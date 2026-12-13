package com.example.faceanonymizer

/**
 * Minimální čtečka protobufu tombstonu (ApplicationExitInfo.getTraceInputStream u REASON_CRASH_NATIVE, Android 12+,
 * schéma AOSP debuggerd/proto/tombstone.proto). Vybere signál, hlášku a backtrace PADLÉHO vlákna (tid) – místo
 * výběru řetězců z celého souboru. Čistě JVM; při poškozených datech vrací null.
 */
object TombstoneParser {
    class Frame(val relPc: Long, val function: String, val offset: Long, val file: String)

    class ThreadInfo(val id: Int, val name: String, val frames: List<Frame>)

    class Summary(
        val pid: Int,
        val tid: Int,
        val signal: String,
        val abortMessage: String,
        val causes: List<String>,
        val threads: List<ThreadInfo>,
    ) {
        val crashing: ThreadInfo? get() = threads.firstOrNull { it.id == tid }
    }

    private class Reader(val buf: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                if (pos >= end || shift > 63) throw IllegalStateException("varint")
                val b = buf[pos++].toInt()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }

        fun length(): Int {
            val n = varint()
            if (n < 0 || n > end - pos) throw IllegalStateException("length")
            return n.toInt()
        }

        fun string(len: Int): String = String(buf, pos, len, Charsets.UTF_8).also { pos += len }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> {
                    val n = length()
                    pos += n
                }
                5 -> pos += 4
                else -> throw IllegalStateException("wire")
            }
            if (pos > end) throw IllegalStateException("skip")
        }
    }

    fun parse(bytes: ByteArray): Summary? = try {
        var pid = 0
        var tid = 0
        var signal = ""
        var abort = ""
        val causes = ArrayList<String>()
        val threads = ArrayList<ThreadInfo>()
        val r = Reader(bytes, 0, bytes.size)
        while (r.more()) {
            val tag = r.varint().toInt()
            val field = tag ushr 3
            val wire = tag and 7
            when {
                field == 5 && wire == 0 -> pid = r.varint().toInt()
                field == 6 && wire == 0 -> tid = r.varint().toInt()
                field == 10 && wire == 2 -> {
                    val len = r.length()
                    signal = parseSignal(Reader(bytes, r.pos, r.pos + len))
                    r.pos += len
                }
                field == 14 && wire == 2 -> abort = r.string(r.length())
                field == 15 && wire == 2 -> {
                    val len = r.length()
                    parseCause(Reader(bytes, r.pos, r.pos + len))?.let { causes += it }
                    r.pos += len
                }
                field == 16 && wire == 2 -> {
                    val len = r.length()
                    parseThreadEntry(Reader(bytes, r.pos, r.pos + len))?.let { threads += it }
                    r.pos += len
                }
                else -> r.skip(wire)
            }
        }
        if (pid == 0 && tid == 0 && threads.isEmpty()) null else Summary(pid, tid, signal, abort, causes, threads)
    } catch (_: Throwable) {
        null
    }

    private fun parseSignal(r: Reader): String {
        var number = 0
        var name = ""
        var code = 0
        var codeName = ""
        var fault: Long? = null
        while (r.more()) {
            val tag = r.varint().toInt()
            when {
                tag == (1 shl 3) -> number = r.varint().toInt()
                tag == (2 shl 3 or 2) -> name = r.string(r.length())
                tag == (3 shl 3) -> code = r.varint().toInt()
                tag == (4 shl 3 or 2) -> codeName = r.string(r.length())
                tag == (9 shl 3) -> fault = r.varint()
                else -> r.skip(tag and 7)
            }
        }
        return buildString {
            append(name.ifEmpty { "signál $number" }).append(" (").append(number).append(")")
            if (codeName.isNotEmpty() || code != 0) append(", ").append(codeName.ifEmpty { "kód $code" })
            fault?.let { append(", adresa 0x").append(java.lang.Long.toHexString(it)) }
        }
    }

    private fun parseCause(r: Reader): String? {
        while (r.more()) {
            val tag = r.varint().toInt()
            if (tag == (1 shl 3 or 2)) return r.string(r.length())
            r.skip(tag and 7)
        }
        return null
    }

    /** Záznam mapy threads: 1 = klíč (tid), 2 = Thread. */
    private fun parseThreadEntry(r: Reader): ThreadInfo? {
        while (r.more()) {
            val tag = r.varint().toInt()
            if (tag == (2 shl 3 or 2)) {
                val len = r.length()
                return parseThread(Reader(r.buf, r.pos, r.pos + len))
            }
            r.skip(tag and 7)
        }
        return null
    }

    private fun parseThread(r: Reader): ThreadInfo {
        var id = 0
        var name = ""
        val frames = ArrayList<Frame>()
        while (r.more()) {
            val tag = r.varint().toInt()
            when {
                tag == (1 shl 3) -> id = r.varint().toInt()
                tag == (2 shl 3 or 2) -> name = r.string(r.length())
                tag == (4 shl 3 or 2) -> {
                    val len = r.length()
                    frames += parseFrame(Reader(r.buf, r.pos, r.pos + len))
                    r.pos += len
                }
                else -> r.skip(tag and 7)
            }
        }
        return ThreadInfo(id, name, frames)
    }

    private fun parseFrame(r: Reader): Frame {
        var rel = 0L
        var fn = ""
        var off = 0L
        var file = ""
        while (r.more()) {
            val tag = r.varint().toInt()
            when {
                tag == (1 shl 3) -> rel = r.varint()
                tag == (4 shl 3 or 2) -> fn = r.string(r.length())
                tag == (5 shl 3) -> off = r.varint()
                tag == (6 shl 3 or 2) -> file = r.string(r.length())
                else -> r.skip(tag and 7)
            }
        }
        return Frame(rel, fn, off, file)
    }

    private fun interesting(t: ThreadInfo) = t.frames.any {
        it.function.contains("faceanonymizer") || it.file.contains("mediapipe", true) || it.file.contains("libmedia") ||
            it.file.contains("mali", true) || it.file.contains("libGLES", true) || it.file.contains("tflite", true)
    }

    fun frameLine(index: Int, f: Frame): String {
        val where = f.file.substringAfterLast('/').ifEmpty { "?" }
        val fn = if (f.function.isNotEmpty()) " ${f.function}" + (if (f.offset > 0) "+${f.offset}" else "") else ""
        return "#%02d %s%s".format(index, where, fn)
    }

    /** Čitelný výpis: signál, hláška, backtrace padlého vlákna a stručně další zajímavá vlákna. */
    fun render(s: Summary, maxFrames: Int = 40, maxOtherThreads: Int = 5): String = buildString {
        append("  Signál: ").append(s.signal).append('\n')
        if (s.abortMessage.isNotBlank()) append("  Hláška: ").append(s.abortMessage.take(300)).append('\n')
        for (c in s.causes.take(3)) append("  Příčina: ").append(c.take(300)).append('\n')
        val crashing = s.crashing
        if (crashing != null) {
            append("  PADLÉ VLÁKNO: ").append(crashing.name).append(" (tid ").append(crashing.id).append(")\n")
            crashing.frames.take(maxFrames).forEachIndexed { i, f -> append("    ").append(frameLine(i, f)).append('\n') }
            if (crashing.frames.size > maxFrames) append("    … (+").append(crashing.frames.size - maxFrames).append(" rámců)\n")
        } else {
            append("  Padlé vlákno (tid ").append(s.tid).append(") v tombstonu není.\n")
        }
        val others = s.threads.filter { it.id != s.tid && interesting(it) }.take(maxOtherThreads)
        for (t in others) {
            append("  Vlákno ").append(t.name).append(" (tid ").append(t.id).append("):\n")
            t.frames.take(12).forEachIndexed { i, f -> append("    ").append(frameLine(i, f)).append('\n') }
        }
    }
}
