package com.example.faceanonymizer

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/**
 * Řada barevných kroužků (volba barvy pro režim „Barva“). Každý kroužek má dotykovou plochu 48 dp
 * a popis pro čtečku obrazovky.
 */
class ColorSwatches(
    private val context: Context,
    private val container: LinearLayout,
    private val colors: IntArray,
    names: List<String>,
    private val onPick: (index: Int) -> Unit,
) {
    private val dots = ArrayList<View>()
    private var selected = -1
    private val density = context.resources.displayMetrics.density

    init {
        val touch = (48 * density).toInt()
        val dot = (32 * density).toInt()
        colors.forEachIndexed { index, color ->
            val cell = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(touch, touch)
                contentDescription = context.getString(R.string.color_swatch_description, names.getOrElse(index) { "" })
                isClickable = true
                isFocusable = true
                setOnClickListener { select(index, notify = true) }
            }
            val circle = View(context).apply {
                layoutParams = FrameLayout.LayoutParams(dot, dot, Gravity.CENTER)
                background = drawableFor(color, false)
            }
            cell.addView(circle)
            container.addView(cell)
            dots.add(circle)
        }
    }

    private fun drawableFor(color: Int, selected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            val width = ((if (selected) 3 else 1) * density).toInt()
            val ring = if (selected) {
                ContextCompat.getColor(context, R.color.swatch_ring)
            } else {
                ContextCompat.getColor(context, R.color.glass_stroke)
            }
            setStroke(width, ring)
        }

    fun select(index: Int, notify: Boolean = false) {
        if (index !in colors.indices) return
        val changed = index != selected
        selected = index
        dots.forEachIndexed { i, view ->
            val on = i == index
            view.background = drawableFor(colors[i], on)
            view.animate().scaleX(if (on) 1.12f else 1f).scaleY(if (on) 1.12f else 1f).setDuration(120).start()
            view.parent.let { (it as View).isSelected = on }
        }
        if (notify && changed) onPick(index)
    }
}
