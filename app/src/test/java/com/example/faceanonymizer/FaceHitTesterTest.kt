package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FaceHitTesterTest {
    // Vzpřímený snímek 720×1280, view 1080×2000 → FILL_CENTER: scale 1,5625, offsetX −22,5, offsetY 0.
    private val iw = 720
    private val ih = 1280
    private val vw = 1080
    private val vh = 2000

    private fun toView(x: Float, y: Float) = FillCenterMapper.mapPoint(x, y, iw, ih, vw, vh)

    @Test
    fun inverseMappingIsInverseOfMapping() {
        val (vx, vy) = toView(123f, 456f)
        val (ix, iy) = FillCenterMapper.inversePoint(vx, vy, iw, ih, vw, vh)
        assertEquals(123f, ix, 1e-3f)
        assertEquals(456f, iy, 1e-3f)
    }

    @Test
    fun tapInsideFaceReturnsItsId() {
        val faces = listOf(FaceBox(7, FloatRect(100f, 300f, 300f, 550f), excluded = false))
        val (vx, vy) = toView(200f, 420f)
        assertEquals(7, FaceHitTester.hit(vx, vy, faces, iw, ih, vw, vh))
    }

    @Test
    fun tapOutsideReturnsNull() {
        val faces = listOf(FaceBox(7, FloatRect(100f, 300f, 300f, 550f), excluded = false))
        assertNull(FaceHitTester.hit(900f, 1800f, faces, iw, ih, vw, vh))
        assertNull(FaceHitTester.hit(10f, 10f, faces, iw, ih, vw, vh))
    }

    @Test
    fun cropOffsetOfFillCenterIsAccountedFor() {
        // Tvář těsně u levého okraje snímku leží ve view za jeho okrajem (offsetX < 0).
        val faces = listOf(FaceBox(1, FloatRect(0f, 400f, 10f, 500f), excluded = false))
        // Bez zohlednění offsetu by view x=5 zasáhlo, správně je tam obraz z x≈17,6.
        assertNull(FaceHitTester.hit(5f, 700f, faces, iw, ih, vw, vh))
        val (vx, vy) = toView(5f, 450f)
        assertEquals(1, FaceHitTester.hit(vx, vy, faces, iw, ih, vw, vh))
    }

    @Test
    fun slopToleratesImpreciseTapNearFace() {
        val faces = listOf(FaceBox(3, FloatRect(100f, 300f, 300f, 550f), excluded = false))
        val (vx, vy) = toView(310f, 420f) // 10 px snímku vpravo od tváře ≈ 15,6 px ve view
        assertNull(FaceHitTester.hit(vx, vy, faces, iw, ih, vw, vh, slopViewPx = 0f))
        assertEquals(3, FaceHitTester.hit(vx, vy, faces, iw, ih, vw, vh, slopViewPx = 40f))
        val (fx, fy) = toView(500f, 420f)
        assertNull(FaceHitTester.hit(fx, fy, faces, iw, ih, vw, vh, slopViewPx = 40f))
    }

    @Test
    fun overlappingFacesPreferSmallerThenNearestCenter() {
        val big = FaceBox(1, FloatRect(100f, 100f, 500f, 600f), excluded = false)
        val small = FaceBox(2, FloatRect(200f, 200f, 300f, 300f), excluded = false)
        val (vx, vy) = toView(250f, 250f)
        assertEquals(2, FaceHitTester.hit(vx, vy, listOf(big, small), iw, ih, vw, vh))
        val (ox, oy) = toView(450f, 550f)
        assertEquals(1, FaceHitTester.hit(ox, oy, listOf(big, small), iw, ih, vw, vh))
    }

    @Test
    fun nearestCenterWinsWhenOnlySlopMatches() {
        val a = FaceBox(1, FloatRect(100f, 300f, 200f, 400f), excluded = false)
        val b = FaceBox(2, FloatRect(220f, 300f, 320f, 400f), excluded = false)
        val (vx, vy) = toView(212f, 350f) // mezi tvářemi, blíž k b
        assertEquals(2, FaceHitTester.hit(vx, vy, listOf(a, b), iw, ih, vw, vh, slopViewPx = 60f))
    }

    @Test
    fun mirroredFrontCameraFrameIsHitWhereThePreviewShowsTheFace() {
        // Na snímku ze senzoru je tvář vlevo (x 72–216 z 720). Přední kamera se zrcadlí už při
        // přípravě snímku (FrameOrientation), takže ve vzpřímeném snímku i v náhledu je vpravo.
        val m = FrameOrientation.matrix(iw, ih, rotationDegrees = 0, mirror = true)
        val (x1, y1) = FrameOrientation.map(m, 72f, 300f)
        val (x2, y2) = FrameOrientation.map(m, 216f, 550f)
        val rect = FloatRect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
        assertEquals(504f, rect.left, 1e-3f)
        assertEquals(648f, rect.right, 1e-3f)
        val faces = listOf(FaceBox(4, rect, excluded = false))
        // Střed zrcadlené tváře ve view (vpravo).
        val (vx, vy) = toView((rect.left + rect.right) / 2f, (rect.top + rect.bottom) / 2f)
        assertEquals(4, FaceHitTester.hit(vx, vy, faces, iw, ih, vw, vh))
        // Na nezrcadlené straně (kde tvář byla na senzoru) nic není.
        val (ox, oy) = toView(144f, 425f)
        assertNull(FaceHitTester.hit(ox, oy, faces, iw, ih, vw, vh))
    }

    @Test
    fun emptyOrInvalidInputsReturnNull() {
        assertNull(FaceHitTester.hit(10f, 10f, emptyList(), iw, ih, vw, vh))
        val faces = listOf(FaceBox(1, FloatRect(0f, 0f, 10f, 10f), excluded = false))
        assertNull(FaceHitTester.hit(5f, 5f, faces, 0, 0, vw, vh))
        assertNull(FaceHitTester.hit(5f, 5f, faces, iw, ih, 0, 0))
    }
}
