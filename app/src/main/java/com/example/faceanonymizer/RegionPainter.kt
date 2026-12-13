package com.example.faceanonymizer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.min

/**
 * Kreslí anonymizované oblasti do libovolného Canvasu v souřadnicích snímku
 * (volající si předtím nastaví translate/scale). Stejný kód používá OverlayView
 * (náhled) i VideoRecorder (záznam), takže nahrané video vypadá jako náhled.
 *
 * Instance není vláknově bezpečná (sdílí Paint/Path) – každé vlákno má svou.
 */
class RegionPainter {
    private val filtered = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val blocky = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val rectF = RectF()
    private val srcRect = Rect()
    private val layerRect = RectF()

    fun draw(canvas: Canvas, regions: List<AnonymizedRegion>) {
        for (region in regions) {
            if (region.alpha >= 1f) {
                drawRegion(canvas, region)
            } else if (region.alpha > 0f) {
                // Mizení po ztrátě stopy: vrstva jen v rozsahu oblasti (levnější než celé plátno).
                val b = region.shape.bounds
                val m = maxOf(b.width, b.height) * 0.5f
                layerRect.set(b.left - m, b.top - m, b.right + m, b.bottom + m)
                val save = canvas.saveLayerAlpha(layerRect, (region.alpha * 255f).toInt().coerceIn(1, 255))
                drawRegion(canvas, region)
                canvas.restoreToCount(save)
            }
        }
    }

    private fun drawRegion(canvas: Canvas, region: AnonymizedRegion) {
        when (region.mode) {
            AnonymizationMode.NONE -> Unit
            AnonymizationMode.BLACKOUT, AnonymizationMode.EYE_BAR -> fillShape(canvas, region.shape, Color.BLACK)
            AnonymizationMode.SOLID_COLOR -> fillShape(canvas, region.shape, region.color)
            AnonymizationMode.EMOJI -> {
                val disc = region.shape as? RegionShape.Disc
                if (disc != null) drawSmiley(canvas, disc) else fillShape(canvas, region.shape, SMILEY_YELLOW)
            }
            AnonymizationMode.MASK_IMAGE -> drawMask(canvas, region)
            AnonymizationMode.BLUR -> drawBitmap(canvas, region, filtered)
            AnonymizationMode.PIXELATE, AnonymizationMode.GLITCH -> drawBitmap(canvas, region, blocky)
            AnonymizationMode.OVAL_BLUR -> {
                val oval = region.shape as? RegionShape.Oval
                if (oval == null) {
                    drawBitmap(canvas, region, filtered)
                } else {
                    canvas.save()
                    buildPath(oval)
                    canvas.clipPath(path)
                    drawBitmap(canvas, region, filtered)
                    canvas.restore()
                }
            }
        }
    }

    private fun drawBitmap(canvas: Canvas, region: AnonymizedRegion, paint: Paint) {
        val bitmap = region.bitmap ?: return
        val b = region.shape.bounds
        if (b.width <= 0f || b.height <= 0f) return
        val bar = region.shape as? RegionShape.Bar
        val save = if (bar != null) {
            // Rozostření / pixelace / glitch oříznuté do pruhu (náhled i výstup stejný tvar jako u Barvy).
            val count = canvas.save()
            clipBar(canvas, bar)
            count
        } else {
            -1
        }
        rectF.set(b.left, b.top, b.right, b.bottom)
        srcRect.set(0, 0, bitmap.width, bitmap.height)
        canvas.drawBitmap(bitmap, srcRect, rectF, paint)
        if (save >= 0) canvas.restoreToCount(save)
    }

    private fun clipBar(canvas: Canvas, bar: RegionShape.Bar) {
        val cs = bar.corners()
        path.reset()
        path.moveTo(cs[0].x, cs[0].y)
        for (i in 1 until cs.size) path.lineTo(cs[i].x, cs[i].y)
        path.close()
        canvas.clipPath(path)
    }

