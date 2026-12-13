package com.example.faceanonymizer

import android.content.Context

/** Krátký čitelný popis nastavení (obrazovka sdílení, historie; od 2.0). */
object SettingsSummary {
    fun modeLabel(mode: AnonymizationMode): Int = when (mode) {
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

    fun voiceLabel(voice: VoiceEffect): Int = when (voice) {
        VoiceEffect.OFF -> R.string.voice_off
        VoiceEffect.LOWER -> R.string.voice_lower
        VoiceEffect.DEEP -> R.string.voice_deep
        VoiceEffect.HIGHER -> R.string.voice_higher
    }

    fun describe(context: Context, s: AnonymizationSettings, includeVoice: Boolean = true): String {
        val parts = ArrayList<String>()
        parts += context.getString(modeLabel(s.mode))
        if (s.mode != AnonymizationMode.NONE) {
            if (s.mode.usesTarget) {
                parts += context.getString(
                    when (s.target) {
                        AnonymizationTarget.EYES -> R.string.target_eyes
                        AnonymizationTarget.FACE -> R.string.target_face
                        AnonymizationTarget.BOTH -> R.string.target_both
                    },
                )
            }
            if (s.wholeBody) parts += context.getString(R.string.summary_whole_body)
            when (s.textMode) {
                TextMode.PLATES -> parts += context.getString(R.string.summary_plates)
                TextMode.ALL -> parts += context.getString(R.string.summary_all_text)
                TextMode.OFF -> Unit
            }
        }
        parts += context.getString(if (s.stripMetadata) R.string.summary_no_metadata else R.string.summary_keep_metadata)
        if (includeVoice && s.voice.active) parts += context.getString(R.string.summary_voice, context.getString(voiceLabel(s.voice)))
        return parts.joinToString(" · ")
    }
}
