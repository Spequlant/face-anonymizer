package com.example.faceanonymizer

import kotlin.math.PI
import kotlin.math.abs

/**
 * One Euro filter (Casiez et al., 2012): dolní propust, jejíž mezní frekvence roste s rychlostí
 * signálu. V klidu silně vyhlazuje (potlačí chvění landmarků), při rychlém pohybu téměř nezpožďuje.
 *
 * @property minCutoff mezní frekvence v klidu [Hz] – menší = hladší, ale pomalejší.
 * @property beta jak moc rychlost zvyšuje mezní frekvenci (v jednotkách signálu za sekundu).
 * @property dCutoff mezní frekvence filtru derivace [Hz].
 *
 * Časy se předávají v milisekundách. Čistě JVM, bez Androidu.
 */
class OneEuroFilter(
    private val minCutoff: Float = 1.5f,
    private val beta: Float = 30f,
    private val dCutoff: Float = 1f,
) {
    private var initialized = false
    private var xPrev = 0f
    private var xRawPrev = 0f
    private var dxPrev = 0f
    private var tPrevMs = 0L

    /** Poslední odhad rychlosti (jednotky signálu za sekundu). */
    val velocity: Float get() = dxPrev

    fun reset() {
        initialized = false
        xPrev = 0f
        dxPrev = 0f
    }

    /** Vyfiltruje hodnotu [x] změřenou v čase [tMs]. První hodnota projde beze změny. */
    fun filter(x: Float, tMs: Long): Float {
        if (!initialized) {
            initialized = true
            xPrev = x
            xRawPrev = x
            dxPrev = 0f
            tPrevMs = tMs
            return x
        }
        val dt = (tMs - tPrevMs) / 1000f
        if (dt <= 0f) return xPrev // stejné či zpětné časové razítko: nic nového

        // Derivace z nefiltrovaných vzorků (z filtrovaných by rychlost přestřelovala o zpoždění filtru).
        val dx = (x - xRawPrev) / dt
        val edx = dxPrev + alpha(dCutoff, dt) * (dx - dxPrev)
        val cutoff = minCutoff + beta * abs(edx)
        val xHat = xPrev + alpha(cutoff, dt) * (x - xPrev)

        xPrev = xHat
        xRawPrev = x
        dxPrev = edx
        tPrevMs = tMs
        return xHat
    }

    companion object {
        /** Vyhlazovací koeficient pro mezní frekvenci [cutoff] a krok [dtSeconds]. */
        fun alpha(cutoff: Float, dtSeconds: Float): Float {
            val tau = 1f / (2f * PI.toFloat() * cutoff)
            return 1f / (1f + tau / dtSeconds)
        }
    }
}
