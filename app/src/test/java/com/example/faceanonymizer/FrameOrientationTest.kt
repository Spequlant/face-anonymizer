package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameOrientationTest {
    private val w = 4
    private val h = 2

    private fun map(m: FloatArray, x: Float, y: Float) = FrameOrientation.map(m, x, y)

    private fun assertPoint(expected: Pair<Float, Float>, actual: Pair<Float, Float>) {
        assertEquals(expected.first, actual.first, 1e-4f)
        assertEquals(expected.second, actual.second, 1e-4f)
    }

    @Test
    fun outputSizeSwapsForQuarterTurns() {
        assertEquals(4 to 2, FrameOrientation.outputSize(w, h, 0))
        assertEquals(2 to 4, FrameOrientation.outputSize(w, h, 90))
        assertEquals(4 to 2, FrameOrientation.outputSize(w, h, 180))
        assertEquals(2 to 4, FrameOrientation.outputSize(w, h, 270))
        assertEquals(2 to 4, FrameOrientation.outputSize(w, h, -90))
        assertEquals(2 to 4, FrameOrientation.outputSize(w, h, 450))
    }

    @Test
    fun identityWithoutRotationOrMirror() {
        val m = FrameOrientation.matrix(w, h, 0, false)
        assertPoint(1f to 1f, map(m, 1f, 1f))
        assertPoint(4f to 2f, map(m, 4f, 2f))
    }

    @Test
    fun rotate90ClockwiseMovesTopLeftToTopRight() {
        val m = FrameOrientation.matrix(w, h, 90, false)
        // výsledek 2×4; levý horní roh zdroje → pravý horní roh výsledku
        assertPoint(2f to 0f, map(m, 0f, 0f))
        assertPoint(2f to 4f, map(m, 4f, 0f))
        assertPoint(0f to 0f, map(m, 0f, 2f))
        assertPoint(0f to 4f, map(m, 4f, 2f))
    }

    @Test
    fun rotate180() {
        val m = FrameOrientation.matrix(w, h, 180, false)
        assertPoint(4f to 2f, map(m, 0f, 0f))
        assertPoint(0f to 0f, map(m, 4f, 2f))
    }

    @Test
    fun rotate270MovesTopLeftToBottomLeft() {
        val m = FrameOrientation.matrix(w, h, 270, false)
        assertPoint(0f to 4f, map(m, 0f, 0f))
        assertPoint(2f to 0f, map(m, 4f, 2f))
        assertPoint(0f to 0f, map(m, 4f, 0f))
    }

    @Test
    fun mirrorFlipsHorizontallyAfterRotation() {
        val m0 = FrameOrientation.matrix(w, h, 0, true)
        assertPoint(4f to 0f, map(m0, 0f, 0f))
        assertPoint(0f to 2f, map(m0, 4f, 2f))
        // 90° + zrcadlo: levý horní roh zdroje → levý horní roh výsledku
        val m90 = FrameOrientation.matrix(w, h, 90, true)
        assertPoint(0f to 0f, map(m90, 0f, 0f))
        assertPoint(2f to 0f, map(m90, 0f, 2f))
    }

    @Test
    fun allCornersStayInsideOutputForEveryRotationAndMirror() {
        for (rotation in listOf(0, 90, 180, 270, -90, 360)) {
            for (mirror in listOf(false, true)) {
                val m = FrameOrientation.matrix(1280, 720, rotation, mirror)
                val (ow, oh) = FrameOrientation.outputSize(1280, 720, rotation)
                for ((x, y) in listOf(0f to 0f, 1280f to 0f, 0f to 720f, 1280f to 720f)) {
                    val (px, py) = FrameOrientation.map(m, x, y)
                    assertEquals("x rot=$rotation mirror=$mirror", true, px >= -1e-3f && px <= ow + 1e-3f)
                    assertEquals("y rot=$rotation mirror=$mirror", true, py >= -1e-3f && py <= oh + 1e-3f)
                }
            }
        }
    }

    @Test
    fun matrixHasAffineBottomRow() {
        val m = FrameOrientation.matrix(w, h, 90, true)
        assertEquals(9, m.size)
        assertEquals(0f, m[6], 0f)
        assertEquals(0f, m[7], 0f)
        assertEquals(1f, m[8], 0f)
    }
}
