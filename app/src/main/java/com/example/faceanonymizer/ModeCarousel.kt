package com.example.faceanonymizer

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import com.example.faceanonymizer.databinding.ItemModeBinding

/** Ikona a popisky režimu pro karusel (ikony jsou vektorové, v res/drawable/ic_mode_*.xml). */
object ModeVisuals {
    @DrawableRes
    fun icon(mode: AnonymizationMode): Int = when (mode) {
        AnonymizationMode.BLUR -> R.drawable.ic_mode_blur
        AnonymizationMode.PIXELATE -> R.drawable.ic_mode_pixelate
        AnonymizationMode.BLACKOUT -> R.drawable.ic_mode_blackout
        AnonymizationMode.EYE_BAR -> R.drawable.ic_mode_eye_bar
        AnonymizationMode.SOLID_COLOR -> R.drawable.ic_mode_color
        AnonymizationMode.OVAL_BLUR -> R.drawable.ic_mode_oval
        AnonymizationMode.EMOJI -> R.drawable.ic_mode_emoji
        AnonymizationMode.MASK_IMAGE -> R.drawable.ic_mode_mask
        AnonymizationMode.GLITCH -> R.drawable.ic_mode_glitch
        AnonymizationMode.NONE -> R.drawable.ic_mode_none
    }

    @StringRes
    fun shortLabel(mode: AnonymizationMode): Int = when (mode) {
        AnonymizationMode.BLUR -> R.string.mode_short_blur
        AnonymizationMode.PIXELATE -> R.string.mode_short_pixelate
        AnonymizationMode.BLACKOUT -> R.string.mode_short_blackout
        AnonymizationMode.EYE_BAR -> R.string.mode_short_eye_bar
        AnonymizationMode.SOLID_COLOR -> R.string.mode_short_solid
        AnonymizationMode.OVAL_BLUR -> R.string.mode_short_oval
        AnonymizationMode.EMOJI -> R.string.mode_short_emoji
        AnonymizationMode.MASK_IMAGE -> R.string.mode_short_mask
        AnonymizationMode.GLITCH -> R.string.mode_short_glitch
        AnonymizationMode.NONE -> R.string.mode_short_none
    }

    /** Plný název režimu (pro čtečku obrazovky a stavový text). */
    @StringRes
    fun fullLabel(mode: AnonymizationMode): Int = when (mode) {
        AnonymizationMode.NONE -> R.string.mode_none
        AnonymizationMode.BLUR -> R.string.mode_blur
        AnonymizationMode.PIXELATE -> R.string.mode_pixelate
        AnonymizationMode.BLACKOUT -> R.string.mode_blackout
        AnonymizationMode.EYE_BAR -> R.string.mode_eye_bar
        AnonymizationMode.SOLID_COLOR -> R.string.mode_solid
        AnonymizationMode.OVAL_BLUR -> R.string.mode_oval
        AnonymizationMode.EMOJI -> R.string.mode_emoji
        AnonymizationMode.MASK_IMAGE -> R.string.mode_mask
        AnonymizationMode.GLITCH -> R.string.mode_glitch
    }
}

/**
 * Vodorovný karusel režimů: karty se vytvoří podle [QuickControls.CAROUSEL_ORDER], vybraná karta
 * je zvýrazněná a ve výřezu (animované dojetí na střed).
 */
class ModeCarousel(
    context: Context,
    private val container: LinearLayout,
    private val scroll: HorizontalScrollView,
    private val onSelected: (AnonymizationMode) -> Unit,
) {
    private val items = LinkedHashMap<AnonymizationMode, View>()
    private var selected: AnonymizationMode? = null

    init {
        val inflater = LayoutInflater.from(context)
        for (mode in QuickControls.CAROUSEL_ORDER) {
            val item = ItemModeBinding.inflate(inflater, container, false)
            item.modeIcon.setImageResource(ModeVisuals.icon(mode))
            item.modeLabel.setText(ModeVisuals.shortLabel(mode))
            item.root.contentDescription = context.getString(ModeVisuals.fullLabel(mode))
            item.root.setOnClickListener { select(mode, notify = true) }
            container.addView(item.root)
            items[mode] = item.root
        }
    }

    /** Vybere režim. [notify] = zavolat [onSelected] (jen při změně uživatelem). */
    fun select(mode: AnonymizationMode, notify: Boolean = false, animate: Boolean = true) {
        val changed = selected != mode
        selected = mode
        val stateText = scroll.context.getString(R.string.mode_selected_state)
        for ((m, view) in items) {
            val on = m == mode
            view.isSelected = on
            ViewCompat.setStateDescription(view, if (on) stateText else null)
        }
        val view = items[mode] ?: return
        scroll.post {
            val target = view.left - (scroll.width - view.width) / 2
            if (animate) scroll.smoothScrollTo(target.coerceAtLeast(0), 0) else scroll.scrollTo(target.coerceAtLeast(0), 0)
        }
        if (notify && changed) onSelected(mode)
    }
}
