package com.example.faceanonymizer

/**
 * Režim vizuální anonymizace.
 *
 * @property usesTarget zda se řídí volbou cíle (oči / obličej / obě); jinak má režim cíl pevný.
 * @property usesIntensity zda reaguje na posuvník síly.
 * @property usesColor zda používá volitelnou barvu.
 */
enum class AnonymizationMode(
    val usesTarget: Boolean,
    val usesIntensity: Boolean,
    val usesColor: Boolean,
) {
    NONE(usesTarget = false, usesIntensity = false, usesColor = false),
    BLUR(usesTarget = true, usesIntensity = true, usesColor = false),
    PIXELATE(usesTarget = true, usesIntensity = true, usesColor = false),
    BLACKOUT(usesTarget = true, usesIntensity = false, usesColor = false),

    /** Černý cenzurní pruh přes obě oči, natočený podle linie očí. Cíl je vždy EYES. */
    EYE_BAR(usesTarget = false, usesIntensity = false, usesColor = false),

    /** Plná barevná plocha (barva se volí tlačítkem). */
    SOLID_COLOR(usesTarget = true, usesIntensity = false, usesColor = true),

    /** Rozostření oříznuté do oválu obličeje (ne obdélník). Cíl je vždy FACE. */
    OVAL_BLUR(usesTarget = false, usesIntensity = true, usesColor = false),

    /** Smajlík přes celý obličej, natočený podle sklonu hlavy. Cíl je vždy FACE. */
    EMOJI(usesTarget = false, usesIntensity = false, usesColor = false),

    /** Maska (emoji nebo vlastní obrázek z galerie) přes celý obličej, natočená podle hlavy. Cíl je vždy FACE. */
    MASK_IMAGE(usesTarget = false, usesIntensity = false, usesColor = false),

    /** Hrubá mozaika s posunutými pruhy a barevným šumem. */
    GLITCH(usesTarget = true, usesIntensity = true, usesColor = false),
    ;

    /** Skutečný cíl po zohlednění režimů s pevným cílem. */
    fun resolveTarget(selected: AnonymizationTarget): AnonymizationTarget = when (this) {
        EYE_BAR -> AnonymizationTarget.EYES
        OVAL_BLUR, EMOJI, MASK_IMAGE -> AnonymizationTarget.FACE
        else -> selected
    }
}
