package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Test

class RegionShapeTransformTest {
    private fun assertRect(expected: FloatRect, actual: FloatRect) {
        assertEquals(expected.left, actual.left, 1e-3f)
        assertEquals(expected.top, actual.top, 1e-3f)
        assertEquals(expected.right, actual.right, 1e-3f)
        assertEquals(expected.bottom, actual.bottom, 1e-3f)
    }

    @Test
    fun boxTranslateAndScale() {
        val box = RegionShape.Box(FloatRect(10f, 20f, 30f, 40f))
        assertRect(FloatRect(15f, 17f, 35f, 37f), box.translated(5f, -3f).bounds)
        assertRect(FloatRect(5f, 15f, 35f, 45f), box.scaled(1.5f).bounds)
    }

    @Test
    fun barKeepsAngleAndScalesAroundCenter() {
        val bar = RegionShape.Bar(cx = 100f, cy = 50f, length = 80f, thickness = 20f, angleDeg = 10f)
        val moved = bar.translated(4f, 6f) as RegionShape.Bar
        assertEquals(104f, moved.cx, 1e-4f)
        assertEquals(56f, moved.cy, 1e-4f)
        assertEquals(10f, moved.angleDeg, 0f)
        val bigger = bar.scaled(1.25f) as RegionShape.Bar
        assertEquals(100f, bigger.length, 1e-4f)
        assertEquals(25f, bigger.thickness, 1e-4f)
        assertEquals(100f, bigger.cx, 0f)
    }

    @Test
    fun ovalTranslateAndScaleKeepCenter() {
        val oval = RegionShape.Oval(listOf(Pt(0f, 0f), Pt(10f, 0f), Pt(10f, 20f), Pt(0f, 20f)))
        assertRect(FloatRect(2f, 3f, 12f, 23f), oval.translated(2f, 3f).bounds)
        assertRect(FloatRect(-1f, -2f, 11f, 22f), oval.scaled(1.2f).bounds)
    }

    @Test
    fun discTranslateAndScale() {
        val disc = RegionShape.Disc(cx = 50f, cy = 60f, radius = 20f, angleDeg = 5f)
        val moved = disc.translated(-10f, 10f) as RegionShape.Disc
        assertEquals(40f, moved.cx, 0f)
        assertEquals(70f, moved.cy, 0f)
        assertEquals(20f, moved.radius, 0f)
        assertEquals(25f, (disc.scaled(1.25f) as RegionShape.Disc).radius, 1e-4f)
    }
}
