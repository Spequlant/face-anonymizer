package com.example.faceanonymizer

import kotlin.math.roundToInt

/** Kvalita záznamu: cílové rozlišení analýzy (a tím i souboru). Delší strana × kratší strana. */
enum class RecordingQuality(val longSide: Int, val shortSide: Int, val label: String) {
    HD720(1280, 720, "720p"),
    FHD1080(1920, 1080, "1080p"),
}

/** Předvolba datového toku: bitů na pixel a snímek při 30 FPS. */
enum class BitratePreset(val bitsPerPixel: Float) {
    LOW(0.08f),
    MEDIUM(0.15f),
    HIGH(0.25f),
}

/** Parametry záznamu (čistě JVM). */
object RecordingConfig {
    /** Konstantní snímková frekvence záznamu. */
    const val FPS = 30
    const val MIN_BITRATE = 1_000_000
    const val MAX_BITRATE = 25_000_000

    /** Datový tok pro rozměry a předvolbu; 720p/střední ≈ 4,1 Mb/s (jako v 1.3), 1080p/vysoká ≈ 15,7 Mb/s. */
    fun bitrate(width: Int, height: Int, preset: BitratePreset, fps: Int = FPS): Int =
        (width.toLong() * height * fps * preset.bitsPerPixel)
            .roundToInt()
            .coerceIn(MIN_BITRATE, MAX_BITRATE)

    /** Datový tok omezený rozsahem podporovaným kodérem. */
    fun clampBitrate(bitrate: Int, codecMin: Int, codecMax: Int): Int =
        if (codecMax < codecMin) bitrate else bitrate.coerceIn(codecMin, codecMax)
}
