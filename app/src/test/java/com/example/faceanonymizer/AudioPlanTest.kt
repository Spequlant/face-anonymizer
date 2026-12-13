package com.example.faceanonymizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class AudioPlanTest {
    @Test
    fun aacAndAmrArePassedThrough() {
        assertEquals(AudioRoute.PASSTHROUGH, AudioPlan.decide("audio/mp4a-latm", 24, hasDecoder = true))
        assertEquals(AudioRoute.PASSTHROUGH, AudioPlan.decide("audio/3gpp", 24, hasDecoder = false))
        assertEquals(AudioRoute.PASSTHROUGH, AudioPlan.decide("audio/amr-wb", 30, hasDecoder = true))
    }

    @Test
    fun opusPassesThroughOnlyFromAndroid10() {
        assertEquals(AudioRoute.PASSTHROUGH, AudioPlan.decide("audio/opus", 29, hasDecoder = true))
        assertEquals(AudioRoute.TRANSCODE, AudioPlan.decide("audio/opus", 28, hasDecoder = true))
    }

    @Test
    fun otherFormatsAreTranscodedWhenDecodable() {
        for (mime in listOf("audio/mpeg", "audio/vorbis", "audio/flac", "audio/raw", "audio/ac3", "audio/eac3")) {
            assertEquals(mime, AudioRoute.TRANSCODE, AudioPlan.decide(mime, 34, hasDecoder = true))
            assertEquals(mime, AudioRoute.NONE, AudioPlan.decide(mime, 34, hasDecoder = false))
        }
    }

    @Test
    fun muxerRejectionFallsBackToTranscode() {
        assertEquals(AudioRoute.TRANSCODE, AudioPlan.decide("audio/mp4a-latm", 34, hasDecoder = true, muxerRejected = true))
        assertEquals(AudioRoute.NONE, AudioPlan.decide("audio/mp4a-latm", 34, hasDecoder = false, muxerRejected = true))
    }

    @Test
    fun missingOrNonAudioMimeMeansNoAudio() {
        assertEquals(AudioRoute.NONE, AudioPlan.decide(null, 34, true))
        assertEquals(AudioRoute.NONE, AudioPlan.decide("", 34, true))
        assertEquals(AudioRoute.NONE, AudioPlan.decide("video/avc", 34, true))
    }

    @Test
    fun encoderRateKeepsAacRatesAndMapsOthers() {
        assertEquals(44_100, AudioPlan.encoderRate(44_100))
        assertEquals(48_000, AudioPlan.encoderRate(48_000))
        assertEquals(16_000, AudioPlan.encoderRate(16_000))
        assertEquals(48_000, AudioPlan.encoderRate(96_000))
        assertEquals(48_000, AudioPlan.encoderRate(192_000))
        assertEquals(8_000, AudioPlan.encoderRate(7_000))
        assertEquals(44_100, AudioPlan.encoderRate(0))
    }

    @Test
    fun channelsAreCappedAtStereo() {
        assertEquals(1, AudioPlan.encoderChannels(1))
        assertEquals(2, AudioPlan.encoderChannels(2))
        assertEquals(2, AudioPlan.encoderChannels(6))
        assertTrue(AudioPlan.aacBitrate(2) > AudioPlan.aacBitrate(1))
    }

    @Test
    fun downmixSurroundToStereoAndMono() {
        // 1 rámec, 6 kanálů: sudé (L) 100, 200, 300; liché (R) -100, -200, -300.
        val in6 = shortArrayOf(100, -100, 200, -200, 300, -300)
        assertArrayEquals(shortArrayOf(200, -200), PcmMath.downmix(in6, 1, 6, 2))
        assertArrayEquals(shortArrayOf(0), PcmMath.downmix(in6, 1, 6, 1))
        assertArrayEquals(shortArrayOf(7, 7, -3, -3), PcmMath.downmix(shortArrayOf(7, -3), 2, 1, 2))
        assertArrayEquals(shortArrayOf(5, 6), PcmMath.downmix(shortArrayOf(5, 6, 9), 1, 2, 2))
    }

    @Test
    fun floatPcmIsClampedTo16Bit() {
        assertArrayEquals(
            shortArrayOf(0, 32767, -32767, 32767, -32767),
            PcmMath.floatToPcm16(floatArrayOf(0f, 1f, -1f, 2f, -3f)),
        )
    }

    @Test
    fun resamplerProducesExpectedLengthAcrossBlocks() {
        val r = LinearResampler(1, 48_000, 44_100)
        var total = 0
        repeat(100) { total += r.process(ShortArray(480) { 1000 }, 480).size }
        // 48 000 vstupních rámců → ~44 100 výstupních (± 2).
        assertTrue("total=$total", abs(total - 44_100) <= 2)
    }

    @Test
    fun resamplerIsContinuousAtBlockBoundaries() {
        val r = LinearResampler(1, 32_000, 48_000)
        val out = ArrayList<Short>()
        var phase = 0
        repeat(10) {
            val block = ShortArray(320) { i -> (10_000 * sin(2 * Math.PI * 440 * (phase + i) / 32_000.0)).toInt().toShort() }
            phase += 320
            out += r.process(block, 320).toList()
        }
        var maxJump = 0
        for (i in 1 until out.size) maxJump = maxOf(maxJump, abs(out[i] - out[i - 1]))
        // Sinus 440 Hz o amplitudě 10 000 při 48 kHz se mezi vzorky mění nejvýš o ~580.
        assertTrue("maxJump=$maxJump", maxJump < 700)
    }

    @Test
    fun resamplerPassesThroughEqualRates() {
        val r = LinearResampler(2, 44_100, 44_100)
        assertTrue(r.passthrough)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4), r.process(shortArrayOf(1, 2, 3, 4, 5, 6), 2))
    }

    @Test
    fun captureCandidatesStartWithPreviousConfigAndAreUnique() {
        val c = AudioCapturePlan.candidates()
        assertEquals(AudioCapturePlan.Config(AudioCapturePlan.SOURCE_MIC, 44_100), c.first())
        assertEquals(c.size, c.toSet().size)
        assertTrue(c.any { it.sampleRate == 48_000 })
        assertTrue(c.any { it.source == AudioCapturePlan.SOURCE_CAMCORDER })
        assertFalse(c.any { it.sampleRate !in AudioPlan.AAC_RATES })
    }
}
