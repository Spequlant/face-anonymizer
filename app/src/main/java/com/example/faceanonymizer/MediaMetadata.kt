package com.example.faceanonymizer

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Metadata v JPEG (od 2.0): odstranění EXIF/XMP/IPTC/komentářů a kontrola, co v souboru zůstalo.
 * Čistě JVM (bez Androidu), testované. Obrazová data (SOS…EOI) se nemění.
 */
object JpegMetadata {
    private const val SOI = 0xD8
    private const val SOS = 0xDA
    private const val APP0 = 0xE0
    private const val APP1 = 0xE1
    private const val APP2 = 0xE2
    private const val APP13 = 0xED
    private const val COM = 0xFE

    /** Segment před obrazovými daty: značka (0xE1…) + obsah bez délky. */
    class Segment(val marker: Int, val data: ByteArray)

    class Parsed(val segments: List<Segment>, val imageData: ByteArray)

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == SOI.toByte()

    fun parse(bytes: ByteArray): Parsed {
        require(isJpeg(bytes)) { "Not a JPEG" }
        val segments = ArrayList<Segment>()
        var i = 2
        while (i + 4 <= bytes.size) {
            if (bytes[i] != 0xFF.toByte()) throw IllegalArgumentException("Bad JPEG marker at $i")
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xFF) { i++; continue } // výplň
            if (marker == SOS) return Parsed(segments, bytes.copyOfRange(i, bytes.size))
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > bytes.size) throw IllegalArgumentException("Bad segment length at $i")
            segments += Segment(marker, bytes.copyOfRange(i + 4, i + 2 + len))
            i += 2 + len
        }
        throw IllegalArgumentException("JPEG without image data")
    }

    fun write(parsed: Parsed): ByteArray {
        val out = ByteArrayOutputStream(parsed.imageData.size + 1024)
        out.write(0xFF); out.write(SOI)
        for (s in parsed.segments) {
            out.write(0xFF); out.write(s.marker)
            val len = s.data.size + 2
            out.write(len shr 8 and 0xFF); out.write(len and 0xFF)
            out.write(s.data)
        }
        out.write(parsed.imageData)
        return out.toByteArray()
    }

    /** Segment nese metadata, která můžou prozradit osobu, místo, čas nebo zařízení. */
    fun isIdentifying(s: Segment): Boolean = when (s.marker) {
        APP1, APP13, COM -> true // EXIF, XMP, Photoshop/IPTC, komentář
        APP2 -> !startsWith(s.data, "ICC_PROFILE\u0000") // FlashPix, MPF… (barevný profil zůstává)
        // Výrobci (Samsung, Ducky…); APP14 „Adobe“ je jen barevná transformace a zůstává.
        in 0xE3..0xEF -> !(s.marker == 0xEE && startsWith(s.data, "Adobe"))
        else -> false
    }

    /**
     * Vrací JPEG bez EXIF/XMP/IPTC/komentářů a segmentů výrobců. Když [keepExifFrom] není null
     * (uživatel metadata ponechat chce), vloží se EXIF z původní fotky s orientací nastavenou na 1
     * (otočení je ve výstupu už „vypálené“) a bez náhledu (miniatura by ukázala neanonymizovaný originál).
     */
    fun strip(bytes: ByteArray, keepExifFrom: ByteArray? = null): ByteArray {
        val parsed = parse(bytes)
        val kept = parsed.segments.filterNot { isIdentifying(it) }.toMutableList()
        if (keepExifFrom != null && isJpeg(keepExifFrom)) {
            val exif = runCatching { parse(keepExifFrom).segments.firstOrNull { it.marker == APP1 && startsWith(it.data, EXIF_HEADER) } }
                .getOrNull()
            if (exif != null) {
                val patched = Exif.withoutThumbnail(Exif.withOrientation(exif.data, 1))
                // EXIF patří hned za SOI / JFIF (APP0).
                val at = kept.indexOfFirst { it.marker != APP0 }.let { if (it < 0) kept.size else it }
                kept.add(at, Segment(APP1, patched))
            }
        }
        return write(Parsed(kept, parsed.imageData))
    }

    /** Co z citlivých údajů v JPEG je (pro testy a kontrolu výstupu). */
    fun findIdentifying(bytes: ByteArray): Set<String> {
        val found = LinkedHashSet<String>()
        for (s in parse(bytes).segments) {
            when {
                s.marker == APP1 && startsWith(s.data, EXIF_HEADER) -> found += Exif.tags(s.data).mapNotNull { Exif.NAMES[it] }
                s.marker == APP1 -> found += "XMP"
                s.marker == APP13 -> found += "IPTC"
                s.marker == COM -> found += "Comment"
                isIdentifying(s) -> found += "APP${s.marker - APP0}"
            }
        }
        return found
    }

    /** EXIF orientace JPEG (1–8), 1 když chybí nebo soubor není JPEG. */
    fun orientation(bytes: ByteArray): Int = try {
        if (!isJpeg(bytes)) 1
        else parse(bytes).segments.firstOrNull { it.marker == APP1 && startsWith(it.data, EXIF_HEADER) }
            ?.let { Exif.orientation(it.data) } ?: 1
    } catch (_: Exception) {
        1
    }

    const val EXIF_HEADER = "Exif\u0000\u0000"

    internal fun startsWith(data: ByteArray, prefix: String): Boolean =
        data.size >= prefix.length && prefix.indices.all { data[it] == prefix[it].code.toByte() }
}

