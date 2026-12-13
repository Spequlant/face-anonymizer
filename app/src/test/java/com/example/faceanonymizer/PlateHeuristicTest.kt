package com.example.faceanonymizer

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateHeuristicTest {
    private val w = 640
    private val h = 360

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Šedé zašuměné pozadí. */
    private fun background(seed: Long = 3): IntArray {
        val rnd = Random(seed)
        return IntArray(w * h) { val v = 90 + rnd.nextInt(20); rgb(v, v, v) }
    }

    /** Syntetická EU značka: bílý obdélník s rámečkem, modrým pruhem vlevo a 7 černými „znaky“. */
    private fun drawPlate(img: IntArray, x0: Int, y0: Int, pw: Int, ph: Int, euStrip: Boolean = true) {
        for (y in y0 until y0 + ph) for (x in x0 until x0 + pw) img[y * w + x] = rgb(235, 235, 230)
        val strip = if (euStrip) pw / 11 else 0
        for (y in y0 until y0 + ph) for (x in x0 until x0 + strip) img[y * w + x] = rgb(20, 50, 170)
        val charTop = y0 + ph / 6
        val charBottom = y0 + ph - ph / 6
        val area = pw - strip - pw / 12
        val cw = area / 9
        for (c in 0 until 7) {
            val cx = x0 + strip + pw / 24 + c * area / 7
            for (y in charTop until charBottom) for (x in cx until cx + cw) {
                // Znak = dva svislé tahy a vodorovná příčka (hodně svislých hran).
                val stroke = (x - cx) < cw / 3 || (x - cx) >= cw - cw / 3 || (y - charTop) in (ph / 3)..(ph / 3 + 2)
                if (stroke) img[y * w + x] = rgb(15, 15, 15)
            }
        }
    }

    @Test
    fun findsSyntheticEuPlate() {
        val img = background()
        drawPlate(img, 250, 200, 140, 30)
        val found = PlateHeuristic.detect(img, w, h)
        assertEquals(1, found.size)
        val r = found[0].rect
        assertTrue(found[0].euStrip)
        // Kandidát pokrývá celou značku (s rezervou).
        assertTrue(r.left <= 250f / w && r.right >= 385f / w)
        assertTrue(r.top <= 205f / h && r.bottom >= 225f / h)
    }

    @Test
    fun plateWithoutStripNeedsBrightFrame() {
        val img = background()
        drawPlate(img, 100, 60, 150, 32, euStrip = false)
        val found = PlateHeuristic.detect(img, w, h)
        assertEquals(1, found.size)
        assertTrue(!found[0].euStrip)
    }

    @Test
    fun emptySceneAndGradientGiveNothing() {
        assertTrue(PlateHeuristic.detect(background(), w, h).isEmpty())
        val gradient = IntArray(w * h) { i -> val v = (i % w) * 255 / w; rgb(v, v, v) }
        assertTrue(PlateHeuristic.detect(gradient, w, h).isEmpty())
    }

    @Test
    fun darkGrilleIsRejected() {
        // Mřížka chladiče: husté svislé hrany, ale tmavé pozadí bez světlého rámečku.
        val img = background()
        for (y in 200 until 230) for (x in 200 until 360) {
            val v = if ((x / 3) % 2 == 0) 25 else 70
            img[y * w + x] = rgb(v, v, v)
        }
        assertTrue(PlateHeuristic.detect(img, w, h).isEmpty())
    }

    @Test
    fun tooSmallInputIsSafe() {
        assertTrue(PlateHeuristic.detect(IntArray(10), 5, 2).isEmpty())
    }

    @Test
    fun suppressKeepsBestOfOverlapping() {
        val a = PlateCandidate(FloatRect(0.1f, 0.1f, 0.3f, 0.15f), 0.9f, true)
        val b = PlateCandidate(FloatRect(0.11f, 0.1f, 0.31f, 0.15f), 0.7f, false)
        val c = PlateCandidate(FloatRect(0.6f, 0.6f, 0.8f, 0.65f), 0.6f, false)
        assertEquals(listOf(a, c), PlateHeuristic.suppress(listOf(b, c, a)))
    }
}
