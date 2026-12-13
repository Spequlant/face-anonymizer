package com.example.faceanonymizer

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Syntetický tombstone podle AOSP debuggerd/proto/tombstone.proto. */
class TombstoneParserTest {
    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7F.inv().toLong() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun msg(block: ByteArrayOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().apply(block).toByteArray()

    private fun ByteArrayOutputStream.num(field: Int, value: Long) {
        varint(this, (field shl 3).toLong())
        varint(this, value)
    }

    private fun ByteArrayOutputStream.bytes(field: Int, data: ByteArray) {
        varint(this, ((field shl 3) or 2).toLong())
        varint(this, data.size.toLong())
        write(data)
    }

    private fun ByteArrayOutputStream.str(field: Int, s: String) = bytes(field, s.toByteArray())

    private fun frame(fn: String, file: String, off: Long = 0): ByteArray = msg {
        num(1, 0x1234)
        str(4, fn)
        if (off > 0) num(5, off)
        str(6, file)
    }

    private fun thread(id: Int, name: String, frames: List<ByteArray>): ByteArray = msg {
        num(1, id.toLong())
        str(2, name)
        // registry (pole 3) a paměť (5) se musí přeskočit
        bytes(3, msg { str(1, "x0"); num(2, 99) })
        for (f in frames) bytes(4, f)
        num(6, 0)
    }

    private fun threadEntry(id: Int, t: ByteArray): ByteArray = msg {
        num(1, id.toLong())
        bytes(2, t)
    }

    private fun tombstone(): ByteArray = msg {
        num(1, 1) // arch
        str(2, "fingerprint")
        num(5, 4321)
        num(6, 4400)
        bytes(10, msg { num(1, 11); str(2, "SIGSEGV"); num(3, 1); str(4, "SEGV_MAPERR"); num(9, 0x20) })
        str(14, "abort text")
        bytes(15, msg { str(1, "null pointer dereference") })
        bytes(
            16,
            threadEntry(
                4321,
                thread(4321, "main", listOf(frame("epoll_wait", "/apex/com.android.runtime/lib64/bionic/libc.so"))),
            ),
        )
        bytes(
            16,
            threadEntry(
                4400,
                thread(
                    4400, "Thread-9",
                    listOf(
                        frame("android::MediaCodec::start", "/system/lib64/libmedia_jni.so", 40),
                        frame("com.example.faceanonymizer.OfflineVideoProcessor.startEncoder", "/data/app/base.apk!classes.dex"),
                    ),
                ),
            ),
        )
        bytes(
            16,
            threadEntry(
                4500, thread(4500, "pool-3", listOf(frame("glDrawArrays", "/vendor/lib64/egl/libGLES_mali.so"))),
            ),
        )
        bytes(17, msg { str(1, "mapping") })
    }

    @Test
    fun parsesSignalCrashingThreadAndFrames() {
        val s = TombstoneParser.parse(tombstone())
        assertNotNull(s)
        s!!
        assertEquals(4321, s.pid)
        assertEquals(4400, s.tid)
        assertTrue(s.signal.contains("SIGSEGV"))
        assertTrue(s.signal.contains("SEGV_MAPERR"))
        assertTrue(s.signal.contains("0x20"))
        assertEquals("abort text", s.abortMessage)
        assertEquals(listOf("null pointer dereference"), s.causes)
        assertEquals(3, s.threads.size)
        val crashing = s.crashing!!
        assertEquals("Thread-9", crashing.name)
        assertEquals(2, crashing.frames.size)
        assertEquals("android::MediaCodec::start", crashing.frames[0].function)
        assertEquals(40L, crashing.frames[0].offset)
    }

    @Test
    fun renderShowsCrashingThreadFirstAndInterestingOthers() {
        val text = TombstoneParser.render(TombstoneParser.parse(tombstone())!!)
        assertTrue(text.contains("PADLÉHO") || text.contains("PADLÉ VLÁKNO"))
        assertTrue(text.contains("Thread-9"))
        assertTrue(text.contains("libmedia_jni.so android::MediaCodec::start+40"))
        assertTrue(text.contains("OfflineVideoProcessor.startEncoder"))
        // zajímavé vlákno s Mali je v přehledu, nezajímavé main (jen libc) ne
        assertTrue(text.contains("pool-3"))
        assertTrue(!text.contains("epoll_wait"))
    }

    @Test
    fun garbageAndTruncatedInputReturnNull() {
        assertNull(TombstoneParser.parse(ByteArray(0)))
        assertNull(TombstoneParser.parse(byteArrayOf(0x7F, 0x7F, 0x7F)))
        val full = tombstone()
        // useknutý uprostřed zprávy: nesmí vyhodit výjimku
        TombstoneParser.parse(full.copyOf(full.size / 2))
        // text, ne protobuf
        TombstoneParser.parse("*** *** *** *** tombstone *** *** ***".toByteArray())
    }

    @Test
    fun missingCrashingThreadIsReported() {
        val data = msg {
            num(5, 1)
            num(6, 77)
            bytes(16, threadEntry(5, thread(5, "other", listOf(frame("f", "/x/libmedia.so")))))
        }
        val s = TombstoneParser.parse(data)!!
        assertNull(s.crashing)
        assertTrue(TombstoneParser.render(s).contains("v tombstonu není"))
    }
}