/** Minimální čtení a úprava EXIF (TIFF) v segmentu APP1 – jen to, co potřebuje [JpegMetadata]. */
object Exif {
    const val TAG_ORIENTATION = 0x0112
    const val TAG_MAKE = 0x010F
    const val TAG_MODEL = 0x0110
    const val TAG_DATETIME = 0x0132
    const val TAG_EXIF_IFD = 0x8769
    const val TAG_GPS_IFD = 0x8825
    const val TAG_DATETIME_ORIGINAL = 0x9003
    const val TAG_SERIAL = 0xA431
    const val TAG_OWNER = 0xA430
    const val TAG_ARTIST = 0x013B

    val NAMES = mapOf(
        TAG_MAKE to "Make", TAG_MODEL to "Model", TAG_DATETIME to "DateTime", TAG_GPS_IFD to "GPS",
        TAG_DATETIME_ORIGINAL to "DateTimeOriginal", TAG_SERIAL to "BodySerialNumber", TAG_OWNER to "CameraOwnerName",
        TAG_ARTIST to "Artist", TAG_ORIENTATION to "Orientation",
    )

    private const val TIFF = 6 // za "Exif\0\0"

    private fun order(d: ByteArray): ByteOrder =
        if (d[TIFF] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN

    private fun buf(d: ByteArray): ByteBuffer = ByteBuffer.wrap(d).order(order(d))

    /** Všechny tagy v IFD0, EXIF IFD a GPS IFD (bez hodnot). */
    fun tags(d: ByteArray): Set<Int> {
        val out = LinkedHashSet<Int>()
        if (d.size < TIFF + 8) return out
        val b = buf(d)
        val visited = HashSet<Int>()
        fun ifd(offset: Int) {
            val at = TIFF + offset
            if (offset <= 0 || at + 2 > d.size || !visited.add(at)) return
            val n = b.getShort(at).toInt() and 0xFFFF
            for (k in 0 until n) {
                val e = at + 2 + 12 * k
                if (e + 12 > d.size) return
                val tag = b.getShort(e).toInt() and 0xFFFF
                out += tag
                if (tag == TAG_EXIF_IFD || tag == TAG_GPS_IFD) ifd(b.getInt(e + 8))
            }
        }
        ifd(b.getInt(TIFF + 4))
        return out
    }

    /** Hodnota tagu Orientation v IFD0 (1–8), jinak null. */
    fun orientation(d: ByteArray): Int? {
        if (d.size < TIFF + 8) return null
        val b = buf(d)
        val at = TIFF + b.getInt(TIFF + 4)
        if (at < TIFF || at + 2 > d.size) return null
        val n = b.getShort(at).toInt() and 0xFFFF
        for (k in 0 until n) {
            val e = at + 2 + 12 * k
            if (e + 12 > d.size) return null
            if ((b.getShort(e).toInt() and 0xFFFF) == TAG_ORIENTATION) {
                return (b.getShort(e + 8).toInt() and 0xFFFF).takeIf { it in 1..8 }
            }
        }
        return null
    }

    /** Kopie EXIF s tagem Orientation nastaveným na [value] (když tag existuje). */
    fun withOrientation(d: ByteArray, value: Int): ByteArray {
        val copy = d.copyOf()
        val b = buf(copy)
        val at = TIFF + b.getInt(TIFF + 4)
        if (at + 2 > copy.size) return copy
        val n = b.getShort(at).toInt() and 0xFFFF
        for (k in 0 until n) {
            val e = at + 2 + 12 * k
            if (e + 12 > copy.size) break
            if ((b.getShort(e).toInt() and 0xFFFF) == TAG_ORIENTATION) b.putShort(e + 8, value.toShort())
        }
        return copy
    }

    /** Kopie EXIF bez odkazu na IFD1 (náhled) – náhled originálu by nebyl anonymizovaný. */
    fun withoutThumbnail(d: ByteArray): ByteArray {
        val copy = d.copyOf()
        val b = buf(copy)
        val at = TIFF + b.getInt(TIFF + 4)
        if (at + 2 > copy.size) return copy
        val n = b.getShort(at).toInt() and 0xFFFF
        val next = at + 2 + 12 * n
        if (next + 4 <= copy.size) b.putInt(next, 0)
        return copy
    }
}

/** Náhodný přístup k souboru pro [Mp4Metadata] (FileChannel v testech, pread/pwrite na Androidu). */
interface RandomIo {
    fun size(): Long

