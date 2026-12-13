package com.example.faceanonymizer

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView

/**
 * Vzhled velké spouště: bílý kruh (foto) / červený kruh (video) / zmenšený červený čtverec se
 * zaoblenými rohy (nahrává se). Přechody jsou plynulé (měřítko, zaoblení i barva).
 */
class ShutterController(
    private val button: View,
    private val inner: MaterialCardView,
) {
    private var style: ShutterStyle? = null
    private var animator: ValueAnimator? = null
    private val white = ContextCompat.getColor(button.context, R.color.sand)
    private val red = ContextCompat.getColor(button.context, R.color.record_red)
    private val baseSizePx: Float get() = inner.layoutParams.width.toFloat()

    fun apply(newStyle: ShutterStyle, animate: Boolean) {
        if (newStyle == style) return
        val from = style
        style = newStyle
        animator?.cancel()
        val toColor = if (newStyle.red) red else white
        val toRadius = baseSizePx * newStyle.cornerFraction
        if (!animate || from == null) {
            inner.scaleX = newStyle.innerScale
            inner.scaleY = newStyle.innerScale
            inner.radius = toRadius
            inner.setCardBackgroundColor(toColor)
            return
        }
        val startScale = inner.scaleX
        val startRadius = inner.radius
        val startColor = if (from.red) red else white
        val evaluator = ArgbEvaluator()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            addUpdateListener { va ->
                val t = va.animatedFraction
                val scale = startScale + (newStyle.innerScale - startScale) * t
                inner.scaleX = scale
                inner.scaleY = scale
                inner.radius = startRadius + (toRadius - startRadius) * t
                inner.setCardBackgroundColor(evaluator.evaluate(t, startColor, toColor) as Int)
            }
            start()
        }
    }

    fun cancel() {
        animator?.cancel()
    }

    private companion object {
        const val DURATION_MS = 180L
    }
}
