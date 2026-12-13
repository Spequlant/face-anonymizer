package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MaskGeometryTest {

    private fun ellipse(rx: Float, ry: Float, cx: Float, cy: Float, rotDeg: Float = 0f, n: Int = 72): List<Pt> {
        val rot = Math.toRadians(rotDeg.toDouble())
        return (0 until n).map { i ->
            val a = 2.0 * Math.PI * i / n
            val dx = rx * cos(a)
            val dy = ry * sin(a)
            Pt(
                (cx + dx * cos(rot) - dy * sin(rot)).toFloat(),
                (cy + dx * sin(rot) + dy * cos(rot)).toFloat(),
            )
        }
    }

    @Test
    fun alignedFaceGivesTightBoundsAndCenter() {
        val box = MaskGeometry.orientedBounds(ellipse(100f, 150f, 500f, 400f), 0f)
        assertNotNull(box)
        box!!
        assertEquals(200f, box.width, 1f)
        assertEquals(300f, box.height, 1f)
        assertEquals(500f, box.cx, 0.5f)
        assertEquals(400f, box.cy, 0.5f)
    }

    @Test
    fun rotatedHeadIsBoundedInItsOwnFrame() {
        val pts = ellipse(100f, 150f, 500f, 400f, rotDeg = 30f)
        val aligned = MaskGeometry.orientedBounds(pts, 30f)!!
        val axisAligned = MaskGeometry.orientedBounds(pts, 0f)!!
        assertEquals(200f, aligned.width, 1.5f)
        assertEquals(300f, aligned.height, 1.5f)
        assertEquals(500f, aligned.cx, 1f)
        assertEquals(400f, aligned.cy, 1f)
        assertEquals(30f, aligned.angleDeg, 0f)
        // Bez natočení by obal byl znatelně větší.
        assertTrue(axisAligned.width * axisAligned.height > aligned.width * aligned.height * 1.04f)
    }

    @Test
    fun offCenterFaceKeepsItsCenter() {
        val box = MaskGeometry.orientedBounds(ellipse(60f, 90f, 120f, 700f, rotDeg = -20f), -20f)!!
        assertEquals(120f, box.cx, 1f)
        assertEquals(700f, box.cy, 1f)
    }

    @Test
    fun coverNeverShrinksBelowTheBoxAndKeepsAspect() {
        for (aspect in floatArrayOf(0.5f, 0.75f, 1f, 1.5f, 3f)) {
            val (w, h) = MaskGeometry.cover(224f, 336f, aspect)
            assertTrue("aspect=$aspect", w >= 224f - 0.01f && h >= 336f - 0.01f)
            assertEquals(aspect, w / h, 0.001f)
        }
        val (w, h) = MaskGeometry.cover(100f, 100f, 0f)
        assertEquals(w, h, 0.001f)
    }

    @Test
    fun maskCoversPaddedFace() {
        val pts = ellipse(100f, 150f, 500f, 400f)
        val square = MaskGeometry.maskFor(pts, 0f, 1f)!!
        assertEquals(300f * MaskGeometry.PAD, square.width, 2f)
        assertEquals(square.width, square.height, 0.01f)
        val wide = MaskGeometry.maskFor(pts, 0f, 2f)!!
        assertEquals(2f, wide.width / wide.height, 0.001f)
        assertTrue(wide.height >= 300f * MaskGeometry.PAD - 2f)
        val tall = MaskGeometry.maskFor(pts, 0f, 0.5f)!!
        assertEquals(200f * MaskGeometry.PAD, tall.width, 2f)
        assertEquals(500f, tall.cx, 0.5f)
    }

    @Test
    fun tooFewPointsGiveNothing() {
        assertNull(MaskGeometry.orientedBounds(listOf(Pt(0f, 0f), Pt(1f, 1f)), 0f))
        assertNull(MaskGeometry.maskFor(emptyList(), 0f, 1f))
    }

    @Test
    fun calculatorBuildsRotatedBarForMaskMode() {
        val w = 1000
        val h = 800
        val lm = MutableList(478) { NormPoint(0.5f, 0.5f) }
        val n = LandmarkIndices.FACE_OVAL.size
        LandmarkIndices.FACE_OVAL.forEachIndexed { i, index ->
            val a = 2.0 * Math.PI * i / n
            lm[index] = NormPoint(((500 + 100 * cos(a)) / w).toFloat(), ((400 + 150 * sin(a)) / h).toFloat())
        }
        val shapes = LandmarkRegionCalculator.shapesFor(lm, w, h, AnonymizationMode.MASK_IMAGE, AnonymizationTarget.EYES, 1f)
        assertEquals(1, shapes.size)
        val bar = shapes.first() as RegionShape.Bar
        assertEquals(bar.length, bar.thickness, 0.01f)
        assertEquals(300f * MaskGeometry.PAD, bar.length, 3f)
        assertEquals(500f, bar.cx, 1f)
        assertEquals(400f, bar.cy, 1f)
        assertEquals(AnonymizationTarget.FACE, AnonymizationMode.MASK_IMAGE.resolveTarget(AnonymizationTarget.EYES))
        assertEquals(AnonymizationMode.PIXELATE, TextRegionPlanner.textRenderMode(AnonymizationMode.MASK_IMAGE))
    }

    @Test
    fun emojiSetIsFiveAndSanitizeRejectsUnknown() {
        assertEquals(5, MaskSet.EMOJIS.size)
        assertEquals(MaskSet.DEFAULT_EMOJI, MaskSet.sanitize("x"))
        assertEquals(MaskSet.DEFAULT_EMOJI, MaskSet.sanitize(null))
        assertEquals(MaskSet.EMOJIS[3], MaskSet.sanitize(MaskSet.EMOJIS[3]))
    }
}
