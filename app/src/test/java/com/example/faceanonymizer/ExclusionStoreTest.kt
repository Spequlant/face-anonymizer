package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExclusionStoreTest {
    private fun face(id: Int, cx: Float, cy: Float = 0.5f, half: Float = 0.1f) =
        FaceCandidate(id, FloatRect(cx - half, cy - half, cx + half, cy + half))

    @Test
    fun toggleExcludesAndReincludes() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f), face(2, 0.7f)))
        assertTrue(s.toggle(1, 0))
        assertTrue(s.isExcluded(1))
        assertFalse(s.isExcluded(2))
        assertFalse(s.toggle(1, 10))
        assertFalse(s.isExcluded(1))
        assertEquals(0, s.size)
    }

    @Test
    fun exclusionSurvivesWhileTrackIsVisible() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        for (t in 1..100) s.update(t * 100L, listOf(face(1, 0.3f)))
        assertTrue(s.isExcluded(1))
    }

    @Test
    fun exclusionIsForgottenWhenTrackLostLongerThanOneSecond() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        s.update(500, emptyList())
        assertTrue(s.isExcluded(1))
        s.update(1000, emptyList())
        assertTrue("přesně 1 s ještě platí", s.isExcluded(1))
        s.update(1001, emptyList())
        assertFalse(s.isExcluded(1))
    }

    @Test
    fun seenAgainResetsTheExpiryClock() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        s.update(900, listOf(face(1, 0.3f)))
        s.update(1800, emptyList())
        assertTrue(s.isExcluded(1))
        s.update(1901, emptyList())
        assertFalse(s.isExcluded(1))
    }

    @Test
    fun forgottenExclusionDoesNotComeBackWithSameId() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        s.update(2000, emptyList())
        s.update(2100, listOf(face(1, 0.3f)))
        assertFalse(s.isExcluded(1))
    }

    @Test
    fun exclusionMovesToNewTrackAtSamePlaceWithinOneSecond() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f), face(2, 0.75f)))
        s.toggle(1, 0)
        s.update(100, listOf(face(2, 0.75f)))
        // tracker po výpadku založil novou stopu 3 na místě staré
        s.update(600, listOf(face(3, 0.31f), face(2, 0.75f)))
        assertTrue(s.isExcluded(3))
        assertFalse(s.isExcluded(1))
        assertFalse(s.isExcluded(2))
        assertEquals(1, s.size)
    }

    @Test
    fun exclusionDoesNotMoveToNewTrackElsewhere() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.2f, half = 0.05f)))
        s.toggle(1, 0)
        s.update(300, listOf(face(5, 0.85f, 0.8f, half = 0.05f)))
        assertFalse(s.isExcluded(5))
        assertTrue(s.isExcluded(1))
    }

    @Test
    fun exclusionDoesNotMoveToNewTrackAfterOneSecond() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        s.update(1500, listOf(face(4, 0.3f)))
        assertFalse(s.isExcluded(4))
        assertEquals(0, s.size)
    }

    @Test
    fun newPersonAppearingNextToExcludedOneDoesNotStealWhileOriginalIsVisible() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f)))
        s.toggle(1, 0)
        s.update(100, listOf(face(1, 0.3f), face(9, 0.32f)))
        assertTrue(s.isExcluded(1))
        assertFalse(s.isExcluded(9))
    }

    @Test
    fun excludeOnlyReplacesPreviousExclusions() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f), face(2, 0.7f)))
        s.toggle(1, 0)
        s.excludeOnly(2, 10)
        assertFalse(s.isExcluded(1))
        assertTrue(s.isExcluded(2))
    }

    @Test
    fun clearRemovesEverything() {
        val s = ExclusionStore()
        s.update(0, listOf(face(1, 0.3f), face(2, 0.7f)))
        s.toggle(1, 0)
        s.toggle(2, 0)
        s.clear()
        assertEquals(0, s.size)
        assertTrue(s.ids().isEmpty())
    }

    @Test
    fun timeGoingBackwardsResets() {
        val s = ExclusionStore()
        s.update(10_000, listOf(face(1, 0.3f)))
        s.toggle(1, 10_000)
        s.update(0, listOf(face(1, 0.3f)))
        assertFalse(s.isExcluded(1))
    }

    @Test
    fun largestIdPicksBiggestAreaAndHandlesEmpty() {
        val faces = listOf(face(1, 0.2f, half = 0.05f), face(2, 0.5f, half = 0.2f), face(3, 0.8f, half = 0.1f))
        assertEquals(2, ExclusionStore.largestId(faces))
        assertNull(ExclusionStore.largestId(emptyList()))
    }

    @Test
    fun longForgetKeepsExclusionButInheritanceStaysShort() {
        val store = ExclusionStore(forgetMs = 2_500, inheritMs = 1_000)
        val a = FaceCandidate(1, FloatRect(0.4f, 0.4f, 0.6f, 0.6f))
        store.update(0, listOf(a))
        store.toggle(1, 0)
        store.update(100, emptyList())
        // 2 s bez stopy: vyřazení trvá (tracker může stopu 1 znovu rozpoznat)…
        store.update(2_000, emptyList())
        assertTrue(store.isExcluded(1))
        // …ale cizí nové id na stejném místě ho po 1 s už nezdědí.
        store.update(2_100, listOf(FaceCandidate(2, a.bounds)))
        assertFalse(store.isExcluded(2))
        assertTrue(store.isExcluded(1))
        store.update(2_700, listOf(FaceCandidate(2, a.bounds)))
        assertFalse(store.isExcluded(1))
    }
}
