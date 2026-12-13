package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceFusionTest {
    private fun r(l: Float, t: Float, rr: Float, b: Float) = FloatRect(l, t, rr, b)

    @Test
    fun iouBasics() {
        val a = r(0f, 0f, 1f, 1f)
        assertEquals(1f, FaceFusion.iou(a, a), 1e-6f)
        assertEquals(0f, FaceFusion.iou(a, r(2f, 2f, 3f, 3f)), 1e-6f)
        assertEquals(0f, FaceFusion.iou(a, r(1f, 0f, 2f, 1f)), 1e-6f) // jen dotyk
        assertEquals(1f / 3f, FaceFusion.iou(a, r(0.5f, 0f, 1.5f, 1f)), 1e-5f)
    }

    @Test
    fun detectorBoxOverlappingLandmarkerFaceIsDuplicate() {
        val lm = TestFaces.mesh(0.5f, 0.5f)
        val box = TestFaces.detector(0.5f, 0.5f, half = 0.1f)
        assertTrue(FaceFusion.extras(listOfNotNull(FaceFusion.boundsOf(lm)), listOf(box)).isEmpty())
    }

    @Test
    fun iouJustBelowAndAboveThresholdDecidesDedupe() {
        val lm = r(0f, 0f, 1f, 1f)
        // IoU 0,25 a uvnitř jen 40 % vlastní plochy → nová tvář
        assertFalse(FaceFusion.isDuplicate(r(0.6f, 0f, 1.6f, 1f), lm))
        // IoU 0,333 → duplikát
        assertTrue(FaceFusion.isDuplicate(r(0.5f, 0f, 1.5f, 1f), lm))
    }

    @Test
    fun smallBoxMostlyInsideLandmarkerFaceIsDuplicateByContainment() {
        val lm = r(0f, 0f, 1f, 1f)
        // IoU = 0,04, ale celá plocha leží uvnitř (ucho u hlavy) → duplikát
        val ear = r(0.8f, 0.4f, 1.0f, 0.6f)
        assertTrue(FaceFusion.isDuplicate(ear, lm))
    }

    @Test
    fun farBoxBecomesExtraFace() {
        val lm = TestFaces.mesh(0.25f, 0.5f)
        val box = TestFaces.detector(0.75f, 0.5f)
        val extras = FaceFusion.extras(listOfNotNull(FaceFusion.boundsOf(lm)), listOf(box))
        assertEquals(1, extras.size)
        assertEquals(box.rect, extras[0].rect)
    }

    @Test
    fun overlappingPartialBoxesOfOneHeadAreMergedToUnion() {
        val face = DetectorFace(r(0.40f, 0.30f, 0.55f, 0.50f), 0.6f)
        val ear = DetectorFace(r(0.50f, 0.32f, 0.65f, 0.52f), 0.4f)
        val merged = FaceFusion.mergeDetections(listOf(face, ear))
        assertEquals(1, merged.size)
        assertEquals(r(0.40f, 0.30f, 0.65f, 0.52f), merged[0].rect)
        assertEquals(0.6f, merged[0].score, 1e-6f)
    }

    @Test
    fun mergeIsTransitiveAcrossChains() {
        val a = DetectorFace(r(0.10f, 0.1f, 0.20f, 0.2f), 0.5f)
        val b = DetectorFace(r(0.17f, 0.1f, 0.27f, 0.2f), 0.5f)
        val c = DetectorFace(r(0.24f, 0.1f, 0.34f, 0.2f), 0.5f)
        val merged = FaceFusion.mergeDetections(listOf(a, b, c))
        assertEquals(1, merged.size)
        assertEquals(0.10f, merged[0].rect.left, 1e-6f)
        assertEquals(0.34f, merged[0].rect.right, 1e-6f)
    }

    @Test
    fun separateFacesAreNotMerged() {
        val merged = FaceFusion.mergeDetections(
            listOf(TestFaces.detector(0.2f, 0.5f), TestFaces.detector(0.8f, 0.5f)),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun tinyOrInvalidBoxesAreDropped() {
        val tiny = DetectorFace(r(0.5f, 0.5f, 0.51f, 0.51f), 0.9f)
        val invalid = DetectorFace(r(0.5f, 0.5f, 0.5f, 0.6f), 0.9f)
        assertTrue(FaceFusion.mergeDetections(listOf(tiny, invalid)).isEmpty())
    }

    @Test
    fun mergedBoxLosesEyeKeypoints() {
        val a = TestFaces.detector(0.5f, 0.5f, half = 0.08f, eyes = true)
        val b = TestFaces.detector(0.55f, 0.5f, half = 0.08f, eyes = true)
        val merged = FaceFusion.mergeDetections(listOf(a, b)).single()
        assertNull(merged.eyeA)
        assertNull(merged.eyeB)
        // jediný box si klíčové body ponechá
        assertNotNull(FaceFusion.mergeDetections(listOf(a)).single().eyeA)
    }

    @Test
    fun fuseKeepsLandmarkerFacesAndAppendsPseudoFaces() {
        val lm = TestFaces.mesh(0.25f, 0.5f)
        val profile = TestFaces.detector(0.75f, 0.5f)
        val dup = TestFaces.detector(0.25f, 0.5f, half = 0.1f)
        val fused = FaceFusion.fuse(listOf(lm), listOf(dup, profile))
        assertEquals(2, fused.size)
        assertSame(lm, fused[0])
        assertEquals(478, fused[0].size)
        assertTrue(PseudoFace.isPseudo(fused[1]))
        assertEquals(PseudoFace.CORNER_COUNT, fused[1].size)
    }

    @Test
    fun fuseWithoutDetectionsReturnsInputUnchanged() {
        val lm = listOf(TestFaces.mesh(0.5f, 0.5f))
        assertSame(lm, FaceFusion.fuse(lm, emptyList()))
    }

    @Test
    fun fuseWithoutLandmarkerFacesTurnsEveryDetectionIntoFace() {
        val fused = FaceFusion.fuse(emptyList(), listOf(TestFaces.detector(0.3f, 0.5f), TestFaces.detector(0.7f, 0.5f)))
        assertEquals(2, fused.size)
        assertTrue(fused.all { PseudoFace.isPseudo(it) })
    }

    @Test
    fun boundsOfHandlesEmptyAndDegenerate() {
        assertNull(FaceFusion.boundsOf(emptyList()))
        assertNull(FaceFusion.boundsOf(listOf(NormPoint(0.5f, 0.5f))))
    }

    @Test
    fun schedulerHighSensitivityRunsEveryFrame() {
        val s = DetectorScheduler(DetectionSensitivity.HIGH.detectorEveryNth)
        repeat(5) { assertTrue(s.shouldRun()) }
    }

    @Test
    fun schedulerNormalRunsEverySecondFrameAndCarriesResult() {
        val s = DetectorScheduler(DetectionSensitivity.NORMAL.detectorEveryNth)
        val faces = listOf(TestFaces.detector(0.5f, 0.5f))
        assertTrue(s.shouldRun())
        s.record(1000, faces)
        assertFalse(s.shouldRun())
        assertEquals(faces, s.carried(1033))
        assertTrue(s.shouldRun())
    }

    @Test
    fun schedulerCarryExpires() {
        val s = DetectorScheduler(2, carryMs = 200)
        s.record(1000, listOf(TestFaces.detector(0.5f, 0.5f)))
        assertEquals(1, s.carried(1200).size)
        assertTrue(s.carried(1201).isEmpty())
        assertTrue(s.carried(999).isEmpty())
        s.reset()
        assertTrue(s.carried(1000).isEmpty())
    }

    @Test
    fun sensitivityDefaultsToHighAndHighIsMoreSensitive() {
        assertEquals(DetectionSensitivity.HIGH, DetectionSensitivity.DEFAULT)
        val n = DetectionSensitivity.NORMAL
        val h = DetectionSensitivity.HIGH
        assertTrue(h.landmarkerDetection < n.landmarkerDetection)
        assertTrue(h.landmarkerPresence < n.landmarkerPresence)
        assertTrue(h.landmarkerTracking < n.landmarkerTracking)
        assertTrue(h.detectorThreshold < n.detectorThreshold)
        assertEquals(1, h.detectorEveryNth)
        assertEquals(DetectionSensitivity.HIGH, DetectionSensitivity.fromName("nesmysl"))
        assertEquals(DetectionSensitivity.NORMAL, DetectionSensitivity.fromName("NORMAL"))
    }
}
