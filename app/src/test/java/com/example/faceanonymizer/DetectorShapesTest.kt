package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorShapesTest {
    private val w = 1000
    private val h = 800

    private fun noEyes(cx: Float = 0.5f, cy: Float = 0.5f, half: Float = 0.1f) =
        PseudoFace.fromDetector(TestFaces.detector(cx, cy, half))

    private fun withEyes(cx: Float = 0.5f, cy: Float = 0.5f, half: Float = 0.1f) =
        PseudoFace.fromDetector(TestFaces.detector(cx, cy, half, eyes = true))

    private fun shapes(
        lm: List<NormPoint>,
        mode: AnonymizationMode,
        target: AnonymizationTarget = AnonymizationTarget.FACE,
    ) = LandmarkRegionCalculator.shapesFor(lm, w, h, mode, target, 1f)

    // ------------------------------------------------------------ kódování pseudo-landmarků

    @Test
    fun cornersAreEncodedWithoutEyesByDefault() {
        val lm = noEyes()
        assertEquals(PseudoFace.CORNER_COUNT, lm.size)
        assertTrue(PseudoFace.isPseudo(lm))
        assertFalse(PseudoFace.hasEyes(lm))
    }

    @Test
    fun usableEyesAreAppendedSortedLeftToRight() {
        val d = TestFaces.detector(0.5f, 0.5f, eyes = true)
        val swapped = d.copy(eyeA = d.eyeB, eyeB = d.eyeA)
        val lm = PseudoFace.fromDetector(swapped)
        assertEquals(PseudoFace.WITH_EYES_COUNT, lm.size)
        assertTrue(lm[4].x < lm[5].x)
        assertTrue(PseudoFace.hasEyes(lm))
    }

    @Test
    fun meshIsNeverMistakenForPseudoFace() {
        assertFalse(PseudoFace.isPseudo(TestFaces.mesh(0.5f, 0.5f)))
        assertFalse(PseudoFace.isPseudo(emptyList()))
    }

    @Test
    fun implausibleEyeKeypointsAreIgnored() {
        val base = TestFaces.detector(0.5f, 0.5f, half = 0.1f)
        val c = base.rect
        // oba oči v jednom bodě (profil)
        val same = base.copy(eyeA = NormPoint(0.5f, 0.45f), eyeB = NormPoint(0.5f, 0.45f))
        // mimo box
        val outside = base.copy(eyeA = NormPoint(0.1f, 0.1f), eyeB = NormPoint(0.9f, 0.1f))
        // příliš dole (ústa)
        val low = base.copy(eyeA = NormPoint(0.46f, c.bottom - 0.01f), eyeB = NormPoint(0.54f, c.bottom - 0.01f))
        // strmý sklon
        val tilted = base.copy(eyeA = NormPoint(0.46f, 0.42f), eyeB = NormPoint(0.54f, 0.52f))
        for (d in listOf(same, outside, low, tilted)) {
            assertFalse(PseudoFace.eyesUsable(d))
            assertEquals(PseudoFace.CORNER_COUNT, PseudoFace.fromDetector(d).size)
        }
        assertFalse(PseudoFace.eyesUsable(base))
    }

    // ------------------------------------------------------------ obličej

    @Test
    fun faceTargetCoversPaddedDetectorBox() {
        val lm = noEyes()
        val box = (shapes(lm, AnonymizationMode.BLUR, AnonymizationTarget.FACE).single() as RegionShape.Box).bounds
        val raw = PseudoFace.rawBox(lm, w, h)!!
        assertTrue(box.left < raw.left && box.right > raw.right)
        assertTrue(box.top < raw.top && box.bottom > raw.bottom)
        assertEquals(raw.width * (1f + 2f * PseudoFace.PAD_X), box.width, 0.5f)
        assertEquals(raw.height * (1f + PseudoFace.PAD_TOP + PseudoFace.PAD_BOTTOM), box.height, 0.5f)
    }

    @Test
    fun paddedBoxIsClippedAtImageEdges() {
        val lm = noEyes(cx = 0.05f, cy = 0.05f, half = 0.08f)
        val box = PseudoFace.paddedBox(lm, w, h)!!
        assertEquals(0f, box.left, 1e-3f)
        assertEquals(0f, box.top, 1e-3f)
        val farLm = noEyes(cx = 0.97f, cy = 0.95f, half = 0.08f)
        val far = PseudoFace.paddedBox(farLm, w, h)!!
        assertEquals(w.toFloat(), far.right, 1e-3f)
        assertEquals(h.toFloat(), far.bottom, 1e-3f)
    }

    // ------------------------------------------------------------ oči: záloha bez klíčových bodů

    @Test
    fun eyesTargetWithoutKeypointsIsSameBarAsEyeBarMode() {
        val lm = noEyes()
        val list = shapes(lm, AnonymizationMode.BLUR, AnonymizationTarget.EYES)
        assertEquals(1, list.size)
        val bar = list.single() as RegionShape.Bar
        val expected = shapes(lm, AnonymizationMode.EYE_BAR, AnonymizationTarget.FACE).single() as RegionShape.Bar
        assertEquals(expected.cx, bar.cx, 0.01f)
        assertEquals(expected.cy, bar.cy, 0.01f)
        assertEquals(expected.length, bar.length, 0.01f)
        assertEquals(expected.thickness, bar.thickness, 0.01f)
        val raw = PseudoFace.rawBox(lm, w, h)!!
        assertTrue(bar.cy - bar.thickness / 2f <= raw.top + raw.height * 0.35f)
        assertTrue(bar.cy + bar.thickness / 2f >= raw.top + raw.height * 0.50f)
    }

    @Test
    fun eyesTargetWithKeypointsUsesSingleBarThroughThem() {
        val lm = withEyes()
        val list = shapes(lm, AnonymizationMode.BLUR, AnonymizationTarget.EYES)
        assertEquals(1, list.size)
        val bar = list.single() as RegionShape.Bar
        val a = lm[PseudoFace.CORNER_COUNT]
        val b = lm[PseudoFace.CORNER_COUNT + 1]
        assertEquals((a.x + b.x) / 2f * w, bar.cx, 0.5f)
        assertEquals((a.y + b.y) / 2f * h, bar.cy, 0.5f)
        assertTrue(bar.length > (b.x - a.x) * w)
        val face = PseudoFace.rawBox(lm, w, h)!!
        assertTrue(bar.thickness < face.height)
    }

    @Test
    fun bothTargetHasFaceFirstThenEyeBar() {
        val withoutKeypoints = shapes(noEyes(), AnonymizationMode.BLUR, AnonymizationTarget.BOTH)
        assertEquals(2, withoutKeypoints.size)
        assertTrue(withoutKeypoints[0] is RegionShape.Box)
        assertTrue(withoutKeypoints[1] is RegionShape.Bar)
        val withKeypoints = shapes(withEyes(), AnonymizationMode.BLUR, AnonymizationTarget.BOTH)
        assertEquals(2, withKeypoints.size)
        assertTrue(withKeypoints[0] is RegionShape.Box)
        assertTrue(withKeypoints[1] is RegionShape.Bar)
        val face = withKeypoints[0].bounds
        assertTrue(withKeypoints[1].bounds.height < face.height)
    }

    // ------------------------------------------------------------ pruh přes oči

    @Test
    fun eyeBarWithoutKeypointsIsHorizontalAtEstimatedEyeLine() {
        val lm = noEyes()
        val bar = shapes(lm, AnonymizationMode.EYE_BAR).single() as RegionShape.Bar
        val raw = PseudoFace.rawBox(lm, w, h)!!
        assertEquals(0f, bar.angleDeg, 1e-6f)
        assertEquals((raw.left + raw.right) / 2f, bar.cx, 0.5f)
        assertEquals(raw.top + raw.height * PseudoFace.EYE_LINE_FRACTION, bar.cy, 0.5f)
        assertTrue(bar.length >= raw.width)
        // pruh musí zasáhnout pásmo, kde oči u hlavy skutečně jsou (35–50 % výšky boxu)
        assertTrue(bar.cy - bar.thickness / 2f <= raw.top + raw.height * 0.35f)
        assertTrue(bar.cy + bar.thickness / 2f >= raw.top + raw.height * 0.50f)
    }

    @Test
    fun eyeBarWithKeypointsPassesThroughEyes() {
        val lm = withEyes()
        val bar = shapes(lm, AnonymizationMode.EYE_BAR).single() as RegionShape.Bar
        val a = lm[4]
        val b = lm[5]
        assertEquals((a.x + b.x) / 2f * w, bar.cx, 0.5f)
        assertEquals((a.y + b.y) / 2f * h, bar.cy, 0.5f)
        assertTrue(bar.length > (b.x - a.x) * w)
    }

    @Test
    fun eyeBarTiltFollowsKeypointsButIsClamped() {
        val d = TestFaces.detector(0.5f, 0.5f, half = 0.1f)
        val tilted = d.copy(eyeA = NormPoint(0.46f, 0.455f), eyeB = NormPoint(0.54f, 0.465f))
        assertTrue(PseudoFace.eyesUsable(tilted))
        val bar = PseudoFace.eyeBar(PseudoFace.fromDetector(tilted), w, h)!!
        assertTrue(bar.angleDeg > 0f && bar.angleDeg < 35f)
    }

    // ------------------------------------------------------------ ostatní režimy

    @Test
    fun everyModeProducesShapesCoveringTheFaceCentre() {
        val lm = noEyes()
        val raw = PseudoFace.rawBox(lm, w, h)!!
        val cx = (raw.left + raw.right) / 2f
        val cy = (raw.top + raw.bottom) / 2f
        for (mode in AnonymizationMode.entries) {
            val list = shapes(lm, mode, AnonymizationTarget.FACE)
            if (mode == AnonymizationMode.NONE) {
                assertTrue(list.isEmpty())
                continue
            }
            assertTrue("režim $mode", list.isNotEmpty())
            val b = list.first().bounds
            assertTrue("režim $mode: střed hlavy musí být zakrytý", b.left <= cx && cx <= b.right && b.top <= cy && cy <= b.bottom)
        }
    }

    @Test
    fun ovalAndDiscAndMaskAreBuiltForPseudoFaces() {
        val lm = noEyes()
        assertTrue(shapes(lm, AnonymizationMode.OVAL_BLUR).single() is RegionShape.Oval)
        assertTrue(shapes(lm, AnonymizationMode.EMOJI).single() is RegionShape.Disc)
        val mask = shapes(lm, AnonymizationMode.MASK_IMAGE).single()
        assertTrue(mask is RegionShape.Bar)
    }

    @Test
    fun degenerateBoxGivesNoShapesInsteadOfCrash() {
        val flat = listOf(NormPoint(0.5f, 0.5f), NormPoint(0.5f, 0.5f), NormPoint(0.5f, 0.5f), NormPoint(0.5f, 0.5f))
        assertTrue(shapes(flat, AnonymizationMode.BLUR).isEmpty())
        assertNull(PseudoFace.rawBox(flat, w, h))
        assertNull(PseudoFace.eyeBar(flat, w, h))
        assertNotNull(PseudoFace.paddedBox(noEyes(), w, h))
        assertTrue(PseudoFace.eyeBoxes(flat, w, h).isEmpty())
    }
}
