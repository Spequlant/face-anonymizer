package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetsTest {
    private val mine = PersistedSettings(
        anonymization = AnonymizationSettings(mode = AnonymizationMode.EMOJI, intensity = 30, textMode = TextMode.OFF),
        audio = true,
        quality = RecordingQuality.HD720,
        bitrate = BitratePreset.HIGH,
    )

    @Test
    fun eachPresetIsDetectedAfterApplying() {
        for (p in listOf(Preset.SOCIAL, Preset.FAST, Preset.MAX_PRIVACY)) {
            assertEquals(p, Presets.detect(Presets.apply(p, mine)))
        }
        assertEquals(Preset.CUSTOM, Presets.detect(mine))
    }

    @Test
    fun socialMapping() {
        val s = Presets.apply(Preset.SOCIAL, mine)
        assertEquals(AnonymizationMode.BLUR, s.anonymization.mode)
        assertEquals(TextMode.PLATES, s.anonymization.textMode)
        assertEquals(RecordingQuality.FHD1080, s.quality)
        assertEquals(BitratePreset.MEDIUM, s.bitrate)
        assertTrue(s.audio) // zvuk předvolba nemění
    }

    @Test
    fun fastAndMaxMapping() {
        val f = Presets.apply(Preset.FAST, mine)
        assertEquals(DetectionSensitivity.NORMAL, f.anonymization.sensitivity)
        assertEquals(BitratePreset.LOW, f.bitrate)
        assertTrue(!f.anonymization.verifyPhoto && !f.anonymization.verifyVideo)
        assertEquals(AnonymizationMode.EMOJI, f.anonymization.mode) // režim zůstává
        val m = Presets.apply(Preset.MAX_PRIVACY, mine)
        assertTrue(m.anonymization.wholeBody && m.anonymization.verifyVideo)
        assertEquals(TextMode.ALL, m.anonymization.textMode)
        assertEquals(DetectionSensitivity.HIGH, m.anonymization.sensitivity)
    }

    @Test
    fun customIsRememberedAndRestored() {
        val social = Presets.apply(Preset.SOCIAL, mine)
        assertNotNull(social.custom)
        // Přepnutí mezi předvolbami vlastní nastavení nepřepíše.
        val fast = Presets.apply(Preset.FAST, social)
        assertEquals(mine.copy(custom = null), fast.custom)
        val back = Presets.apply(Preset.CUSTOM, fast)
        assertEquals(AnonymizationMode.EMOJI, back.anonymization.mode)
        assertEquals(BitratePreset.HIGH, back.bitrate)
        assertNull(back.custom)
        assertEquals(Preset.CUSTOM, Presets.detect(back))
    }

    @Test
    fun customSnapshotSurvivesCodec() {
        val social = Presets.apply(Preset.SOCIAL, mine)
        val decoded = SettingsCodec.decode(SettingsCodec.encode(social))
        assertEquals(social.anonymization, decoded.anonymization)
        assertEquals(social.custom?.anonymization, decoded.custom?.anonymization)
        assertEquals(social.custom?.bitrate, decoded.custom?.bitrate)
        assertNull(SettingsCodec.decode(SettingsCodec.encode(mine)).custom)
    }
}
