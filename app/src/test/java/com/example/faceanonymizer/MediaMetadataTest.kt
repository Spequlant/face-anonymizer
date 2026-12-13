package com.example.faceanonymizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Odstranění metadat (2.0): syntetický JPEG s EXIF (GPS, Make, Model…) a syntetické MP4. */
class MediaMetadataTest {
    // ------------------------------------------------------------------ JPEG

    private fun entry(b: ByteBuffer, tag: Int, type: Int, count: Int, value: Int) {
        b.putShort(tag.toShort()); b.putShort(type.toShort()); b.putInt(count); b.putInt(value)
    }

    private fun ascii4(s: String): Int = ByteBuffer.wrap(s.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int

    /** EXIF: IFD0 (Make, Model, Orientation=6, EXIF, GPS) → EXIF IFD (DateTimeOriginal), GPS IFD, IFD1 (náhled). */
    private fun exifSegment(): ByteArray {
        val tiff = ByteBuffer.allocate(116).order(ByteOrder.LITTLE_ENDIAN)
        tiff.put('I'.code.toByte()); tiff.put('I'.code.toByte()); tiff.putShort(42); tiff.putInt(8)
        tiff.putShort(5)
        entry(tiff, Exif.TAG_MAKE, 2, 4, ascii4("Abc\u0000"))
        entry(tiff, Exif.TAG_MODEL, 2, 4, ascii4("Xyz\u0000"))
        entry(tiff, Exif.TAG_ORIENTATION, 3, 1, 6)
        entry(tiff, Exif.TAG_EXIF_IFD, 4, 1, 74)
        entry(tiff, Exif.TAG_GPS_IFD, 4, 1, 92)
        tiff.putInt(110) // IFD1 = náhled
        tiff.putShort(1); entry(tiff, Exif.TAG_DATETIME_ORIGINAL, 2, 4, ascii4("2026")); tiff.putInt(0)
        tiff.putShort(1); entry(tiff, 0x0002, 5, 1, 0); tiff.putInt(0) // GPSLatitude
        tiff.putShort(0); tiff.putInt(0)
        return JpegMetadata.EXIF_HEADER.toByteArray(Charsets.ISO_8859_1) + tiff.array()
    }

    private fun seg(out: ByteArrayOutputStream, marker: Int, data: ByteArray) {
        out.write(0xFF); out.write(marker)
        val len = data.size + 2
        out.write(len shr 8); out.write(len and 0xFF)
        out.write(data)
    }

    private val scan = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 8, 1, 1, 0, 0, 0x3F, 0, 0x12, 0x34, 0x56, 0xFF.toByte(), 0xD9.toByte())

