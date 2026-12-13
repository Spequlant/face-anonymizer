package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvSyncTest {

    private val nowMono = 10_000_000_000L

    @Test
    fun monotonicFrameTimestampIsKept() {
        val ts = nowMono - 40_000_000L
        assertEquals(9_960_000L, ClockMapper.toMonotonicUs(ts, nowMono, nowMono + 5_000_000_000L))
    }

    @Test
    fun realtimeFrameTimestampIsConvertedToMonotonic() {
        // Boottime je o 5 s před monotonic (zařízení spalo).
        val nowReal = nowMono + 5_000_000_000L
        val ts = nowReal - 30_000_000L
        assertEquals(9_970_000L, ClockMapper.toMonotonicUs(ts, nowMono, nowReal))
    }

    @Test
    fun implausibleTimestampFallsBackToArrivalTime() {
        assertEquals(10_000_000L, ClockMapper.toMonotonicUs(1L, nowMono, nowMono))
        assertEquals(10_000_000L, ClockMapper.toMonotonicUs(0L, nowMono, nowMono + 1_000_000_000L))
    }

    @Test
    fun frameFromSlightFutureIsClampedToNow() {
        assertEquals(10_000_000L, ClockMapper.toMonotonicUs(nowMono + 3_000_000L, nowMono, nowMono + 90_000_000_000L))
    }

    @Test
    fun audioStartFromTimestampPair() {
        // Po 44 100 vzorcích (1 s) bylo nanoTime 2 s → vzorek 0 vznikl v čase 1 s.
        assertEquals(1_000_000L, AudioSync.t0FromTimestamp(2_000_000_000L, 44_100L, 44_100))
        assertEquals(2_000_000L, AudioSync.sampleTimeUs(1_000_000L, 44_100L, 44_100))
        assertEquals(4_000_000L, AudioSync.t0FromArrival(5_000_000L, 44_100L, 44_100))
    }

    @Test
    fun audioBeforeVideoStartIsDropped() {
        val t0 = 1_000_000L
        val origin = 1_500_000L
        assertEquals(22_050L, AudioSync.samplesToDrop(0, t0, origin, 44_100))
        assertEquals(2_050L, AudioSync.samplesToDrop(20_000, t0, origin, 44_100))
        assertEquals(0L, AudioSync.samplesToDrop(30_000, t0, origin, 44_100))
        // Zvuk začal po videu: nic se nezahazuje a PTS je kladné.
        assertEquals(0L, AudioSync.samplesToDrop(0, 2_000_000L, origin, 44_100))
        assertEquals(500_000L, AudioSync.relativePtsUs(2_000_000L, 0, origin, 44_100))
    }

    @Test
    fun firstKeptSampleHasPtsZeroWhenAudioStartsEarly() {
        val t0 = 1_000_000L
        val origin = 1_500_000L
        val drop = AudioSync.samplesToDrop(0, t0, origin, 44_100)
        val pts = AudioSync.relativePtsUs(t0, drop, origin, 44_100)
        assertTrue("pts=$pts", pts in 0..23)
    }

    @Test
    fun videoAndAudioShareTheSameOrigin() {
        // Snímek pořízený v čase C je v ose na (C − origin), vzorek zvuku ve stejném čase na stejném PTS.
        val origin = 5_000_000L
        val timeline = CfrTimeline(30).also { it.start(origin) }
        val t0 = 4_900_000L
        val k = 30L
        val videoPts = timeline.ptsUs(k)
        val index = (timeline.contentTimeUs(k) - t0) * 44_100L / 1_000_000L
        val audioPts = AudioSync.relativePtsUs(t0, index, origin, 44_100)
        assertTrue("v=$videoPts a=$audioPts", kotlin.math.abs(videoPts - audioPts) < 25)
    }

    // ---- kodér a kvalita

    @Test
    fun alignsToSixteen() {
        assertEquals(1088, EncoderPlanner.align16(1080))
        assertEquals(720, EncoderPlanner.align16(720))
        assertEquals(1280, EncoderPlanner.align16(1281))
        assertEquals(16, EncoderPlanner.align16(3))
    }

    @Test
    fun keepsFrameSizeWhenSupported() {
        val size = EncoderPlanner.chooseSize(1920, 1080) { _, _ -> true }
        assertNotNull(size)
        assertEquals(1920, size!!.width)
        assertEquals(1088, size.height)
        assertEquals(false, size.scaledDown)
    }

    @Test
    fun scalesDownWhenEncoderCannotDo1080p() {
        val size = EncoderPlanner.chooseSize(1920, 1080) { w, h -> w <= 1280 && h <= 720 }
        assertNotNull(size)
        assertEquals(1280, size!!.width)
        assertEquals(720, size.height)
        assertEquals(true, size.scaledDown)
    }

    @Test
    fun noSupportedSizeGivesNull() {
        assertNull(EncoderPlanner.chooseSize(1280, 720) { _, _ -> false })
        assertNull(EncoderPlanner.chooseSize(0, 720) { _, _ -> true })
    }

    @Test
    fun downgradeNoteOnlyWhenBelowRequestedQuality() {
        assertNotNull(EncoderPlanner.downgradeNote(RecordingQuality.FHD1080, 1280, 720))
        assertNull(EncoderPlanner.downgradeNote(RecordingQuality.FHD1080, 1920, 1088))
        assertNull(EncoderPlanner.downgradeNote(RecordingQuality.HD720, 1280, 720))
        assertNull(EncoderPlanner.downgradeNote(RecordingQuality.HD720, 1920, 1088))
    }

    private fun candidate(
        name: String,
        hw: Boolean,
        surface: Boolean = true,
        size: Boolean = true,
        rate: Boolean = true,
    ) = EncoderPlanner.CodecCandidate(name, hw, surface, size, rate, 100_000, 40_000_000)

    @Test
    fun hardwareEncodersAreRankedFirstAndUnusableOnesDropped() {
        val ranked = EncoderPlanner.rankCodecs(
            listOf(
                candidate("sw1", hw = false),
                candidate("hw-nosurface", hw = true, surface = false),
                candidate("hw-nosize", hw = true, size = false),
                candidate("hw-norate", hw = true, rate = false),
                candidate("hw1", hw = true),
                candidate("hw2", hw = true),
            ),
        )
        assertEquals(listOf("hw1", "hw2", "sw1"), ranked.map { it.name })
    }

    @Test
    fun bitratePresetsScaleWithResolution() {
        assertEquals(4_147_200, RecordingConfig.bitrate(1280, 720, BitratePreset.MEDIUM))
        assertEquals(2_211_840, RecordingConfig.bitrate(1280, 720, BitratePreset.LOW))
        assertEquals(15_667_200, RecordingConfig.bitrate(1920, 1088, BitratePreset.HIGH))
        assertTrue(
            RecordingConfig.bitrate(1920, 1088, BitratePreset.MEDIUM) >
                RecordingConfig.bitrate(1280, 720, BitratePreset.HIGH) - 1_000_000,
        )
    }

    @Test
    fun bitrateIsClamped() {
        assertEquals(RecordingConfig.MAX_BITRATE, RecordingConfig.bitrate(3840, 2160, BitratePreset.HIGH))
        assertEquals(RecordingConfig.MIN_BITRATE, RecordingConfig.bitrate(320, 240, BitratePreset.LOW))
        assertEquals(8_000_000, RecordingConfig.clampBitrate(12_000_000, 100_000, 8_000_000))
        assertEquals(1_000_000, RecordingConfig.clampBitrate(500_000, 1_000_000, 8_000_000))
        assertEquals(12_000_000, RecordingConfig.clampBitrate(12_000_000, 5, 1))
    }
}
