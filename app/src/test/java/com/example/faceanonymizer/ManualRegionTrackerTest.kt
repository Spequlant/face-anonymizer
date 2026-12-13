package com.example.faceanonymizer

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualRegionTrackerTest {
    private val w = 160
    private val h = 120

    /** Pozadí z náhodného šumu + texturovaný čtverec 24×24 px na pozici ([ox], [oy]). */
    private fun frame(ox: Int, oy: Int, withObject: Boolean = true): IntArray {
        val bg = Random(1)
        val obj = Random(7)
        val out = IntArray(w * h) { 60 + bg.nextInt(40) }
        if (withObject) {
            for (y in 0 until 24) for (x in 0 until 24) {
                val px = ox + x
                val py = oy + y
                if (px in 0 until w && py in 0 until h) out[py * w + px] = if ((x / 4 + y / 4) % 2 == 0) 220 else 20 + obj.nextInt(30)
            }
        }
        return out
    }

    private fun rectPx(x: Int, y: Int) = FloatRect(x / w.toFloat(), y / h.toFloat(), (x + 24) / w.toFloat(), (y + 24) / h.toFloat())

    @Test
    fun followsMovingObject() {
        val tracker = ManualRegionTracker(listOf(ManualRegion(1, startUs = 0L, rect = rectPx(20, 40))))
        var last = FloatRect(0f, 0f, 0f, 0f)
        for (i in 0..20) {
            val x = 20 + i * 3
            val y = 40 + i
            last = tracker.update(i * 33_000L, frame(x, y), w, h).single()
            val cx = (last.left + last.right) / 2f * w
            val cy = (last.top + last.bottom) / 2f * h
            assertEquals("snímek $i x", x + 12f, cx, 2.5f)
            assertEquals("snímek $i y", y + 12f, cy, 2.5f)
        }
        // Velikost zůstává uživatelova (při dobré shodě se nezvětšuje).
        assertEquals(24f / w, last.width, 1e-3f)
    }

    @Test
    fun inactiveBeforeStartAndAfterEnd() {
        val region = ManualRegion(1, startUs = 1_000_000L, rect = rectPx(20, 40), endUs = 2_000_000L)
        val tracker = ManualRegionTracker(listOf(region))
        assertTrue(tracker.update(500_000L, frame(20, 40), w, h).isEmpty())
        assertEquals(1, tracker.update(1_000_000L, frame(20, 40), w, h).size)
        assertTrue(tracker.update(2_100_000L, frame(20, 40), w, h).isEmpty())
    }

    @Test
    fun lostObjectStaysAndGrowsUpToLimit() {
        val start = rectPx(60, 50)
        val tracker = ManualRegionTracker(listOf(ManualRegion(1, 0L, start)))
        tracker.update(0L, frame(60, 50), w, h)
        var last = start
        // Objekt zmizí (jen pozadí) – oblast se nesmí rozjet, jen zůstat a zvětšit se (soukromí).
        val noObject = IntArray(w * h) { 128 }
        for (i in 1..80) last = tracker.update(i * 33_000L, noObject, w, h).single()
        val cx = (last.left + last.right) / 2f
        assertEquals((start.left + start.right) / 2f, cx, 0.02f)
        assertTrue(last.width > start.width * 1.4f)
        assertTrue(last.width <= start.width * ManualRegionTracker.LOST_MAX_GROWTH + 1e-3f)
    }

    @Test
    fun anchorPullsTowardDetectedFace() {
        val tracker = ManualRegionTracker(listOf(ManualRegion(1, 0L, rectPx(60, 50))))
        val flat = IntArray(w * h) { 128 }
        tracker.update(0L, flat, w, h)
        // Detekce mírně vpravo, překryv s oblastí → střed se k ní přitáhne.
        val anchor = rectPx(66, 50)
        val moved = tracker.update(33_000L, flat, w, h, listOf(anchor)).single()
        assertTrue((moved.left + moved.right) / 2f > (rectPx(60, 50).left + rectPx(60, 50).right) / 2f)
    }

    @Test
    fun downscaleLumaKeepsAspect() {
        val argb = IntArray(640 * 360) { 0xFF808080.toInt() }
        val (luma, lh) = ManualRegionTracker.downscaleLuma(argb, 640, 360, 320)
        assertEquals(180, lh)
        assertEquals(320 * 180, luma.size)
        assertEquals(128, luma[0], 1)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertTrue("$actual ≉ $expected", kotlin.math.abs(expected - actual) <= tolerance)
}
