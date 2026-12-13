package com.example.faceanonymizer

/**
 * Předvolby jedním klepnutím (od 1.9). Předvolba přepíše jen „svoje“ položky nastavení; ostatní
 * (kamera, zvuk, režim spouště, maska, barva) zůstanou. „Vlastní“ vrátí nastavení, které měl uživatel
 * před prvním přepnutím na předvolbu ([PersistedSettings.custom]).
 */
enum class Preset {
    /** Sociální sítě: silné rozmazání, SPZ, 1080p, střední datový tok, kontrola fotky. */
    SOCIAL,

    /** Rychlé: 720p, nízký tok, normální citlivost (detektor jen na každém 2. snímku → plynulejší), bez kontroly a textu. */
    FAST,

    /** Maximální soukromí: celá postava, vysoká citlivost, veškerý text, plné rozmazání celé tváře, kontrola fotky i videa. */
    MAX_PRIVACY,

    /** Vlastní nastavení uživatele. */
    CUSTOM,
}

object Presets {
    const val SOCIAL_INTENSITY = 85
    const val MAX_INTENSITY = 100

    /** Nastavení po klepnutí na předvolbu [preset]. */
    fun apply(preset: Preset, current: PersistedSettings): PersistedSettings {
        // Při odchodu z vlastního nastavení si ho zapamatujeme (aby šlo vrátit volbou „Vlastní“).
        val custom = if (detect(current) == Preset.CUSTOM) current.copy(custom = null) else current.custom
        val a = current.anonymization
        return when (preset) {
            Preset.SOCIAL -> current.copy(
                anonymization = a.copy(
                    mode = AnonymizationMode.BLUR,
                    target = AnonymizationTarget.FACE,
                    intensity = SOCIAL_INTENSITY,
                    textMode = if (a.textMode == TextMode.ALL) TextMode.ALL else TextMode.PLATES,
                    sensitivity = DetectionSensitivity.HIGH,
                    smoothing = true,
                    wholeBody = false,
                    verifyPhoto = true,
                    verifyVideo = false,
                ),
                quality = RecordingQuality.FHD1080,
                bitrate = BitratePreset.MEDIUM,
                custom = custom,
            )
            Preset.FAST -> current.copy(
                anonymization = a.copy(
                    mode = if (a.mode == AnonymizationMode.NONE) AnonymizationMode.BLUR else a.mode,
                    textMode = TextMode.OFF,
                    sensitivity = DetectionSensitivity.NORMAL,
                    smoothing = true,
                    wholeBody = false,
                    verifyPhoto = false,
                    verifyVideo = false,
                ),
                quality = RecordingQuality.HD720,
                bitrate = BitratePreset.LOW,
                custom = custom,
            )
            Preset.MAX_PRIVACY -> current.copy(
                anonymization = a.copy(
                    mode = AnonymizationMode.BLUR,
                    target = AnonymizationTarget.FACE,
                    intensity = MAX_INTENSITY,
                    textMode = TextMode.ALL,
                    sensitivity = DetectionSensitivity.HIGH,
                    smoothing = true,
                    wholeBody = true,
                    verifyPhoto = true,
                    verifyVideo = true,
                    stripMetadata = true,
                ),
                custom = custom,
            )
            Preset.CUSTOM -> {
                val saved = current.custom ?: return current
                // Vrátí uložené vlastní nastavení; kamera a režim spouště zůstanou aktuální.
                saved.copy(frontCamera = current.frontCamera, capture = current.capture, custom = null)
            }
        }
    }

    /** Která předvolba odpovídá nastavení (CUSTOM, když žádná). */
    fun detect(p: PersistedSettings): Preset {
        val a = p.anonymization
        if (a.mode == AnonymizationMode.BLUR && a.target == AnonymizationTarget.FACE && a.intensity == SOCIAL_INTENSITY &&
            a.textMode != TextMode.OFF && a.sensitivity == DetectionSensitivity.HIGH && a.smoothing && !a.wholeBody &&
            a.verifyPhoto && !a.verifyVideo && p.quality == RecordingQuality.FHD1080 && p.bitrate == BitratePreset.MEDIUM
        ) {
            return Preset.SOCIAL
        }
        if (a.mode != AnonymizationMode.NONE && a.textMode == TextMode.OFF && a.sensitivity == DetectionSensitivity.NORMAL &&
            a.smoothing && !a.wholeBody && !a.verifyPhoto && !a.verifyVideo &&
            p.quality == RecordingQuality.HD720 && p.bitrate == BitratePreset.LOW
        ) {
            return Preset.FAST
        }
        if (a.mode == AnonymizationMode.BLUR && a.target == AnonymizationTarget.FACE && a.intensity == MAX_INTENSITY &&
            a.textMode == TextMode.ALL && a.sensitivity == DetectionSensitivity.HIGH && a.smoothing && a.wholeBody &&
            a.verifyPhoto && a.verifyVideo && a.stripMetadata
        ) {
            return Preset.MAX_PRIVACY
        }
        return Preset.CUSTOM
    }
}