    private fun jpeg(withMetadata: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8)
        seg(out, 0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        if (withMetadata) {
            seg(out, 0xE1, exifSegment())
            seg(out, 0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".toByteArray(Charsets.ISO_8859_1))
            seg(out, 0xED, "Photoshop 3.0\u0000IPTC".toByteArray(Charsets.ISO_8859_1))
            seg(out, 0xFE, "secret comment".toByteArray())
            seg(out, 0xE4, "vendor".toByteArray())
        }
        seg(out, 0xE2, "ICC_PROFILE\u0000\u0001\u0001profile".toByteArray(Charsets.ISO_8859_1))
        seg(out, 0xEE, "Adobe\u0000\u0064\u0000\u0000\u0000\u0000\u0001".toByteArray(Charsets.ISO_8859_1))
        seg(out, 0xDB, ByteArray(65) { 1 })
        out.write(scan)
        return out.toByteArray()
    }

    private fun exifOf(bytes: ByteArray): ByteArray? =
        JpegMetadata.parse(bytes).segments.firstOrNull { it.marker == 0xE1 && JpegMetadata.startsWith(it.data, JpegMetadata.EXIF_HEADER) }?.data

    private fun orientation(exif: ByteArray): Int {
        val b = ByteBuffer.wrap(exif).order(ByteOrder.LITTLE_ENDIAN)
        val at = 6 + b.getInt(10)
        val n = b.getShort(at).toInt()
        for (k in 0 until n) {
            val e = at + 2 + 12 * k
            if (b.getShort(e).toInt() == Exif.TAG_ORIENTATION) return b.getShort(e + 8).toInt()
        }
        return -1
    }

    private fun nextIfd(exif: ByteArray): Int {
        val b = ByteBuffer.wrap(exif).order(ByteOrder.LITTLE_ENDIAN)
        val at = 6 + b.getInt(10)
        val n = b.getShort(at).toInt()
        return b.getInt(at + 2 + 12 * n)
    }

    @Test
    fun syntheticSourceReallyContainsIdentifyingData() {
        val found = JpegMetadata.findIdentifying(jpeg(withMetadata = true))
        for (k in listOf("Make", "Model", "GPS", "DateTimeOriginal", "XMP", "IPTC", "Comment", "APP4")) {
            assertTrue("$k in $found", k in found)
        }
    }

    @Test
    fun stripRemovesGpsMakeModelAndEverythingIdentifying() {
        val src = jpeg(withMetadata = true)
        val out = JpegMetadata.strip(src)
        assertTrue(JpegMetadata.findIdentifying(out).toString(), JpegMetadata.findIdentifying(out).isEmpty())
        assertEquals(null, exifOf(out))
        val markers = JpegMetadata.parse(out).segments.map { it.marker }
        // JFIF, ICC profil, Adobe (barvy) a tabulky kvantizace zůstávají.
        assertEquals(listOf(0xE0, 0xE2, 0xEE, 0xDB), markers)
        // Obrazová data beze změny.
        assertArrayEquals(scan, out.copyOfRange(out.size - scan.size, out.size))
        // Bez metadat je výsledek totožný se „syntetickým čistým“ JPEG.
        assertArrayEquals(jpeg(withMetadata = false), out)
    }

    @Test
    fun keepExifResetsOrientationAndDropsThumbnail() {
        val src = jpeg(withMetadata = true)
        val fresh = jpeg(withMetadata = false)
        val out = JpegMetadata.strip(fresh, keepExifFrom = src)
        val exif = exifOf(out)!!
        assertEquals(6, orientation(exifOf(src)!!))
        assertEquals(1, orientation(exif))
        assertEquals(0, nextIfd(exif))
        assertTrue(nextIfd(exifOf(src)!!) != 0)
        // EXIF hned za JFIF; XMP / IPTC / komentář se nepřenáší.
        assertEquals(listOf(0xE0, 0xE1, 0xE2, 0xEE, 0xDB), JpegMetadata.parse(out).segments.map { it.marker })
        val found = JpegMetadata.findIdentifying(out)
        assertFalse("XMP" in found || "IPTC" in found || "Comment" in found)
    }

    @Test
    fun orientationIsReadFromExif() {
        assertEquals(6, JpegMetadata.orientation(jpeg(withMetadata = true)))
        assertEquals(1, JpegMetadata.orientation(jpeg(withMetadata = false)))
        assertEquals(1, JpegMetadata.orientation(byteArrayOf(1, 2, 3)))
        assertEquals(1, JpegMetadata.orientation(JpegMetadata.strip(jpeg(withMetadata = false), jpeg(withMetadata = true))))
    }

    @Test
    fun keepExifFromNonJpegIsIgnored() {
        val out = JpegMetadata.strip(jpeg(withMetadata = true), keepExifFrom = byteArrayOf(1, 2, 3, 4))
        assertTrue(JpegMetadata.findIdentifying(out).isEmpty())
    }

    @Test
    fun exifTagScanFollowsSubIfds() {
        val tags = Exif.tags(exifSegment())
        assertTrue(Exif.TAG_DATETIME_ORIGINAL in tags)
        assertTrue(0x0002 in tags)
    }

    // ------------------------------------------------------------------ MP4

    private fun box(type: String, body: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(8 + body.size)
        b.putInt(8 + body.size); b.put(type.toByteArray(Charsets.ISO_8859_1)); b.put(body)
        return b.array()
    }

    private fun fullBoxV0(creation: Long): ByteArray =
        ByteBuffer.allocate(100).apply { putInt(0); putInt(creation.toInt()); putInt(creation.toInt() + 5); putInt(1000) }.array()

    private fun fullBoxV1(creation: Long): ByteArray =
        ByteBuffer.allocate(36).apply { putInt(0x01000000); putLong(creation); putLong(creation + 5); putInt(1000) }.array()

    private val mdatPayload = ByteArray(64) { (it * 7).toByte() }

    private fun mp4(): ByteArray {
        val created = 3_700_000_000L
        val udtaGps = box("udta", box("\u00A9xyz", "+50.0755+014.4378/".toByteArray()))
        val trak = box(
            "trak",
            box("tkhd", fullBoxV0(created)) + box("mdia", box("mdhd", fullBoxV1(created)) + box("hdlr", ByteArray(24))) +
                box("meta", ByteArray(12)),
        )
        val moov = box("moov", box("mvhd", fullBoxV0(created)) + trak + udtaGps)
        return box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(Charsets.ISO_8859_1)) + moov + box("mdat", mdatPayload)
    }

    private fun <T> withFile(bytes: ByteArray, block: (RandomIo, File) -> T): T {
        val f = File.createTempFile("meta", ".mp4")
        try {
            f.writeBytes(bytes)
            return RandomAccessFile(f, "rw").use { raf -> block(ChannelIo(raf.channel), f) }
        } finally {
            f.delete()
        }
    }

    @Test
    fun mp4SanitizeHidesUserDataAndZeroesTimes() {
        val src = mp4()
        withFile(src) { io, file ->
            assertTrue("udta" in Mp4Metadata.boxTypes(io))
            assertEquals(3_700_000_000L, Mp4Metadata.movieCreationTime(io))
            val report = Mp4Metadata.sanitize(io)
            assertEquals(2, report.hiddenBoxes) // moov/udta + trak/meta
            assertEquals(3, report.clearedTimes) // mvhd, tkhd, mdhd
            val types = Mp4Metadata.boxTypes(io)
            assertFalse(types.toString(), "udta" in types || "meta" in types)
            assertEquals(0L, Mp4Metadata.movieCreationTime(io))
            val out = file.readBytes()
            assertEquals(src.size, out.size)
            assertArrayEquals(mdatPayload, out.copyOfRange(out.size - mdatPayload.size, out.size))
            // Souřadnice ve skrytém boxu už nejsou adresovatelné jako udta (přehrávače „free“ přeskakují).
            assertTrue(types.count { it == "free" } == 2)
        }
    }

    @Test
    fun mp4SanitizeIsIdempotentAndToleratesGarbage() {
        withFile(mp4()) { io, _ ->
            Mp4Metadata.sanitize(io)
            val again = Mp4Metadata.sanitize(io)
            assertEquals(0, again.hiddenBoxes)
        }
        withFile(ByteArray(30) { 0x7F }) { io, _ ->
            val r = Mp4Metadata.sanitize(io)
            assertEquals(0, r.hiddenBoxes)
        }
    }
}
