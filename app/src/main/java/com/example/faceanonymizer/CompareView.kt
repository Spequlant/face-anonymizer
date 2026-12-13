package com.example.faceanonymizer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/**
 * Porovnání před/po posuvníkem (od 2.0): vlevo od dělicí čáry originál, vpravo anonymizovaná verze.
 * Obě bitmapy drží jen paměť (nic se neukládá); uvolňuje je volající po zavření.
 */
class CompareView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var before: Bitmap? = null
    private var after: Bitmap? = null

    /** Poloha dělicí čáry 0–1 (podíl šířky obrázku). */
    var split: Float = 0.5f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val dst = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f * resources.displayMetrics.density
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.teal_light) }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * resources.displayMetrics.scaledDensity
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }
    private val beforeLabel = context.getString(R.string.compare_before)
    private val afterLabel = context.getString(R.string.compare_after)

    fun setImages(before: Bitmap?, after: Bitmap?) {
        this.before = before
        this.after = after
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = after ?: return
        val b = before ?: a
        val scale = minOf(width / a.width.toFloat(), height / a.height.toFloat())
        val w = a.width * scale
        val h = a.height * scale
        dst.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
        canvas.drawBitmap(a, null, dst, bitmapPaint)
        val x = dst.left + w * split
        canvas.save()
        canvas.clipRect(dst.left, dst.top, x, dst.bottom)
        canvas.drawBitmap(b, null, dst, bitmapPaint)
        canvas.restore()
        canvas.drawLine(x, dst.top, x, dst.bottom, linePaint)
        val r = 14f * resources.displayMetrics.density
        canvas.drawCircle(x, dst.centerY(), r, knobPaint)
        canvas.drawCircle(x, dst.centerY(), r, linePaint.apply { style = Paint.Style.STROKE })
        linePaint.style = Paint.Style.FILL
        val pad = 8f * resources.displayMetrics.density
        val y = dst.top + pad + labelPaint.textSize
        if (split > 0.15f) canvas.drawText(beforeLabel, dst.left + pad, y, labelPaint)
        if (split < 0.85f) canvas.drawText(afterLabel, dst.right - pad - labelPaint.measureText(afterLabel), y, labelPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (after == null || dst.width() <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                split = (event.x - dst.left) / dst.width()
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
