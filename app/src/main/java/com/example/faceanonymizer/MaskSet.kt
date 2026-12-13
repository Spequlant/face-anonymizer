package com.example.faceanonymizer

/** Zdroj masky pro režim MASK_IMAGE. */
enum class MaskKind {
    /** Vestavěné emoji vykreslené písmem zařízení. */
    EMOJI,

    /** Vlastní obrázek vybraný z galerie (zkopírovaný do souborů aplikace). */
    IMAGE,
}

/** Vestavěná sada emoji masek. */
object MaskSet {
    val EMOJIS: List<String> = listOf("\uD83D\uDE00", "\uD83D\uDE0E", "\uD83E\uDD21", "\uD83D\uDC7D", "\uD83D\uDC31")
    val DEFAULT_EMOJI: String = EMOJIS.first()

    /** Emoji z úložiště pustí dál jen, když patří do sady; jinak výchozí. */
    fun sanitize(emoji: String?): String = if (emoji != null && emoji in EMOJIS) emoji else DEFAULT_EMOJI
}
