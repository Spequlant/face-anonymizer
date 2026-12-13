package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CfrTimelineTest {

    @Test
    fun ptsHasNoAccumulatedRoundingError() {
        val t = CfrTimeline(30)
        t.start(1_000_000L)
        assertEquals(0L, t.ptsUs(0))
        assertEquals(33_333L, t.ptsUs(1))
        assertEquals(1_000_000L, t.ptsUs(30))
        assertEquals(10_000_000L, t.ptsUs(300))
        assertEquals(2_000_000L, t.contentTimeUs(30))
    }

    @Test
    fun dueTicksWaitForTheDelay() {
        val t = CfrTimeline(30)
        t.start(1_000_000L)
        val delay = 150_000L
        assertEquals(0, t.dueTicks(1_149_999L, delay, 0))
        assertEquals(1, t.dueTicks(1_150_000L, delay, 0))
        // Tick 1 (33 333 µs) je splatný až po 33 333 + delay.
        assertEquals(0, t.dueTicks(1_150_000L + 33_333L - 1L, delay, 1))
        assertEquals(1, t.dueTicks(1_150_000L + 33_334L, delay, 1))
        // Zaseknutí o ~1 s: nasbírá se víc ticků.
        assertEquals(31, t.dueTicks(1_150_000L + 1_000_000L, delay, 0))
        // Před startem se nic nezpracovává.
        assertEquals(0, CfrTimeline(30).dueTicks(5_000_000L, delay, 0))
    }

    @Test
    fun slowSourceDuplicatesFrames() {
        // 15 FPS zdroj do 30 FPS osy: každý snímek se použije dvakrát.
        val times = (0 until 15).map { it * 66_667L }
        val picked = CfrTimeline.plan(times, 0L, 30)
        assertEquals(30, picked.size)
        assertEquals(15, picked.toSet().size)
        assertTrue(CfrTimeline.duplicates(picked) in 14..16)
        assertEquals(0, CfrTimeline.drops(picked))
    }

    @Test
    fun fastSourceDropsFrames() {
        // 60 FPS zdroj: polovina snímků se zahodí, nic se nezdvojí.
        val times = (0 until 60).map { it * 16_667L }
        val picked = CfrTimeline.plan(times, 0L, 30)
        assertEquals(0, CfrTimeline.duplicates(picked))
        assertTrue("drops=${CfrTimeline.drops(picked)}", CfrTimeline.drops(picked) in 27..31)
    }

    @Test
    fun jitteredThirtyFpsSourceIsNeitherDuplicatedNorDropped() {
        val jitter = longArrayOf(0, 6_000, -7_000, 4_000, -3_000, 8_000, -8_000, 2_000, 0, 5_000)
        val times = (0 until 60).map { it * 33_333L + jitter[it % jitter.size] }
        val picked = CfrTimeline.plan(times, times.first(), 55)
        assertEquals(0, CfrTimeline.duplicates(picked))
        assertEquals(0, CfrTimeline.drops(picked))
    }

    @Test
    fun gapInSourceRepeatsLastFrame() {
        val times = (0 until 10).map { it * 33_333L } + listOf(600_000L, 633_333L)
        val picked = CfrTimeline.plan(times, 0L, 20)
        // Od ticku 10 (333 ms) do příchodu dalšího snímku (~584 ms) se drží snímek č. 9.
        assertTrue(CfrTimeline.duplicates(picked) >= 7)
        assertEquals(9, picked[10])
        assertEquals(9, picked[15])
    }

    @Test
    fun ringKeepsCapacityAndPrunesOlder() {
        val ring = FrameRing<String>(3)
        ring.add(10, "a"); ring.add(20, "b"); ring.add(30, "c")
        assertEquals(1, ring.add(40, "d"))
        assertEquals(3, ring.size)
        assertEquals("b", ring.pickNearest(0)!!.item)
        // Po výběru „b“ se starší zahodí.
        assertEquals("c", ring.pickNearest(31)!!.item)
        assertEquals(2, ring.size)
        ring.clear()
        assertNull(ring.pickNearest(5))
    }

    @Test
    fun ringTieGoesToOlderFrame() {
        val ring = FrameRing<Int>(5)
        ring.add(100, 1); ring.add(200, 2)
        assertEquals(1, ring.pickNearest(150)!!.item)
    }

    @Test
    fun ptsMapperMatchesAndSkipsEncoderDrops() {
        val m = PtsMapper()
        m.register(1_000, 0)
        m.register(34_333, 33_333)
        m.register(67_666, 66_666)
        m.register(100_999, 100_000)
        assertEquals(0L, m.map(1_010))
        assertEquals(33_333L, m.map(34_340))
        // Kodér zahodil snímek s PTS 66 666: výstup patří čtvrtému.
        assertEquals(100_000L, m.map(101_000))
        assertNull(m.map(200_000))
    }

    @Test
    fun ptsMapperFallsBackToOrderWhenClocksDiffer() {
        val m = PtsMapper()
        m.register(0, 0)
        m.register(33_333, 33_333)
        assertEquals(0L, m.map(10_000_000L))
        assertEquals(33_333L, m.map(10_033_333L))
        assertNotNull(PtsMapper.MAX_MATCH_US)
    }
}
