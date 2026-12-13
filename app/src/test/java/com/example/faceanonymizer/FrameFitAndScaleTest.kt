package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameFitAndScaleTest {

    @Test
    fun sameAspectIsStretchedToAlignedEncoderSize() {
        // 1280×720 → kodér zarovnaný na 16: 1280×720 (beze změny)
        val a = FrameFit.compute(1280, 720, 1280, 720)
        assertEquals(1f, a.sx, 0f)
        assertEquals(1f, a.sy, 0f)
        assertEquals(0f, a.dx, 0f)
        // 722×1282 → 720×1280: téměř shodný poměr → natáhnout bez pruhů
        val b = FrameFit.compute(722, 1282, 720, 1280)
        assertEquals(0f, b.dx, 0f)
        assertEquals(0f, b.dy, 0f)
        assertTrue(b.sx < 1f && b.sy < 1f)
    }

    @Test
    fun differentAspectIsLetterboxedWithoutCropping() {
        // Snímek na šířku 1280×720 do kodéru na výšku 720×1280.
        val f = FrameFit.compute(1280, 720, 720, 1280)
        assertEquals(f.sx, f.sy, 0f)
        assertEquals(720f / 1280f, f.sx, 0.0001f)
        assertEquals(0f, f.dx, 0.001f)
        assertEquals((1280f - 720f * f.sy) / 2f, f.dy, 0.01f)
        // celý snímek se vejde (nic se neořízne, tedy ani neodhalí)
        assertTrue(1280 * f.sx + 2 * f.dx <= 720.01f)
        assertTrue(720 * f.sy + 2 * f.dy <= 1280.01f)
    }

    @Test
    fun invalidSizesGiveIdentity() {
        val f = FrameFit.compute(0, 720, 720, 1280)
        assertEquals(1f, f.sx, 0f)
        assertEquals(0f, f.dx, 0f)
    }

    @Test
    fun align16RoundsToNearestMultiple() {
        assertEquals(720, EncoderPlanner.align16(720))
        assertEquals(1280, EncoderPlanner.align16(1280))
        assertEquals(480, EncoderPlanner.align16(478))
        assertEquals(640, EncoderPlanner.align16(645))
        assertEquals(16, EncoderPlanner.align16(3))
    }

    @Test
    fun intensityMapsToFewerCellsWhenStronger() {
        assertTrue(IntensityScale.blurCells(0) > IntensityScale.blurCells(50))
        assertTrue(IntensityScale.blurCells(50) > IntensityScale.blurCells(100))
        assertEquals(14, IntensityScale.blurCells(0))
        assertEquals(4, IntensityScale.blurCells(100))
        assertEquals(24, IntensityScale.pixelCells(0))
        assertEquals(6, IntensityScale.pixelCells(100))
        assertEquals(4, IntensityScale.blurCells(500))
        assertEquals(14, IntensityScale.blurCells(-5))
        assertTrue(IntensityScale.glitchCells(0) > IntensityScale.glitchCells(100))
    }

    @Test
    fun cellGridKeepsAspectAndNeverExceedsRegion() {
        assertEquals(10 to 12, IntensityScale.cellGrid(500, 600, 10))
        assertEquals(10 to 3, IntensityScale.cellGrid(400, 120, 10))
        assertEquals(5 to 5, IntensityScale.cellGrid(5, 5, 24))
        assertEquals(1 to 1, IntensityScale.cellGrid(0, 100, 10))
        // velmi nízká oblast → alespoň 1 řádek
        assertEquals(10 to 1, IntensityScale.cellGrid(1000, 2, 10))
    }
}
