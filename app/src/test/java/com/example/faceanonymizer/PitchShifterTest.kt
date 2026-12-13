package com.example.faceanonymizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Změna hlasu (2.0): na syntetickém sinu se posune frekvence a délka zůstane stejná. */
class PitchShifterTest {
    private val rate = 44_100

    private fun sine(freq: Double, seconds: Double, channels: Int = 1): ShortArray {
        val frames = (rate * seconds).toInt()
        return ShortArray(frames * channels) { i -> (12_000 * sin(2 * PI * freq * (i / channels) / rate)).toInt().toShort() }
    }

    /** Výkon na frekvenci [f] (Goertzel) z mono signálu. */
    private fun power(x: DoubleArray, f: Double): Double {
        val w = 2 * PI * f / rate
        val c = 2 * cos(w)
        var s1 = 0.0
        var s2 = 0.0
        for (v in x) {
            val s0 = v + c * s1 - s2
            s2 = s1
            s1 = s0
        }
        return s1 * s1 + s2 * s2 - c * s1 * s2
    }

    private fun dominant(samples: ShortArray, channels: Int = 1, from: Double = 150.0, to: Double = 900.0): Double {
        // Střední část (bez náběhu zpožďovací linky).
        val frames = samples.size / channels
        val x = DoubleArray(frames / 2) { samples[(frames / 4 + it) * channels].toDouble() }
        var best = from
        var bestP = -1.0
        var f = from
        while (f <= to) {
            val p = power(x, f)
            if (p > bestP) {
                bestP = p
                best = f
            }
            f += 1.0
        }
        return best
    }

    private fun rms(s: ShortArray): Double = sqrt(s.sumOf { it.toDouble() * it } / s.size)

    @Test
    fun lowerShiftsFrequencyDownAndKeepsLength() {
        val input = sine(440.0, 2.0)
        val out = PitchShifter(rate, 1, VoiceEffect.LOWER.ratio).process(input)
        assertEquals(input.size, out.size)
        val f = dominant(out)
        assertEquals(440.0 * VoiceEffect.LOWER.ratio, f, 440.0 * 0.03)
    }

    @Test
    fun deepAndHigherShiftAsExpected() {
        val input = sine(330.0, 2.0)
        for (effect in listOf(VoiceEffect.DEEP, VoiceEffect.HIGHER)) {
            val out = PitchShifter.forEffect(effect, rate, 1)!!.process(input)
            assertEquals(input.size, out.size)
            assertEquals("$effect", 330.0 * effect.ratio, dominant(out), 330.0 * 0.03)
        }
    }

    @Test
    fun loudnessIsRoughlyPreserved() {
        val input = sine(440.0, 1.0)
        val out = PitchShifter(rate, 1, 0.8).process(input)
        val ratio = rms(out) / rms(input)
        assertTrue("rms ratio $ratio", ratio in 0.7..1.2)
    }

    @Test
    fun blockwiseProcessingEqualsWholeBuffer() {
        val input = sine(440.0, 0.5)
        val whole = PitchShifter(rate, 1, 0.8).process(input)
        val blocks = PitchShifter(rate, 1, 0.8)
        val joined = ArrayList<Short>()
        var i = 0
        while (i < input.size) {
            val n = minOf(1_000 + i % 777, input.size - i)
            joined += blocks.process(input.copyOfRange(i, i + n)).toList()
            i += n
        }
        assertArrayEquals(whole, joined.toShortArray())
    }

    @Test
    fun stereoChannelsShiftIndependently() {
        val input = sine(440.0, 1.0, channels = 2)
        val out = PitchShifter(rate, 2, 0.8).process(input)
        assertEquals(input.size, out.size)
        assertEquals(352.0, dominant(out, channels = 2), 440.0 * 0.03)
    }

    @Test
    fun bytesRoundTripLittleEndianAndOddTail() {
        val input = sine(440.0, 0.2)
        val bytes = ByteArray(input.size * 2 + 1)
        for (k in input.indices) {
            bytes[2 * k] = (input[k].toInt() and 0xFF).toByte()
            bytes[2 * k + 1] = (input[k].toInt() shr 8).toByte()
        }
        bytes[bytes.size - 1] = 0x5A
        val out = PitchShifter(rate, 1, 0.8).processBytes(bytes, bytes.size)
        assertEquals(bytes.size, out.size)
        assertEquals(0x5A.toByte(), out.last())
        val expected = PitchShifter(rate, 1, 0.8).process(input)
        for (k in expected.indices) {
            val v = ((out[2 * k].toInt() and 0xFF) or (out[2 * k + 1].toInt() shl 8)).toShort()
            assertEquals(expected[k], v)
        }
    }

    @Test
    fun offIsPassthroughAndNamesDecode() {
        assertEquals(null, PitchShifter.forEffect(VoiceEffect.OFF, rate, 1))
        val input = sine(440.0, 0.1)
        assertArrayEquals(input, PitchShifter(rate, 1, 1.0).process(input))
        assertEquals(VoiceEffect.DEEP, VoiceEffect.fromName("DEEP"))
        assertEquals(VoiceEffect.OFF, VoiceEffect.fromName("nonsense"))
        assertTrue(abs(VoiceEffect.HIGHER.ratio - 1.26) < 1e-9)
    }
}
