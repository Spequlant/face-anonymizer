package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowExcludedTest {
    private fun solid(argb: Int): FloatArray = AppearanceSignature.fromArgb(IntArray(256) { argb })!!

    private val me = solid(0xFFC89070.toInt())
    private val meSlightlyDifferentLight = solid(0xFFC48C6C.toInt())
    private val stranger = solid(0xFF2040C0.toInt())

    private val rect = FloatRect(0.4f, 0.4f, 0.6f, 0.6f)
    private val tap = ExclusionMark(1, 0L, rect)

    private fun face(id: Int, sig: FloatArray?, held: Boolean = false, r: FloatRect = rect) = FaceCandidate(id, r, sig, held)

    /** Běží [frames] snímků po 33 ms od [fromUs] se stejnými tvářemi. */
    private fun run(b: ExclusionBinder, fromUs: Long, frames: Int, faces: List<FaceCandidate>) {
        for (i in 0 until frames) b.update(fromUs + i * 33_000L, faces)
    }

    @Test
    fun withoutFollowingNothingIsInherited() {
        val b = ExclusionBinder(listOf(tap))
        run(b, 0, 10, listOf(face(1, me)))
        assertTrue(b.isExcluded(1))
        run(b, 2_000_000, 30, listOf(face(2, me)))
        assertFalse(b.isExcluded(2))
    }

    @Test
    fun returningPersonIsRecognisedAfterLeavingAndConfirmationDelay() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        assertTrue(b.isExcluded(1))
        assertFalse(b.isInferred(1))
        // Odešla; po 2 s se objeví nová stopa 2 se stejným vzhledem.
        run(b, 2_000_000, 3, listOf(face(2, meSlightlyDifferentLight)))
        assertFalse("před potvrzením se musí anonymizovat", b.isExcluded(2))
        run(b, 2_100_000, 30, listOf(face(2, meSlightlyDifferentLight)))
        assertTrue(b.isExcluded(2))
        assertTrue(b.isInferred(2))
        assertEquals(setOf(2), b.inferredIds)
    }

    @Test
    fun differentLookingNewcomerIsStillAnonymised() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        run(b, 2_000_000, 60, listOf(face(2, stranger)))
        assertFalse(b.isExcluded(2))
    }

    @Test
    fun lookAlikeWhileExcludedPersonIsStillVisibleIsNeverInherited() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        // Druhá stopa se stejným vzhledem, zatímco vyřazená osoba je pořád v záběru (cizí člověk, nebo duplicita).
        run(b, 400_000, 60, listOf(face(1, me), face(2, me, r = FloatRect(0.1f, 0.1f, 0.25f, 0.3f))))
        assertFalse(b.isExcluded(2))
    }

    @Test
    fun peopleWhoWereAlreadyInFrameBeforeTheExcludedPersonLeftAreNeverInherited() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me), face(3, me, r = FloatRect(0.7f, 0.1f, 0.85f, 0.3f))))
        // Osoba 1 odejde, osoba 3 (stejné barvy, byla tu dřív) zůstává.
        run(b, 1_000_000, 60, listOf(face(3, me, r = FloatRect(0.7f, 0.1f, 0.85f, 0.3f))))
        assertFalse(b.isExcluded(3))
    }

    @Test
    fun ambiguityBetweenTwoNewcomersBlocksInheritance() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        val a = face(2, me, r = FloatRect(0.1f, 0.1f, 0.25f, 0.3f))
        val c = face(4, meSlightlyDifferentLight, r = FloatRect(0.7f, 0.5f, 0.85f, 0.7f))
        run(b, 2_000_000, 60, listOf(a, c))
        assertFalse(b.isExcluded(2))
        assertFalse(b.isExcluded(4))
    }

    @Test
    fun heldFacesAndMissingSignaturesNeverQualify() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        run(b, 2_000_000, 60, listOf(face(2, me, held = true)))
        run(b, 4_000_000, 60, listOf(face(5, null)))
        assertFalse(b.isExcluded(2))
        assertFalse(b.isExcluded(5))
    }

    @Test
    fun interruptedMatchRestartsTheConfirmationClock() {
        val b = ExclusionBinder(listOf(tap), followAppearance = true)
        run(b, 0, 10, listOf(face(1, me)))
        run(b, 2_000_000, 4, listOf(face(2, me)))
        run(b, 2_200_000, 1, listOf(face(2, stranger))) // krátká neshoda (třeba jiné světlo / překryv)
        run(b, 2_300_000, 4, listOf(face(2, me)))
        assertFalse(b.isExcluded(2))
        run(b, 2_500_000, 20, listOf(face(2, me)))
        assertTrue(b.isExcluded(2))
    }

    @Test
    fun trackedFaceExposesSignatureFromTracker() {
        val tracker = FaceTracker(smoothing = false)
        val pts = listOf(NormPoint(0.4f, 0.4f), NormPoint(0.6f, 0.4f), NormPoint(0.6f, 0.6f), NormPoint(0.4f, 0.6f))
        val out = tracker.update(0, listOf(pts), listOf(me)).faces.single()
        assertTrue(AppearanceSignature.similarity(me, out.signature) > 0.99f)
        val held = tracker.update(100, emptyList()).faces.single()
        assertTrue(held.held)
        assertTrue(AppearanceSignature.similarity(me, held.signature) > 0.99f)
    }
}
