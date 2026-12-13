package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OneEuroFilterTest {
    @Test
    fun firstValuePassesThrough() {
        val f = OneEuroFilter()
        assertEquals(0.42f, f.filter(0.42f, 1000), 0f)
        assertEquals(0f, f.velocity, 0f)
    }

    @Test
    fun constantSignalStaysConstant() {
        val f = OneEuroFilter()
        var out = 0f
        for (i in 0 until 50) out = f.filter(0.5f, i * 33L)
        assertEquals(0.5f, out, 1e-5f)
        assertEquals(0f, f.velocity, 1e-4f)
    }

    @Test
    fun jitterIsReducedAtRest() {
        val f = OneEuroFilter()
        var rawDev = 0f
        var filtDev = 0f
        for (i in 0 until 200) {
            val noise = if (i % 2 == 0) 0.004f else -0.004f
            val out = f.filter(0.5f + noise, i * 33L)
            if (i >= 20) {
                rawDev += abs(noise)
                filtDev += abs(out - 0.5f)
            }
        }
        assertTrue("filtr má šum zmenšit alespoň 3×: raw=$rawDev filt=$filtDev", filtDev < rawDev / 3f)
    }

    @Test
    fun fastMotionIsFollowedWithSmallLag() {
        val f = OneEuroFilter()
        var out = 0f
        var x = 0f
        for (i in 0 until 60) {
            x = 0.01f * i // 0,3 jednotky/s při 33 ms
            out = f.filter(x, i * 33L)
        }
        assertTrue("zpoždění ${x - out}", x - out < 0.03f)
        assertTrue(out < x + 1e-6f)
        assertEquals(0.3f, f.velocity, 0.08f)
    }

    @Test
    fun higherBetaReducesLag() {
        val slow = OneEuroFilter(beta = 0f)
        val fast = OneEuroFilter(beta = 60f)
        var a = 0f
        var b = 0f
        var x = 0f
        for (i in 0 until 40) {
            x = 0.02f * i
            a = slow.filter(x, i * 33L)
            b = fast.filter(x, i * 33L)
        }
        assertTrue(x - b < x - a)
    }

    @Test
    fun nonIncreasingTimeKeepsPreviousValue() {
        val f = OneEuroFilter()
        f.filter(0.2f, 100)
        val second = f.filter(0.3f, 133)
        assertEquals(second, f.filter(0.9f, 133), 0f)
        assertEquals(second, f.filter(0.9f, 100), 0f)
    }

    @Test
    fun resetForgetsHistory() {
        val f = OneEuroFilter()
        f.filter(0.1f, 0)
        f.filter(0.2f, 33)
        f.reset()
        assertEquals(0.9f, f.filter(0.9f, 66), 0f)
    }

    @Test
    fun alphaIsBetweenZeroAndOneAndGrowsWithCutoff() {
        val low = OneEuroFilter.alpha(1f, 0.033f)
        val high = OneEuroFilter.alpha(10f, 0.033f)
        assertTrue(low in 0f..1f && high in 0f..1f)
        assertTrue(high > low)
    }

    @Test
    fun smoothSineIsTrackedClosely() {
        val f = OneEuroFilter()
        var maxErr = 0f
        for (i in 0 until 300) {
            val x = 0.5f + 0.2f * sin(i * 0.1f)
            val out = f.filter(x, i * 33L)
            if (i > 30) maxErr = maxOf(maxErr, abs(out - x))
        }
        assertTrue("chyba $maxErr", maxErr < 0.05f)
    }
}
