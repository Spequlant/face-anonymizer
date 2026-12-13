package com.example.faceanonymizer

/** Anonymizace textu ve snímku (OCR). */
enum class TextMode {
    /** Text se nehledá. */
    OFF,

    /** Jen texty, které vypadají jako registrační značka (SPZ). */
    PLATES,

    /** Veškerý rozpoznaný text. */
    ALL,
}
