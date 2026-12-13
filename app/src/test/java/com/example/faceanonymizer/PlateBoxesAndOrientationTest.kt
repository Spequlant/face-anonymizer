package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Boxy modelu SPZ, EXIF orientace fotek z galerie a audio trasa se změnou hlasu (2.0). */
class PlateBoxesAndOrientationTest {
    @Test
    fun plausibleKeepsPlatesAndRejectsFacadesAndSigns() {
        // EU značka 104×22 px na snímku 1280×960.
        assertTrue(PlateBoxes.plausible(FloatRect(0.40f, 0.70f, 0.40f + 104f / 1280, 0.70f + 22f / 960), 1280, 960))
        // Čtvercovější moto značka (poměr ≈ 1,6).
        assertTrue(PlateBoxes.plausible(FloatRect(0.5f, 0.5f, 0.5f + 48f / 1280, 0.5f + 30f / 960), 1280, 960))
        // Obří box přes fasádu (40 % snímku).
        assertFalse(PlateBoxes.plausible(FloatRect(0.1f, 0.0f, 0.6f, 0.8f), 1280, 960))
        // Vysoká úzká cedule.
        assertFalse(PlateBoxes.plausible(FloatRect(0.5f, 0.2f, 0.52f, 0.3f), 1280, 960))
        // Dlouhý pruh textu (poměr ≈ 12).
        assertFalse(PlateBoxes.plausible(FloatRect(0.1f, 0.5f, 0.1f + 240f / 1280, 0.5f + 20f / 960), 1280, 960))
        assertFalse(PlateBoxes.plausible(FloatRect(0.5f, 0.5f, 0.5f, 0.6f), 1280, 960))
    }

    @Test
    fun tilesCoverWholeFrameWithOverlap() {
        val t = PlateBoxes.tiles()
        assertEquals(4, t.size)
        for (x in listOf(0.01f, 0.5f, 0.99f)) for (y in listOf(0.01f, 0.5f, 0.99f)) {
            assertTrue(t.any { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom })
        }
        assertTrue(t[0].right > t[1].left) // překryv
    }

    @Test
    fun suppressKeepsBestOfOverlapping() {
        val a = PlateBoxes.Scored(FloatRect(0.1f, 0.1f, 0.3f, 0.2f), 0.9f)
        val b = PlateBoxes.Scored(FloatRect(0.11f, 0.1f, 0.31f, 0.2f), 0.5f)
        val c = PlateBoxes.Scored(FloatRect(0.6f, 0.6f, 0.8f, 0.7f), 0.4f)
        assertEquals(listOf(a, c), PlateBoxes.suppress(listOf(b, c, a)))
    }

    @Test
    fun padGrowsAndClamps() {
        val p = PlateBoxes.pad(FloatRect(0.4f, 0.4f, 0.6f, 0.5f))
        assertEquals(0.37f, p.left, 1e-5f)
        assertEquals(0.63f, p.right, 1e-5f)
        assertEquals(0.385f, p.top, 1e-5f)
        val edge = PlateBoxes.pad(FloatRect(0f, 0f, 1f, 0.1f))
        assertEquals(0f, edge.left, 0f)
        assertEquals(1f, edge.right, 0f)
    }

    @Test
    fun iouBasics() {
        val r = FloatRect(0f, 0f, 1f, 1f)
        assertEquals(1f, PlateBoxes.iou(r, r), 1e-6f)
        assertEquals(0f, PlateBoxes.iou(r, FloatRect(2f, 2f, 3f, 3f)), 0f)
        assertEquals(1f / 3f, PlateBoxes.iou(FloatRect(0f, 0f, 2f, 1f), FloatRect(1f, 0f, 3f, 1f)), 1e-6f)
    }

    private fun apply(m: FloatArray, x: Float, y: Float) = Pair(m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5])

    @Test
    fun exifOrientationMatrices() {
        assertNull(ExifOrientation.matrix(1))
        assertNull(ExifOrientation.matrix(0))
        // 6 = otočit o 90° po směru: bod (1, 0) → (0, 1).
        assertEquals(Pair(0f, 1f), apply(ExifOrientation.matrix(6)!!, 1f, 0f))
        // 8 = 90° proti směru: (1, 0) → (0, −1).
        assertEquals(Pair(0f, -1f), apply(ExifOrientation.matrix(8)!!, 1f, 0f))
        assertEquals(Pair(-1f, -2f), apply(ExifOrientation.matrix(3)!!, 1f, 2f))
        for (o in 2..8) {
            val m = ExifOrientation.matrix(o)!!
            val det = m[0] * m[4] - m[1] * m[3]
            assertEquals(1f, kotlin.math.abs(det), 1e-6f) // bez změny měřítka
            assertEquals(o in 5..8, ExifOrientation.swapsSides(o))
        }
        assertFalse(ExifOrientation.swapsSides(1))
    }

    @Test
    fun voiceChangeDisablesAudioPassthrough() {
        assertEquals(AudioRoute.PASSTHROUGH, AudioPlan.decide("audio/mp4a-latm", 30, hasDecoder = true))
        assertEquals(AudioRoute.TRANSCODE, AudioPlan.decide("audio/mp4a-latm", 30, hasDecoder = true, needsPcm = true))
        // Bez dekodéru se původní hlas nesmí propašovat: zvuk se vynechá.
        assertEquals(AudioRoute.NONE, AudioPlan.decide("audio/mp4a-latm", 30, hasDecoder = false, needsPcm = true))
    }
}
