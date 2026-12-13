package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRegionTest {
    private val w = 1280
    private val h = 720

    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, FloatRect(l, t, r, b))

    @Test
    fun offModeProducesNothing() {
        assertTrue(TextRegionPlanner.plan(listOf(line("Ahoj", 10f, 10f, 200f, 50f)), TextMode.OFF, w, h).isEmpty())
    }

    @Test
    fun allModeKeepsEveryLineAndPadsAndNormalizes() {
        val out = TextRegionPlanner.plan(listOf(line("Ahoj svete", 100f, 100f, 400f, 140f)), TextMode.ALL, w, h)
        assertEquals(1, out.size)
        val r = out[0]
        // výška 40 → rezerva x 12 px, y 8 px
        assertEquals((100f - 12f) / w, r.left, 1e-5f)
        assertEquals((100f - 8f) / h, r.top, 1e-5f)
        assertEquals((400f + 12f) / w, r.right, 1e-5f)
        assertEquals((140f + 8f) / h, r.bottom, 1e-5f)
    }

    @Test
    fun platesModeKeepsOnlyPlateLikeLines() {
        val lines = listOf(
            line("1AB 2345", 100f, 100f, 400f, 160f),
            line("PRODEJNA", 100f, 300f, 400f, 360f),
            line("1AB 2345", 500f, 100f, 560f, 160f), // čtverec, ne SPZ
        )
        val out = TextRegionPlanner.plan(lines, TextMode.PLATES, w, h)
        assertEquals(1, out.size)
        assertTrue(out[0].left < 100f / w)
    }

    @Test
    fun tinyNoiseAndBlankTextAreIgnored() {
        val lines = listOf(
            line("x", 10f, 10f, 30f, 14f), // 4 px < 1,2 % z 720
            line("   ", 10f, 100f, 300f, 140f),
            line("OK", 10f, 200f, 100f, 240f),
        )
        assertEquals(1, TextRegionPlanner.plan(lines, TextMode.ALL, w, h).size)
    }

    @Test
    fun regionsAreClippedToImage() {
        val out = TextRegionPlanner.plan(listOf(line("Okraj", 0f, 0f, 1280f, 40f)), TextMode.ALL, w, h)
        val r = out.single()
        assertEquals(0f, r.left, 0f)
        assertEquals(0f, r.top, 0f)
        assertEquals(1f, r.right, 0f)
    }

    @Test
    fun invalidDimensionsGiveNothing() {
        assertTrue(TextRegionPlanner.plan(listOf(line("a", 0f, 0f, 10f, 10f)), TextMode.ALL, 0, 0).isEmpty())
    }

    @Test
    fun textRenderModeFallsBackToPixelateForFaceOnlyModes() {
        assertEquals(AnonymizationMode.PIXELATE, TextRegionPlanner.textRenderMode(AnonymizationMode.EYE_BAR))
        assertEquals(AnonymizationMode.PIXELATE, TextRegionPlanner.textRenderMode(AnonymizationMode.EMOJI))
        assertEquals(AnonymizationMode.PIXELATE, TextRegionPlanner.textRenderMode(AnonymizationMode.OVAL_BLUR))
        assertEquals(AnonymizationMode.BLUR, TextRegionPlanner.textRenderMode(AnonymizationMode.BLUR))
        assertEquals(AnonymizationMode.BLACKOUT, TextRegionPlanner.textRenderMode(AnonymizationMode.BLACKOUT))
        assertEquals(AnonymizationMode.SOLID_COLOR, TextRegionPlanner.textRenderMode(AnonymizationMode.SOLID_COLOR))
        assertEquals(AnonymizationMode.GLITCH, TextRegionPlanner.textRenderMode(AnonymizationMode.GLITCH))
    }

    // ---- podržení

    private val box = FloatRect(0.1f, 0.1f, 0.3f, 0.2f)

    @Test
    fun holdKeepsRegionFor500ms() {
        val hold = TextRegionHold()
        hold.update(1000, listOf(box))
        assertEquals(1, hold.active(1000).size)
        assertEquals(1, hold.active(1500).size)
        assertTrue(hold.active(1501).isEmpty())
    }

    @Test
    fun newResultRefreshesAndReplacesOverlappingRegion() {
        val hold = TextRegionHold()
        hold.update(0, listOf(box))
        val moved = FloatRect(0.11f, 0.1f, 0.31f, 0.2f)
        hold.update(400, listOf(moved))
        val active = hold.active(800)
        assertEquals(1, active.size)
        assertEquals(moved, active[0])
    }

    @Test
    fun unconfirmedRegionSurvivesOneMissedRunButExpires() {
        val hold = TextRegionHold()
        hold.update(0, listOf(box))
        hold.update(200, emptyList()) // OCR jednou nic nenašlo
        assertEquals(1, hold.active(300).size)
        hold.update(400, emptyList())
        assertTrue(hold.active(501).isEmpty())
    }

    @Test
    fun separateRegionsAreKeptSeparately() {
        val hold = TextRegionHold()
        val other = FloatRect(0.6f, 0.6f, 0.9f, 0.7f)
        hold.update(0, listOf(box, other))
        assertEquals(2, hold.active(100).size)
        hold.update(300, listOf(other))
        assertEquals(2, hold.active(400).size)
        assertEquals(1, hold.active(700).size)
    }

    @Test
    fun clearAndTimeGoingBackwards() {
        val hold = TextRegionHold()
        hold.update(5000, listOf(box))
        assertTrue(hold.active(10).isEmpty())
        hold.update(0, listOf(box))
        hold.clear()
        assertTrue(hold.active(0).isEmpty())
    }
}
