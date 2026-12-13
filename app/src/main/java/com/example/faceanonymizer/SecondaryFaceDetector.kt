package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult
import java.io.IOException

/**
 * Doplňkový detektor obličejů: MediaPipe Face Detector (BlazeFace short-range, ~230 kB, součást
 * stejného `tasks-vision` – žádná nová závislost, funguje offline). Na rozdíl od Face Landmarkeru
 * najde i hlavu natočenou do profilu; pro anonymizaci stačí box.
 *
 * Běží synchronně na analytickém vlákně (zlomek milisekundy až jednotky ms na CPU). Živý náhled
 * používá režim IMAGE (každý snímek nezávisle, bez stavu), offline zpracování režim VIDEO.
 */
class SecondaryFaceDetector private constructor(
    private val detector: FaceDetector,
    private val video: Boolean,
) : AutoCloseable {

    /** Obličeje na snímku (normalizované boxy 0–1). [timestampMs] musí v režimu VIDEO ostře růst. */
    fun detect(bitmap: Bitmap, timestampMs: Long): List<DetectorFace> {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w <= 0f || h <= 0f) return emptyList()
        val image = BitmapImageBuilder(bitmap).build()
        val result: FaceDetectorResult = if (video) detector.detectForVideo(image, timestampMs) else detector.detect(image)
        return result.detections().mapNotNull { det ->
            val box = det.boundingBox()
            val rect = FloatRect(
                (box.left / w).coerceIn(0f, 1f),
                (box.top / h).coerceIn(0f, 1f),
                (box.right / w).coerceIn(0f, 1f),
                (box.bottom / h).coerceIn(0f, 1f),
            )
            if (!rect.isValid()) return@mapNotNull null
            val score = det.categories().firstOrNull()?.score() ?: 0f
            // BlazeFace: klíčové body 0 a 1 jsou oči (pravé a levé oko subjektu).
            val keypoints = det.keypoints().orElse(null)
            val eyeA = keypoints?.getOrNull(0)?.let { NormPoint(it.x(), it.y()) }
            val eyeB = keypoints?.getOrNull(1)?.let { NormPoint(it.x(), it.y()) }
            DetectorFace(rect, score, eyeA, eyeB)
        }
    }

    override fun close() {
        try {
            detector.close()
        } catch (error: Exception) {
            Log.w(TAG, "Zavření doplňkového detektoru selhalo.", error)
        }
    }

    companion object {
        private const val TAG = "FaceAnonymizer"
        const val MODEL_ASSET = "blaze_face_short_range.tflite"
        const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite"

        fun assetAvailable(context: Context): Boolean =
            try {
                context.assets.open(MODEL_ASSET).use { it.available() > 0 }
            } catch (_: IOException) {
                false
            }

        /** Vytvoří detektor, nebo vrátí null (chybí model / selhání) – anonymizace pak jede jen na landmarkeru. */
        fun create(context: Context, sensitivity: DetectionSensitivity, video: Boolean): SecondaryFaceDetector? {
            if (!assetAvailable(context)) return null
            return try {
                val base = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .setDelegate(Delegate.CPU)
                    .build()
                val options = FaceDetector.FaceDetectorOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(if (video) RunningMode.VIDEO else RunningMode.IMAGE)
                    .setMinDetectionConfidence(sensitivity.detectorThreshold)
                    .setMinSuppressionThreshold(0.3f)
                    .build()
                SecondaryFaceDetector(FaceDetector.createFromOptions(context, options), video)
            } catch (error: Exception) {
                Log.w(TAG, "Doplňkový detektor se nepodařilo vytvořit.", error)
                null
            }
        }
    }
}
