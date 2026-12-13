package com.example.faceanonymizer

import android.graphics.Bitmap

/** Vzorkování pixelů tváře pro [AppearanceSignature] (mřížka 16 × 16 ve vnitřních 70 % boxu). */
object AppearanceSampler {
    private const val GRID = 16
    private const val INNER = 0.7f

    /** [norm] je box tváře v normalizovaných souřadnicích; null, když je box mimo snímek nebo prázdný. */
    fun sample(bitmap: Bitmap, norm: FloatRect): FloatArray? {
        if (bitmap.isRecycled) return null
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || !norm.isValid()) return null
        val cx = (norm.left + norm.right) / 2f * w
        val cy = (norm.top + norm.bottom) / 2f * h
        val hw = norm.width * w * INNER / 2f
        val hh = norm.height * h * INNER / 2f
        if (hw < 2f || hh < 2f) return null
        val pixels = IntArray(GRID * GRID)
        var n = 0
        for (gy in 0 until GRID) {
            val y = (cy - hh + (gy + 0.5f) * 2f * hh / GRID).toInt()
            if (y < 0 || y >= h) continue
            for (gx in 0 until GRID) {
                val x = (cx - hw + (gx + 0.5f) * 2f * hw / GRID).toInt()
                if (x < 0 || x >= w) continue
                pixels[n++] = bitmap.getPixel(x, y)
            }
        }
        return AppearanceSignature.fromArgb(pixels, n)
    }

    /** Normalizovaný obal bodů tváře. */
    fun bounds(points: List<NormPoint>): FloatRect {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        return FloatRect(minX, minY, maxX, maxY)
    }
}
