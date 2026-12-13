package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Čistá logika konfigurace offline zpracování videa (bez Androidu, testovatelná na JVM):
 * rotace, rozměry, bitrate, mapování souřadnic a pojmenování výstupu.
 */
object OfflineConfig {
    /** Strop výstupu 1080p: delší strana ≤ 1920, kratší ≤ 1080 (na výšku i na šířku). */
    const val MAX_LONG_SIDE = 1920
    const val MAX_SHORT_SIDE = 1080

    const val MIN_BITRATE = 2_000_000
    const val MAX_BITRATE = 25_000_000
    const val DEFAULT_FPS = 30

    // Konstanty MediaFormat / MediaCodecInfo (opsané, aby šly použít v JVM testech).
    const val TRANSFER_ST2084 = 6
    const val TRANSFER_HLG = 7
    const val HEVC_MAIN10 = 0x2
    const val HEVC_MAIN10_HDR10 = 0x1000
    const val HEVC_MAIN10_HDR10_PLUS = 0x2000
    const val VP9_PROFILE2 = 0x4
    const val VP9_PROFILE3 = 0x8
    const val VP9_PROFILE2_HDR = 0x1000
    const val AV1_MAIN10 = 0x2

    /** Rotace z metadat videa do {0, 90, 180, 270} (po směru hodinových ručiček při zobrazení). */
    fun normalizeRotation(degrees: Int): Int {
        val snapped = (degrees / 90.0).roundToInt() * 90
        return ((snapped % 360) + 360) % 360
    }

    /** Rozměry po otočení do vzpřímené podoby. */
    fun uprightSize(codedWidth: Int, codedHeight: Int, rotation: Int): Pair<Int, Int> =
        if (rotation == 90 || rotation == 270) codedHeight to codedWidth else codedWidth to codedHeight

    /** Výstupní rozměry: max. 1080p, sudé hodnoty, poměr stran zachován, nikdy se nezvětšuje. */
    fun outputSize(uprightWidth: Int, uprightHeight: Int): Pair<Int, Int> {
        require(uprightWidth > 0 && uprightHeight > 0) { "Invalid video dimensions." }
        val longSide = max(uprightWidth, uprightHeight)
        val shortSide = min(uprightWidth, uprightHeight)
        val scale = min(1f, min(MAX_LONG_SIDE.toFloat() / longSide, MAX_SHORT_SIDE.toFloat() / shortSide))
        return even((uprightWidth * scale).roundToInt()) to even((uprightHeight * scale).roundToInt())
    }

    fun even(value: Int): Int = max(2, value and 1.inv())

    /** Zarovnání na násobek 16 (záloha, když kodér nepodporuje sudé rozměry). */
    fun align16(value: Int): Int = max(16, (value + 8) / 16 * 16)

    /** Snímková frekvence zdroje (nebo výchozí 30), v rozsahu 1–120. */
    fun frameRate(sourceFps: Float?): Int {
        val fps = sourceFps?.takeIf { it > 0f && it.isFinite() } ?: return DEFAULT_FPS
        return fps.roundToInt().coerceIn(1, 120)
    }

    /**
     * Bitrate výstupu: ~0,12 bit/px/snímek, ne méně než zdroj (pokud je znám); 2–25 Mb/s.
     * Zdroj bývá HEVC a H.264 potřebuje na stejnou kvalitu víc, proto se bere maximum.
     */
    fun bitrate(width: Int, height: Int, fps: Int, sourceBitrate: Int?): Int {
        val estimated = width.toLong() * height * fps * 12 / 100
        val base = max(estimated, (sourceBitrate ?: 0).toLong())
        return base.coerceIn(MIN_BITRATE.toLong(), MAX_BITRATE.toLong()).toInt()
    }

    /**
     * Zdrojová souřadnice dekódovaného (nerotovaného) snímku cw×ch pro bod ([pu], [pv])
     * ve vzpřímeném snímku. Rotace je ve směru hodinových ručiček (KEY_ROTATION).
     */
    fun sourceX(pu: Int, pv: Int, cw: Int, ch: Int, rotation: Int): Int = when (rotation) {
        90 -> pv
        180 -> cw - 1 - pu
        270 -> cw - 1 - pv
        else -> pu
    }

    fun sourceY(pu: Int, pv: Int, cw: Int, ch: Int, rotation: Int): Int = when (rotation) {
        90 -> ch - 1 - pu
        180 -> ch - 1 - pv
        270 -> pu
        else -> pv
    }

    fun isHdrTransfer(transfer: Int?): Boolean = transfer == TRANSFER_ST2084 || transfer == TRANSFER_HLG

    /** 10bitové profily (HDR i SDR 10 bit), které offline pipeline (8bitové YUV) nezvládne. */
    fun isTenBitProfile(mime: String?, profile: Int?): Boolean {
        if (mime == null || profile == null) return false
        return when (mime.lowercase()) {
            "video/hevc" -> profile == HEVC_MAIN10 || profile == HEVC_MAIN10_HDR10 || profile == HEVC_MAIN10_HDR10_PLUS
            "video/x-vnd.on2.vp9" -> profile == VP9_PROFILE2 || profile == VP9_PROFILE3 || profile == VP9_PROFILE2_HDR
            "video/av01" -> profile == AV1_MAIN10
            else -> false
        }
    }

    /**
     * Neutrální název výstupu (od 2.0, při „Odstranit metadata“): jen čas zpracování, nic z názvu zdroje
     * (ten často nese čas pořízení, model telefonu nebo jméno).
     */
    fun neutralName(stamp: String, ext: String): String = "FaceAnonymizer_$stamp.$ext"

    /** Základ názvu výstupu z názvu zdroje: bez přípony a bez nebezpečných znaků, max. 60 znaků. */
    fun outputName(sourceDisplayName: String?, fallbackStamp: String): String {
        val withoutExt = sourceDisplayName?.substringBeforeLast('.', sourceDisplayName).orEmpty()
        val cleaned = withoutExt
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_', '.', '-')
            .take(60)
        val base = cleaned.ifEmpty { "video_$fallbackStamp" }
        return "${base}_anon.mp4"
    }
}
