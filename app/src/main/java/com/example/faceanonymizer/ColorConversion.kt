package com.example.faceanonymizer

import kotlin.math.roundToInt

/** Barevný standard YUV (koeficienty Kr, Kb). */
enum class ColorStandard(val kr: Float, val kb: Float) {
    BT601(0.299f, 0.114f),
    BT709(0.2126f, 0.0722f),
    BT2020(0.2627f, 0.0593f),
    ;

    companion object {
        // Kódy z MediaFormat.COLOR_STANDARD_*.
        const val CODE_BT709 = 1
        const val CODE_BT601_PAL = 2
        const val CODE_BT601_NTSC = 4
        const val CODE_BT2020 = 6
        const val RANGE_FULL = 1

        /** Standard z formátu dekodéru; bez údaje se HD (≥ 720 řádků) bere jako BT.709, SD jako BT.601. */
        fun fromCode(code: Int?, width: Int, height: Int): ColorStandard = when (code) {
            CODE_BT709 -> BT709
            CODE_BT601_PAL, CODE_BT601_NTSC -> BT601
            CODE_BT2020 -> BT2020
            else -> if (height >= 720 || width > 1024) BT709 else BT601
        }

        fun isFullRange(rangeCode: Int?): Boolean = rangeCode == RANGE_FULL
    }
}

/**
 * Převod YUV 4:2:0 (roviny z `Image`) na ARGB s rotací a změnou měřítka v jednom průchodu
 * (nejbližší soused). Čistá logika nad poli bajtů, testovatelná na JVM.
 */
class YuvToArgb(val standard: ColorStandard, val fullRange: Boolean) {
    private val lutY = IntArray(256)
    private val lutRv = IntArray(256)
    private val lutGu = IntArray(256)
    private val lutGv = IntArray(256)
    private val lutBu = IntArray(256)

    init {
        val kr = standard.kr
        val kb = standard.kb
        val kg = 1f - kr - kb
        val yScale = if (fullRange) 1f else 255f / 219f
        val cScale = if (fullRange) 1f else 255f / 224f
        val yOffset = if (fullRange) 0 else 16
        val rv = 2f * (1f - kr)
        val bu = 2f * (1f - kb)
        val gu = -(kb / kg) * bu
        val gv = -(kr / kg) * rv
        for (i in 0..255) {
            lutY[i] = ((i - yOffset) * yScale * FIX).roundToInt()
            val c = (i - 128) * cScale
            lutRv[i] = (c * rv * FIX).roundToInt()
            lutGu[i] = (c * gu * FIX).roundToInt()
            lutGv[i] = (c * gv * FIX).roundToInt()
            lutBu[i] = (c * bu * FIX).roundToInt()
        }
    }

