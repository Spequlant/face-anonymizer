package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap

/**
 * Sestavení „strict“ (od 2.1): bez Google Play services, ML Kit i Firebase, a tedy bez oprávnění INTERNET.
 * Rozpoznávání veškerého textu (OCR) tu proto není; SPZ hledá vestavěný offline detektor ([PlateScanner]).
 * Stejné API jako ve „standard“, aby zbytek aplikace zůstal beze změny; volání vždy hlásí nedostupnost.
 */
@Suppress("UNUSED_PARAMETER")
class TextRecognizerClient(context: Context) {
    fun requestModelDownload(onResult: (success: Boolean, message: String?) -> Unit) = onResult(true, null)

    fun recognizeAsync(bitmap: Bitmap, onResult: (List<TextLine>) -> Unit, onError: (Exception) -> Unit) =
        onError(UnsupportedOperationException(UNAVAILABLE))

    fun recognizeBlocking(bitmap: Bitmap): List<TextLine> = throw UnsupportedOperationException(UNAVAILABLE)

    fun close() = Unit

    companion object {
        const val AVAILABLE = false
        private const val UNAVAILABLE = "OCR není v offline sestavení k dispozici."
    }
}
