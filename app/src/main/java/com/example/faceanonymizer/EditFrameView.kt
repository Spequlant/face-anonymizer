package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Náhled snímku v editoru videa (od 1.9): bitmapa „fit center“ + obdélníky ručních oblastí, nalezené
 * tváře (klepnutím se odeberou) a právě tažený obdélník. Souřadnice ven jsou normalizované (0–1).
 */
class EditFrameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    enum class Mode { ADD, REMOVE }

    class Face(val rect: FloatRect, val removed: Boolean)

    /** Ruční oblast k vykreslení; [startsHere] = začíná na právě zobrazeném snímku. */
    class Manual(val rect: FloatRect, val label: String, val startsHere: Boolean)

    var mode: Mode = Mode.ADD
    var onRegionDrawn: ((FloatRect) -> Unit)? = null
    var onFaceTapped: ((Int) -> Unit)? = null

    private var frame: Bitmap? = null
    private var faces: List<Face> = emptyList()
    private var manual: List<Manual> = emptyList()
    private var dragStart: Pair<Float, Float>? = null
    private var dragEnd: Pair<Float, Float>? = null
    private val dst = RectF()

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val manualPaint = stroke(0xFF7CCBE3.toInt())
    private val manualFill = fill(0x337CCBE3)
    private val laterPaint = stroke(0xFF7CCBE3.toInt()).apply { pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f) }
    private val facePaint = stroke(0xFFFFB74D.toInt())
    private val removedPaint = stroke(0xFF81C784.toInt())
    private val dragPaint = stroke(0xFFF4EFE6.toInt())
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF4EFE6.toInt()
        textSize = 12 * density
    }

    private fun stroke(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private fun fill(c: Int) = Paint().apply {
        color = c
        style = Paint.Style.FILL
    }

    fun setFrame(bitmap: Bitmap?) {
        frame = bitmap
        invalidate()
    }

    fun setOverlay(faces: List<Face>, manual: List<Manual>) {
        this.faces = faces
        this.manual = manual
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = frame ?: return
        val s = min(width / bmp.width.toFloat(), height / bmp.height.toFloat())
        val dw = bmp.width * s
        val dh = bmp.height * s
        dst.set((width - dw) / 2f, (height - dh) / 2f, (width + dw) / 2f, (height + dh) / 2f)
        canvas.drawBitmap(bmp, null, dst, bitmapPaint)
        for (f in faces) {
            val r = toView(f.rect)
            canvas.drawRect(r, if (f.removed) removedPaint else facePaint)
            if (f.removed) canvas.drawLine(r.left, r.top, r.right, r.bottom, removedPaint)
        }
        for (m in manual) {
            val r = toView(m.rect)
            if (m.startsHere) canvas.drawRect(r, manualFill)
            canvas.drawRect(r, if (m.startsHere) manualPaint else laterPaint)
            canvas.drawText(m.label, r.left + 4 * density, r.top + 14 * density, labelPaint)
        }
        val a = dragStart
        val b = dragEnd
        if (a != null && b != null) canvas.drawRect(min(a.first, b.first), min(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second), dragPaint)
    }

    private fun toView(n: FloatRect) = RectF(
        dst.left + n.left * dst.width(), dst.top + n.top * dst.height(),
        dst.left + n.right * dst.width(), dst.top + n.bottom * dst.height(),
    )

    private fun normX(x: Float) = ((x - dst.left) / dst.width()).coerceIn(0f, 1f)

    private fun normY(y: Float) = ((y - dst.top) / dst.height()).coerceIn(0f, 1f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (frame == null || dst.width() <= 0f) return false
        when (mode) {
            Mode.ADD -> when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragStart = event.x to event.y
                    dragEnd = dragStart
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    dragEnd = event.x to event.y
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val a = dragStart
                    dragStart = null
                    dragEnd = null
                    invalidate()
                    if (a != null) {
                        val rect = VideoEdits.normalizeRect(normX(a.first), normY(a.second), normX(event.x), normY(event.y))
                        if (rect.width >= VideoEdits.MIN_SIDE && rect.height >= VideoEdits.MIN_SIDE) {
                            onRegionDrawn?.invoke(rect)
                        } else {
                            // Klepnutí bez tahu: čtverec kolem bodu (rychlé zakrytí malého detailu).
                            val cx = normX(event.x)
                            val cy = normY(event.y)
                            val half = TAP_SIZE / 2f
                            val ratio = dst.width() / dst.height()
                            onRegionDrawn?.invoke(VideoEdits.normalizeRect(cx - half, cy - half * ratio, cx + half, cy + half * ratio))
                        }
                        performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragStart = null
                    dragEnd = null
                    invalidate()
                }
            }
            Mode.REMOVE -> if (event.actionMasked == MotionEvent.ACTION_UP) {
                val x = normX(event.x)
                val y = normY(event.y)
                val index = faces.indices
                    .filter { val r = faces[it].rect; x in r.left..r.right && y in r.top..r.bottom }
                    .minByOrNull { faces[it].rect.width * faces[it].rect.height }
                if (index != null) onFaceTapped?.invoke(index)
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        /** Velikost oblasti po pouhém klepnutí (podíl šířky snímku). */
        const val TAP_SIZE = 0.12f
    }
}
