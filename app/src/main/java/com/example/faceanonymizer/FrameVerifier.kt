package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker

/**
 * Důkladná detekce na jednom čistém snímku (od 1.8, „Kontrola před uložením“).
 *
 * Pohledy: celý snímek a jeho vodorovné zrcadlo (Face Landmarker v režimu IMAGE + BlazeFace) a 4 překrývající
 * se dlaždice 2×2 (jen BlazeFace – malé a okrajové tváře jsou v dlaždici pro model 2–3× větší).
 * Výsledky jsou [ViewCandidate] v souřadnicích celého snímku; sloučení řeší [VerificationMerge].
 * Pomalé (stovky ms na CPU), proto jen před uložením fotky / v offline průchodu, nikdy v náhledu.
 */
class FrameVerifier private constructor(
    private val landmarker: FaceLandmarker?,
    private val detector: SecondaryFaceDetector?,
) : AutoCloseable {

    class Cancelled : Exception()

    /** Všechny pohledy (fotka). [cancelled] se kontroluje mezi pohledy; [onStep] hlásí postup 0–1. */
    fun detectAll(bitmap: Bitmap, cancelled: () -> Boolean = { false }, onStep: (Float) -> Unit = {}): List<ViewCandidate> {
        val out = ArrayList<ViewCandidate>()
        val tiles = ViewGeometry.tiles()
        val steps = 2 + tiles.size
        var step = 0
        fun tick() {
            if (cancelled()) throw Cancelled()
            onStep(++step / steps.toFloat())
        }
        out += landmarks(bitmap, flipped = false)
        out += detections(bitmap, ViewGeometry.VIEW_FULL)
        tick()
        val flipped = flip(bitmap)
        try {
            out += landmarks(flipped, flipped = true)
            out += detections(flipped, ViewGeometry.VIEW_FLIPPED).map { it.copy(rect = ViewGeometry.fromFlipped(it.rect)) }
        } finally {
            flipped.recycle()
        }
        tick()
        tiles.forEachIndexed { i, tile ->
            out += tileDetections(bitmap, tile, ViewGeometry.FIRST_TILE_VIEW + i)
            tick()
        }
        return out
    }

    /** Jen boxy detektoru ze zrcadla a dlaždic (doplněk ke snímku z videa, kde landmarker běží zvlášť). */
    fun detectExtraViews(bitmap: Bitmap): List<ViewCandidate> {
        val out = ArrayList<ViewCandidate>()
        out += detections(bitmap, ViewGeometry.VIEW_FULL)
        val flipped = flip(bitmap)
        try {
            out += detections(flipped, ViewGeometry.VIEW_FLIPPED).map { it.copy(rect = ViewGeometry.fromFlipped(it.rect)) }
        } finally {
            flipped.recycle()
        }
        ViewGeometry.tiles().forEachIndexed { i, tile -> out += tileDetections(bitmap, tile, ViewGeometry.FIRST_TILE_VIEW + i) }
        return out
    }

    private fun landmarks(bitmap: Bitmap, flipped: Boolean): List<ViewCandidate> {
        val marker = landmarker ?: return emptyList()
        val result = try {
            marker.detect(BitmapImageBuilder(bitmap).build())
        } catch (e: Exception) {
            Log.w(TAG, "Kontrola: landmarker selhal.", e)
            return emptyList()
        }
        return result.faceLandmarks().mapNotNull { face ->
            val pts = face.map { p ->
                val n = NormPoint(p.x(), p.y())
                if (flipped) ViewGeometry.pointFromFlipped(n) else n
            }
            val rect = FaceFusion.boundsOf(pts) ?: return@mapNotNull null
            ViewCandidate(rect, 1f, if (flipped) ViewGeometry.VIEW_FLIPPED else ViewGeometry.VIEW_FULL, pts)
        }
    }

    private fun detections(bitmap: Bitmap, view: Int): List<ViewCandidate> {
        val det = detector ?: return emptyList()
        return try {
            det.detect(bitmap, 0L).map { ViewCandidate(it.rect, it.score, view) }
        } catch (e: Exception) {
            Log.w(TAG, "Kontrola: detektor selhal.", e)
            emptyList()
        }
    }

    private fun tileDetections(bitmap: Bitmap, tile: FloatRect, view: Int): List<ViewCandidate> {
        val x = (tile.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y = (tile.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val w = (tile.width * bitmap.width).toInt().coerceAtMost(bitmap.width - x)
        val h = (tile.height * bitmap.height).toInt().coerceAtMost(bitmap.height - y)
        if (w < MIN_TILE_PX || h < MIN_TILE_PX) return emptyList()
        val crop = Bitmap.createBitmap(bitmap, x, y, w, h)
        // Skutečná dlaždice po zaokrouhlení na pixely.
        val real = FloatRect(
            x / bitmap.width.toFloat(), y / bitmap.height.toFloat(),
            (x + w) / bitmap.width.toFloat(), (y + h) / bitmap.height.toFloat(),
        )
        try {
            // Box useknutý vnitřním okrajem dlaždice se zahodí – tu tvář vidí sousední dlaždice nebo celý snímek.
            return detections(crop, view)
                .map { it.copy(rect = ViewGeometry.fromTile(it.rect, real)) }
                .filterNot { ViewGeometry.touchesInnerEdge(it.rect, real) }
        } finally {
            if (crop !== bitmap) crop.recycle()
        }
    }

    private fun flip(bitmap: Bitmap): Bitmap {
        val m = Matrix().apply { preScale(-1f, 1f) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    override fun close() {
        runCatching { landmarker?.close() }
        runCatching { detector?.close() }
    }

    companion object {
        private const val TAG = "FaceAnonymizer.Verify"
        private const val MIN_TILE_PX = 64

        /** Kolik tváří hledá landmarker při kontrole (víc než živě – čas tu nevadí). */
        const val MAX_FACES = 10

        /**
         * Vytvoří ověřovač. [withLandmarker] = false pro offline video (landmarker tam už běží v režimu VIDEO).
         * Vrací null, když nejde vytvořit nic.
         */
        fun create(context: Context, sensitivity: DetectionSensitivity, withLandmarker: Boolean = true): FrameVerifier? {
            val marker = if (withLandmarker && FaceAnonymizerHelper.modelAssetAvailable(context)) {
                try {
                    val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                        .setBaseOptions(
                            BaseOptions.builder()
                                .setModelAssetPath(FaceAnonymizerHelper.MODEL_ASSET)
                                .setDelegate(Delegate.CPU)
                                .build(),
                        )
                        .setRunningMode(RunningMode.IMAGE)
                        .setNumFaces(MAX_FACES)
                        .setMinFaceDetectionConfidence(sensitivity.landmarkerDetection)
                        .setMinFacePresenceConfidence(sensitivity.landmarkerPresence)
                        .setOutputFaceBlendshapes(false)
                        .build()
                    FaceLandmarker.createFromOptions(context, options)
                } catch (e: Exception) {
                    Log.w(TAG, "Kontrola: landmarker nejde vytvořit.", e)
                    null
                }
            } else {
                null
            }
            val detector = SecondaryFaceDetector.create(context, sensitivity, video = false)
            if (marker == null && detector == null) return null
            return FrameVerifier(marker, detector)
        }
    }
}
