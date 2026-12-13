package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCodecTest {

    private val custom = PersistedSettings(
        anonymization = AnonymizationSettings(
            mode = AnonymizationMode.MASK_IMAGE,
            target = AnonymizationTarget.BOTH,
            intensity = 77,
            color = 0xFFD32F2F.toInt(),
            smoothing = false,
            textMode = TextMode.PLATES,
            maskKind = MaskKind.IMAGE,
            maskEmoji = MaskSet.EMOJIS[2],
            maskImagePath = "/data/user/0/app/files/mask/mask_1.png",
            sensitivity = DetectionSensitivity.NORMAL,
        ),
        audio = true,
        quality = RecordingQuality.FHD1080,
        bitrate = BitratePreset.HIGH,
        frontCamera = false,
        capture = CaptureMode.VIDEO,
    )

    @Test
    fun defaultsRoundTrip() {
        val d = PersistedSettings()
        assertEquals(d, SettingsCodec.decode(SettingsCodec.encode(d)))
    }

    @Test
    fun customSettingsRoundTrip() {
        assertEquals(custom, SettingsCodec.decode(SettingsCodec.encode(custom)))
    }

    @Test
    fun everyModeSurvives() {
        for (mode in AnonymizationMode.values()) {
            val p = custom.copy(anonymization = custom.anonymization.copy(mode = mode))
            assertEquals(mode, SettingsCodec.decode(SettingsCodec.encode(p)).anonymization.mode)
        }
    }

    @Test
    fun emptyStorageGivesDefaults() {
        assertEquals(PersistedSettings(), SettingsCodec.decode(emptyMap<String, Any>()))
    }

    @Test
    fun unknownEnumValuesFallBackToDefaults() {
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.K_MODE to "HOLOGRAM",
                SettingsCodec.K_TARGET to 5,
                SettingsCodec.K_QUALITY to "8K",
                SettingsCodec.K_BITRATE to "",
                SettingsCodec.K_TEXT_MODE to "x",
                SettingsCodec.K_MASK_KIND to "GIF",
                SettingsCodec.K_SENSITIVITY to "EXTREME",
                SettingsCodec.K_CAPTURE to "HOLOGRAM",
            ),
        )
        assertEquals(PersistedSettings(), decoded)
    }

    @Test
    fun captureModeDefaultsToPhotoAndSurvivesRoundTrip() {
        assertEquals(CaptureMode.PHOTO, PersistedSettings().capture)
        assertEquals(CaptureMode.PHOTO, SettingsCodec.decode(emptyMap<String, Any>()).capture)
        val p = PersistedSettings(capture = CaptureMode.VIDEO)
        assertEquals(CaptureMode.VIDEO, SettingsCodec.decode(SettingsCodec.encode(p)).capture)
    }

    @Test
    fun sensitivityDefaultsToHighForPrivacy() {
        assertEquals(DetectionSensitivity.HIGH, PersistedSettings().anonymization.sensitivity)
        // uložení z verze 1.4 klíč nemá → Vysoká
        assertEquals(
            DetectionSensitivity.HIGH,
            SettingsCodec.decode(mapOf(SettingsCodec.K_MODE to "BLUR")).anonymization.sensitivity,
        )
    }

    @Test
    fun sensitivityNormalSurvivesRoundTrip() {
        val p = PersistedSettings(anonymization = AnonymizationSettings(sensitivity = DetectionSensitivity.NORMAL))
        assertEquals(DetectionSensitivity.NORMAL, SettingsCodec.decode(SettingsCodec.encode(p)).anonymization.sensitivity)
    }

    @Test
    fun intensityIsClamped() {
        val high = SettingsCodec.decode(mapOf(SettingsCodec.K_INTENSITY to 500))
        val low = SettingsCodec.decode(mapOf(SettingsCodec.K_INTENSITY to -3))
        assertEquals(100, high.anonymization.intensity)
        assertEquals(0, low.anonymization.intensity)
    }

    @Test
    fun wrongTypesAreIgnored() {
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.K_INTENSITY to "high",
                SettingsCodec.K_COLOR to "red",
                SettingsCodec.K_SMOOTHING to 1,
                SettingsCodec.K_AUDIO to "yes",
                SettingsCodec.K_FRONT to 0,
            ),
        )
        assertEquals(PersistedSettings(), decoded)
    }

    @Test
    fun unknownEmojiAndBlankPathAreSanitized() {
        val decoded = SettingsCodec.decode(
            mapOf(SettingsCodec.K_MASK_EMOJI to "💩", SettingsCodec.K_MASK_PATH to "  "),
        )
        assertEquals(MaskSet.DEFAULT_EMOJI, decoded.anonymization.maskEmoji)
        assertNull(decoded.anonymization.maskImagePath)
    }

    @Test
    fun nullPathIsNotStored() {
        val encoded = SettingsCodec.encode(PersistedSettings())
        assertFalse(encoded.containsKey(SettingsCodec.K_MASK_PATH))
        assertTrue(encoded[SettingsCodec.K_SMOOTHING] as Boolean)
        assertEquals(RecordingQuality.HD720.name, encoded[SettingsCodec.K_QUALITY])
    }

    @Test
    fun audioIsOffByDefault() {
        assertFalse(PersistedSettings().audio)
    }

    @Test
    fun wholeBodyDefaultsOffAndSurvivesRoundTrip() {
        assertFalse(AnonymizationSettings().wholeBody)
        assertFalse(SettingsCodec.decode(emptyMap<String, Any>()).anonymization.wholeBody)
        val p = PersistedSettings(anonymization = AnonymizationSettings(wholeBody = true))
        assertTrue(SettingsCodec.decode(SettingsCodec.encode(p)).anonymization.wholeBody)
        assertFalse(SettingsCodec.decode(mapOf(SettingsCodec.K_WHOLE_BODY to "yes")).anonymization.wholeBody)
    }

    @Test
    fun verificationDefaultsAndRoundTrip() {
        // Fotka: kontrola ve výchozím stavu zapnutá; video: vypnutá (výrazně pomalejší).
        assertTrue(AnonymizationSettings().verifyPhoto)
        assertFalse(AnonymizationSettings().verifyVideo)
        val decodedDefaults = SettingsCodec.decode(emptyMap<String, Any>()).anonymization
        assertTrue(decodedDefaults.verifyPhoto)
        assertFalse(decodedDefaults.verifyVideo)
        val p = PersistedSettings(anonymization = AnonymizationSettings(verifyPhoto = false, verifyVideo = true))
        val back = SettingsCodec.decode(SettingsCodec.encode(p)).anonymization
        assertFalse(back.verifyPhoto)
        assertTrue(back.verifyVideo)
        assertTrue(SettingsCodec.decode(mapOf(SettingsCodec.K_VERIFY_PHOTO to 1)).anonymization.verifyPhoto)
    }
}
