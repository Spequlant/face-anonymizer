package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.roundToInt

/** Volba rozměru záznamu a kodéru podle schopností zařízení (čistě JVM). */
object EncoderPlanner {
    class Size(val width: Int, val height: Int, val scaledDown: Boolean)

    private val LONG_SIDES = intArrayOf(1920, 1600, 1280, 1024, 854, 640, 480)

    fun align16(value: Int): Int = max(16, (value + 8) / 16 * 16)

    /**
     * Rozměr, který [isSupported] přijme: nejdřív velikost snímku zarovnaná na 16, jinak postupně
     * zmenšované varianty se zachovaným poměrem stran. Null, když nepodporuje nic.
     */
    fun chooseSize(frameWidth: Int, frameHeight: Int, isSupported: (Int, Int) -> Boolean): Size? {
        if (frameWidth <= 0 || frameHeight <= 0) return null
        val w0 = align16(frameWidth)
        val h0 = align16(frameHeight)
        if (isSupported(w0, h0)) return Size(w0, h0, scaledDown = false)
        val longSide = max(frameWidth, frameHeight)
        for (side in LONG_SIDES) {
            if (side >= longSide) continue
            val scale = side / longSide.toFloat()
            val w = align16((frameWidth * scale).roundToInt())
            val h = align16((frameHeight * scale).roundToInt())
            if (isSupported(w, h)) return Size(w, h, scaledDown = true)
        }
        return null
    }

    class CodecCandidate(
        val name: String,
        val hardware: Boolean,
        val supportsSurfaceInput: Boolean,
        val supportsSize: Boolean,
        val supportsFrameRate: Boolean,
        val bitrateMin: Int,
        val bitrateMax: Int,
    )

    /**
     * Kodéry použitelné pro záznam, seřazené podle preference: hardwarové před softwarovými,
     * v rámci skupiny původní pořadí. Vyřadí ty bez Surface vstupu, rozměru nebo 30 FPS.
     */
    fun rankCodecs(candidates: List<CodecCandidate>): List<CodecCandidate> {
        val usable = candidates.filter { it.supportsSurfaceInput && it.supportsSize && it.supportsFrameRate }
        return usable.filter { it.hardware } + usable.filter { !it.hardware }
    }

    /** Poznámka pro uživatele, když se záznam liší od požadované kvality; jinak null. */
    fun downgradeNote(quality: RecordingQuality, actualWidth: Int, actualHeight: Int): String? {
        val actualLong = max(actualWidth, actualHeight)
        return if (actualLong < quality.longSide - 32) "${actualWidth}x$actualHeight" else null
    }
}
