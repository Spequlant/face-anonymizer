package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTrackerReidTest {
    private fun face(cx: Float, cy: Float, half: Float = 0.1f): List<NormPoint> = listOf(
        NormPoint(cx - half, cy - half),
        NormPoint(cx + half, cy - half),
        NormPoint(cx + half, cy + half),
        NormPoint(cx - half, cy + half),
    )

    private fun solid(argb: Int): FloatArray = AppearanceSignature.fromArgb(IntArray(256) { argb })!!

    private val skin = solid(0xFFC89070.toInt())
    private val blueHat = solid(0xFF2040C0.toInt())

    private fun tracker() = FaceTracker(smoothing = false, fadeMs = 250, reidMs = 2_000)

    @Test
    fun faceReturningAfterOcclusionKeepsItsIdWhenItLooksTheSame() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        // Zakrytí delší než podržení (300) + mizení (250): stopa se nekreslí, ale pamatuje.
        assertTrue(t.update(700, emptyList()).faces.isEmpty())
        assertEquals(1, t.trackCount)
        val back = t.update(1_200, listOf(face(0.56f, 0.5f)), listOf(skin)).faces.single()
        assertEquals(id, back.id)
        assertFalse(back.held)
        assertEquals(1f, back.alpha, 0f)
    }

    @Test
    fun differentLookingFaceAtSameSpotGetsNewId() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        val other = t.update(1_200, listOf(face(0.5f, 0.5f)), listOf(blueHat)).faces.single()
        assertNotEquals(id, other.id)
    }

    @Test
    fun excludedTrackNeedsSignatureForReid() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        val noSig = t.update(1_000, listOf(face(0.5f, 0.5f)), listOf(null)) { it == id }.faces
            .first { !it.held }
        assertNotEquals("bez podpisu se vyřazená stopa nesmí navázat", id, noSig.id)
    }

    @Test
    fun excludedTrackWithMatchingSignatureIsReidentified() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        val back = t.update(1_000, listOf(face(0.52f, 0.5f)), listOf(skin)) { it == id }.faces.single()
        assertEquals(id, back.id)
    }

    @Test
    fun nonExcludedTrackWithoutSignatureIsReidentifiedOnlyNearby() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f))).faces.single().id
        t.update(700, emptyList())
        assertEquals(id, t.update(900, listOf(face(0.52f, 0.5f))).faces.single().id)

        val t2 = tracker()
        val id2 = t2.update(0, listOf(face(0.3f, 0.5f))).faces.single().id
        t2.update(700, emptyList())
        // 0.3 → 0.55: daleko za běžnou tolerancí; bez podpisu nová stopa.
        assertNotEquals(id2, t2.update(1_500, listOf(face(0.55f, 0.5f))).faces.single().id)
    }

    @Test
    fun reidToleranceGrowsWithTimeLost() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.3f, 0.5f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        // Za 1,5 s smí střed ujet až (0,75 + 1,5) × 0,2 = 0,45.
        assertEquals(id, t.update(1_500, listOf(face(0.6f, 0.5f)), listOf(skin)).faces.single().id)
    }

    @Test
    fun faceFarBeyondToleranceIsNewTrack() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.2f, 0.5f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        assertNotEquals(id, t.update(800, listOf(face(0.85f, 0.5f)), listOf(skin)).faces.single().id)
    }

    @Test
    fun bigScaleChangeIsNotReidentified() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f, half = 0.05f)), listOf(skin)).faces.single().id
        t.update(700, emptyList())
        assertNotEquals(id, t.update(900, listOf(face(0.5f, 0.5f, half = 0.2f)), listOf(skin)).faces.single().id)
    }

    @Test
    fun lostTrackIsForgottenAfterReidWindow() {
        val t = tracker()
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        t.update(1_000, emptyList())
        t.update(2_100, emptyList())
        assertEquals(0, t.trackCount)
        assertNotEquals(id, t.update(2_200, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id)
    }

    @Test
    fun effectFadesOnlyAfterHoldAndNewFaceIsFullStrength() {
        val t = tracker()
        t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin))
        assertEquals(1f, t.update(300, emptyList()).faces.single().alpha, 0f)
        val mid = t.update(425, emptyList()).faces.single()
        assertTrue(mid.held)
        assertEquals(0.5f, mid.alpha, 0.01f)
        assertTrue(t.update(551, emptyList()).faces.isEmpty())
        val fresh = t.update(600, listOf(face(0.1f, 0.1f)), listOf(blueHat)).faces.first { !it.held }
        assertEquals(1f, fresh.alpha, 0f)
    }

    @Test
    fun reidentifiedTrackJumpsToRawPositionEvenWithSmoothing() {
        val t = FaceTracker(smoothing = true, fadeMs = 250, reidMs = 2_000)
        for (ms in 0L..300L step 33L) t.update(ms, listOf(face(0.3f, 0.5f)), listOf(skin))
        t.update(1_000, emptyList())
        val raw = face(0.6f, 0.5f)
        val back = t.update(1_500, listOf(raw), listOf(skin)).faces.single()
        // Filtr se po znovurozpoznání resetuje: žádné „táhnutí“ ze staré polohy, které by odkrylo obličej.
        assertEquals(raw, back.landmarks)
    }

    @Test
    fun legacyTrackerWithoutFadeOrReidBehavesAsBefore() {
        val t = FaceTracker(smoothing = false)
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        assertTrue(t.update(301, emptyList()).faces.isEmpty())
        assertEquals(0, t.trackCount)
        assertNotEquals(id, t.update(400, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id)
    }

    @Test
    fun liveFactoryEnablesFadeAndReid() {
        val t = FaceTracker.live(smoothing = false)
        val id = t.update(0, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id
        assertTrue(t.update(FaceTracker.DEFAULT_HOLD_MS + 100, emptyList()).faces.single().alpha < 1f)
        assertEquals(id, t.update(1_500, listOf(face(0.5f, 0.5f)), listOf(skin)).faces.single().id)
    }
}