    /** Maska natočená podle hlavy; bez bitmapy (nebo bez natočeného tvaru) se oblast jen zakryje. */
    private fun drawMask(canvas: Canvas, region: AnonymizedRegion) {
        val bitmap = region.bitmap
        val bar = region.shape as? RegionShape.Bar
        if (bitmap == null || bitmap.isRecycled) {
            fillShape(canvas, region.shape, Color.BLACK)
            return
        }
        srcRect.set(0, 0, bitmap.width, bitmap.height)
        if (bar == null) {
            drawBitmap(canvas, region, filtered)
            return
        }
        canvas.save()
        canvas.translate(bar.cx, bar.cy)
        canvas.rotate(bar.angleDeg)
        rectF.set(-bar.length / 2f, -bar.thickness / 2f, bar.length / 2f, bar.thickness / 2f)
        canvas.drawBitmap(bitmap, srcRect, rectF, filtered)
        canvas.restore()
    }

    private fun buildPath(oval: RegionShape.Oval) {
        path.rewind()
        oval.points.forEachIndexed { i, p ->
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        path.close()
    }

    private fun fillShape(canvas: Canvas, shape: RegionShape, color: Int) {
        fill.color = color
        when (shape) {
            is RegionShape.Box -> {
                val b = shape.bounds
                rectF.set(b.left, b.top, b.right, b.bottom)
                val r = min(b.width, b.height) * CORNER_RATIO
                canvas.drawRoundRect(rectF, r, r, fill)
            }
            is RegionShape.Bar -> {
                canvas.save()
                canvas.translate(shape.cx, shape.cy)
                canvas.rotate(shape.angleDeg)
                rectF.set(-shape.length / 2f, -shape.thickness / 2f, shape.length / 2f, shape.thickness / 2f)
                val r = shape.thickness * CORNER_RATIO
                canvas.drawRoundRect(rectF, r, r, fill)
                canvas.restore()
            }
            is RegionShape.Oval -> {
                buildPath(shape)
                canvas.drawPath(path, fill)
            }
            is RegionShape.Disc -> canvas.drawCircle(shape.cx, shape.cy, shape.radius, fill)
        }
    }

    /** Smajlík kreslený z primitiv (žádné externí soubory), natočený podle sklonu hlavy. */
    private fun drawSmiley(canvas: Canvas, disc: RegionShape.Disc) {
        val r = disc.radius
        canvas.save()
        canvas.translate(disc.cx, disc.cy)
        canvas.rotate(disc.angleDeg)

        fill.color = SMILEY_YELLOW
        canvas.drawCircle(0f, 0f, r, fill)

        stroke.color = SMILEY_OUTLINE
        stroke.strokeWidth = r * 0.06f
        canvas.drawCircle(0f, 0f, r * 0.97f, stroke)

        fill.color = SMILEY_OUTLINE
        val eyeY = -r * 0.22f
        val eyeX = r * 0.34f
        rectF.set(-eyeX - r * 0.09f, eyeY - r * 0.14f, -eyeX + r * 0.09f, eyeY + r * 0.14f)
        canvas.drawOval(rectF, fill)
        rectF.set(eyeX - r * 0.09f, eyeY - r * 0.14f, eyeX + r * 0.09f, eyeY + r * 0.14f)
        canvas.drawOval(rectF, fill)

        stroke.strokeWidth = r * 0.08f
        rectF.set(-r * 0.52f, -r * 0.40f, r * 0.52f, r * 0.58f)
        canvas.drawArc(rectF, 25f, 130f, false, stroke)

        canvas.restore()
    }

    companion object {
        private const val CORNER_RATIO = 0.12f
        private val SMILEY_YELLOW = Color.rgb(0xFF, 0xD5, 0x4F)
        private val SMILEY_OUTLINE = Color.rgb(0x5D, 0x40, 0x37)
    }
}
