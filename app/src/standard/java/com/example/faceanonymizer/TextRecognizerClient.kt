package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * Obal ML Kit Text Recognition (latinka, nebalená varianta přes Google Play services).
 * Model stahuje Play services (jednou); rozpoznávání běží na zařízení, snímky se nikam neposílají.
 */
class TextRecognizerClient(private val context: Context) {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    @Volatile
    private var closed = false

    /** Požádá Play services o stažení modelu předem (bez čekání); chyby se jen zalogují. */
    fun requestModelDownload(onResult: (success: Boolean, message: String?) -> Unit) {
        try {
            val request = ModuleInstallRequest.newBuilder().addApi(recognizer).build()
            ModuleInstall.getClient(context).installModules(request)
                .addOnSuccessListener { onResult(true, null) }
                .addOnFailureListener { e -> onResult(false, e.message ?: e.javaClass.simpleName) }
        } catch (e: Exception) {
            Log.w(TAG, "Stažení modelu OCR nelze požádat.", e)
            onResult(false, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Asynchronně rozpozná text; výsledek / chyba se vrací na vlákně Play services (ne na hlavním). */
    fun recognizeAsync(bitmap: Bitmap, onResult: (List<TextLine>) -> Unit, onError: (Exception) -> Unit) {
        if (closed) return
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { text -> onResult(toLines(text)) }
                .addOnFailureListener { e -> onError(e) }
        } catch (e: Exception) {
            onError(e)
        }
    }

    /** Synchronní varianta pro offline zpracování (volat jen z pracovního vlákna). */
    fun recognizeBlocking(bitmap: Bitmap): List<TextLine> {
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), AWAIT_TIMEOUT_S, TimeUnit.SECONDS)
        return toLines(text)
    }

    fun close() {
        closed = true
        try {
            recognizer.close()
        } catch (e: Exception) {
            Log.w(TAG, "Zavření OCR selhalo.", e)
        }
    }

    private fun toLines(text: Text): List<TextLine> {
        val out = ArrayList<TextLine>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                out += TextLine(
                    line.text,
                    FloatRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat()),
                )
            }
        }
        return out
    }

    companion object {
        /** Sestavení „standard“ má OCR přes Google Play services (nahrazuje stub z „strict“). */
        const val AVAILABLE = true
        private const val TAG = "TextRecognizer"
        private const val AWAIT_TIMEOUT_S = 20L
    }
}
