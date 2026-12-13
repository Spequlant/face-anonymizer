package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.min

/** Převod časových razítek snímků z kamery na společné monotónní hodiny (System.nanoTime). */
object ClockMapper {
    /** Snímek nemůže být z budoucnosti víc než o tuto toleranci. */
    private const val MIN_LATENCY_NS = -5_000_000L

    /** A zpoždění do doručení do aplikace je rozumně pod 2 s. */
    private const val MAX_LATENCY_NS = 2_000_000_000L

    /**
     * Čas pořízení snímku v µs na hodinách `System.nanoTime`. Časové razítko z kamery je buď
     * na hodinách `nanoTime` (monotonic), nebo `elapsedRealtimeNanos` (boottime); zdroj se pozná
     * podle toho, které hodiny dávají věrohodné zpoždění. Když žádné, použije se čas doručení.
     */
    fun toMonotonicUs(frameTimestampNs: Long, nowMonotonicNs: Long, nowElapsedRealtimeNs: Long): Long {
        val dMono = nowMonotonicNs - frameTimestampNs
        val dReal = nowElapsedRealtimeNs - frameTimestampNs
        val monoOk = dMono in MIN_LATENCY_NS..MAX_LATENCY_NS
        val realOk = dReal in MIN_LATENCY_NS..MAX_LATENCY_NS
        val latencyNs = when {
            monoOk && realOk -> min(abs(dMono), abs(dReal))
            monoOk -> dMono
            realOk -> dReal
            else -> 0L
        }
        return (nowMonotonicNs - latencyNs.coerceAtLeast(0L)) / 1000L
    }
}

/** Časování zvuku na společných hodinách a ořez zvuku před prvním snímkem videa. */
object AudioSync {
    /** Čas (µs) vzorku č. 0 z páru (pozice, čas) z `AudioRecord.getTimestamp`. */
    fun t0FromTimestamp(nanoTimeNs: Long, framePosition: Long, sampleRate: Int): Long =
        nanoTimeNs / 1000L - framePosition * 1_000_000L / sampleRate

    /** Záložní odhad t0 podle času doručení bloku: konec bloku minus jeho délka. */
    fun t0FromArrival(arrivalUs: Long, samplesReadSoFar: Long, sampleRate: Int): Long =
        arrivalUs - samplesReadSoFar * 1_000_000L / sampleRate

    fun sampleTimeUs(t0Us: Long, index: Long, sampleRate: Int): Long =
        t0Us + index * 1_000_000L / sampleRate

    /**
     * Kolik vzorků od indexu [firstIndex] je před začátkem videa [originUs] a musí se zahodit
     * (zvuk před prvním snímkem videa nemá obraz).
     */
    fun samplesToDrop(firstIndex: Long, t0Us: Long, originUs: Long, sampleRate: Int): Long {
        val needed = ceilDiv((originUs - t0Us) * sampleRate, 1_000_000L)
        return (needed - firstIndex).coerceAtLeast(0L)
    }

    /** PTS vzorku [index] vůči začátku videa. */
    fun relativePtsUs(t0Us: Long, index: Long, originUs: Long, sampleRate: Int): Long =
        sampleTimeUs(t0Us, index, sampleRate) - originUs

    private fun ceilDiv(a: Long, b: Long): Long = Math.floorDiv(a + b - 1, b)
}
