package com.example.faceanonymizer

import kotlin.math.roundToInt

/**
 * Převod síly 0–100 na počet „buněk“ napříč šířkou oblasti.
 * Počítá se relativně k velikosti oblasti, takže anonymizace je stejně silná
 * na malé i velké tváři a nezávisí na rozlišení snímku.
 */
object IntensityScale {
    const val DEFAULT = 50

    fun blurCells(intensity: Int): Int = lerpCells(weak = 14, strong = 4, intensity = intensity)

    fun pixelCells(intensity: Int): Int = lerpCells(weak = 24, strong = 6, intensity = intensity)

    fun glitchCells(intensity: Int): Int = lerpCells(weak = 20, strong = 8, intensity = intensity)

    fun lerpCells(weak: Int, strong: Int, intensity: Int): Int {
        val t = intensity.coerceIn(0, 100) / 100f
        return (weak + (strong - weak) * t).roundToInt().coerceAtLeast(1)
    }

    /** Rozměry mřížky buněk pro oblast width×height (poměr stran se zachovává). */
    fun cellGrid(widthPx: Int, heightPx: Int, cells: Int): Pair<Int, Int> {
        if (widthPx <= 0 || heightPx <= 0) return 1 to 1
        val cw = cells.coerceIn(1, widthPx)
        val ch = (cw * heightPx / widthPx.toFloat()).roundToInt().coerceIn(1, heightPx)
        return cw to ch
    }
}
