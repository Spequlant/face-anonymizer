package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceAndFadeTest {
    private fun sig(vararg colors: Int): FloatArray =
        AppearanceSignature.fromArgb(IntArray(240) { colors[it % colors.size] })!!

    @Test
    fun identicalPixelsAreFullySimilar() {
        val a = sig(0xFFC89070.toInt(), 0xFF402010.toInt())
        assertEquals(1f, AppearanceSignature.similarity(a, a.copyOf()), 1e-4f)
    }

    @Test
    fun differentColorsAreDissimilar() {
        val red = sig(0xFFE02020.toInt())
        val blue = sig(0xFF2020E0.toInt())
        assertTrue(AppearanceSignature.similarity(red, blue) < 0.1f)
    }

    @Test
    fun grayPixelsUseBrightnessBins() {
        val dark = sig(0xFF202020.toInt())
        val light = sig(0xFFE0E0E0.toInt())
        assertTrue(AppearanceSignature.similarity(dark, light) < 0.1f)
        assertEquals(1f, AppearanceSignature.similarity(dark, sig(0xFF262626.toInt())), 1e-4f)
    }

    @Test
    fun histogramIsNormalizedAndHasExpectedSize() {
        val s = sig(0xFF00FF00.toInt(), 0xFF808080.toInt())
        assertEquals(AppearanceSignature.SIZE, s.size)
        assertEquals(1f, s.sum(), 1e-4f)
    }

    @Test
    fun tooFewPixelsGiveNoSignature() {
        assertNull(AppearanceSignature.fromArgb(IntArray(8) { -1 }))
        assertNull(AppearanceSignature.fromArgb(IntArray(100) { -1 }, count = 3))
    }

    @Test
    fun missingSignaturesAreNotSimilar() {
        assertEquals(0f, AppearanceSignature.similarity(null, sig(-1)), 0f)
    }

    @Test
    fun blendKeepsNormalizationAndMovesTowardsNew() {
        val a = sig(0xFFE02020.toInt())
        val b = sig(0xFF2020E0.toInt())
        val m = AppearanceSignature.blend(a, b, keep = 0.8f)!!
        assertEquals(1f, m.sum(), 1e-4f)
        assertTrue(AppearanceSignature.similarity(m, a) > AppearanceSignature.similarity(m, b))
        assertEquals(a.toList(), AppearanceSignature.blend(a, null)!!.toList())
        assertEquals(b.toList(), AppearanceSignature.blend(null, b)!!.toList())
    }

    @Test
    fun fadeIsFullDuringHoldThenLinear() {
        assertEquals(1f, TrackFade.alpha(0, 300, 250), 0f)
        assertEquals(1f, TrackFade.alpha(300, 300, 250), 0f)
        assertEquals(0.5f, TrackFade.alpha(425, 300, 250), 1e-4f)
        assertEquals(0f, TrackFade.alpha(550, 300, 250), 0f)
        assertEquals(0f, TrackFade.alpha(301, 300, 0), 0f)
    }

    @Test
    fun padGrowsImmediatelyAndShrinksSlowly() {
        val p = PadSmoother(releaseMs = 250)
        assertEquals(0f, p.smooth(1, 0f, 0), 0f)
        assertEquals(0.3f, p.smooth(1, 0.3f, 33), 0f)
        val after = p.smooth(1, 0f, 66)
        assertTrue(after > 0.2f && after < 0.3f)
        var v = after
        for (ms in 99L..2_000L step 33L) v = p.smooth(1, 0f, ms)
        assertTrue(v < 0.01f)
    }

    @Test
    fun padSmootherForgetsTracksAndHandlesTimeGoingBack() {
        val p = PadSmoother()
        p.smooth(1, 0.4f, 100)
        p.retain(emptySet())
        assertEquals(0.1f, p.smooth(1, 0.1f, 133), 0f)
        p.smooth(2, 0.4f, 500)
        assertEquals(0.05f, p.smooth(2, 0.05f, 100), 0f)
    }
}
