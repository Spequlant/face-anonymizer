package com.example.faceanonymizer

/** Řádek textu z OCR; [rect] v pixelech vzpřímeného snímku. */
data class TextLine(val text: String, val rect: FloatRect)

/** Převod výsledků OCR na normalizované (0–1) oblasti k anonymizaci. Čistě JVM. */
object TextRegionPlanner {
    /** Rámečky nižší než tento podíl výšky snímku se ignorují (šum OCR). */
    const val MIN_RELATIVE_HEIGHT = 0.012f

    /** Rezerva kolem rámečku (násobek výšky řádku). */
    const val PAD_X_FACTOR = 0.30f
    const val PAD_Y_FACTOR = 0.20f

    fun plan(lines: List<TextLine>, mode: TextMode, imageWidth: Int, imageHeight: Int): List<FloatRect> {
        if (mode == TextMode.OFF || imageWidth <= 0 || imageHeight <= 0) return emptyList()
        val out = ArrayList<FloatRect>()
        for (line in lines) {
            val r = line.rect
            if (!r.isValid() || line.text.isBlank()) continue
            if (r.height < MIN_RELATIVE_HEIGHT * imageHeight) continue
            if (mode == TextMode.PLATES && !PlateFilter.looksLikePlate(line.text, r.width, r.height)) continue
            val padded = r.padded(r.height * PAD_X_FACTOR, r.height * PAD_Y_FACTOR)
            val norm = FloatRect(
                padded.left / imageWidth,
                padded.top / imageHeight,
                padded.right / imageWidth,
                padded.bottom / imageHeight,
            ).clip(1f, 1f)
            if (norm.isValid()) out += norm
        }
        return out
    }

    /** Zvolí režim, ve kterém se text kreslí: režimy bez smyslu pro text padají na pixelaci. */
    fun textRenderMode(mode: AnonymizationMode): AnonymizationMode = when (mode) {
        AnonymizationMode.EYE_BAR, AnonymizationMode.EMOJI, AnonymizationMode.OVAL_BLUR,
        AnonymizationMode.MASK_IMAGE,
        -> AnonymizationMode.PIXELATE
        else -> mode
    }
}