    /**
     * @param cropLeft,cropTop,cropW,cropH výřez dekódovaného snímku (Image.cropRect)
     * @param rotation 0/90/180/270 po směru hodinových ručiček
     * @param out pole [dstW]*[dstH] ARGB (neprůhledné)
     */
    fun convert(
        y: ByteArray, yRowStride: Int, yPixelStride: Int,
        u: ByteArray, v: ByteArray, uvRowStride: Int, uvPixelStride: Int,
        cropLeft: Int, cropTop: Int, cropW: Int, cropH: Int,
        rotation: Int, dstW: Int, dstH: Int,
        out: IntArray,
    ) {
        val (uw, uh) = OfflineConfig.uprightSize(cropW, cropH, rotation)
        val xMap = IntArray(dstW) { ((it + 0.5f) * uw / dstW).toInt().coerceIn(0, uw - 1) }
        val yMap = IntArray(dstH) { ((it + 0.5f) * uh / dstH).toInt().coerceIn(0, uh - 1) }
        var o = 0
        for (dv in 0 until dstH) {
            val pv = yMap[dv]
            for (du in 0 until dstW) {
                val pu = xMap[du]
                val sx = OfflineConfig.sourceX(pu, pv, cropW, cropH, rotation)
                val sy = OfflineConfig.sourceY(pu, pv, cropW, cropH, rotation)
                val ax = cropLeft + sx
                val ay = cropTop + sy
                val yy = lutY[y[ay * yRowStride + ax * yPixelStride].toInt() and 0xFF]
                val cIndex = (ay shr 1) * uvRowStride + (ax shr 1) * uvPixelStride
                val uu = u[cIndex].toInt() and 0xFF
                val vv = v[cIndex].toInt() and 0xFF
                var r = (yy + lutRv[vv] + HALF) shr 16
                var g = (yy + lutGu[uu] + lutGv[vv] + HALF) shr 16
                var b = (yy + lutBu[uu] + HALF) shr 16
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255
                out[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    companion object {
        private const val FIX = 65536
        private const val HALF = 32768
    }
}

/** Převod ARGB na planární Y, U, V (4:2:0, střední hodnota 2×2 bloku pro chroma). */
class ArgbToYuv(val standard: ColorStandard, val fullRange: Boolean) {
    private val yR: Int
    private val yG: Int
    private val yB: Int
    private val cbR: Int
    private val cbG: Int
    private val cbB: Int
    private val crR: Int
    private val crG: Int
    private val crB: Int
    private val yOffset: Int

    init {
        val kr = standard.kr
        val kb = standard.kb
        val kg = 1f - kr - kb
        val yS = if (fullRange) 1f else 219f / 255f
        val cS = if (fullRange) 1f else 224f / 255f
        yOffset = if (fullRange) 0 else 16
        yR = (kr * yS * FIX).roundToInt()
        yG = (kg * yS * FIX).roundToInt()
        yB = (kb * yS * FIX).roundToInt()
        cbR = (-kr / (2f * (1f - kb)) * cS * FIX).roundToInt()
        cbG = (-kg / (2f * (1f - kb)) * cS * FIX).roundToInt()
        cbB = (0.5f * cS * FIX).roundToInt()
        crR = (0.5f * cS * FIX).roundToInt()
        crG = (-kg / (2f * (1f - kr)) * cS * FIX).roundToInt()
        crB = (-kb / (2f * (1f - kr)) * cS * FIX).roundToInt()
    }

    /**
     * @param argb pixely w×h; @param outY w*h bajtů; @param outU,outV ((w+1)/2)*((h+1)/2) bajtů
     */
    fun convert(argb: IntArray, w: Int, h: Int, outY: ByteArray, outU: ByteArray, outV: ByteArray) {
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        for (j in 0 until h) {
            val row = j * w
            for (i in 0 until w) {
                val p = argb[row + i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val yv = ((yR * r + yG * g + yB * b + HALF) shr 16) + yOffset
                outY[row + i] = yv.coerceIn(0, 255).toByte()
            }
        }
        for (cj in 0 until ch) {
            for (ci in 0 until cw) {
                var sr = 0
                var sg = 0
                var sb = 0
                var n = 0
                for (dj in 0..1) {
                    val j = cj * 2 + dj
                    if (j >= h) continue
                    for (di in 0..1) {
                        val i = ci * 2 + di
                        if (i >= w) continue
                        val p = argb[j * w + i]
                        sr += (p shr 16) and 0xFF
                        sg += (p shr 8) and 0xFF
                        sb += p and 0xFF
                        n++
                    }
                }
                val r = sr / n
                val g = sg / n
                val b = sb / n
                val cb = ((cbR * r + cbG * g + cbB * b + HALF) shr 16) + 128
                val cr = ((crR * r + crG * g + crB * b + HALF) shr 16) + 128
                outU[cj * cw + ci] = cb.coerceIn(0, 255).toByte()
                outV[cj * cw + ci] = cr.coerceIn(0, 255).toByte()
            }
        }
    }

    companion object {
        private const val FIX = 65536
        private const val HALF = 32768
    }
}
