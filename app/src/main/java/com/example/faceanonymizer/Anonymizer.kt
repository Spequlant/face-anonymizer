package com.example.faceanonymizer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Rychlé úpravy výřezů. Rozostření i pixelace se počítají jako malá mřížka buněk
 * (zmenšení průměrováním po půlkách); do oblasti ji natáhne až Canvas
 * (bilinear = rozostření, bez filtru = ostré bloky). Tím je to levné i pro záznam.
 */
object Anonymizer {
    const val DEFAULT_INTENSITY = IntensityScale.DEFAULT

    fun crop(source: Bitmap, rect: FloatRect): Bitmap? {
        val left = floor(rect.left.toDouble()).toInt().coerceIn(0, source.width - 1)
        val top = floor(rect.top.toDouble()).toInt().coerceIn(0, source.height - 1)
        val right = ceil(rect.right.toDouble()).toInt().coerceIn(left + 1, source.width)
        val bottom = ceil(rect.bottom.toDouble()).toInt().coerceIn(top + 1, source.height)
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return null
        return Bitmap.createBitmap(source, left, top, width, height)
    }

    /** Vrací bitmapu k natažení do oblasti (může být stejná instance jako [source]), nebo null. */
    fun apply(source: Bitmap, mode: AnonymizationMode, intensity: Int, seed: Long): Bitmap? =
        when (mode) {
            AnonymizationMode.BLUR, AnonymizationMode.OVAL_BLUR -> blurGrid(source, intensity)
            AnonymizationMode.PIXELATE -> pixelGrid(source, intensity)
            AnonymizationMode.GLITCH -> glitch(source, intensity, seed)
            else -> null
        }

    fun blurGrid(source: Bitmap, intensity: Int): Bitmap {
        val (cw, ch) = IntensityScale.cellGrid(source.width, source.height, IntensityScale.blurCells(intensity))
        return downscaleAveraged(source, cw, ch)
    }

    fun pixelGrid(source: Bitmap, intensity: Int): Bitmap {
        val (cw, ch) = IntensityScale.cellGrid(source.width, source.height, IntensityScale.pixelCells(intensity))
        return downscaleAveraged(source, cw, ch)
    }

    /**
     * Zmenšení po půlkách s bilineárním filtrem (každý krok průměruje 2×2 pixely),
     * takže buňka je opravdu průměr oblasti a ne jediný vzorek.
     */
    fun downscaleAveraged(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val tw = targetW.coerceIn(1, source.width)
        val th = targetH.coerceIn(1, source.height)
        var current = source
        while (current.width != tw || current.height != th) {
            val nw = max(tw, (current.width + 1) / 2)
            val nh = max(th, (current.height + 1) / 2)
            val next = Bitmap.createScaledBitmap(current, nw, nh, true)
            if (current !== source && current !== next) current.recycle()
            current = next
            if (next === source) break
        }
        return current
    }

    /**
     * Glitch: hrubá mozaika (nečitelná) + vodorovné pruhy posunuté do stran s azurovým
     * či purpurovým nádechem. Náhodnost je dána [seed] (časové razítko snímku).
     */
    fun glitch(source: Bitmap, intensity: Int, seed: Long): Bitmap {
        val w = source.width
        val h = source.height
        val (cw, ch) = IntensityScale.cellGrid(w, h, IntensityScale.glitchCells(intensity))
        val small = downscaleAveraged(source, cw, ch)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        canvas.drawBitmap(small, null, Rect(0, 0, w, h), paint)

        val random = Random(seed)
        val cyan = PorterDuffColorFilter(0x6600FFFF, PorterDuff.Mode.SRC_ATOP)
        val magenta = PorterDuffColorFilter(0x66FF00FF, PorterDuff.Mode.SRC_ATOP)
        val minBand = max(2, h / 20)
        val maxBand = max(minBand + 1, h / 6)
        var y = 0
        while (y < h) {
            val bandH = min(h - y, minBand + random.nextInt(maxBand - minBand + 1))
            if (random.nextFloat() < 0.5f) {
                val shift = ((random.nextFloat() - 0.5f) * w * 0.35f).toInt()
                val srcTop = (y * small.height) / h
                var srcBottom = ((y + bandH) * small.height) / h
                if (srcBottom <= srcTop) srcBottom = min(small.height, srcTop + 1)
                paint.colorFilter = when (random.nextInt(3)) {
                    0 -> cyan
                    1 -> magenta
                    else -> null
                }
                canvas.drawBitmap(
                    small,
                    Rect(0, srcTop, small.width, srcBottom),
                    Rect(shift, y, w + shift, y + bandH),
                    paint,
                )
            }
            y += bandH
        }
        if (small !== source) small.recycle()
        return result
    }
}
