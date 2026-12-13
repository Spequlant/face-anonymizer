package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineConfigTest {
    @Test
    fun rotationIsNormalized() {
        assertEquals(0, OfflineConfig.normalizeRotation(0))
        assertEquals(90, OfflineConfig.normalizeRotation(90))
        assertEquals(270, OfflineConfig.normalizeRotation(-90))
        assertEquals(0, OfflineConfig.normalizeRotation(360))
        assertEquals(90, OfflineConfig.normalizeRotation(450))
        assertEquals(90, OfflineConfig.normalizeRotation(88))
    }

    @Test
    fun uprightSizeSwapsForQuarterTurns() {
        assertEquals(1920 to 1080, OfflineConfig.uprightSize(1920, 1080, 0))
        assertEquals(1080 to 1920, OfflineConfig.uprightSize(1920, 1080, 90))
        assertEquals(1920 to 1080, OfflineConfig.uprightSize(1920, 1080, 180))
        assertEquals(1080 to 1920, OfflineConfig.uprightSize(1920, 1080, 270))
    }

    @Test
    fun fullHdKeepsSizeAndPortraitToo() {
        assertEquals(1920 to 1080, OfflineConfig.outputSize(1920, 1080))
        assertEquals(1080 to 1920, OfflineConfig.outputSize(1080, 1920))
        assertEquals(1280 to 720, OfflineConfig.outputSize(1280, 720))
    }

    @Test
    fun fourKIsCappedTo1080p() {
        assertEquals(1920 to 1080, OfflineConfig.outputSize(3840, 2160))
        assertEquals(1080 to 1920, OfflineConfig.outputSize(2160, 3840))
    }

    @Test
    fun smallVideoIsNeverUpscaledAndSizesAreEven() {
        assertEquals(640 to 360, OfflineConfig.outputSize(640, 360))
        val (w, h) = OfflineConfig.outputSize(641, 361)
        assertTrue(w % 2 == 0 && h % 2 == 0)
        assertEquals(640 to 360, w to h)
    }

    @Test
    fun oddSizesFromScalingAreMadeEven() {
        val (w, h) = OfflineConfig.outputSize(4000, 3001)
        assertTrue(w % 2 == 0 && h % 2 == 0)
        assertTrue(w <= 1920 && h <= 1080 || (w <= 1080 && h <= 1920))
    }

    @Test
    fun squareVideoLimitedByShortSide() {
        assertEquals(1080 to 1080, OfflineConfig.outputSize(3000, 3000))
    }

    @Test
    fun align16RoundsToNearestMultiple() {
        assertEquals(1088, OfflineConfig.align16(1080))
        assertEquals(1920, OfflineConfig.align16(1920))
        assertEquals(16, OfflineConfig.align16(2))
    }

    @Test
    fun frameRateFollowsSourceWithFallback() {
        assertEquals(30, OfflineConfig.frameRate(null))
        assertEquals(30, OfflineConfig.frameRate(0f))
        assertEquals(30, OfflineConfig.frameRate(Float.NaN))
        assertEquals(24, OfflineConfig.frameRate(23.976f))
        assertEquals(60, OfflineConfig.frameRate(60f))
        assertEquals(120, OfflineConfig.frameRate(240f))
    }

    @Test
    fun bitrateIsBoundedAndNotBelowSource() {
        assertEquals(OfflineConfig.MIN_BITRATE, OfflineConfig.bitrate(320, 240, 15, null))
        val hd = OfflineConfig.bitrate(1920, 1080, 30, null)
        assertTrue(hd in 5_000_000..25_000_000)
        assertEquals(20_000_000, OfflineConfig.bitrate(1280, 720, 30, 20_000_000))
        assertEquals(OfflineConfig.MAX_BITRATE, OfflineConfig.bitrate(1920, 1080, 60, 100_000_000))
    }

    /** Obraz 4×2 s unikátními hodnotami: ověřuje směr otáčení proti definici KEY_ROTATION. */
    @Test
    fun sourceMappingMatchesClockwiseRotation() {
        val cw = 4
        val ch = 2
        // Zdroj (x,y) → hodnota y*10+x
        fun upright(rotation: Int): List<List<Int>> {
            val (uw, uh) = OfflineConfig.uprightSize(cw, ch, rotation)
            return (0 until uh).map { pv ->
                (0 until uw).map { pu ->
                    val sx = OfflineConfig.sourceX(pu, pv, cw, ch, rotation)
                    val sy = OfflineConfig.sourceY(pu, pv, cw, ch, rotation)
                    sy * 10 + sx
                }
            }
        }
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(10, 11, 12, 13)), upright(0))
        // 90° po směru hodin: levý sloupec zdroje (shora dolů) je v cíli horní řádek zprava doleva.
        assertEquals(
            listOf(listOf(10, 0), listOf(11, 1), listOf(12, 2), listOf(13, 3)),
            upright(90),
        )
        assertEquals(listOf(listOf(13, 12, 11, 10), listOf(3, 2, 1, 0)), upright(180))
        assertEquals(
            listOf(listOf(3, 13), listOf(2, 12), listOf(1, 11), listOf(0, 10)),
            upright(270),
        )
    }

    @Test
    fun hdrAndTenBitDetection() {
        assertTrue(OfflineConfig.isHdrTransfer(OfflineConfig.TRANSFER_ST2084))
        assertTrue(OfflineConfig.isHdrTransfer(OfflineConfig.TRANSFER_HLG))
        assertFalse(OfflineConfig.isHdrTransfer(3))
        assertFalse(OfflineConfig.isHdrTransfer(null))
        assertTrue(OfflineConfig.isTenBitProfile("video/hevc", OfflineConfig.HEVC_MAIN10))
        assertTrue(OfflineConfig.isTenBitProfile("video/hevc", OfflineConfig.HEVC_MAIN10_HDR10))
        assertFalse(OfflineConfig.isTenBitProfile("video/hevc", 1))
        assertFalse(OfflineConfig.isTenBitProfile("video/avc", 8))
        assertFalse(OfflineConfig.isTenBitProfile(null, 2))
        assertTrue(OfflineConfig.isTenBitProfile("video/av01", OfflineConfig.AV1_MAIN10))
    }

    @Test
    fun outputNameIsSafeAndHasAnonSuffix() {
        assertEquals("dovolena_anon.mp4", OfflineConfig.outputName("dovolena.mp4", "x"))
        assertEquals("VID_2026_anon.mp4", OfflineConfig.outputName("VID_2026.mov", "x"))
        assertEquals("a_b_c_anon.mp4", OfflineConfig.outputName("a b/c.mp4", "x"))
        assertEquals("video_20261202_anon.mp4", OfflineConfig.outputName(null, "20261202"))
        assertEquals("video_1_anon.mp4", OfflineConfig.outputName("...", "1"))
        assertTrue(OfflineConfig.outputName("x".repeat(200) + ".mp4", "s").length <= 70)
    }
}
