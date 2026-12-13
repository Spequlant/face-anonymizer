package com.example.faceanonymizer

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Tvář pro účely vyřazení: id stopy z [FaceTracker] a normalizovaný obdélník (0–1).
 * Od 2.1 volitelně i podpis vzhledu a příznak podržení (pro [ExclusionBinder] s následováním vyřazené tváře).
 */
data class FaceCandidate(
    val id: Int,
    val bounds: FloatRect,
    val signature: FloatArray? = null,
    val held: Boolean = false,
)

/**
 * Tváře vyřazené z anonymizace (uživatel na ně klepl). Vyřazení se váže na id stopy z [FaceTracker].
 *
 * Bezpečný výchozí stav je anonymizovat: vyřazení platí jen dokud je stopa vidět. Když stopa
 * zmizí na déle než [forgetMs] (1 s), vyřazení se zapomene. Pokud se do [forgetMs] objeví nová
 * stopa na stejném místě (tracker po delším výpadku přidělí nové id), vyřazení se na ni přenese.
 *
 * Čistě JVM, vláknově bezpečné.
 *
 * Od 1.7: [forgetMs] může být delší než [inheritMs] – vyřazení stopy přežije zakrytí, po kterém
 * [FaceTracker] stopu znovu rozpozná (stejné id), ale přenos na CIZÍ nové id na stejném místě
 * se povolí jen krátce po ztrátě (soukromí: jiná osoba na stejném místě nesmí zdědit vyřazení).
 */
class ExclusionStore(
    private val forgetMs: Long = DEFAULT_FORGET_MS,
    private val inheritMs: Long = forgetMs,
) {
    private class Excluded(var lastSeenMs: Long, var bounds: FloatRect?)

    private val excluded = LinkedHashMap<Int, Excluded>()
    private val latestBounds = HashMap<Int, FloatRect>()
    private val knownIds = HashMap<Int, Long>()

    /** Počet aktuálně vyřazených stop. */
    @get:Synchronized
    val size: Int get() = excluded.size

    @Synchronized
    fun isExcluded(id: Int): Boolean = excluded.containsKey(id)

    @Synchronized
    fun ids(): Set<Int> = excluded.keys.toSet()

    @Synchronized
    fun clear() {
        excluded.clear()
    }

    /** Přepne vyřazení stopy [id]; vrací nový stav (true = vyřazena). */
    @Synchronized
    fun toggle(id: Int, nowMs: Long): Boolean {
        if (excluded.remove(id) != null) return false
        excluded[id] = Excluded(nowMs, latestBounds[id])
        return true
    }

    /** „Jen já“: vyřadí jen stopu [id], ostatní vyřazení zruší. */
    @Synchronized
    fun excludeOnly(id: Int, nowMs: Long) {
        excluded.clear()
        excluded[id] = Excluded(nowMs, latestBounds[id])
    }

    /**
     * Aktualizace po každém snímku se všemi sledovanými tvářemi (včetně podržených).
     * Zapomíná vypršená vyřazení a přenáší vyřazení na nové stopy na stejném místě.
     */
    @Synchronized
    fun update(nowMs: Long, faces: List<FaceCandidate>) {
        // Čas šel zpět (restart) → začít znovu.
        if (excluded.values.any { nowMs < it.lastSeenMs }) {
            excluded.clear()
            knownIds.clear()
        }
        val present = faces.associateBy { it.id }
        latestBounds.clear()
        for (f in faces) latestBounds[f.id] = f.bounds

        // 1) Vyřazené stopy, které jsou vidět.
        for ((id, entry) in excluded) {
            val face = present[id] ?: continue
            entry.lastSeenMs = nowMs
            entry.bounds = face.bounds
        }

        // 2) Nové stopy (id, které jsme ještě neviděli) mohou zdědit vyřazení ztracené stopy.
        for (face in faces) {
            if (knownIds.containsKey(face.id)) continue
            val lostId = excluded.entries
                .filter { (id, e) -> !present.containsKey(id) && nowMs - e.lastSeenMs <= inheritMs && e.bounds != null }
                .minByOrNull { (_, e) -> distance(e.bounds!!, face.bounds) }
                ?.takeIf { (_, e) -> sameSpot(e.bounds!!, face.bounds) }
                ?.key
            if (lostId != null) {
                excluded.remove(lostId)
                excluded[face.id] = Excluded(nowMs, face.bounds)
            }
        }

        // 3) Zapomenout vyřazení stop, které jsou pryč déle než forgetMs.
        val iterator = excluded.entries.iterator()
        while (iterator.hasNext()) {
            val (id, e) = iterator.next()
            if (!present.containsKey(id) && nowMs - e.lastSeenMs > forgetMs) iterator.remove()
        }

        for (f in faces) knownIds[f.id] = nowMs
        knownIds.entries.removeAll { nowMs - it.value > KNOWN_TTL_MS }
    }

    private fun distance(a: FloatRect, b: FloatRect): Float =
        hypot(centerX(a) - centerX(b), centerY(a) - centerY(b))

    private fun centerX(r: FloatRect) = (r.left + r.right) / 2f

    private fun centerY(r: FloatRect) = (r.top + r.bottom) / 2f

    /** Stejné místo: překryv IoU ≥ 0,2 nebo střed blíž než 0,75× větší rozměr. */
    private fun sameSpot(a: FloatRect, b: FloatRect): Boolean {
        val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val inter = ix * iy
        val union = a.width * a.height + b.width * b.height - inter
        if (union > 0f && inter / union >= MIN_IOU) return true
        val size = max(max(a.width, a.height), max(b.width, b.height))
        return size > 0f && distance(a, b) <= MATCH_FACTOR * size
    }

    companion object {
        const val DEFAULT_FORGET_MS = 1000L

        /** Živý náhled od 1.7: vyřazení přežije znovurozpoznání stopy po zakrytí. */
        const val LIVE_FORGET_MS = FaceTracker.DEFAULT_REID_MS + 500L
        const val MIN_IOU = 0.2f
        const val MATCH_FACTOR = 0.75f
        private const val KNOWN_TTL_MS = 10_000L

        /** Největší tvář podle plochy („Jen já“ = nejblíž kameře); null pro prázdný seznam. */
        fun largestId(faces: List<FaceCandidate>): Int? =
            faces.maxByOrNull { it.bounds.width * it.bounds.height }?.id
    }
}
