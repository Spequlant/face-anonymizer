package com.example.faceanonymizer

import kotlin.math.abs

/**
 * Pevná časová osa záznamu (CFR): snímek č. k má obsahový čas `origin + k/fps` a PTS `k/fps`.
 * Zdrojové snímky chodí nepravidelně (VFR); na každý tick osy se vybere nejbližší snímek
 * (chybí-li nový, předchozí se zdvojí, přebývající se zahodí). Čistě JVM.
 */
class CfrTimeline(val fps: Int = RecordingConfig.FPS) {
    @Volatile
    var originUs: Long = -1L
        private set

    val started: Boolean get() = originUs >= 0

    fun start(originUs: Long) {
        this.originUs = originUs
    }

    fun reset() {
        originUs = -1L
    }

    /** PTS ticku [k] od začátku záznamu (µs); bez kumulace zaokrouhlovací chyby. */
    fun ptsUs(k: Long): Long = k * 1_000_000L / fps

    /** Čas na sdílených hodinách, který tick [k] zobrazuje. */
    fun contentTimeUs(k: Long): Long = originUs + ptsUs(k)

    /**
     * Kolik ticků od [nextTick] je už „splatných“: tick se zpracuje, až uplyne [delayUs]
     * po jeho obsahovém čase (výsledek detekce k tomu snímku musí stihnout dorazit).
     */
    fun dueTicks(nowUs: Long, delayUs: Long, nextTick: Long): Long {
        if (!started) return 0
        val elapsed = nowUs - delayUs - originUs
        if (elapsed < 0) return 0
        val lastDue = elapsed * fps / 1_000_000L
        return (lastDue + 1 - nextTick).coerceAtLeast(0)
    }

    /** Čas (na sdílených hodinách), kdy bude splatný tick [k]. */
    fun dueTimeUs(k: Long, delayUs: Long): Long = contentTimeUs(k) + delayUs

    companion object {
        /**
         * Simulace výběru pro testy: pro každý z [tickCount] ticků vrátí index nejbližšího snímku
         * z [frameTimesUs] (rostoucí časy). Snímky se vybírají stejným [FrameRing] jako za běhu.
         */
        fun plan(frameTimesUs: List<Long>, originUs: Long, tickCount: Int, fps: Int = RecordingConfig.FPS): List<Int> {
            val timeline = CfrTimeline(fps).also { it.start(originUs) }
            val ring = FrameRing<Int>(capacity = Int.MAX_VALUE)
            var next = 0
            val out = ArrayList<Int>(tickCount)
            for (k in 0 until tickCount) {
                val t = timeline.contentTimeUs(k.toLong())
                // Snímky, které už „dorazily“ (jejich čas ≤ čas ticku + půl periody), jsou k dispozici.
                while (next < frameTimesUs.size && frameTimesUs[next] <= t + 500_000L / fps) {
                    ring.add(frameTimesUs[next], next)
                    next++
                }
                val picked = ring.pickNearest(t) ?: continue
                out += picked.item
            }
            return out
        }

        /** Počet zdvojených snímků (stejný index po sobě). */
        fun duplicates(indices: List<Int>): Int = indices.zipWithNext().count { (a, b) -> a == b }

        /** Počet zahozených snímků mezi první a poslední vybraným indexem. */
        fun drops(indices: List<Int>): Int {
            if (indices.isEmpty()) return 0
            val span = indices.last() - indices.first() + 1
            return span - indices.toSet().size
        }
    }
}

/**
 * Krátká historie nedávných snímků (podle času vzniku). [pickNearest] vybere nejbližší čas
 * a zahodí starší snímky (osa běží jen dopředu), takže paměť zůstává omezená.
 */
class FrameRing<T>(private val capacity: Int) {
    class Entry<T>(val tsUs: Long, val item: T)

    private val entries = ArrayList<Entry<T>>()

    @get:Synchronized
    val size: Int get() = entries.size

    @Synchronized
    fun clear() = entries.clear()

    /** Přidá snímek; při překročení kapacity zahodí nejstarší. Vrací počet zahozených. */
    @Synchronized
    fun add(tsUs: Long, item: T): Int {
        var removed = 0
        entries += Entry(tsUs, item)
        while (entries.size > capacity) {
            entries.removeAt(0)
            removed++
        }
        return removed
    }

    /** Nejbližší snímek k [timeUs] (při shodě starší); null, když je prázdno. */
    @Synchronized
    fun pickNearest(timeUs: Long): Entry<T>? {
        if (entries.isEmpty()) return null
        var best = 0
        var bestDiff = Long.MAX_VALUE
        for (i in entries.indices) {
            val diff = abs(entries[i].tsUs - timeUs)
            if (diff < bestDiff) {
                bestDiff = diff
                best = i
            }
        }
        val picked = entries[best]
        // Starší už nebudou potřeba.
        if (best > 0) entries.subList(0, best).clear()
        return picked
    }
}

/**
 * Převod PTS z kodéru (čas vložení snímku do Surface) na PTS časové osy. Za každý vykreslený
 * snímek se zaregistruje dvojice (čas vložení, cílové PTS); výstup kodéru se spáruje s nejbližším
 * časem vložení. Snímky, které kodér zahodil, se přeskočí.
 */
class PtsMapper {
    private class Item(val postUs: Long, val ptsUs: Long)

    private val queue = ArrayDeque<Item>()

    /** Hodiny kodéru nesedí s hodinami vložení (neznámý zdroj času): páruje se jen podle pořadí. */
    private var sequential = false

    @Synchronized
    fun register(postUs: Long, ptsUs: Long) {
        queue.addLast(Item(postUs, ptsUs))
    }

    /** PTS pro výstup kodéru s časem [encoderUs], nebo null, když není co spárovat. */
    @Synchronized
    fun map(encoderUs: Long): Long? {
        if (queue.isEmpty()) return null
        if (!sequential && queue.none { abs(it.postUs - encoderUs) <= MAX_MATCH_US }) {
            // Žádný kandidát není blízko: kodér používá jiné hodiny, přepneme na pořadí.
            sequential = true
        }
        if (!sequential) {
            while (queue.size >= 2 && abs(queue[1].postUs - encoderUs) < abs(queue[0].postUs - encoderUs)) {
                queue.removeFirst()
            }
        }
        return queue.removeFirst().ptsUs
    }

    @Synchronized
    fun clear() {
        queue.clear()
        sequential = false
    }

    companion object {
        /** Největší přijatelný rozdíl času vložení a času z kodéru při spárování (µs). */
        const val MAX_MATCH_US = 250_000L
    }
}
