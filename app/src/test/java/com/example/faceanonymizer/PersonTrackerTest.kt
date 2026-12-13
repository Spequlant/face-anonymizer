package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonTrackerTest {
    private fun box(l: Float, t: Float, r: Float, b: Float) = FloatRect(l, t, r, b)

    @Test
    fun personKeepsIdWhileMoving() {
        val pt = PersonTracker()
        val id = pt.update(0, listOf(box(0.1f, 0.2f, 0.3f, 0.9f))).single().id
        assertEquals(id, pt.update(100, listOf(box(0.13f, 0.2f, 0.33f, 0.9f))).single().id)
    }

    @Test
    fun expandingEdgesFollowImmediatelyShrinkingSlowly() {
        val pt = PersonTracker(shrinkMs = 300)
        pt.update(0, listOf(box(0.2f, 0.2f, 0.4f, 0.9f)))
        val grown = pt.update(33, listOf(box(0.15f, 0.2f, 0.4f, 0.95f))).single().box
        assertEquals(0.15f, grown.left, 1e-6f)
        assertEquals(0.95f, grown.bottom, 1e-6f)
        val shrunk = pt.update(66, listOf(box(0.2f, 0.2f, 0.4f, 0.9f))).single().box
        assertTrue("levá hrana se dotahuje pozvolna", shrunk.left > 0.15f && shrunk.left < 0.2f)
        assertTrue(shrunk.bottom < 0.95f && shrunk.bottom > 0.9f)
    }

    @Test
    fun skippedDetectorFramesDoNotDropPerson() {
        val pt = PersonTracker(holdMs = 500, fadeMs = 250)
        pt.update(0, listOf(box(0.1f, 0.1f, 0.3f, 0.8f)))
        val held = pt.update(400, null).single()
        assertEquals(1f, held.alpha, 0f)
        assertTrue(held.held)
    }

    @Test
    fun lostPersonFadesAfterHoldThenDisappears() {
        val pt = PersonTracker(holdMs = 500, fadeMs = 250)
        pt.update(0, listOf(box(0.1f, 0.1f, 0.3f, 0.8f)))
        assertEquals(1f, pt.update(500, emptyList()).single().alpha, 0f)
        assertEquals(0.5f, pt.update(625, emptyList()).single().alpha, 0.01f)
        assertTrue(pt.update(751, emptyList()).isEmpty())
    }

    @Test
    fun newPersonIsCoveredImmediatelyAtFullStrength() {
        val pt = PersonTracker()
        val p = pt.update(0, listOf(box(0.5f, 0.1f, 0.7f, 0.9f))).single()
        assertEquals(1f, p.alpha, 0f)
        assertFalse(p.held)
    }

    @Test
    fun twoPeopleKeepSeparateIds() {
        val pt = PersonTracker()
        val first = pt.update(0, listOf(box(0.1f, 0.1f, 0.3f, 0.9f), box(0.6f, 0.1f, 0.8f, 0.9f)))
        val second = pt.update(50, listOf(box(0.61f, 0.1f, 0.81f, 0.9f), box(0.11f, 0.1f, 0.31f, 0.9f)))
        assertEquals(first.map { it.id }.toSet(), second.map { it.id }.toSet())
        assertNotEquals(first[0].id, first[1].id)
    }

    @Test
    fun timeGoingBackResets() {
        val pt = PersonTracker()
        val id = pt.update(1_000, listOf(box(0.1f, 0.1f, 0.3f, 0.9f))).single().id
        assertNotEquals(id, pt.update(10, listOf(box(0.1f, 0.1f, 0.3f, 0.9f))).single().id)
    }

    @Test
    fun invalidBoxesAreIgnored() {
        assertTrue(PersonTracker().update(0, listOf(box(0.5f, 0.5f, 0.4f, 0.6f))).isEmpty())
    }

    @Test
    fun personWithOnlyExcludedFaceIsSkipped() {
        val person = box(0.1f, 0.1f, 0.4f, 0.9f)
        val myFace = box(0.2f, 0.15f, 0.3f, 0.3f)
        assertTrue(PersonRegions.shouldSkip(person, listOf(myFace), emptyList()))
    }

    @Test
    fun personWithAnotherFaceInsideIsStillCovered() {
        val person = box(0.1f, 0.1f, 0.4f, 0.9f)
        val myFace = box(0.2f, 0.15f, 0.3f, 0.3f)
        val stranger = box(0.25f, 0.2f, 0.35f, 0.35f)
        assertFalse(PersonRegions.shouldSkip(person, listOf(myFace), listOf(stranger)))
    }

    @Test
    fun personWithoutExcludedFaceIsCovered() {
        val person = box(0.1f, 0.1f, 0.4f, 0.9f)
        assertFalse(PersonRegions.shouldSkip(person, listOf(box(0.6f, 0.1f, 0.7f, 0.2f)), emptyList()))
        assertFalse(PersonRegions.shouldSkip(person, emptyList(), emptyList()))
    }

    @Test
    fun pixelBoxIsPaddedAndClipped() {
        val px = PersonRegions.pixelBox(box(0.0f, 0.5f, 0.5f, 1.0f), 1000, 1000)!!
        assertEquals(0f, px.left, 0f)
        assertEquals(1000f, px.bottom, 0f)
        assertEquals(500f + 500f * PersonRegions.PAD, px.right, 0.01f)
        assertEquals(500f - 500f * PersonRegions.PAD, px.top, 0.01f)
        assertNull(PersonRegions.pixelBox(box(1.2f, 1.2f, 1.5f, 1.5f), 100, 100))
    }

    @Test
    fun faceBoundShapesRenderAsPixelationForBodies() {
        assertEquals(AnonymizationMode.PIXELATE, PersonRegions.renderMode(AnonymizationMode.EMOJI))
        assertEquals(AnonymizationMode.PIXELATE, PersonRegions.renderMode(AnonymizationMode.MASK_IMAGE))
        assertEquals(AnonymizationMode.PIXELATE, PersonRegions.renderMode(AnonymizationMode.EYE_BAR))
        assertEquals(AnonymizationMode.BLUR, PersonRegions.renderMode(AnonymizationMode.BLUR))
        assertEquals(AnonymizationMode.BLACKOUT, PersonRegions.renderMode(AnonymizationMode.BLACKOUT))
    }
}
