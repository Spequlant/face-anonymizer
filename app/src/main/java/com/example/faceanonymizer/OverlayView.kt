package com.example.faceanonymizer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

/**
 * Průhledná vrstva nad PreviewView. Kreslí anonymizované oblasti a obrys vyřazených tváří
 * (tenký zelený rámeček + štítek „Vyřazeno“); zbytek obrazu zůstává v CameraX náhledu.
 * Souřadnice snímku se mapují stejně jako PreviewView.ScaleType.FILL_CENTER.
 * Klepnutí na tvář ji vyřadí z anonymizace / vrátí zpět ([onFaceTap]).
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    fun interface OnFaceTapListener {
        fun onFaceTapped(faceId: Int)
    }

    /** Posluchač klepnutí na tvář (id stopy z FaceTracker). */
    var onFaceTap: OnFaceTapListener? = null

    private var frame: AnonymizedFrame? = null
    private val painter = RegionPainter()

    private val density = resources.displayMetrics.density
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = OUTLINE_GREEN
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OUTLINE_GREEN
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics,
        )
        isFakeBoldText = true
    }
    private val rectF = RectF()

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                performClick()
                handleTap(e.x, e.y)
                return true
            }
        },
    )

    fun submit(frame: AnonymizedFrame) {
        this.frame = frame
        postInvalidateOnAnimation()
    }

    fun clear() {
        frame = null
        postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility") // performClick() se volá z detektoru gest při klepnutí
    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event) || super.onTouchEvent(event)

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun handleTap(x: Float, y: Float) {
        val current = frame ?: return
        val id = FaceHitTester.hit(
            x, y, current.faces, current.imageWidth, current.imageHeight, width, height,
            slopViewPx = TAP_SLOP_DP * density,
        ) ?: return
        onFaceTap?.onFaceTapped(id)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = frame ?: return
        if (current.mode == AnonymizationMode.NONE) return
        if (current.imageWidth <= 0 || current.imageHeight <= 0 || width == 0 || height == 0) return

        val scale = FillCenterMapper.scale(current.imageWidth, current.imageHeight, width, height)
        val dx = FillCenterMapper.offsetX(current.imageWidth, current.imageHeight, width, height)
        val dy = FillCenterMapper.offsetY(current.imageWidth, current.imageHeight, width, height)

        if (current.regions.isNotEmpty()) {
            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            painter.draw(canvas, current.regions)
            canvas.restore()
        }

        // Obrys vyřazených tváří kreslíme ve view souřadnicích (konstantní tloušťka čáry a písma).
        val label = context.getString(R.string.excluded_label)
        for (face in current.faces) {
            if (!face.excluded) continue
            val r = FillCenterMapper.mapRect(
                face.rect, current.imageWidth, current.imageHeight, width, height,
            )
            rectF.set(r.left, r.top, r.right, r.bottom)
            canvas.drawRoundRect(rectF, 8f * density, 8f * density, outlinePaint)

            val textWidth = labelText.measureText(label)
            val padX = 6f * density
            val padY = 3f * density
            val textHeight = labelText.fontMetrics.let { it.descent - it.ascent }
            val bgHeight = textHeight + 2 * padY
            // Štítek nad rámečkem; když by vyjel z view, dovnitř rámečku.
            val top = if (rectF.top - bgHeight >= 0f) rectF.top - bgHeight else rectF.top
            val left = rectF.left.coerceIn(0f, (width - textWidth - 2 * padX).coerceAtLeast(0f))
            canvas.drawRoundRect(
                left, top, left + textWidth + 2 * padX, top + bgHeight,
                4f * density, 4f * density, labelBg,
            )
            canvas.drawText(label, left + padX, top + padY - labelText.fontMetrics.ascent, labelText)
        }
    }

    companion object {
        private val OUTLINE_GREEN = Color.rgb(0x2E, 0xCC, 0x71)
        private const val TAP_SLOP_DP = 24f
    }
}
