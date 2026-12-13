package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Detektor celých postav pro režim „Celá postava“ (od 1.7): MediaPipe Object Detector
 * s modelem EfficientDet-Lite0 (int8, COCO), jen třída „person“. Součást stejné knihovny
 * `tasks-vision` – žádná nová závislost, funguje offline.
 *
 * Model je v assets jako `efficientdet_lite0_int8.bin` (přípona ne-.tflite → v APK se komprimuje,
 * ušetří ~1,2 MB) a načítá se do přímého bufferu (`setModelAssetBuffer`), takže komprese nevadí.
 *
 * Živý náhled: režim IMAGE (synchronně na analytickém vlákně, jen každý n-tý snímek);
 * offline: režim VIDEO.
 */
class PersonDetector private constructor(
    private val detector: ObjectDetector,
    private val video: Boolean,
) : AutoCloseable {

    /** Boxy postav normalizované 0–1. */
    fun detect(bitmap: Bitmap, timestampMs: Long): List<FloatRect> {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w <= 0f || h <= 0f) return emptyList()
        val image = BitmapImageBuilder(bitmap).build()
        val result = if (video) detector.detectForVideo(image, timestampMs) else detector.detect(image)
        return result.detections().mapNotNull { det ->
            val b = det.boundingBox()
            val rect = FloatRect(
                (b.left / w).coerceIn(0f, 1f),
                (b.top / h).coerceIn(0f, 1f),
                (b.right / w).coerceIn(0f, 1f),
                (b.bottom / h).coerceIn(0f, 1f),
            )
            rect.takeIf { it.isValid() }
        }
    }

    override fun close() {
        try {
            detector.close()
        } catch (error: Exception) {
            Log.w(TAG, "Zavření detektoru osob selhalo.", error)
        }
    }

    companion object {
        private const val TAG = "FaceAnonymizer"
        const val MODEL_ASSET = "efficientdet_lite0_int8.bin"
        const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite"
        const val MAX_PERSONS = 10

        @Volatile
        private var cachedModel: ByteBuffer? = null

        /** Model z assets do přímého bufferu (jednou za běh procesu; ~4,6 MB). */
        @Synchronized
        private fun model(context: Context): ByteBuffer? {
            cachedModel?.let { return it.duplicate() }
            return try {
                val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
                if (bytes.isEmpty()) return null
                val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                buffer.put(bytes)
                buffer.rewind()
                cachedModel = buffer
                buffer.duplicate()
            } catch (_: IOException) {
                null
            }
        }

        fun assetAvailable(context: Context): Boolean =
            try {
                context.assets.open(MODEL_ASSET).use { it.available() > 0 }
            } catch (_: IOException) {
                false
            }

        /** Detektor, nebo null (chybí model / selhání) – volající ohlásí uživateli. */
        fun create(context: Context, sensitivity: DetectionSensitivity, video: Boolean): PersonDetector? {
            val buffer = model(context) ?: return null
            return try {
                val base = BaseOptions.builder()
                    .setModelAssetBuffer(buffer)
                    .setDelegate(Delegate.CPU)
                    .build()
                val options = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(if (video) RunningMode.VIDEO else RunningMode.IMAGE)
                    .setScoreThreshold(sensitivity.personThreshold)
                    .setMaxResults(MAX_PERSONS)
                    .setCategoryAllowlist(listOf("person"))
                    .build()
                PersonDetector(ObjectDetector.createFromOptions(context, options), video)
            } catch (error: Exception) {
                Log.w(TAG, "Detektor osob se nepodařilo vytvořit.", error)
                null
            }
        }
    }
}
