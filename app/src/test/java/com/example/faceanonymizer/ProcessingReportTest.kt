package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessingReportTest {
    private fun track(id: Int, x: Float = 0.5f, y: Float = 0.5f, held: Boolean = false, excluded: Boolean = false, inferred: Boolean = false) =
        TrackObs(id, held, x, y, excluded, inferred)

    /** Simuluje [frames] snímků po 33 ms od [startMs]. */
    private fun run(b: ReportBuilder, startMs: Long, frames: Int, step: Long = 33L, make: (Int, Long) -> FrameObs) {
        for (i in 0 until frames) {
            val ts = startMs + i * step
            b.add(make(i, ts))
        }
    }

    @Test
    fun steadyFaceProducesCleanReport() {
        val b = ReportBuilder()
        run(b, 0, 90) { _, ts -> FrameObs(ts, listOf(track(1))) }
        val r = b.build()
        assertTrue(r.clean)
        assertEquals(90, r.frames)
        assertEquals(90, r.framesWithFaces)
        assertEquals(1, r.faceTracks)
        assertNull(r.firstReviewMs)
    }

    @Test
    fun faceLeavingThroughTheEdgeIsNotARisk() {
        val b = ReportBuilder()
        run(b, 0, 30) { _, ts -> FrameObs(ts, listOf(track(1, x = 0.95f))) }
        run(b, 1000, 60) { _, ts -> FrameObs(ts, emptyList()) }
        assertTrue(b.build().clean)
    }

    @Test
    fun faceVanishingInTheMiddleIsFlaggedFromItsLastSighting() {
        val b = ReportBuilder()
        run(b, 0, 30) { _, ts -> FrameObs(ts, listOf(track(1))) } // 0–957 ms
        run(b, 957 + 33, 90) { _, ts -> FrameObs(ts, emptyList()) }
        val r = b.build()
        val seg = r.reviewSegments.single()
        assertEquals(RiskKind.VANISHED, seg.kind)
        assertEquals(957L, seg.startMs)
        assertEquals(957L, r.firstReviewMs)
        assertFalse(r.clean)
    }

    @Test
    fun vanishedFaceThatReappearsNearbyWithNewIdIsNotARisk() {
        val b = ReportBuilder()
        run(b, 0, 30) { _, ts -> FrameObs(ts, listOf(track(1))) }
        // 150 ms mezera, pak nová stopa na stejném místě.
        run(b, 957 + 150, 30) { _, ts -> FrameObs(ts, listOf(track(2, x = 0.52f))) }
        assertTrue(b.build().clean)
    }

    @Test
    fun veryShortFalseDetectionVanishingIsIgnored() {
        val b = ReportBuilder()
        run(b, 0, 3) { _, ts -> FrameObs(ts, listOf(track(7))) } // 66 ms
        run(b, 100, 60) { _, ts -> FrameObs(ts, emptyList()) }
        assertTrue(b.build().clean)
    }

    @Test
    fun briefHoldIsToleratedButLongHoldIsFlagged() {
        val brief = ReportBuilder()
        run(brief, 0, 30) { _, ts -> FrameObs(ts, listOf(track(1))) }
        run(brief, 1000, 5) { _, ts -> FrameObs(ts, listOf(track(1, held = true))) } // 132 ms
        run(brief, 1200, 30) { _, ts -> FrameObs(ts, listOf(track(1))) }
        assertTrue(brief.build().clean)

        val long = ReportBuilder()
        run(long, 0, 30) { _, ts -> FrameObs(ts, listOf(track(1))) }
        run(long, 1000, 14) { _, ts -> FrameObs(ts, listOf(track(1, held = true))) } // ~430 ms
        run(long, 1500, 30) { _, ts -> FrameObs(ts, listOf(track(1))) }
        val seg = long.build().reviewSegments.single()
        assertEquals(RiskKind.HELD_FACE, seg.kind)
        assertTrue(seg.startMs >= 1000L + ReportBuilder.HELD_MIN_MS)
    }

    @Test
    fun weakDetectionsAreMergedIntoOneSegment() {
        val b = ReportBuilder()
        run(b, 0, 10) { i, ts -> FrameObs(ts, listOf(track(1)), if (i % 2 == 0) listOf(0.55f) else emptyList()) }
        val r = b.build()
        val seg = r.reviewSegments.single()
        assertEquals(RiskKind.WEAK_DETECTION, seg.kind)
        assertEquals(0L, seg.startMs)
        assertEquals(8 * 33L, seg.endMs)
    }

    @Test
    fun userExclusionIsInformationalButInferredExclusionNeedsReview() {
        val manual = ReportBuilder()
        run(manual, 0, 20) { _, ts -> FrameObs(ts, listOf(track(1, excluded = true))) }
        val m = manual.build()
        assertTrue(m.clean)
        assertEquals(RiskKind.USER_EXCLUDED, m.segments.single().kind)

        val inferred = ReportBuilder()
        run(inferred, 0, 20) { _, ts -> FrameObs(ts, listOf(track(2, excluded = true, inferred = true))) }
        val i = inferred.build()
        assertFalse(i.clean)
        assertEquals(Severity.HIGH, i.reviewSegments.single().severity)
        assertEquals(1, i.highCount)
    }

    @Test
    fun separateIncidentsStaySeparateAndNextReviewWalksThem() {
        val b = ReportBuilder()
        run(b, 0, 10) { _, ts -> FrameObs(ts, listOf(track(1)), listOf(0.5f)) }
        run(b, 10_000, 10) { _, ts -> FrameObs(ts, listOf(track(1)), listOf(0.5f)) }
        val r = b.build()
        assertEquals(2, r.reviewSegments.size)
        assertEquals(0L, r.firstReviewMs)
        assertEquals(10_000L, r.nextReviewAfter(0L)?.startMs)
        assertNull(r.nextReviewAfter(10_000L))
    }

    @Test
    fun formatTime() {
        assertEquals("0:00", ProcessingReport.formatTime(0))
        assertEquals("1:05", ProcessingReport.formatTime(65_900))
        assertEquals("1:02:03", ProcessingReport.formatTime(3_723_000))
        assertEquals("0:00", ProcessingReport.formatTime(-5))
    }
}
