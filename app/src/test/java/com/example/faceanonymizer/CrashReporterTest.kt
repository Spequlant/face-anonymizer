package com.example.faceanonymizer

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReporterTest {
    private fun tmp(): File = Files.createTempDirectory("fa201").toFile().also { it.deleteOnExit() }

    @Test
    fun readCappedStopsAtCap() {
        val data = ByteArray(50_000) { 7 }
        assertEquals(10_000, CrashText.readCapped(ByteArrayInputStream(data), 10_000).size)
        assertEquals(50_000, CrashText.readCapped(ByteArrayInputStream(data), 100_000).size)
        assertEquals(0, CrashText.readCapped(ByteArrayInputStream(ByteArray(0)), 10).size)
    }

    @Test
    fun stackIsTruncated() {
        val e = RuntimeException("x".repeat(CrashText.MAX_STACK_CHARS * 2))
        val s = CrashText.stack(e)
        assertTrue(s.length < CrashText.MAX_STACK_CHARS + 50)
        assertTrue(s.endsWith("(zkráceno)"))
    }

    @Test
    fun buildContainsHeaderThreadAndStack() {
        val text = CrashText.build("PÁD", listOf("Verze" to "2.0.1", "Zařízení" to "Poco"), "main", IllegalStateException("boom"))
        assertTrue(text.startsWith("== PÁD =="))
        assertTrue(text.contains("Verze: 2.0.1"))
        assertTrue(text.contains("Vlákno: main"))
        assertTrue(text.contains("IllegalStateException: boom"))
    }

    @Test
    fun printableStringsPutInterestingFirst() {
        val bytes = "\u0001\u0002hello_world_x\u0000libmediapipe_tasks_vision_jni.so\u0003abc\u0000Fatal signal 11 (SIGSEGV)\u0000".toByteArray(Charsets.ISO_8859_1)
        val out = CrashText.printableStrings(bytes)
        assertEquals("hello_world_x", out.last())
        assertTrue(out.first().contains(".so") || out.first().contains("SIG"))
        assertFalse(out.contains("abc"))
    }

    @Test
    fun printableStringsRespectLimit() {
        val sb = StringBuilder()
        repeat(500) { sb.append("string_number_$it\u0000") }
        assertEquals(10, CrashText.printableStrings(sb.toString().toByteArray(), limit = 10).size)
    }

    @Test
    fun traceRoundTripAndOtherProcess() {
        val f = File(tmp(), "trace.txt")
        var now = 1000L
        val t = PipelineTrace(f, pid = 10) { now }
        assertNull(t.read())
        t.begin("video|a.mp4")
        now = 2000
        t.stage("zpracování | snímků")
        val e = t.read()!!
        assertTrue(e.running)
        assertEquals(10, e.pid)
        assertEquals(2000, e.timeMs)
        assertEquals("video/a.mp4", e.what)
        assertEquals("zpracování / snímků", e.stage)
        assertNull(t.unfinishedFromOtherProcess())
        val other = PipelineTrace(f, pid = 11) { now }
        assertNotNull(other.unfinishedFromOtherProcess())
        t.end(true)
        assertNull(other.unfinishedFromOtherProcess())
        assertFalse(t.read()!!.running)
        t.clear()
        assertNull(t.read())
    }

    @Test
    fun traceParseRejectsGarbage() {
        assertNull(PipelineTrace.parse(null))
        assertNull(PipelineTrace.parse(""))
        assertNull(PipelineTrace.parse("RUNNING|x|1|a|b"))
        assertNull(PipelineTrace.parse("RUNNING|1|2|a"))
    }

    @Test
    fun plateGuardDisablesAfterDeadProcess() {
        val dir = tmp()
        val first = PlateGuard(dir, pid = 1)
        assertFalse(first.onStartup())
        first.markPending()
        // stejný proces (běží dál) nic nevypíná
        assertFalse(PlateGuard(dir, pid = 1).onStartup())
        assertFalse(first.isDisabled())
        // nový proces najde nedokončené načtení → vypne model
        val second = PlateGuard(dir, pid = 2)
        assertTrue(second.onStartup())
        assertTrue(second.isDisabled())
        assertNotNull(second.disabledSinceMs())
        second.reset()
        assertFalse(second.isDisabled())
        assertFalse(second.onStartup())
    }

    @Test
    fun plateGuardVerifiedClearsPending() {
        val dir = tmp()
        val g = PlateGuard(dir, pid = 1)
        g.markPending()
        g.markVerified()
        assertFalse(PlateGuard(dir, pid = 2).onStartup())
    }
}
