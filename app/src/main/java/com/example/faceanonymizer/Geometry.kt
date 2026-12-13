package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Normalizovaný bod v rozsahu 0–1 (souřadnice MediaPipe landmarku). */
data class NormPoint(val x: Float, val y: Float)

/** Bod v pixelových souřadnicích. */
data class Pt(val x: Float, val y: Float)

/**
 * Obdélník v pixelových souřadnicích vzpřímeného analytického snímku.
 * Držíme ho jako čisté Kotlin data (bez android.graphics), aby šel testovat na JVM.
 */
data class FloatRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun padded(padX: Float, padY: Float): FloatRect =
        FloatRect(left - padX, top - padY, right + padX, bottom + padY)

    fun clip(maxW: Float, maxH: Float): FloatRect =
        FloatRect(
            left.coerceIn(0f, maxW),
            top.coerceIn(0f, maxH),
            right.coerceIn(0f, maxW),
            bottom.coerceIn(0f, maxH),
        )

    fun isValid(): Boolean = right > left && bottom > top
}

/**
 * Mapování z prostoru analytického snímku do OverlayView při scale type FILL_CENTER
 * (stejné pravidlo jako PreviewView.ScaleType.FILL_CENTER).
 */
object FillCenterMapper {
    fun scale(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): Float {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return 1f
        }
        return max(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
    }

    fun offsetX(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): Float {
        val s = scale(imageWidth, imageHeight, viewWidth, viewHeight)
        return (viewWidth - imageWidth * s) / 2f
    }

    fun offsetY(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): Float {
        val s = scale(imageWidth, imageHeight, viewWidth, viewHeight)
        return (viewHeight - imageHeight * s) / 2f
    }

    fun mapRect(
        source: FloatRect,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
    ): FloatRect {
        val s = scale(imageWidth, imageHeight, viewWidth, viewHeight)
        val dx = offsetX(imageWidth, imageHeight, viewWidth, viewHeight)
        val dy = offsetY(imageWidth, imageHeight, viewWidth, viewHeight)
        return FloatRect(
            source.left * s + dx,
            source.top * s + dy,
            source.right * s + dx,
            source.bottom * s + dy,
        )
    }

    fun mapPoint(
        x: Float,
        y: Float,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
    ): Pair<Float, Float> {
        val s = scale(imageWidth, imageHeight, viewWidth, viewHeight)
        val dx = offsetX(imageWidth, imageHeight, viewWidth, viewHeight)
        val dy = offsetY(imageWidth, imageHeight, viewWidth, viewHeight)
        return x * s + dx to y * s + dy
    }

    /** Opak [mapPoint]: bod z pixelů view zpět do pixelů snímku. */
    fun inversePoint(
        viewX: Float,
        viewY: Float,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
    ): Pair<Float, Float> {
        val s = scale(imageWidth, imageHeight, viewWidth, viewHeight)
        val dx = offsetX(imageWidth, imageHeight, viewWidth, viewHeight)
        val dy = offsetY(imageWidth, imageHeight, viewWidth, viewHeight)
        return (viewX - dx) / s to (viewY - dy) / s
    }

    /** Pomůcka pro testy: min() by odpovídalo FIT_CENTER, nesmí se použít pro overlay. */
    fun fitScale(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): Float {
        if (imageWidth <= 0 || imageHeight <= 0) return 1f
        return min(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
    }
}

/**
 * Vložení snímku do rámce kodéru. Při téměř shodném poměru stran (≤ 3 %) se snímek
 * natáhne přes celý rámec (zarovnání na násobek 16 px), jinak se vloží s černými pruhy,
 * aby se nic neořezalo (a tedy ani neodkrylo).
 */
data class FrameFit(val sx: Float, val sy: Float, val dx: Float, val dy: Float) {
    companion object {
        const val STRETCH_TOLERANCE = 0.03f

        fun compute(srcW: Int, srcH: Int, dstW: Int, dstH: Int): FrameFit {
            if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return FrameFit(1f, 1f, 0f, 0f)
            val fullX = dstW / srcW.toFloat()
            val fullY = dstH / srcH.toFloat()
            if (abs(fullX / fullY - 1f) <= STRETCH_TOLERANCE) {
                return FrameFit(fullX, fullY, 0f, 0f)
            }
            val s = min(fullX, fullY)
            return FrameFit(s, s, (dstW - srcW * s) / 2f, (dstH - srcH * s) / 2f)
        }
    }
}
