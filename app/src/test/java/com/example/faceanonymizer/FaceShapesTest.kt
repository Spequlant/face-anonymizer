package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceShapesTest {

    private val w = 1000
    private val h = 800

    /** Ovál: body FACE_OVAL na elipse se středem (0,5; 0,5) a poloosami [rx], [ry] v pixelech. */
    private fun ovalLandmarks(rx: Float, ry: Float, cx: Float = 500f, cy: Float = 400f): MutableList<NormPoint> {
        val list = MutableList(478) { NormPoint(cx / w, cy / h) }
        val n = LandmarkIndices.FACE_OVAL.size
        LandmarkIndices.FACE_OVAL.forEachIndexed { i, index ->
            val a = 2.0 * Math.PI * i / n
            list[index] = NormPoint(
                ((cx + rx * Math.cos(a)) / w).toFloat(),
                ((cy + ry * Math.sin(a)) / h).toFloat(),
            )
        }
        return list
    }

    @Test
    fun ovalIsScaledAroundCentroidAndHasAllPoints() {
        val oval = LandmarkRegionCalculator.faceOval(ovalLandmarks(100f, 150f), w, h)
        assertNotNull(oval)
        oval!!
        assertEquals(LandmarkIndices.FACE_OVAL.size, oval.points.size)
        val b = oval.bounds
        assertEquals(500f - 100f * LandmarkRegionCalculator.OVAL_SCALE, b.left, 1.5f)
        assertEquals(500f + 100f * LandmarkRegionCalculator.OVAL_SCALE, b.right, 1.5f)
        assertEquals(400f - 150f * LandmarkRegionCalculator.OVAL_SCALE, b.top, 1.5f)
        assertEquals(400f + 150f * LandmarkRegionCalculator.OVAL_SCALE, b.bottom, 1.5f)
        val cx = oval.points.sumOf { it.x.toDouble() } / oval.points.size
        val cy = oval.points.sumOf { it.y.toDouble() } / oval.points.size
        assertEquals(500.0, cx, 1.0)
        assertEquals(400.0, cy, 1.0)
    }

    @Test
    fun ovalIsClippedToImage() {
        // Ovál přesahující okraje snímku.
        val oval = LandmarkRegionCalculator.faceOval(ovalLandmarks(600f, 500f), w, h)!!
        oval.points.forEach {
            assertTrue(it.x in 0f..w.toFloat())
            assertTrue(it.y in 0f..h.toFloat())
        }
        assertTrue(oval.bounds.isValid())
    }

    @Test
    fun ovalReturnsNullForMissingLandmarks() {
        assertNull(LandmarkRegionCalculator.faceOval(emptyList(), w, h))
        assertNull(LandmarkRegionCalculator.faceOval(MutableList(5) { NormPoint(0.5f, 0.5f) }, w, h))
        assertNull(LandmarkRegionCalculator.faceOval(ovalLandmarks(10f, 10f), 0, h))
    }

    @Test
    fun ovalBoundsAreCropRectangleForBlur() {
        val oval = LandmarkRegionCalculator.faceOval(ovalLandmarks(80f, 120f), w, h)!!
        val shapes = LandmarkRegionCalculator.shapesFor(
            ovalLandmarks(80f, 120f), w, h, AnonymizationMode.OVAL_BLUR, AnonymizationTarget.EYES,
        )
        assertEquals(1, shapes.size)
        assertTrue("OVAL_BLUR ignoruje cíl a vrací ovál", shapes[0] is RegionShape.Oval)
        assertEquals(oval.bounds, shapes[0].bounds)
    }

    @Test
    fun discCoversFaceAndFollowsHeadTilt() {
        val list = ovalLandmarks(100f, 150f)
        list[LandmarkIndices.RIGHT_EYE_OUTER] = NormPoint(400f / w, 400f / h)
        list[LandmarkIndices.LEFT_EYE_OUTER] = NormPoint(600f / w, (400f + 72.7f) / h)
        val disc = LandmarkRegionCalculator.faceDisc(list, w, h)!!
        assertEquals(500f, disc.cx, 1f)
        assertEquals(400f, disc.cy, 1f)
        // delší strana obalu = výška 300 px → poloměr 150 * 1,10
        assertEquals(150f * LandmarkRegionCalculator.DISC_SCALE, disc.radius, 2f)
        assertEquals(20f, disc.angleDeg, 0.2f)
        // obal kruhu obsahuje obal obličeje
        val b = disc.bounds
        assertTrue(b.left <= 400f && b.right >= 600f && b.top <= 250f && b.bottom >= 550f)
    }

    @Test
    fun discWithoutEyeLandmarksHasZeroAngle() {
        val list = ovalLandmarks(100f, 150f)
        val disc = LandmarkRegionCalculator.faceDisc(list, w, h)!!
        // koutky očí jsou na výchozím místě (shodné) → bez osy → úhel 0
        assertEquals(0f, disc.angleDeg, 0.001f)
    }

    @Test
    fun shapesForBoxModesRespectTarget() {
        val list = ovalLandmarks(100f, 150f)
        for (mode in listOf(AnonymizationMode.BLUR, AnonymizationMode.PIXELATE, AnonymizationMode.SOLID_COLOR, AnonymizationMode.GLITCH)) {
            val face = LandmarkRegionCalculator.shapesFor(list, w, h, mode, AnonymizationTarget.FACE)
            assertEquals(1, face.size)
            assertTrue(face[0] is RegionShape.Box)
        }
        assertTrue(LandmarkRegionCalculator.shapesFor(list, w, h, AnonymizationMode.NONE, AnonymizationTarget.BOTH).isEmpty())
    }

    @Test
    fun fixedTargetModesResolveTarget() {
        assertEquals(AnonymizationTarget.EYES, AnonymizationMode.EYE_BAR.resolveTarget(AnonymizationTarget.FACE))
        assertEquals(AnonymizationTarget.FACE, AnonymizationMode.EMOJI.resolveTarget(AnonymizationTarget.EYES))
        assertEquals(AnonymizationTarget.FACE, AnonymizationMode.OVAL_BLUR.resolveTarget(AnonymizationTarget.BOTH))
        assertEquals(AnonymizationTarget.BOTH, AnonymizationMode.BLUR.resolveTarget(AnonymizationTarget.BOTH))
        assertTrue(AnonymizationMode.values().filter { it.usesTarget }.containsAll(
            listOf(AnonymizationMode.BLUR, AnonymizationMode.PIXELATE, AnonymizationMode.BLACKOUT, AnonymizationMode.SOLID_COLOR, AnonymizationMode.GLITCH),
        ))
        assertTrue(!AnonymizationMode.EYE_BAR.usesTarget && !AnonymizationMode.EMOJI.usesTarget && !AnonymizationMode.OVAL_BLUR.usesTarget)
        assertTrue(AnonymizationMode.SOLID_COLOR.usesColor)
    }

    @Test
    fun specialModesFallBackToFaceBoxInsteadOfLeavingFaceUncovered() {
        // Ovál obličeje existuje, ale koutky očí splývají → pruh nelze spočítat.
        val list = ovalLandmarks(100f, 150f)
        for (mode in listOf(AnonymizationMode.EYE_BAR)) {
            val shapes = LandmarkRegionCalculator.shapesFor(list, w, h, mode, AnonymizationTarget.EYES)
            assertEquals(1, shapes.size)
            assertTrue(shapes[0] is RegionShape.Box)
        }
        // Žádné použitelné landmarky → nic ke kreslení (není co zakrýt).
        assertTrue(
            LandmarkRegionCalculator.shapesFor(emptyList(), w, h, AnonymizationMode.EYE_BAR, AnonymizationTarget.EYES).isEmpty(),
        )
    }
}
