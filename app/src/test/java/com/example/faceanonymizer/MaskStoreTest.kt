package com.example.faceanonymizer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class MaskStoreTest {
    @Test
    fun sampleSizeStaysOneWhenAlreadyWithinLimit() {
        assertEquals(1, MaskStore.sampleSize(1024, 768, MaskStore.MAX_SIDE))
        assertEquals(1, MaskStore.sampleSize(1024, 1024, MaskStore.MAX_SIDE))
        assertEquals(1, MaskStore.sampleSize(1, 1, MaskStore.MAX_SIDE))
    }

    @Test
    fun sampleSizeIsPowerOfTwoThatBringsLongSideNearLimit() {
        assertEquals(2, MaskStore.sampleSize(2048, 1536, MaskStore.MAX_SIDE))
        assertEquals(4, MaskStore.sampleSize(4096, 1024, MaskStore.MAX_SIDE))
        assertEquals(8, MaskStore.sampleSize(8192, 8192, MaskStore.MAX_SIDE))
        // 2047 / 2 = 1023 < 1024 → ještě není třeba zmenšovat na polovinu
        assertEquals(1, MaskStore.sampleSize(2047, 100, MaskStore.MAX_SIDE))
    }

    @Test
    fun sampleSizeRejectsNonPositiveInputs() {
        assertEquals(1, MaskStore.sampleSize(0, 100, 1024))
        assertEquals(1, MaskStore.sampleSize(100, -1, 1024))
        assertEquals(1, MaskStore.sampleSize(100, 100, 0))
    }

    @Test
    fun targetSizeKeepsAspectAndCapsLongSide() {
        assertEquals(1024 to 768, MaskStore.targetSize(1024, 768, MaskStore.MAX_SIDE))
        assertEquals(1024 to 512, MaskStore.targetSize(2048, 1024, MaskStore.MAX_SIDE))
        assertEquals(512 to 1024, MaskStore.targetSize(1000, 2000, MaskStore.MAX_SIDE))
        val (w, h) = MaskStore.targetSize(3000, 1000, MaskStore.MAX_SIDE)
        assertEquals(1024, w)
        assertEquals(341, h)
        assertEquals(1 to 1, MaskStore.targetSize(0, 10, MaskStore.MAX_SIDE))
    }

    @Test
    fun boundsValidIgnoresTheAlwaysNullDecodeReturnWhenOnlyReadingSize() {
        // BitmapFactory s inJustDecodeBounds vrací vždy null; platnost se pozná jen z outWidth/outHeight.
        assertTrue(MaskStore.boundsValid(4000, 3000))
        assertTrue(MaskStore.boundsValid(1, 1))
        assertFalse(MaskStore.boundsValid(-1, 100))
        assertFalse(MaskStore.boundsValid(100, 0))
        assertFalse(MaskStore.boundsValid(0, 0))
    }

    @Test
    fun copyStreamWritesEveryByteIncludingALargeBuffer() {
        val data = ByteArray(200_000) { i -> (i * 13).toByte() }
        val file = File.createTempFile("mask_copy", ".bin")
        try {
            val written = MaskStore.copyStreamToFile(ByteArrayInputStream(data), file)
            assertEquals(data.size.toLong(), written)
            assertArrayEquals(data, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test
    fun copyStreamOfEmptyInputCreatesEmptyFile() {
        val file = File.createTempFile("mask_empty", ".bin")
        try {
            assertEquals(0L, MaskStore.copyStreamToFile(ByteArrayInputStream(ByteArray(0)), file))
            assertEquals(0L, file.length())
        } finally {
            file.delete()
        }
    }

    @Test
    fun existsRequiresARealFile() {
        assertFalse(MaskStore.exists(null))
        assertFalse(MaskStore.exists(""))
        assertFalse(MaskStore.exists("/definitely/missing/mask.png"))
        val file = File.createTempFile("mask_exists", ".png")
        try {
            assertTrue(MaskStore.exists(file.absolutePath))
            file.delete()
            assertFalse(MaskStore.exists(file.absolutePath))
        } finally {
            file.delete()
        }
    }

    @Test
    fun eachImportErrorHasItsOwnMessageResource() {
        val ids = MaskImportError.entries.map { MaskStore.messageRes(it) }
        assertEquals(MaskImportError.entries.size, ids.toSet().size)
        assertEquals(R.string.mask_pick_failed_open, MaskStore.messageRes(MaskImportError.OPEN))
        assertEquals(R.string.mask_pick_failed_decode, MaskStore.messageRes(MaskImportError.DECODE))
        assertEquals(R.string.mask_pick_failed_write, MaskStore.messageRes(MaskImportError.WRITE))
        assertEquals(R.string.mask_pick_failed_memory, MaskStore.messageRes(MaskImportError.MEMORY))
        assertNotEquals(R.string.mask_pick_failed, MaskStore.messageRes(MaskImportError.OPEN))
    }
}
