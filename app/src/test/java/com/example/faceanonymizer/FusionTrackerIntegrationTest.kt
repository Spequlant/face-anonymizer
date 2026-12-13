package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Landmarker + doplňkový detektor → fúze → tracker (jako v živém řetězci, bez Androidu). */
class FusionTrackerIntegrationTest {
    private val w = 1000
    private val h = 1000

    private fun step(
        tracker: FaceTracker,
        ts: Long,
        landmarkerFaces: List<List<NormPoint>>,
        detections: List<DetectorFace>,
    ): FaceTracker.Result = tracker.update(ts, FaceFusion.fuse(landmarkerFaces, detections))

    @Test
    fun faceTurningIntoProfileKeepsTheSameTrackId() {
        val t = FaceTracker(smoothing = true)
        val id = step(t, 0, listOf(TestFaces.mesh(0.5f, 0.5f)), listOf(TestFaces.detector(0.5f, 0.5f, half = 0.1f)))
            .faces.single().id
        // landmarker se ztratil, detektor tvář stále vidí (hlava v profilu, box trochu vedle)
        val profile = step(t, 33, emptyList(), listOf(TestFaces.detector(0.52f, 0.5f, half = 0.1f)))
        assertEquals(1, profile.faces.size)
        assertEquals(id, profile.faces.single().id)
        assertFalse(profile.faces.single().held)
        assertTrue(PseudoFace.isPseudo(profile.faces.single().landmarks))
        // a zase zpátky na landmarker
        val back = step(t, 66, listOf(TestFaces.mesh(0.53f, 0.5f)), listOf(TestFaces.detector(0.53f, 0.5f, half = 0.1f)))
        assertEquals(1, back.faces.size)
        assertEquals(id, back.faces.single().id)
        assertFalse(PseudoFace.isPseudo(back.faces.single().landmarks))
    }

    @Test
    fun detectorOnlyFaceIsHeldFor300msAndStillHasShapes() {
        val t = FaceTracker(smoothing = false)
        step(t, 0, emptyList(), listOf(TestFaces.detector(0.4f, 0.5f)))
        val held = step(t, 250, emptyList(), emptyList())
        assertEquals(1, held.heldCount)
        val face = held.faces.single()
        assertTrue(face.held)
        val shapes = LandmarkRegionCalculator.shapesFor(
            face.landmarks, w, h, AnonymizationMode.BLUR, AnonymizationTarget.FACE,
        )
        assertEquals(1, shapes.size)
        assertEquals(0, step(t, 400, emptyList(), emptyList()).faces.size)
    }

    @Test
    fun landmarkerAndProfileFaceAreTrackedSeparately() {
        val t = FaceTracker(smoothing = true)
        val lm = listOf(TestFaces.mesh(0.25f, 0.5f))
        val det = listOf(TestFaces.detector(0.25f, 0.5f, half = 0.1f), TestFaces.detector(0.75f, 0.5f))
        val r1 = step(t, 0, lm, det)
        val r2 = step(t, 33, lm, det)
        assertEquals(2, r1.faces.size)
        assertEquals(2, r2.faces.size)
        assertEquals(r1.faces.map { it.id }.toSet(), r2.faces.map { it.id }.toSet())
        assertEquals(2, r2.faces.map { it.id }.distinct().size)
    }

    @Test
    fun smoothingAppliesToPseudoFacesAndPredictionWorks() {
        val t = FaceTracker(smoothing = true)
        var last: FaceTracker.TrackedFace? = null
        for (i in 0 until 10) {
            val cx = 0.3f + i * 0.01f
            last = step(t, i * 33L, emptyList(), listOf(TestFaces.detector(cx, 0.5f))).faces.single()
        }
        val face = last!!
        assertTrue("rychlost doprava", face.vx > 0f)
        assertTrue(MotionPrediction.shift(face.vx, 50) > 0f)
        // vyhlazená poloha zaostává za poslední měřenou, ale je mezi prvním a posledním snímkem
        val cx = (face.bounds.left + face.bounds.right) / 2f
        assertTrue(cx > 0.3f && cx <= 0.39f + 1e-3f)
    }

    @Test
    fun exclusionSurvivesSwitchBetweenLandmarkerAndDetector() {
        val t = FaceTracker(smoothing = false)
        val ex = ExclusionStore()
        fun frame(ts: Long, lm: List<List<NormPoint>>, det: List<DetectorFace>): FaceTracker.Result {
            val r = step(t, ts, lm, det)
            ex.update(ts, r.faces.map { FaceCandidate(it.id, it.bounds) })
            return r
        }
        val first = frame(0, listOf(TestFaces.mesh(0.5f, 0.5f)), listOf(TestFaces.detector(0.5f, 0.5f, half = 0.1f)))
        val id = first.faces.single().id
        ex.toggle(id, 0)
        val viaDetector = frame(33, emptyList(), listOf(TestFaces.detector(0.51f, 0.5f, half = 0.1f)))
        assertTrue(ex.isExcluded(viaDetector.faces.single().id))
        val another = frame(66, emptyList(), listOf(TestFaces.detector(0.51f, 0.5f, half = 0.1f), TestFaces.detector(0.85f, 0.5f)))
        val excludedNow = another.faces.filter { ex.isExcluded(it.id) }
        assertEquals(1, excludedNow.size)
        assertTrue(excludedNow.single().bounds.left < 0.6f)
    }

    @Test
    fun trackerHandlesPointCountChangeWithSmoothing() {
        val t = FaceTracker(smoothing = true)
        step(t, 0, listOf(TestFaces.mesh(0.5f, 0.5f)), emptyList())
        val pseudo = step(t, 33, emptyList(), listOf(TestFaces.detector(0.5f, 0.5f, half = 0.1f)))
        assertEquals(PseudoFace.CORNER_COUNT, pseudo.faces.single().landmarks.size)
        val mesh = step(t, 66, listOf(TestFaces.mesh(0.5f, 0.5f)), emptyList())
        assertEquals(478, mesh.faces.single().landmarks.size)
    }

    @Test
    fun noDetectionsMeansIdenticalBehaviourToLandmarkerOnly() {
        val a = FaceTracker(smoothing = true)
        val b = FaceTracker(smoothing = true)
        for (i in 0 until 5) {
            val lm = listOf(TestFaces.mesh(0.5f + i * 0.01f, 0.5f))
            val x = a.update(i * 33L, lm)
            val y = step(b, i * 33L, lm, emptyList())
            assertEquals(x.faces.single().landmarks, y.faces.single().landmarks)
        }
    }
}
