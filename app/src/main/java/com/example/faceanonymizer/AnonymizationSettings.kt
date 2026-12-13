package com.example.faceanonymizer

/** Neměnný snímek nastavení; helper ho čte atomicky (jedno @Volatile pole). */
data class AnonymizationSettings(
    val mode: AnonymizationMode = AnonymizationMode.BLUR,
    val target: AnonymizationTarget = AnonymizationTarget.FACE,
    val intensity: Int = IntensityScale.DEFAULT,
    val color: Int = DEFAULT_COLOR,
    /** Vyhlazování landmarků (One Euro) + předpověď polohy v živém náhledu. */
    val smoothing: Boolean = true,
    /** Anonymizace textu / SPZ (OCR). */
    val textMode: TextMode = TextMode.OFF,
    /** Zdroj masky pro režim MASK_IMAGE. */
    val maskKind: MaskKind = MaskKind.EMOJI,
    /** Vybrané emoji masky (jedno z [MaskSet.EMOJIS]). */
    val maskEmoji: String = MaskSet.DEFAULT_EMOJI,
    /** Absolutní cesta ke zkopírovanému obrázku masky v souborech aplikace, nebo null. */
    val maskImagePath: String? = null,
    /** Citlivost detekce obličejů (výchozí Vysoká: i profil, nižší prahy – kvůli soukromí). */
    val sensitivity: DetectionSensitivity = DetectionSensitivity.DEFAULT,
    /** Zakrýt i celé postavy (detektor osob, od 1.7); tváře se anonymizují dál zvlášť. */
    val wholeBody: Boolean = false,
    /** „Kontrola před uložením“ u fotky: důkladná detekce na čistém snímku (od 1.8, výchozí zapnuto). */
    val verifyPhoto: Boolean = true,
    /**
     * Kontrola u videa (od 1.8, výchozí vypnuto – zpracování je výrazně pomalejší): video z galerie projde
     * detekcí i ve zrcadle a v dlaždicích a nahrané video se po uložení ještě jednou zpracuje offline.
     */
    val verifyVideo: Boolean = false,
    /**
     * Odstranit metadata (od 2.0, výchozí zapnuto): uložené fotky a videa bez GPS, výrobce a modelu zařízení,
     * času pořízení a dalších EXIF/XMP údajů; u videa vynulované časy v MP4 a bez boxů udta/meta.
     */
    val stripMetadata: Boolean = true,
    /** Změna hlasu ve videu (od 2.0): posun výšky tónu při nahrávání i při zpracování z galerie. */
    val voice: VoiceEffect = VoiceEffect.OFF,
    /** Porovnání před/po u fotky z kamery před uložením (od 2.0, výchozí vypnuto). */
    val comparePhoto: Boolean = false,
    /**
     * Sledovat vyřazené tváře napříč videem (od 2.1, výchozí vypnuto): když vyřazená („Jen já“ / ručně odebraná) tvář
     * opustí záběr a pak se vrátí, zůstane odkrytá i podle podobnosti vzhledu ([ExclusionBinder]). Podobnost je jen
     * barevný histogram, ne biometrie, proto je pravidlo přísné a report takové úseky označí ke kontrole.
     */
    val followExcluded: Boolean = false,
) {
    companion object {
        val DEFAULT_COLOR: Int = 0xFF1976D2.toInt()
    }
}
