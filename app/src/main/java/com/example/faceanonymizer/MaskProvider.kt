package com.example.faceanonymizer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect

/**
 * Bitmapa masky pro režim MASK_IMAGE: buď emoji vykreslené písmem zařízení, nebo obrázek
 * zkopírovaný z galerie. Poslední použitá maska se drží v paměti; vrácená bitmapa je sdílená,
 * proto se nikdy nerecykluje (viz [AnonymizedRegion.ownsBitmap]).
 */
object MaskProvider {
    private const val CANVAS_SIZE = 480
    private const val TEXT_SIZE = 320f

    private var cacheKey: String? = null
    private var cached: Bitmap? = null

    @Synchronized
    fun bitmap(settings: AnonymizationSettings): Bitmap {
        val path = settings.maskImagePath
        val useImage = settings.maskKind == MaskKind.IMAGE && path != null
        val key = if (useImage) "file:$path" else "emoji:${settings.maskEmoji}"
        val hit = cached
        if (hit != null && key == cacheKey && !hit.isRecycled) return hit
        val created = (if (useImage) decodeImage(path!!) else null) ?: renderEmoji(MaskSet.sanitize(settings.maskEmoji))
        cacheKey = key
        cached = created
        return created
    }

    /** Emoji vykreslené do bitmapy oříznuté na viditelný obsah (maska pak sedí na obličej těsně). */
    fun renderEmoji(emoji: String): Bitmap {
        val full = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TEXT_SIZE
            textAlign = Paint.Align.CENTER
            color = Color.BLACK
        }
        val metrics = paint.fontMetrics
        val baseline = CANVAS_SIZE / 2f - (metrics.ascent + metrics.descent) / 2f
        Canvas(full).drawText(emoji, CANVAS_SIZE / 2f, baseline, paint)
        val bounds = opaqueBounds(full)
        if (bounds == null) {
            // Písmo emoji nemá: aspoň žlutý kruh, aby obličej nezůstal odkrytý.
            full.eraseColor(Color.TRANSPARENT)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xFF, 0xD5, 0x4F) }
            Canvas(full).drawCircle(CANVAS_SIZE / 2f, CANVAS_SIZE / 2f, CANVAS_SIZE * 0.45f, fill)
            return full
        }
        val cropped = Bitmap.createBitmap(full, bounds.left, bounds.top, bounds.width(), bounds.height())
        if (cropped !== full) full.recycle()
        return cropped
    }

    private fun opaqueBounds(bitmap: Bitmap): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        var minX = w
        var maxX = -1
        var minY = h
        var maxY = -1
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (Color.alpha(row[x]) > 8) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null
        return Rect(minX, minY, maxX + 1, maxY + 1)
    }

    private fun decodeImage(path: String): Bitmap? = try {
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
