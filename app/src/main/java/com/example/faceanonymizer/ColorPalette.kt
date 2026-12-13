package com.example.faceanonymizer

/**
 * Paleta režimu „Barva“. Uložená volba je hodnota ARGB (ne index), takže přidání barvy
 * na začátek nezmění dříve uloženou modrou, červenou atd.
 */
object ColorPalette {
    const val BLACK = 0xFF000000.toInt()
    const val BLUE = 0xFF1976D2.toInt()
    const val RED = 0xFFD32F2F.toInt()
    const val GREEN = 0xFF388E3C.toInt()
    const val YELLOW = 0xFFFFC107.toInt()
    const val PINK = 0xFFE91E63.toInt()
    const val WHITE = 0xFFF4EFE6.toInt()
    const val GRAY = 0xFF616161.toInt()

    /** Černá je první; výchozí barva nastavení zůstává [AnonymizationSettings.DEFAULT_COLOR] (modrá). */
    val COLORS = intArrayOf(BLACK, BLUE, RED, GREEN, YELLOW, PINK, WHITE, GRAY)

    val NAME_IDS = intArrayOf(
        R.string.color_name_black,
        R.string.color_name_blue,
        R.string.color_name_red,
        R.string.color_name_green,
        R.string.color_name_yellow,
        R.string.color_name_pink,
        R.string.color_name_white,
        R.string.color_name_gray,
    )

    /** Index v paletě, nebo 0 jako nouzová hodnota (nemělo by nastat u známé barvy). */
    fun indexOf(color: Int): Int {
        val i = COLORS.indexOf(color)
        if (i >= 0) return i
        val fallback = COLORS.indexOf(AnonymizationSettings.DEFAULT_COLOR)
        return if (fallback >= 0) fallback else 0
    }
}
