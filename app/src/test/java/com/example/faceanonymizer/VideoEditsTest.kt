package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEditsTest {
    private val r1 = FloatRect(0.1f, 0.2f, 0.3f, 0.4f)

    @Test
    fun encodeDecodeRoundTrip() {
        val edits = VideoEdits(
            added = listOf(ManualRegion(1, 1_500_000L, r1), ManualRegion(3, 0L, FloatRect(0.5f, 0.5f, 0.9f, 0.8f), 4_000_000L)),
            removed = listOf(ExclusionMark(2, 2_000_000L, FloatRect(0.6f, 0.1f, 0.8f, 0.4f))),
        )
        val back = VideoEdits.decode(edits.encode())
        assertEquals(edits.added.map { it.id to it.startUs to it.endUs }, back.added.map { it.id to it.startUs to it.endUs })
        assertEquals(0.1f, back.added[0].rect.left, 1e-4f)
        assertEquals(1, back.removed.size)
        assertEquals(2_000_000L, back.removed[0].timeUs)
        assertEquals(4, back.nextId())
    }

    @Test
    fun corruptOrTinyEntriesAreSkipped() {
        val text = "A;1;0;9223372036854775807;0.1;0.1;0.3;0.3|A;x;0;0;0;0;0;0|Q;1|R;2;5;0.5;0.5;0.505;0.505"
        val edits = VideoEdits.decode(text)
        assertEquals(1, edits.added.size)
        assertTrue(edits.removed.isEmpty()) // menší než MIN_SIDE
        assertTrue(VideoEdits.decode(null).isEmpty)
        assertTrue(VideoEdits.decode("").isEmpty)
    }

    @Test
    fun normalizeRectFromAnyDragDirection() {
        val r = VideoEdits.normalizeRect(0.8f, 0.9f, 0.2f, -0.1f)
        assertEquals(FloatRect(0.2f, 0f, 0.8f, 0.9f), r)
    }

    @Test
    fun binderExcludesTrackAtTappedSpot() {
        val binder = ExclusionBinder(listOf(ExclusionMark(1, 1_000_000L, FloatRect(0.6f, 0.2f, 0.8f, 0.5f))))
        val faces = listOf(FaceCandidate(10, FloatRect(0.1f, 0.2f, 0.3f, 0.5f)), FaceCandidate(11, FloatRect(0.62f, 0.22f, 0.79f, 0.52f)))
        binder.update(900_000L, faces) // před časem značky nic
        assertFalse(binder.isExcluded(11))
        binder.update(1_000_000L, faces)
        assertTrue(binder.isExcluded(11))
        assertFalse(binder.isExcluded(10))
    }

    @Test
    fun binderGivesUpAfterWindowWhenNoFace() {
        val binder = ExclusionBinder(listOf(ExclusionMark(1, 0L, FloatRect(0.6f, 0.2f, 0.8f, 0.5f))), windowUs = 500_000L)
        binder.update(0L, emptyList())
        binder.update(600_000L, emptyList())
        // Tvář, která přijde až po okně, se už NEvyřadí (raději anonymizovat).
        binder.update(700_000L, listOf(FaceCandidate(5, FloatRect(0.6f, 0.2f, 0.8f, 0.5f))))
        assertFalse(binder.isExcluded(5))
    }

    @Test
    fun uprightRotationDecision() {
        // Kódované 1920×1080 s rotací 90 → vzpřímené na výšku.
        assertEquals(0, FrameUpright.extraRotation(1080, 1920, 1920, 1080, 90)) // retriever už otočil
        assertEquals(90, FrameUpright.extraRotation(1920, 1080, 1920, 1080, 90)) // neotočil → dotočit
        assertEquals(270, FrameUpright.extraRotation(1920, 1080, 1920, 1080, 270))
        assertEquals(0, FrameUpright.extraRotation(1920, 1080, 1920, 1080, 0))
    }
}
