package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTrackerTest {
    /** Syntetická „tvář“: čtyři body obdélníku kolem středu. */
    private fun face(cx: Float, cy: Float, half: Float = 0.1f): List<NormPoint> = listOf(
        NormPoint(cx - half, cy - half),
        NormPoint(cx + half, cy - half),
        NormPoint(cx + half, cy + half),
        NormPoint(cx - half, cy + half),
    )

    @Test
    fun detectedFacePassesThroughWithoutSmoothing() {
        val t = FaceTracker(smoothing = false)
        val input = face(0.5f, 0.5f)
        val r = t.update(0, listOf(input))
        assertEquals(1, r.detectedCount)
        assertEquals(0, r.heldCount)
        assertEquals(input, r.faces[0].landmarks)
        assertFalse(r.faces[0].held)
    }

    @Test
    fun missingFaceIsHeldFor300ms() {
        val t = FaceTracker(smoothing = false)
        t.update(0, listOf(face(0.5f, 0.5f)))
        val held = t.update(200, emptyList())
        assertEquals(0, held.detectedCount)
        assertEquals(1, held.heldCount)
        assertTrue(held.faces[0].held)
        assertEquals(face(0.5f, 0.5f), held.faces[0].landmarks)
        val gone = t.update(301, emptyList())
        assertTrue(gone.faces.isEmpty())
    }

    @Test
    fun holdBoundaryIsInclusive() {
        val t = FaceTracker(smoothing = false)
        t.update(1000, listOf(face(0.5f, 0.5f)))
        assertEquals(1, t.update(1300, emptyList()).heldCount)
        assertEquals(0, t.update(1301, emptyList()).heldCount)
    }

    @Test
    fun reappearingFaceKeepsIdWithinHold() {
        val t = FaceTracker(smoothing = false)
        val id = t.update(0, listOf(face(0.5f, 0.5f))).faces[0].id
        t.update(100, emptyList())
        val back = t.update(200, listOf(face(0.51f, 0.5f)))
        assertEquals(id, back.faces[0].id)
        assertEquals(0, back.heldCount)
    }

    @Test
    fun associationKeepsIdsWhenOrderSwaps() {
        val t = FaceTracker(smoothing = false)
        val a = face(0.25f, 0.5f)
        val b = face(0.75f, 0.5f)
        val first = t.update(0, listOf(a, b))
        val idA = first.faces[0].id
        val idB = first.faces[1].id
        assertNotEquals(idA, idB)
        // Detektor vrátí tváře v opačném pořadí.
        val second = t.update(33, listOf(face(0.76f, 0.5f), face(0.26f, 0.5f)))
        assertEquals(idB, second.faces[0].id)
        assertEquals(idA, second.faces[1].id)
    }

    @Test
    fun farAwayFaceBecomesNewTrackAndOldIsHeld() {
        val t = FaceTracker(smoothing = false)
        val idOld = t.update(0, listOf(face(0.15f, 0.2f, 0.05f))).faces[0].id
        val r = t.update(33, listOf(face(0.85f, 0.8f, 0.05f)))
        assertEquals(1, r.detectedCount)
        assertEquals(1, r.heldCount)
        assertNotEquals(idOld, r.faces[0].id)
        assertEquals(idOld, r.faces[1].id)
        assertTrue(r.faces[1].held)
    }

    @Test
    fun fastMovingFaceIsStillAssociatedByCenterDistance() {
        val t = FaceTracker(smoothing = false)
        val id = t.update(0, listOf(face(0.30f, 0.5f, 0.05f))).faces[0].id
        // Žádný překryv (posun > velikost), ale střed je blízko vzhledem k velikosti.
        val r = t.update(33, listOf(face(0.38f, 0.5f, 0.05f)))
        assertEquals(id, r.faces[0].id)
        assertEquals(0, r.heldCount)
    }

    @Test
    fun smoothingReducesJitter() {
        val smooth = FaceTracker(smoothing = true)
        var rawDev = 0f
        var smDev = 0f
        for (i in 0 until 120) {
            val noise = if (i % 2 == 0) 0.004f else -0.004f
            val r = smooth.update(i * 33L, listOf(face(0.5f + noise, 0.5f)))
            if (i >= 20) {
                rawDev += kotlin.math.abs(noise)
                smDev += kotlin.math.abs(r.faces[0].landmarks[0].x - (0.5f - 0.1f))
            }
        }
        assertTrue("smoothed=$smDev raw=$rawDev", smDev < rawDev / 2f)
    }

    @Test
    fun restingFaceHasZeroVelocity() {
        val t = FaceTracker(smoothing = true)
        var r = t.update(0, listOf(face(0.5f, 0.5f)))
        for (i in 1 until 30) {
            val noise = if (i % 2 == 0) 0.002f else -0.002f
            r = t.update(i * 33L, listOf(face(0.5f + noise, 0.5f)))
        }
        assertEquals(0f, r.faces[0].vx, 0f)
        assertEquals(0f, r.faces[0].speed, 0f)
    }

    @Test
    fun movingFaceHasVelocityInRightDirection() {
        val t = FaceTracker(smoothing = true)
        var r = t.update(0, listOf(face(0.2f, 0.5f)))
        for (i in 1 until 40) {
            r = t.update(i * 33L, listOf(face(0.2f + 0.01f * i, 0.5f)))
        }
        // ≈ 0,3 jednotky/s doprava
        assertTrue("vx=${r.faces[0].vx}", r.faces[0].vx > 0.2f)
        assertEquals(0f, r.faces[0].vy, 0.05f)
    }

    @Test
    fun noVelocityWhenSmoothingIsOff() {
        val t = FaceTracker(smoothing = false)
        var r = t.update(0, listOf(face(0.2f, 0.5f)))
        for (i in 1 until 20) r = t.update(i * 33L, listOf(face(0.2f + 0.02f * i, 0.5f)))
        assertEquals(0f, r.faces[0].speed, 0f)
    }

    @Test
    fun togglingSmoothingMidwayWorks() {
        val t = FaceTracker(smoothing = true)
        t.update(0, listOf(face(0.5f, 0.5f)))
        t.smoothing = false
        val raw = face(0.52f, 0.5f)
        assertEquals(raw, t.update(33, listOf(raw)).faces[0].landmarks)
        t.smoothing = true
        val r = t.update(66, listOf(face(0.53f, 0.5f)))
        assertEquals(1, r.faces.size)
    }

    @Test
    fun timeGoingBackwardsResetsTracks() {
        val t = FaceTracker(smoothing = false)
        val id = t.update(10_000, listOf(face(0.5f, 0.5f))).faces[0].id
        val r = t.update(0, emptyList())
        assertTrue(r.faces.isEmpty())
        val again = t.update(33, listOf(face(0.5f, 0.5f)))
        assertNotEquals(id, again.faces[0].id)
    }

    @Test
    fun emptyLandmarkListsAreIgnored() {
        val t = FaceTracker(smoothing = false)
        val r = t.update(0, listOf(emptyList()))
        assertEquals(0, r.detectedCount)
        assertTrue(r.faces.isEmpty())
    }

    @Test
    fun resetForgetsHeldFaces() {
        val t = FaceTracker(smoothing = false)
        t.update(0, listOf(face(0.5f, 0.5f)))
        t.reset()
        assertTrue(t.update(50, emptyList()).faces.isEmpty())
    }
}

class FaceTrackerBoundsTest {
    @Test
    fun trackedFaceExposesNormalizedBounds() {
        val t = FaceTracker(smoothing = false)
        val lm = listOf(NormPoint(0.2f, 0.3f), NormPoint(0.6f, 0.3f), NormPoint(0.4f, 0.8f))
        val b = t.update(0, listOf(lm)).faces[0].bounds
        assertEquals(0.2f, b.left, 1e-6f)
        assertEquals(0.3f, b.top, 1e-6f)
        assertEquals(0.6f, b.right, 1e-6f)
        assertEquals(0.8f, b.bottom, 1e-6f)
    }
}
