package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickControlsTest {
    @Test
    fun carouselContainsEveryModeExactlyOnce() {
        assertEquals(AnonymizationMode.entries.toSet(), QuickControls.CAROUSEL_ORDER.toSet())
        assertEquals(AnonymizationMode.entries.size, QuickControls.CAROUSEL_ORDER.size)
    }

    @Test
    fun noneIsLastSoRawVideoIsNeverTheFirstChoice() {
        assertEquals(AnonymizationMode.NONE, QuickControls.CAROUSEL_ORDER.last())
        assertEquals(AnonymizationMode.BLUR, QuickControls.CAROUSEL_ORDER.first())
    }

    @Test
    fun carouselIndexMatchesOrder() {
        QuickControls.CAROUSEL_ORDER.forEachIndexed { i, mode -> assertEquals(i, QuickControls.carouselIndex(mode)) }
    }

    @Test
    fun blurShowsTargetAndStrengthOnly() {
        val v = QuickControls.forMode(AnonymizationMode.BLUR)
        assertTrue(v.target)
        assertTrue(v.intensity)
        assertFalse(v.color)
        assertFalse(v.mask)
        assertEquals(2, v.count)
    }

    @Test
    fun solidColorShowsTargetAndColorButNoStrength() {
        val v = QuickControls.forMode(AnonymizationMode.SOLID_COLOR)
        assertTrue(v.target)
        assertTrue(v.color)
        assertFalse(v.intensity)
        assertFalse(v.mask)
    }

    @Test
    fun maskShowsOnlyMaskPicker() {
        val v = QuickControls.forMode(AnonymizationMode.MASK_IMAGE)
        assertTrue(v.mask)
        assertFalse(v.target || v.intensity || v.color)
        assertEquals(1, v.count)
    }

    @Test
    fun ovalHasStrengthButNoTargetBecauseTargetIsFixedToFace() {
        val v = QuickControls.forMode(AnonymizationMode.OVAL_BLUR)
        assertTrue(v.intensity)
        assertFalse(v.target)
    }

    @Test
    fun modesWithoutOptionsHideTheWholeCard() {
        for (mode in listOf(AnonymizationMode.NONE, AnonymizationMode.EYE_BAR, AnonymizationMode.EMOJI)) {
            val v = QuickControls.forMode(mode)
            assertFalse("režim $mode", v.any)
            assertEquals(0, v.count)
        }
    }

    @Test
    fun visibilityFollowsModeFlagsForEveryMode() {
        for (mode in AnonymizationMode.entries) {
            val v = QuickControls.forMode(mode)
            assertEquals(mode.usesTarget, v.target)
            assertEquals(mode.usesIntensity, v.intensity)
            assertEquals(mode.usesColor, v.color)
            assertEquals(mode == AnonymizationMode.MASK_IMAGE, v.mask)
        }
    }

    @Test
    fun blackoutShowsOnlyTarget() {
        val v = QuickControls.forMode(AnonymizationMode.BLACKOUT)
        assertTrue(v.target)
        assertEquals(1, v.count)
    }
}
