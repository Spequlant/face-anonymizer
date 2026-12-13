package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LandmarkRegionCalculatorTest {

    @Test
    fun faceOvalHasExpectedSizeAndUniqueIndices() {
        assertEquals(36, LandmarkIndices.FACE_OVAL.size)
        assertEquals(LandmarkIndices.FACE_OVAL.size, LandmarkIndices.FACE_OVAL.toSet().size)
    }

    @Test
    fun eyeSetsMatchOfficialMediaPipeCounts() {
        assertEquals(16, LandmarkIndices.LEFT_EYE.size)
        assertEquals(16, LandmarkIndices.RIGHT_EYE.size)
        assertEquals(10, LandmarkIndices.LEFT_EYEBROW.size)
        assertEquals(10, LandmarkIndices.RIGHT_EYEBROW.size)
        assertEquals(26, LandmarkIndices.LEFT_EYE_WITH_BROW.size)
        assertEquals(26, LandmarkIndices.RIGHT_EYE_WITH_BROW.size)
        assertTrue(LandmarkIndices.LEFT_EYE.toSet().intersect(LandmarkIndices.RIGHT_EYE.toSet()).isEmpty())
    }

    @Test
    fun knownIndicesAreInside478Mesh() {
        val all = LandmarkIndices.FACE_OVAL +
            LandmarkIndices.LEFT_EYE_WITH_BROW +
            LandmarkIndices.RIGHT_EYE_WITH_BROW
        assertTrue(all.all { it in 0 until 478 })
        // Kontrolní body z oficiálních connections (začátky sad).
        assertTrue(10 in LandmarkIndices.FACE_OVAL)
        assertTrue(152 in LandmarkIndices.FACE_OVAL)
        assertTrue(263 in LandmarkIndices.LEFT_EYE)
        assertTrue(33 in LandmarkIndices.RIGHT_EYE)
    }

    @Test
    fun boxUsesNormalizedCoordinatesAndPadding() {
        val landmarks = MutableList(478) { NormPoint(0.5f, 0.5f) }
        // Malý ovál uprostřed 100×100 obrazu: x 0.40–0.60, y 0.30–0.70
        for (i in LandmarkIndices.FACE_OVAL) {
            landmarks[i] = NormPoint(0.40f, 0.30f)
        }
        landmarks[LandmarkIndices.FACE_OVAL.first()] = NormPoint(0.60f, 0.70f)

        val box = LandmarkRegionCalculator.faceBox(landmarks, 100, 100)
        assertNotNull(box)
        // raw: 40–60 × 30–70, pad 8 % šířky (20) a 10 % výšky (40)
        val expected = FloatRect(
            40f - 20f * LandmarkRegionCalculator.FACE_PAD_X,
            30f - 40f * LandmarkRegionCalculator.FACE_PAD_Y,
            60f + 20f * LandmarkRegionCalculator.FACE_PAD_X,
            70f + 40f * LandmarkRegionCalculator.FACE_PAD_Y,
        )
        assertEquals(expected.left, box!!.left, 0.01f)
        assertEquals(expected.top, box.top, 0.01f)
        assertEquals(expected.right, box.right, 0.01f)
        assertEquals(expected.bottom, box.bottom, 0.01f)
    }

    @Test
    fun boxIsClippedToImageBounds() {
        val landmarks = MutableList(478) { NormPoint(0f, 0f) }
        landmarks[LandmarkIndices.RIGHT_EYE[0]] = NormPoint(0.01f, 0.01f)
        landmarks[LandmarkIndices.RIGHT_EYE[1]] = NormPoint(0.05f, 0.05f)
        val box = LandmarkRegionCalculator.rightEyeBox(landmarks, 100, 100)
        assertNotNull(box)
        assertTrue(box!!.left >= 0f)
        assertTrue(box.top >= 0f)
        assertTrue(box.right <= 100f)
        assertTrue(box.bottom <= 100f)
        assertTrue(box.isValid())
    }

    @Test
    fun regionsForHonorsTarget() {
        val landmarks = MutableList(478) { NormPoint(0.5f, 0.5f) }
        fun set(indices: IntArray, a: NormPoint, b: NormPoint) {
            for (i in indices) landmarks[i] = a
            landmarks[indices.first()] = b
        }
        set(LandmarkIndices.FACE_OVAL, NormPoint(0.3f, 0.2f), NormPoint(0.7f, 0.9f))
        set(LandmarkIndices.LEFT_EYE_WITH_BROW, NormPoint(0.55f, 0.30f), NormPoint(0.70f, 0.40f))
        set(LandmarkIndices.RIGHT_EYE_WITH_BROW, NormPoint(0.30f, 0.30f), NormPoint(0.45f, 0.40f))

        assertEquals(1, LandmarkRegionCalculator.regionsFor(landmarks, 200, 200, AnonymizationTarget.FACE).size)
        assertEquals(2, LandmarkRegionCalculator.regionsFor(landmarks, 200, 200, AnonymizationTarget.EYES).size)
        assertEquals(3, LandmarkRegionCalculator.regionsFor(landmarks, 200, 200, AnonymizationTarget.BOTH).size)
    }

    @Test
    fun emptyOrInvalidInputReturnsNull() {
        assertNull(LandmarkRegionCalculator.faceBox(emptyList(), 100, 100))
        assertNull(LandmarkRegionCalculator.faceBox(listOf(NormPoint(0.5f, 0.5f)), 0, 100))
    }

    @Test
    fun floatRectClipAndValidity() {
        val raw = FloatRect(-10f, -5f, 50f, 50f)
        val clipped = raw.clip(40f, 40f)
        assertEquals(0f, clipped.left, 0f)
        assertEquals(0f, clipped.top, 0f)
        assertEquals(40f, clipped.right, 0f)
        assertEquals(40f, clipped.bottom, 0f)
        assertFalse(FloatRect(10f, 10f, 10f, 20f).isValid())
    }
}
