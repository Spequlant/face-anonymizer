package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Kontrola před uložením“ (1.8): geometrie pohledů a sloučení nálezů s živou detekcí. */
class VerificationMergeTest {
    /** Snímek na výšku 720×1280. */
    private val aspect = 720f / 1280f

    /** Čtvercový (v pixelech) box se středem cx, cy a šířkou w (normalizovaně). */
    private fun box(cx: Float, cy: Float, w: Float): FloatRect {
        val h = w * aspect
        return FloatRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    private fun det(rect: FloatRect, score: Float, view: Int) = ViewCandidate(rect, score, view)

    private fun lm(rect: FloatRect, view: Int = ViewGeometry.VIEW_FULL): ViewCandidate {
        // Pár bodů po obvodu stačí (landmarky se v testu jen předávají dál).
        val pts = listOf(
            NormPoint(rect.left, rect.top), NormPoint(rect.right, rect.top),
            NormPoint(rect.right, rect.bottom), NormPoint(rect.left, rect.bottom),
            NormPoint((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2),
        )
        return ViewCandidate(rect, 1f, view, pts)
    }

    private fun merge(c: List<ViewCandidate>, live: List<FloatRect> = emptyList(), excluded: List<FloatRect> = emptyList()) =
        VerificationMerge.merge(c, live, excluded, aspect, DetectionSensitivity.HIGH.secondaryMinScore)

    private fun assertRect(e: FloatRect, a: FloatRect) {
        assertEquals(e.left, a.left, 1e-6f)
        assertEquals(e.top, a.top, 1e-6f)
        assertEquals(e.right, a.right, 1e-6f)
        assertEquals(e.bottom, a.bottom, 1e-6f)
    }

    // ------------------------------------------------------------------ geometrie

    @Test
    fun tilesCoverWholeFrameWithOverlap() {
        val tiles = ViewGeometry.tiles()
        assertEquals(4, tiles.size)
        assertEquals(0f, tiles.minOf { it.left }, 1e-6f)
        assertEquals(1f, tiles.maxOf { it.right }, 1e-6f)
        assertEquals(1f, tiles.maxOf { it.bottom }, 1e-6f)
        // Překryv mezi levou a pravou dlaždicí.
        assertTrue(tiles[0].right > tiles[1].left)
    }

    @Test
    fun tileAndFlipMappingReturnToFullFrame() {
        val tile = FloatRect(0.4f, 0.4f, 1f, 1f)
        assertRect(FloatRect(0.7f, 0.7f, 1f, 1f), ViewGeometry.fromTile(FloatRect(0.5f, 0.5f, 1f, 1f), tile))
        assertRect(FloatRect(0.7f, 0.2f, 0.9f, 0.4f), ViewGeometry.fromFlipped(FloatRect(0.1f, 0.2f, 0.3f, 0.4f)))
        val p = ViewGeometry.pointFromFlipped(NormPoint(0.25f, 0.5f))
        assertEquals(0.75f, p.x, 1e-6f)
        val q = ViewGeometry.pointFromTile(NormPoint(0.5f, 0.5f), tile)
        assertEquals(0.7f, q.x, 1e-6f)
        assertEquals(0.7f, q.y, 1e-6f)
    }

    @Test
    fun boxCutByInnerTileEdgeIsDetected() {
        val tile = FloatRect(0.4f, 0f, 1f, 0.6f)
        assertTrue(ViewGeometry.touchesInnerEdge(FloatRect(0.4f, 0.2f, 0.5f, 0.3f), tile))
        assertTrue(ViewGeometry.touchesInnerEdge(FloatRect(0.6f, 0.5f, 0.7f, 0.6f), tile))
        // Vnější okraj snímku vnitřní není.
        assertFalse(ViewGeometry.touchesInnerEdge(FloatRect(0.9f, 0f, 1f, 0.1f), tile))
    }

    // ------------------------------------------------------------------ sloučení

    @Test
    fun landmarkerFaceMissedLiveIsAdded() {
        val r = merge(listOf(lm(box(0.3f, 0.3f, 0.2f))))
        assertEquals(1, r.newFaces.size)
        assertEquals(5, r.newFaces.single().size) // landmarky, ne pseudo-tvář
    }

    @Test
    fun faceAlreadyCoveredLiveIsNotAddedTwice() {
        val face = box(0.3f, 0.3f, 0.2f)
        val r = merge(listOf(lm(face), det(face, 0.9f, ViewGeometry.VIEW_FULL)), live = listOf(face))
        assertTrue(r.newFaces.isEmpty())
    }

    @Test
    fun singleViewMediumScoreDetectorBoxIsRejected() {
        val r = merge(listOf(det(box(0.5f, 0.5f, 0.2f), 0.55f, ViewGeometry.VIEW_FULL)))
        assertTrue(r.newFaces.isEmpty())
    }

    @Test
    fun detectorBoxSeenInTwoViewsIsAddedAsPseudoFace() {
        val r = merge(
            listOf(
                det(box(0.5f, 0.5f, 0.2f), 0.55f, ViewGeometry.VIEW_FULL),
                det(box(0.51f, 0.5f, 0.2f), 0.5f, ViewGeometry.VIEW_FLIPPED),
            ),
        )
        assertEquals(1, r.newFaces.size)
        assertTrue(PseudoFace.isPseudo(r.newFaces.single()))
    }

    @Test
    fun strongSingleViewDetectorBoxIsAdded() {
        val r = merge(listOf(det(box(0.2f, 0.8f, 0.08f), 0.9f, ViewGeometry.FIRST_TILE_VIEW + 2)))
        assertEquals(1, r.newFaces.size)
    }

    @Test
    fun twoBoxesFromSameViewDoNotConfirmEachOther() {
        val r = merge(
            listOf(
                det(box(0.5f, 0.5f, 0.2f), 0.55f, ViewGeometry.VIEW_FULL),
                det(box(0.5f, 0.5f, 0.21f), 0.5f, ViewGeometry.VIEW_FULL),
            ),
        )
        assertTrue(r.newFaces.isEmpty())
    }

    @Test
    fun hugeOrWeakDetectorBoxesAreRejectedEvenInManyViews() {
        // Gating z 1.7.1 platí i při kontrole: obří box přes celou šířku se nepřidá, ani když ho vidí 3 pohledy.
        val huge = box(0.5f, 0.4f, 0.95f)
        val weak = box(0.3f, 0.7f, 0.2f)
        val r = merge(
            listOf(
                det(huge, 0.7f, 0), det(huge, 0.7f, 1), det(huge, 0.7f, 2),
                det(weak, 0.25f, 0), det(weak, 0.25f, 1),
            ),
        )
        assertTrue(r.newFaces.isEmpty())
    }

    @Test
    fun excludedFaceIsNeverCovered() {
        val me = box(0.5f, 0.4f, 0.3f)
        // Kontrola najde vyřazenou tvář (landmarker i detektor) – nesmí ji zakrýt.
        val r = merge(listOf(lm(me), det(me, 0.95f, 0)), excluded = listOf(me))
        assertTrue(r.newFaces.isEmpty())
        // Jiná tvář vedle se ale přidá.
        val other = box(0.15f, 0.8f, 0.15f)
        val r2 = merge(listOf(lm(me), lm(other)), excluded = listOf(me))
        assertEquals(1, r2.newFaces.size)
    }

    @Test
    fun landmarkerAndDetectorOfSameFaceGiveOneFace() {
        val face = box(0.6f, 0.3f, 0.2f)
        val r = merge(listOf(lm(face), det(face, 0.9f, 0), det(face, 0.8f, 1), lm(face, ViewGeometry.VIEW_FLIPPED)))
        assertEquals(1, r.newFaces.size)
    }

    @Test
    fun combineViewsMergesAndBoostsMultiViewBoxes() {
        val face = box(0.5f, 0.5f, 0.2f)
        val combined = VerificationMerge.combineViews(
            listOf(det(face, 0.5f, 0), det(face, 0.45f, 1), det(box(0.1f, 0.1f, 0.1f), 0.4f, 0)),
        )
        assertEquals(2, combined.size)
        val merged = combined.maxBy { it.score }
        assertEquals(0.5f + VerificationMerge.MULTI_VIEW_BOOST, merged.score, 1e-5f)
        assertEquals(0.4f, combined.minOf { it.score }, 1e-6f)
    }

    @Test
    fun combineViewsNeverLowersScoreOrExceedsStrong() {
        val face = box(0.5f, 0.5f, 0.2f)
        val combined = VerificationMerge.combineViews(listOf(det(face, 0.95f, 0), det(face, 0.9f, 1)))
        assertEquals(0.95f, combined.single().score, 1e-6f)
        val near = VerificationMerge.combineViews(listOf(det(face, 0.78f, 0), det(face, 0.7f, 1)))
        assertEquals(SecondaryFaceGate.STRONG_SCORE, near.single().score, 1e-6f)
    }
}
