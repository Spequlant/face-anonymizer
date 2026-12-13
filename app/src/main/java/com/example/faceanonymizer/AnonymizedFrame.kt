package com.example.faceanonymizer

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Jedna anonymizovaná oblast ve souřadnicích vzpřímeného analytického snímku.
 * [bitmap] je obsah k natažení do obalu tvaru (rozostření / pixelace / glitch), jinak null.
 */
data class AnonymizedRegion(
    val shape: RegionShape,
    val bitmap: Bitmap?,
    val mode: AnonymizationMode,
    val color: Int = Color.BLACK,
    /**
     * Zda region bitmapu vlastní (po použití se smí recyklovat). Maska je sdílená z [MaskProvider],
     * ta se nikdy recyklovat nesmí.
     */
    val ownsBitmap: Boolean = true,
    /** Neprůhlednost 0–1 (méně než 1 jen při mizení po ztrátě stopy, viz [TrackFade]). */
    val alpha: Float = 1f,
)

/**
 * Tvář nalezená ve snímku pro výběr klepnutím: id stopy z [FaceTracker], rámeček v pixelech
 * vzpřímeného snímku a příznak, zda je vyřazena z anonymizace.
 */
data class FaceBox(val id: Int, val rect: FloatRect, val excluded: Boolean)

/** Jeden zpracovaný snímek pro OverlayView a pro nahrávání. */
data class AnonymizedFrame(
    val imageWidth: Int,
    val imageHeight: Int,
    val regions: List<AnonymizedRegion>,
    val inferenceMs: Long,
    val timestampMs: Long,
    val mode: AnonymizationMode,
    val target: AnonymizationTarget,
    val faceCount: Int,
    val heldCount: Int = 0,
    /** Všechny sledované tváře (pro klepnutí a obrys vyřazených). */
    val faces: List<FaceBox> = emptyList(),
    /** Počet oblastí textu (OCR) ve snímku. */
    val textCount: Int = 0,
    /**
     * Čas pořízení snímku v µs na hodinách System.nanoTime (společné se zvukem); 0, když není znám.
     */
    val captureUs: Long = 0L,
    /** Počet zakrytých postav (režim „Celá postava“, od 1.7). */
    val personCount: Int = 0,
)
