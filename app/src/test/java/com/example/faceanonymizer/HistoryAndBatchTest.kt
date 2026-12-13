package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Historie, nastavení v jednom řádku, dávka a sdílení (2.0). */
class HistoryAndBatchTest {
    private fun entry(id: Long, source: String? = "content://media/picker/0/x/1", origin: HistoryOrigin = HistoryOrigin.GALLERY) =
        HistoryEntry(
            id = id, timeMs = 1_764_000_000_000L + id, video = id % 2 == 0L,
            outputUri = "content://media/external/video/media/$id", sourceUri = source, origin = origin,
            settings = SettingsLine.encode(AnonymizationSettings(mode = AnonymizationMode.PIXELATE, voice = VoiceEffect.DEEP)),
            location = "Movies/FaceAnonymizer/FaceAnonymizer_$id.mp4",
        )

    @Test
    fun codecRoundTripIncludingSpecialCharacters() {
        val tricky = entry(3).copy(location = "a\tb\nc\\d", sourceUri = null, origin = HistoryOrigin.CAMERA)
        val list = listOf(entry(1), entry(2, origin = HistoryOrigin.SHARE), tricky)
        val decoded = HistoryCodec.decode(HistoryCodec.encode(list))
        assertEquals(list, decoded)
        assertFalse(decoded[2].canReExport)
        assertTrue(decoded[0].canReExport)
    }

    @Test
    fun codecRejectsUnknownVersionAndBrokenLines() {
        assertTrue(HistoryCodec.decode("v9\n1\t2\tV\tx\t\tGALLERY\t\tl").isEmpty())
        assertTrue(HistoryCodec.decode(null).isEmpty())
        val text = HistoryCodec.encode(listOf(entry(1))) + "garbage\n\tnot\ta\tnumber\n"
        assertEquals(1, HistoryCodec.decode(text).size)
    }

    @Test
    fun storeAddRemoveReplaceClear() {
        val dir = createTempDir("hist")
        try {
            val store = HistoryStore(File(dir, HistoryStore.FILE_NAME))
            assertTrue(store.load().isEmpty())
            store.add(entry(1)); store.add(entry(2)); store.add(entry(3))
            assertEquals(listOf(3L, 2L, 1L), store.load().map { it.id }) // nejnovější první
            store.add(entry(2))
            assertEquals(listOf(2L, 3L, 1L), store.load().map { it.id }) // bez duplicit
            store.replaceOutput(entry(3).outputUri, "content://new", "Movies/new.mp4")
            assertEquals("content://new", store.load().first { it.id == 3L }.outputUri)
            store.remove(2)
            assertEquals(listOf(3L, 1L), store.load().map { it.id })
            assertFalse(File(dir, HistoryStore.FILE_NAME + ".tmp").exists())
            store.clear()
            assertTrue(store.load().isEmpty())
            assertFalse(File(dir, HistoryStore.FILE_NAME).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeKeepsAtMostMaxEntries() {
        val dir = createTempDir("hist")
        try {
            val store = HistoryStore(File(dir, HistoryStore.FILE_NAME))
            for (i in 1..(HistoryStore.MAX_ENTRIES + 5)) store.add(entry(i.toLong()))
            val loaded = store.load()
            assertEquals(HistoryStore.MAX_ENTRIES, loaded.size)
            assertEquals((HistoryStore.MAX_ENTRIES + 5).toLong(), loaded.first().id)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun idsAreUniqueAndIncreasing() {
        val ids = List(50) { HistoryStore.newId(1000L) }
        assertEquals(50, ids.toSet().size)
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun settingsLineRoundTrip() {
        val s = AnonymizationSettings(
            mode = AnonymizationMode.EYE_BAR, voice = VoiceEffect.HIGHER, stripMetadata = false,
            wholeBody = true, textMode = TextMode.ALL, comparePhoto = true,
        )
        val line = SettingsLine.encode(s)
        val back = SettingsLine.decode(line)
        assertEquals(s.mode, back.mode)
        assertEquals(VoiceEffect.HIGHER, back.voice)
        assertFalse(back.stripMetadata)
        assertTrue(back.wholeBody)
        assertEquals(TextMode.ALL, back.textMode)
        assertFalse(line.contains('\t') || line.contains('\n'))
        // Prázdný / poškozený řádek = výchozí nastavení (metadata se odstraňují).
        assertTrue(SettingsLine.decode("").stripMetadata)
        assertTrue(SettingsLine.decode("x,=,mode=q,strip_metadata").stripMetadata)
        assertEquals(VoiceEffect.OFF, SettingsLine.decode(null).voice)
    }

    @Test
    fun defaultsStripMetadataAndNoVoice() {
        val d = AnonymizationSettings()
        assertTrue(d.stripMetadata)
        assertEquals(VoiceEffect.OFF, d.voice)
        assertFalse(d.comparePhoto)
        assertTrue(SettingsCodec.ANONYMIZATION_KEYS.isNotEmpty())
    }

    @Test
    fun batchOverallProgress() {
        assertEquals(0.5f, BatchMath.overall(0, 1, 0.5f), 1e-6f)
        assertEquals(-1f, BatchMath.overall(0, 1, -1f), 1e-6f)
        assertEquals(0.25f, BatchMath.overall(1, 4, 0f), 1e-6f)
        assertEquals(0.375f, BatchMath.overall(1, 4, 0.5f), 1e-6f)
        assertEquals(0.5f, BatchMath.overall(2, 4, -1f), 1e-6f) // příprava položky = začátek
        assertEquals(1f, BatchMath.overall(9, 4, 1f), 1e-6f)
    }

    @Test
    fun batchKindsAndCounts() {
        assertEquals(true, BatchMath.isVideo("video/mp4"))
        assertEquals(false, BatchMath.isVideo("image/heic"))
        assertNull(BatchMath.isVideo("application/pdf"))
        assertNull(BatchMath.isVideo(null))
        assertEquals(Triple(2, 1, 2), BatchMath.countsOf(listOf(true, false, true), 5))
        assertEquals(Triple(0, 0, 0), BatchMath.countsOf(emptyList(), 0))
    }

    @Test
    fun shareMimeForMixedResults() {
        assertEquals("image/jpeg", ShareMime.common(listOf("image/jpeg", "image/jpeg")))
        assertEquals("video/mp4", ShareMime.common(listOf("video/mp4")))
        assertEquals("image/*", ShareMime.common(listOf("image/jpeg", "image/png")))
        assertEquals("*/*", ShareMime.common(listOf("image/jpeg", "video/mp4")))
    }

    @Test
    fun neutralOutputName() {
        assertEquals("FaceAnonymizer_20261205_010203.mp4", OfflineConfig.neutralName("20261205_010203", "mp4"))
    }
}
