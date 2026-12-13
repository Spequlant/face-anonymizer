package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileExpansionTest {
    private val w = 1000
    private val h = 1000

    @Test
    fun frontalFaceHasZeroYawAndNoExpansion() {
        val face = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0f)
        assertEquals(0f, HeadPose.yawRatio(face, w, h)!!, 1e-4f)
        assertNull(HeadPose.expansion(face, w, h))
    }

    @Test
    fun smallTurnInsideDeadZoneDoesNotExpand() {
        val face = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0.25f)
        assertNull(HeadPose.expansion(face, w, h))
    }

    @Test
    fun noseTowardRightExpandsLeftSide() {
        val face = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0.9f)
        val e = HeadPose.expansion(face, w, h)
        assertNotNull(e)
        assertEquals(-1, e!!.farSign)
        assertTrue(e.fraction > 0.3f)
    }

    @Test
    fun noseTowardLeftExpandsRightSide() {
        val face = TestFaces.mesh(0.5f, 0.5f, noseOffset = -0.9f)
        val e = HeadPose.expansion(face, w, h)!!
        assertEquals(1, e.farSign)
    }

    @Test
    fun fractionIsZeroInDeadZoneMonotonicAndCapped() {
        assertEquals(0f, HeadPose.fractionFor(0f), 1e-6f)
        assertEquals(0f, HeadPose.fractionFor(HeadPose.DEAD_ZONE), 1e-6f)
        var previous = 0f
        for (i in 0..20) {
            val f = HeadPose.fractionFor(i / 20f)
            assertTrue(f >= previous - 1e-6f)
            previous = f
        }
        assertEquals(HeadPose.MAX_FRACTION, HeadPose.fractionFor(1f), 1e-6f)
        assertEquals(HeadPose.fractionFor(0.7f), HeadPose.fractionFor(-0.7f), 1e-6f)
    }

    @Test
    fun faceBoxGrowsOnlyOnFarSideWhenHeadTurns() {
        val frontal = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0f)
        val turned = TestFaces.mesh(0.5f, 0.5f, noseOffset = 1f)
        val a = LandmarkRegionCalculator.regionsFor(frontal, w, h, AnonymizationTarget.FACE).single()
        val b = LandmarkRegionCalculator.regionsFor(turned, w, h, AnonymizationTarget.FACE).single()
        // nos míří doprava → rozšíří se levá strana, pravá zůstává
        assertEquals(a.right, b.right, 0.5f)
        assertEquals(a.top, b.top, 0.5f)
        assertEquals(a.bottom, b.bottom, 0.5f)
        val grown = a.left - b.left
        assertEquals(a.width * HeadPose.MAX_FRACTION, grown, 1f)
    }

    @Test
    fun mirroredProfileExpandsRightSide() {
        val frontal = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0f)
        val turned = TestFaces.mesh(0.5f, 0.5f, noseOffset = -1f)
        val a = LandmarkRegionCalculator.regionsFor(frontal, w, h, AnonymizationTarget.FACE).single()
        val b = LandmarkRegionCalculator.regionsFor(turned, w, h, AnonymizationTarget.FACE).single()
        assertEquals(a.left, b.left, 0.5f)
        assertTrue(b.right > a.right + 10f)
    }

    @Test
    fun expandedBoxIsClippedToImage() {
        val turned = TestFaces.mesh(0.12f, 0.5f, noseOffset = 1f)
        val b = LandmarkRegionCalculator.regionsFor(turned, w, h, AnonymizationTarget.FACE).single()
        assertTrue(b.left >= 0f)
        assertTrue(b.right <= w.toFloat())
    }

    @Test
    fun ovalAndDiscAndMaskCoverTheFarSideInProfile() {
        val frontal = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0f)
        val turned = TestFaces.mesh(0.5f, 0.5f, noseOffset = 1f)
        val ovalA = LandmarkRegionCalculator.faceOval(frontal, w, h)!!.bounds
        val ovalB = LandmarkRegionCalculator.faceOval(turned, w, h)!!.bounds
        assertTrue(ovalB.left < ovalA.left - 20f)
        assertEquals(ovalA.right, ovalB.right, 6f)

        val discA = LandmarkRegionCalculator.faceDisc(frontal, w, h)!!
        val discB = LandmarkRegionCalculator.faceDisc(turned, w, h)!!
        assertTrue(discB.cx < discA.cx)

        val maskA = LandmarkRegionCalculator.faceMask(frontal, w, h, 1f)!!.bounds
        val maskB = LandmarkRegionCalculator.faceMask(turned, w, h, 1f)!!.bounds
        assertTrue(maskB.left < maskA.left)
    }

    @Test
    fun eyeRegionsAreNotAffectedByYaw() {
        val frontal = TestFaces.mesh(0.5f, 0.5f, noseOffset = 0f)
        val turned = TestFaces.mesh(0.5f, 0.5f, noseOffset = 1f)
        assertEquals(
            LandmarkRegionCalculator.eyeBar(frontal, w, h),
            LandmarkRegionCalculator.eyeBar(turned, w, h),
        )
    }

    @Test
    fun expandPointsOnlyMovesFarHalfAlongAxis() {
        val pts = listOf(Pt(0f, 0f), Pt(100f, 0f), Pt(50f, 40f), Pt(0f, 80f))
        val out = HeadPose.expandPoints(pts, HeadPose.Expansion(farSign = -1, fraction = 0.5f, angleDeg = 0f))
        assertEquals(Pt(100f, 0f), out[1])      // blízká strana beze změny
        assertEquals(Pt(50f, 40f), out[2])      // střed beze změny
        assertEquals(-50f, out[0].x, 1e-3f)     // odvrácený okraj +50 % šířky ven
        assertEquals(0f, out[0].y, 1e-3f)
        assertEquals(-50f, out[3].x, 1e-3f)
    }

    @Test
    fun expandPointsFollowsRolledAxis() {
        // osa u míří dolů (90°): odvrácená strana je nahoře
        val pts = listOf(Pt(10f, 0f), Pt(10f, 100f))
        val out = HeadPose.expandPoints(pts, HeadPose.Expansion(farSign = -1, fraction = 0.5f, angleDeg = 90f))
        assertEquals(-50f, out[0].y, 1e-2f)
        assertEquals(100f, out[1].y, 1e-2f)
        assertEquals(10f, out[0].x, 1e-2f)
    }

    @Test
    fun yawRatioNeedsFullMeshAndSaneGeometry() {
        assertNull(HeadPose.yawRatio(emptyList(), w, h))
        assertNull(HeadPose.yawRatio(List(4) { NormPoint(0.5f, 0.5f) }, w, h))
        // degenerovaná tvář (okraje na stejném místě) nesmí dát NaN
        assertNull(HeadPose.yawRatio(List(478) { NormPoint(0.5f, 0.5f) }, w, h))
        assertNull(HeadPose.yawRatio(TestFaces.mesh(0.5f, 0.5f), 0, h))
    }

    @Test
    fun pseudoFaceIsNeverExpandedByYaw() {
        val pseudo = PseudoFace.fromDetector(TestFaces.detector(0.5f, 0.5f))
        assertNull(HeadPose.expansion(pseudo, w, h))
    }
}
