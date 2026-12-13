package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brána proti falešným obličejům z doplňkového detektoru, strop oblasti a přiřazení podle velikosti (1.7.1). */
class FalsePositiveGuardTest {
    /** Snímek na výšku 1220×2712 (jako v hlášení chyby). */
    private val aspect = 1220f / 2712f

    private fun det(score: Float, cx: Float, cy: Float, wNorm: Float, aspectRatio: Float = 1f): DetectorFace {
        // Box čtvercový v pixelech: výška normalizovaná = šířka × aspect / poměr.
        val h = wNorm * aspect / aspectRatio
        return DetectorFace(FloatRect(cx - wNorm / 2, cy - h / 2, cx + wNorm / 2, cy + h / 2), score)
    }

    // ------------------------------------------------------------------ SecondaryFaceGate

    @Test
    fun weakScoreIsRejected() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        val weak = det(0.30f, 0.5f, 0.5f, 0.3f)
        repeat(4) { assertTrue(gate.filter(listOf(weak), aspect).isEmpty()) }
    }

    @Test
    fun boxCoveringWholeScreenWidthIsRejectedEvenWithMediumScore() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        val huge = det(0.69f, 0.5f, 0.3f, 0.92f)
        repeat(4) { assertTrue(gate.filter(listOf(huge), aspect).isEmpty()) }
    }

    @Test
    fun implausibleAspectRatioIsRejected() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        val wide = det(0.9f, 0.5f, 0.5f, 0.3f, aspectRatio = 3f)
        val tall = det(0.9f, 0.5f, 0.5f, 0.2f, aspectRatio = 0.3f)
        assertTrue(gate.filter(listOf(wide, tall), aspect).isEmpty())
    }

    @Test
    fun tooTinyBoxIsRejected() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        assertTrue(gate.filter(listOf(det(0.95f, 0.5f, 0.5f, 0.02f)), aspect).isEmpty())
    }

    @Test
    fun mediumScoreBoxNeedsToBeSeenTwiceInARow() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        val a = det(0.55f, 0.5f, 0.5f, 0.3f)
        assertTrue("první výskyt se nepropustí", gate.filter(listOf(a), aspect).isEmpty())
        val second = gate.filter(listOf(det(0.55f, 0.51f, 0.5f, 0.3f)), aspect)
        assertEquals(1, second.size)
    }

    @Test
    fun oneFrameFlickerNeverPasses() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        val passed = ArrayList<Int>()
        // Box skáče po obrazovce: nikdy se nepotvrdí.
        val positions = listOf(0.2f to 0.2f, 0.8f to 0.7f, 0.3f to 0.8f, 0.7f to 0.2f)
        for ((x, y) in positions) passed += gate.filter(listOf(det(0.6f, x, y, 0.25f)), aspect).size
        assertEquals(0, passed.sum())
    }

    @Test
    fun strongScoreFaceIsCoveredImmediately() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        assertEquals(1, gate.filter(listOf(det(0.9f, 0.5f, 0.5f, 0.35f)), aspect).size)
    }

    @Test
    fun sustainedConfirmedFaceKeepsPassing() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        gate.filter(listOf(det(0.5f, 0.5f, 0.5f, 0.3f)), aspect)
        repeat(5) { assertEquals(1, gate.filter(listOf(det(0.5f, 0.5f, 0.5f, 0.3f)), aspect).size) }
    }

    @Test
    fun resetForgetsHistory() {
        val gate = SecondaryFaceGate(minScore = 0.45f)
        gate.filter(listOf(det(0.5f, 0.5f, 0.5f, 0.3f)), aspect)
        gate.reset()
        assertTrue(gate.filter(listOf(det(0.5f, 0.5f, 0.5f, 0.3f)), aspect).isEmpty())
    }

    @Test
    fun sensitivityLevelsHaveStricterNormalThanHigh() {
        assertTrue(DetectionSensitivity.NORMAL.secondaryMinScore > DetectionSensitivity.HIGH.secondaryMinScore)
        assertTrue(DetectionSensitivity.HIGH.secondaryMinScore > DetectionSensitivity.HIGH.detectorThreshold)
    }

    /**
     * Regrese z hlášení: BlazeFace s prahem 0,2 na nahrávce místnosti bez obličejů
     * (`blazeface_room_false_positives.csv`, 62 snímků po 0,1 s, 83 falešných boxů; dvě z nich až přes celou šířku).
     * 1.7.0 je propustila všechny; brána musí zahodit drtivou většinu a žádný obří box.
     */
    @Test
    fun gateRemovesFalseBoxesFromRoomRecording() {
        val byFrame = loadFixture()
        assertTrue("fixture má mít desítky boxů", byFrame.values.sumOf { it.size } >= 60)
        for (sens in listOf(DetectionSensitivity.HIGH, DetectionSensitivity.NORMAL)) {
            val gate = SecondaryFaceGate(sens.secondaryMinScore)
            var passed = 0
            var hugePassed = 0
            for (frame in 0..61) {
                val out = gate.filter(byFrame[frame].orEmpty(), aspect)
                passed += out.size
                hugePassed += out.count { it.rect.width > 0.6f }
            }
            assertEquals("obří box nesmí projít (${sens.name})", 0, hugePassed)
            // Zbytek (do ~10 %) jsou stabilní boxy s dobrým skóre ve střední velikosti; víc se jich bez ztráty
            // skutečných profilů odfiltrovat nedá (viz CHANGELOG 1.7.1).
            assertTrue("propuštěno ${passed} z ${byFrame.values.sumOf { it.size }} (${sens.name})", passed <= 8)
        }
    }

    private fun loadFixture(): Map<Int, List<DetectorFace>> {
        val stream = javaClass.classLoader!!.getResourceAsStream("blazeface_room_false_positives.csv")!!
        val map = HashMap<Int, MutableList<DetectorFace>>()
        stream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val p = line.split(',')
                map.getOrPut(p[0].toInt()) { ArrayList() } +=
                    DetectorFace(FloatRect(p[2].toFloat(), p[3].toFloat(), p[4].toFloat(), p[5].toFloat()), p[1].toFloat())
            }
        }
        return map
    }

    // ------------------------------------------------------------------ RegionLimits

    @Test
    fun normalRegionIsNotClamped() {
        val face = FloatRect(400f, 800f, 600f, 1000f)
        val mask = FloatRect(330f, 730f, 670f, 1070f) // 1,7× box
        assertEquals(1f, RegionLimits.factor(mask, face, 1220f, 2712f), 0f)
    }

    @Test
    fun runawayRegionIsScaledDownToFaceMultiple() {
        val face = FloatRect(500f, 800f, 600f, 900f) // 100 px
        val giant = FloatRect(0f, 400f, 1220f, 1600f)
        val f = RegionLimits.factor(giant, face, 1220f, 2712f)
        assertTrue(f < 1f)
        val clamped = RegionLimits.clamp(RegionShape.Box(giant), face, 1220f, 2712f).bounds
        assertTrue(clamped.width <= 100f * RegionLimits.MAX_SCALE + 0.01f)
        assertTrue(clamped.height <= 100f * RegionLimits.MAX_SCALE + 0.01f)
    }

    @Test
    fun clampNeverExceedsFrameEvenForHugeFace() {
        val face = FloatRect(0f, 0f, 1200f, 1200f)
        val shape = FloatRect(-600f, -600f, 1800f, 1800f)
        val clamped = RegionLimits.clamp(RegionShape.Box(shape), face, 1220f, 2712f).bounds
        assertTrue(clamped.width <= 1220f * RegionLimits.MAX_FRAME_FACTOR + 0.01f)
    }

    @Test
    fun clampKeepsCenter() {
        val face = FloatRect(500f, 800f, 600f, 900f)
        val giant = RegionShape.Box(FloatRect(100f, 400f, 1000f, 1300f))
        val c = RegionLimits.clamp(giant, face, 1220f, 2712f).bounds
        assertEquals(550f, (c.left + c.right) / 2f, 0.01f)
        assertEquals(850f, (c.top + c.bottom) / 2f, 0.01f)
    }

    @Test
    fun pseudoFaceMaskStaysWithinLimitsWithoutClamping() {
        // Maska přes pseudo-tvář s běžným boxem nesmí narazit na strop (tvář zůstane zakrytá celá).
        val w = 1220
        val h = 2712
        val box = listOf(
            NormPoint(0.40f, 0.40f), NormPoint(0.60f, 0.40f), NormPoint(0.60f, 0.40f + 0.2f * w / h),
            NormPoint(0.40f, 0.40f + 0.2f * w / h),
        )
        val shape = PseudoFace.shapesFor(box, w, h, AnonymizationMode.MASK_IMAGE, AnonymizationTarget.FACE).single()
        val face = PseudoFace.rawBox(box, w, h)!!
        assertEquals(1f, RegionLimits.factor(shape.bounds, face, w.toFloat(), h.toFloat()), 0f)
    }

    // ------------------------------------------------------------------ FaceTracker: velikostní brána

    private fun quad(cx: Float, cy: Float, half: Float): List<NormPoint> = listOf(
        NormPoint(cx - half, cy - half), NormPoint(cx + half, cy - half),
        NormPoint(cx + half, cy + half), NormPoint(cx - half, cy + half),
    )

    @Test
    fun hugeBoxDoesNotAbsorbSmallFaceTrack() {
        val t = FaceTracker(smoothing = false)
        val small = t.update(0, listOf(quad(0.5f, 0.5f, 0.05f))).faces.single().id
        // Obří falešný box okolo (IoU malé, střed shodný) – dřív přetáhl stopu malé tváře.
        val result = t.update(40, listOf(quad(0.5f, 0.5f, 0.45f)))
        val ids = result.faces.map { it.id }
        assertNotEquals(small, result.faces.first { !it.held }.id)
        assertTrue("malá stopa se drží dál", ids.contains(small))
    }

    @Test
    fun normalGrowthStillMatches() {
        val t = FaceTracker(smoothing = false)
        val id = t.update(0, listOf(quad(0.5f, 0.5f, 0.10f))).faces.single().id
        assertEquals(id, t.update(33, listOf(quad(0.5f, 0.5f, 0.14f))).faces.single().id)
    }

    // ------------------------------------------------------------------ postavy nikdy nepoužijí masku obličeje

    @Test
    fun personRegionsNeverUseFaceStyleModes() {
        val faceStyle = setOf(
            AnonymizationMode.MASK_IMAGE, AnonymizationMode.EMOJI, AnonymizationMode.EYE_BAR, AnonymizationMode.OVAL_BLUR,
        )
        for (mode in AnonymizationMode.entries) {
            assertFalse("$mode → ${PersonRegions.renderMode(mode)}", PersonRegions.renderMode(mode) in faceStyle)
        }
    }
}
