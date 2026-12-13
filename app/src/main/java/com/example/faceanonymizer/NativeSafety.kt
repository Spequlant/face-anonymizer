package com.example.faceanonymizer

import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Od 2.0.2: pomůcky proti pádům v nativním kódu (čistě JVM, otestovatelné).
 * Nativní pád nejde zachytit try/catch, proto se hlídá pořadí a četnost volání a chybný kód se při opakování obchází.
 */

/** Uvolnění zdroje přesně jednou, i když se zavolá víckrát nebo z více vláken (MediaExtractor, MediaCodec…). */
class ReleaseOnce(private val action: () -> Unit) {
    private val done = AtomicBoolean(false)

    val isReleased: Boolean get() = done.get()

    /** Vrací true, jen když akce právě proběhla (poprvé). Výjimky se nepropagují. */
    fun release(): Boolean {
        if (!done.compareAndSet(false, true)) return false
        try {
            action()
        } catch (_: Throwable) {
            // Uvolnění nesmí shodit úklid dalších zdrojů.
        }
        return true
    }
}

/**
 * Jeden zámek na „startovní“ volání nativního media API (miniatura, otevření MediaExtractor, dotazy na kodeky,
 * vytvoření a spuštění kodérů). Souběžné volání z více vláken (miniatura z UI × služba) bylo podezřelé z pádu v libmedia_jni.
 */
object MediaNativeLock {
    private val lock = ReentrantLock()

    /** Spustí [block] pod zámkem; když ho nezíská do [timeoutMs], vrátí null a [block] se nespustí. */
    fun <T> tryRun(timeoutMs: Long, block: () -> T): T? {
        val got = try {
            lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!got) return null
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** Pro zpracování videa: počká na zámek; po [timeoutMs] pokračuje i bez něj (zpracování se kvůli tomu nezastaví). */
    fun <T> runAlways(timeoutMs: Long, block: () -> T): T {
        val got = try {
            lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        try {
            return block()
        } finally {
            if (got) lock.unlock()
        }
    }
}

/** Pořadí kodeků, které se zkusí; null = výchozí kodek pro typ (createByType), řetězec = konkrétní jméno. */
object CodecFallback {
    class Info(val name: String, val software: Boolean)

    val SW_VIDEO_ENCODERS = listOf("c2.android.avc.encoder", "OMX.google.h264.encoder")
    val SW_AAC_ENCODERS = listOf("c2.android.aac.encoder", "OMX.google.aac.encoder")

    fun isSoftwareName(name: String): Boolean =
        name.startsWith("c2.android.") || name.startsWith("OMX.google.") || name.startsWith("c2.google.")

    /**
     * [available] = kodeky z MediaCodecList pro daný typ, [known] = jména softwarových kodeků, která se zkusí první,
     * i když je seznam nevrátí (některá zařízení je skrývají).
     * Normálně: výchozí, pak software. S [softwareOnly]: jen software (a když žádný není, výchozí – lepší než nic).
     */
    fun order(available: List<Info>, softwareOnly: Boolean, known: List<String> = emptyList()): List<String?> {
        val software = LinkedHashSet<String>()
        for (n in known) if (available.any { it.name == n }) software += n
        for (i in available) if (i.software) software += i.name
        return if (softwareOnly) {
            if (software.isEmpty()) listOf(null) else software.toList()
        } else {
            listOf<String?>(null) + software.toList()
        }
    }
}

/** Volba rozměru výstupu: požadovaný → zarovnaný na 16 → zmenšené varianty se stejným poměrem → 1280×720 → 640×360. */
object EncoderSizing {
    private val LONG_SIDES = intArrayOf(1280, 1024, 854, 640)

    fun candidates(wantedW: Int, wantedH: Int): List<Pair<Int, Int>> {
        val out = LinkedHashSet<Pair<Int, Int>>()
        if (wantedW <= 0 || wantedH <= 0) return listOf(1280 to 720, 640 to 360)
        out += wantedW to wantedH
        out += OfflineConfig.align16(wantedW) to OfflineConfig.align16(wantedH)
        val longSide = max(wantedW, wantedH)
        for (side in LONG_SIDES) {
            if (side >= longSide) continue
            val scale = side / longSide.toFloat()
            out += OfflineConfig.align16((wantedW * scale).roundToInt()) to OfflineConfig.align16((wantedH * scale).roundToInt())
        }
        val landscape = wantedW >= wantedH
        out += if (landscape) 1280 to 720 else 720 to 1280
        out += if (landscape) 640 to 360 else 360 to 640
        return out.toList()
    }

    /** První kandidát, který [isSupported] přijme (výjimka z dotazu = nepodporováno); null, když žádný. */
    fun choose(wantedW: Int, wantedH: Int, isSupported: (Int, Int) -> Boolean): Pair<Int, Int>? =
        candidates(wantedW, wantedH).firstOrNull { (w, h) ->
            try {
                isSupported(w, h)
            } catch (_: Throwable) {
                false
            }
        }
}

/** Rozměry miniatury: žádná nulová/záporná velikost (getScaledFrameAtTime s neplatnými rozměry). */
object ThumbMath {
    fun scaledSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0 || maxSide <= 0) return null
        val scale = min(1f, maxSide.toFloat() / max(width, height))
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }
}