    /** Přečte až [buf].remaining() bajtů od [pos]; vrací počet přečtených. */
    fun read(buf: ByteBuffer, pos: Long): Int

    fun write(buf: ByteBuffer, pos: Long)
}

class ChannelIo(private val ch: FileChannel) : RandomIo {
    override fun size(): Long = ch.size()

    override fun read(buf: ByteBuffer, pos: Long): Int {
        var total = 0
        while (buf.hasRemaining()) {
            val n = ch.read(buf, pos + total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    override fun write(buf: ByteBuffer, pos: Long) {
        var at = pos
        while (buf.hasRemaining()) at += ch.write(buf, at)
    }
}

/**
 * Úklid metadat v hotovém MP4 (od 2.0), na místě a bez změny velikosti souboru:
 * - časy vytvoření/změny v mvhd, tkhd a mdhd se vynulují (žádný čas pořízení),
 * - boxy udta a meta (poloha ©xyz, verze Androidu, výrobce…) se přejmenují na „free“ (přehrávače je přeskočí).
 * Čistě JVM, testované.
 */
object Mp4Metadata {
    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf")
    private val HIDE = setOf("udta", "meta")

    class Report(val hiddenBoxes: Int, val clearedTimes: Int)

    private class Box(val type: String, val start: Long, val size: Long, val headerLen: Int)

    private fun boxes(io: RandomIo, start: Long, end: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = start
        while (pos + 8 <= end) {
            val head = ByteBuffer.allocate(16)
            val n = io.read(head, pos)
            if (n < 8) break
            head.flip()
            var size = head.getInt().toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also { head.get(it) }, Charsets.ISO_8859_1)
            var headerLen = 8
            if (size == 1L) {
                if (n < 16) break
                size = head.getLong()
                headerLen = 16
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerLen || pos + size > end) break
            out += Box(type, pos, size, headerLen)
            pos += size
        }
        return out
    }

    fun sanitize(io: RandomIo): Report {
        var hidden = 0
        var cleared = 0
        fun walk(start: Long, end: Long, depth: Int) {
            for (b in boxes(io, start, end)) {
                val body = b.start + b.headerLen
                when {
                    depth > 0 && b.type in HIDE -> {
                        io.write(ByteBuffer.wrap("free".toByteArray(Charsets.ISO_8859_1)), b.start + 4)
                        hidden++
                    }
                    b.type == "mvhd" || b.type == "tkhd" || b.type == "mdhd" -> if (clearTimes(io, body)) cleared++
                    b.type in CONTAINERS -> walk(body, b.start + b.size, depth + 1)
                }
            }
        }
        walk(0, io.size(), 0)
        return Report(hidden, cleared)
    }

    /** Full box: verze 1 = 64bit časy, jinak 32bit; obojí (vytvoření, změna) na 0. */
    private fun clearTimes(io: RandomIo, body: Long): Boolean {
        val v = ByteBuffer.allocate(1)
        if (io.read(v, body) != 1) return false
        val version = v.get(0).toInt()
        io.write(ByteBuffer.wrap(ByteArray(if (version == 1) 16 else 8)), body + 4)
        return true
    }

    /** Typy boxů do hloubky (pro testy). */
    fun boxTypes(io: RandomIo): List<String> {
        val out = ArrayList<String>()
        fun walk(start: Long, end: Long) {
            for (b in boxes(io, start, end)) {
                out += b.type
                if (b.type in CONTAINERS) walk(b.start + b.headerLen, b.start + b.size)
            }
        }
        walk(0, io.size())
        return out
    }

    /** Čas vytvoření z mvhd (sekundy od 1904), nebo null. Pro testy a kontrolu. */
    fun movieCreationTime(io: RandomIo): Long? {
        val moov = boxes(io, 0, io.size()).firstOrNull { it.type == "moov" } ?: return null
        val mvhd = boxes(io, moov.start + moov.headerLen, moov.start + moov.size).firstOrNull { it.type == "mvhd" } ?: return null
        val b = ByteBuffer.allocate(12)
        io.read(b, mvhd.start + mvhd.headerLen)
        b.flip()
        val version = b.get().toInt()
        b.position(4)
        return if (version == 1) b.getLong() else b.getInt().toLong() and 0xFFFFFFFFL
    }
}
