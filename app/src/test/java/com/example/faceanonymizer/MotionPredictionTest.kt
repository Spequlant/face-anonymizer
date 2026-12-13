package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPredictionTest {
    @Test
    fun leadCompensatesLatencyAndIsCapped() {
        assertEquals(MotionPrediction.RENDER_LATENCY_MS, MotionPrediction.leadMs(0))
        assertEquals(66L + MotionPrediction.RENDER_LATENCY_MS, MotionPrediction.leadMs(66))
        assertEquals(MotionPrediction.MAX_LEAD_MS, MotionPrediction.leadMs(5_000))
        assertEquals(0L, MotionPrediction.leadMs(-1000))
    }

    @Test
    fun shiftIsLinearInVelocityAndSigned() {
        assertEquals(0.05f, MotionPrediction.shift(0.5f, 100), 1e-6f)
        assertEquals(-0.05f, MotionPrediction.shift(-0.5f, 100), 1e-6f)
        assertEquals(0f, MotionPrediction.shift(0f, 100), 0f)
    }

    @Test
    fun shiftIsCapped() {
        assertEquals(MotionPrediction.MAX_SHIFT, MotionPrediction.shift(50f, 100), 1e-6f)
        assertEquals(-MotionPrediction.MAX_SHIFT, MotionPrediction.shift(-50f, 100), 1e-6f)
    }

    @Test
    fun velocityPadHasDeadzoneGrowthAndCap() {
        assertEquals(0f, MotionPrediction.velocityPad(0f), 0f)
        assertEquals(0f, MotionPrediction.velocityPad(MotionPrediction.VELOCITY_DEADZONE), 0f)
        val slow = MotionPrediction.velocityPad(0.2f)
        val fast = MotionPrediction.velocityPad(0.5f)
        assertTrue(slow > 0f)
        assertTrue(fast > slow)
        assertEquals(MotionPrediction.MAX_PAD, MotionPrediction.velocityPad(100f), 1e-6f)
    }
}