/** Názvy kroků ve stopě zpracování; podle nich se pozná, jestli proces zemřel u kodeku. */
object TraceStage {
    private val CODEC_PREFIXES = listOf("kodér", "dekodér", "první snímek", "zpracování snímků")

    fun isCodecStage(stage: String): Boolean = CODEC_PREFIXES.any { stage.startsWith(it) }
}

/**
 * Pojistka po opakovaných pádech (čistě JVM, soubor v soukromé složce).
 * - Po JAKÉMKOLI úmrtí procesu uprostřed zpracování videa se vypne GPU delegát živého landmarkeru (živý FaceLandmarker
 *   se při přechodu do offline režimu zavírá a GPU/GL kontext na Mali byl hlavní podezřelý).
 * - Po [SW_AFTER] po sobě jdoucích úmrtích v kroku kodeku se použijí softwarové kodeky.
 * Úspěšné dokončení zpracování vynuluje počítadlo kodeků; [reset] vrátí vše (tlačítko v „Poslední chyba“).
 */
class SafeMode(private val file: File) {
    class State(val codecDeaths: Int, val offlineDeaths: Int, val gpuOff: Boolean, val lastKey: String)

    @Synchronized
    fun state(): State {
        val map = HashMap<String, String>()
        runCatching {
            file.readLines().forEach { line ->
                val i = line.indexOf('=')
                if (i > 0) map[line.substring(0, i)] = line.substring(i + 1)
            }
        }
        return State(
            codecDeaths = map["codec"]?.toIntOrNull() ?: 0,
            offlineDeaths = map["offline"]?.toIntOrNull() ?: 0,
            gpuOff = map["gpuOff"] == "1",
            lastKey = map["key"] ?: "",
        )
    }

    @Synchronized
    private fun write(s: State) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText("codec=${s.codecDeaths}\noffline=${s.offlineDeaths}\ngpuOff=${if (s.gpuOff) 1 else 0}\nkey=${s.lastKey}\n")
        }
    }

    /** Zaregistruje nedokončené zpracování z mrtvého procesu (jednou na proces). Vrací true, když se započítalo. */
    @Synchronized
    fun registerDeath(entry: PipelineTrace.Entry): Boolean {
        if (!entry.running) return false
        val key = "${entry.pid}:${entry.timeMs}"
        val s = state()
        if (s.lastKey == key) return false
        write(
            State(
                codecDeaths = if (TraceStage.isCodecStage(entry.stage)) s.codecDeaths + 1 else s.codecDeaths,
                offlineDeaths = s.offlineDeaths + 1,
                gpuOff = true,
                lastKey = key,
            ),
        )
        return true
    }

    @Synchronized
    fun onJobSucceeded() {
        val s = state()
        if (s.codecDeaths != 0 || s.offlineDeaths != 0) write(State(0, 0, s.gpuOff, s.lastKey))
    }

    fun softwareCodecs(): Boolean = state().codecDeaths >= SW_AFTER

    fun gpuOff(): Boolean = state().gpuOff

    @Synchronized
    fun reset() {
        write(State(0, 0, false, state().lastKey))
    }

    fun isActive(): Boolean = softwareCodecs() || gpuOff()

    companion object {
        const val SW_AFTER = 2
    }
}
