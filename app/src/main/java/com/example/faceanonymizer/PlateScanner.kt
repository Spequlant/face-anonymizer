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
import kotlin.math.roundToInt

/**
 * Detekce SPZ offline (bez Play služeb a internetu).
 *
 * Od 2.0: když APK obsahuje model [PlateModel.ASSET] (jen zmenšená varianta `debugMinified` a release –
 * do běžného debug APK se pod 25 MB nevejde), běží vlastní detektor SSD MobileNetV2 (natrénovaný přes MediaPipe Model Maker, data CC BY 4.0) přes MediaPipe
 * ObjectDetector (stejný runtime jako detektor osob, žádná nová knihovna). Jinak, nebo když model selže,
 * heuristika [PlateHeuristic] z 1.9. Jedno vlákno na instanci; [close] uvolní model.
 *
 * [thorough] = důkladný režim (kontrola fotky, fotky z galerie): model běží na celém snímku i na
 * dlaždicích 2×2, heuristika ve vyšším rozlišení.
 */
class PlateScanner(
    context: Context? = null,
    private val workWidth: Int = PlateHeuristic.WORK_WIDTH,
    private val thorough: Boolean = false,
) : AutoCloseable {
    private var pixels = IntArray(0)
    private val model: PlateModel? = context?.let { PlateModel.create(it) }

    /** Běží model (true), nebo jen heuristika. */
    val usesModel: Boolean get() = model != null

    fun scan(bitmap: Bitmap): List<FloatRect> {
        if (bitmap.width < 32 || bitmap.height < 16) return emptyList()
        model?.let { m ->
            try {
                return m.detect(bitmap, thorough)
            } catch (e: Throwable) {
                Log.w(TAG, "Model SPZ selhal, použije se heuristika.", e)
            }
        }
        return heuristic(bitmap)
    }

    private fun heuristic(bitmap: Bitmap): List<FloatRect> {
        val w = minOf(workWidth, bitmap.width)
        val h = (bitmap.height * w / bitmap.width.toFloat()).roundToInt().coerceAtLeast(1)
        val src = if (w == bitmap.width) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        try {
            if (pixels.size != w * h) pixels = IntArray(w * h)
            src.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (src !== bitmap) src.recycle()
        }
        return PlateHeuristic.detect(pixels, w, h).map { it.rect }
    }

    override fun close() {
        model?.close()
    }

    companion object {
        private const val TAG = "FaceAnonymizer"

        /** Jak často (ms) se v živém náhledu hledají SPZ; mezi tím drží [TextRegionHold]. */
        const val LIVE_INTERVAL_MS = 200L

        /** Pracovní šířka heuristiky pro důkladnou kontrolu fotky (malé vzdálené SPZ). */
        const val PHOTO_WORK_WIDTH = 1280
    }
}

/** Natrénovaný detektor SPZ (od 2.0) přes MediaPipe ObjectDetector, režim IMAGE. */
class PlateModel private constructor(
    private val detector: ObjectDetector,
    private val guard: PlateGuard?,
) : AutoCloseable {
    private val lock = Any()
    private var closed = false
    private var verified = false

    /**
     * Od 2.0.1 pod zámkem: [close] (z jiného vlákna, např. při přechodu do offline režimu) nikdy nezavře model
     * uprostřed [detect] – použití nativního modelu po uvolnění by shodilo proces. Po zavření vrací prázdný seznam.
     */
    fun detect(bitmap: Bitmap, thorough: Boolean): List<FloatRect> = synchronized(lock) {
        if (closed) return emptyList()
        val boxes = detectLocked(bitmap, thorough)
        if (!verified) {
            verified = true
            guard?.markVerified()
        }
        boxes
    }

    private fun detectLocked(bitmap: Bitmap, thorough: Boolean): List<FloatRect> {
        val found = ArrayList<PlateBoxes.Scored>()
        found += run(bitmap, FULL)
        if (thorough) {
            for (tile in PlateBoxes.tiles()) {
                val crop = crop(bitmap, tile) ?: continue
                try {
                    found += run(crop, tile)
                } finally {
                    crop.recycle()
                }
            }
        }
        // Tvarová pojistka: model (hlavně na dlaždicích) občas označí celou fasádu nebo nápis.
        val plausible = found.filter { PlateBoxes.plausible(it.rect, bitmap.width, bitmap.height) }
        return PlateBoxes.suppress(plausible).map { PlateBoxes.pad(it.rect) }
    }

    private fun run(bitmap: Bitmap, tile: FloatRect): List<PlateBoxes.Scored> {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val result = detector.detect(BitmapImageBuilder(bitmap).build())
        return result.detections().mapNotNull { det ->
            val b = det.boundingBox()
            val score = det.categories().firstOrNull()?.score() ?: 0f
            val local = FloatRect(
                (b.left / w).coerceIn(0f, 1f), (b.top / h).coerceIn(0f, 1f),
                (b.right / w).coerceIn(0f, 1f), (b.bottom / h).coerceIn(0f, 1f),
            )
            if (!local.isValid()) return@mapNotNull null
            PlateBoxes.Scored(ViewGeometry.fromTile(local, tile), score)
        }
    }

    private fun crop(bitmap: Bitmap, tile: FloatRect): Bitmap? {
        val x = (tile.left * bitmap.width).toInt()
        val y = (tile.top * bitmap.height).toInt()
        val cw = ((tile.right - tile.left) * bitmap.width).toInt().coerceAtMost(bitmap.width - x)
        val ch = ((tile.bottom - tile.top) * bitmap.height).toInt().coerceAtMost(bitmap.height - y)
        if (cw < 32 || ch < 32) return null
        return Bitmap.createBitmap(bitmap, x, y, cw, ch)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { detector.close() }
        }
    }

    companion object {
        private const val TAG = "FaceAnonymizer"

        /** Přípona .bin: v APK se komprimuje; načítá se do přímého bufferu (jako detektor osob). */
        const val ASSET = "plate_detector.bin"

        /** Práh skóre (měřeno na 58 fotkách z Wikimedia Commons, viz app/src/plateModel/README.md). */
        const val SCORE_THRESHOLD = 0.30f
        const val MAX_RESULTS = 8
        private val FULL = FloatRect(0f, 0f, 1f, 1f)

        @Volatile
        private var cached: ByteBuffer? = null

        @Volatile
        private var missing = false

        @Synchronized
        private fun buffer(context: Context): ByteBuffer? {
            cached?.let { return it.duplicate() }
            if (missing) return null
            return try {
                val bytes = context.assets.open(ASSET).use { it.readBytes() }
                if (bytes.isEmpty()) {
                    missing = true
                    return null
                }
                val b = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                b.put(bytes)
                b.rewind()
                cached = b
                b.duplicate()
            } catch (_: IOException) {
                missing = true
                null
            }
        }

        fun available(context: Context): Boolean = buffer(context) != null

        fun create(context: Context): PlateModel? {
            // Po nativním pádu při načtení modelu (viz PlateGuard) se model už nepoužije – jede heuristika.
            val guard = CrashReporter.plateGuard(context)
            if (guard.isDisabled()) return null
            val model = buffer(context) ?: return null
            guard.markPending()
            return try {
                val base = BaseOptions.builder().setModelAssetBuffer(model).setDelegate(Delegate.CPU).build()
                val options = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.IMAGE)
                    .setScoreThreshold(SCORE_THRESHOLD)
                    .setMaxResults(MAX_RESULTS)
                    .build()
                PlateModel(ObjectDetector.createFromOptions(context, options), guard)
            } catch (e: Throwable) {
                // Ošetřená chyba (výjimka, ne pád procesu): model se prostě nepoužije.
                Log.w(TAG, "Model SPZ se nepodařilo načíst.", e)
                guard.markVerified()
                CrashReporter.recordCaught(context, "načtení modelu SPZ", e)
                null
            }
        }
    }
}

/** Čisté výpočty kolem boxů SPZ (dlaždice, potlačení překryvů, okraj) – JVM, testované. */
object PlateBoxes {
    data class Scored(val rect: FloatRect, val score: Float)

    /** Okraj kolem boxu (model kreslí těsně kolem značky; rozmazání má přesahovat). */
    const val PAD = 0.15f
    const val NMS_IOU = 0.4f

    /** Dlaždice 2×2 s 20% překryvem (malé vzdálené značky). */
    fun tiles(): List<FloatRect> = listOf(
        FloatRect(0f, 0f, 0.6f, 0.6f), FloatRect(0.4f, 0f, 1f, 0.6f),
        FloatRect(0f, 0.4f, 0.6f, 1f), FloatRect(0.4f, 0.4f, 1f, 1f),
    )

    fun suppress(items: List<Scored>): List<Scored> {
        val out = ArrayList<Scored>()
        for (c in items.sortedByDescending { it.score }) {
            if (out.none { iou(it.rect, c.rect) > NMS_IOU }) out += c
        }
        return out
    }

    /** Poměr stran SPZ v pixelech (EU 520×110 ≈ 4,7; čtvercové moto/US ≈ 1,5–2) a strop plochy. */
    const val MIN_ASPECT = 1.3f
    const val MAX_ASPECT = 6.5f
    const val MAX_AREA = 0.04f

    /**
     * Je box věrohodná SPZ? Na 58 fotkách z Wikimedia Commons tahle pojistka vyřadila 31 z 90 boxů modelu
     * (obří boxy přes fasády a cedule z dlaždic), skutečné značky zůstaly.
     */
    fun plausible(r: FloatRect, imageW: Int, imageH: Int): Boolean {
        val w = (r.right - r.left) * imageW
        val h = (r.bottom - r.top) * imageH
        if (w <= 0f || h <= 0f) return false
        val aspect = w / h
        val area = (r.right - r.left) * (r.bottom - r.top)
        return aspect in MIN_ASPECT..MAX_ASPECT && area <= MAX_AREA
    }

    fun pad(r: FloatRect, pad: Float = PAD): FloatRect {
        val dx = (r.right - r.left) * pad
        val dy = (r.bottom - r.top) * pad
        return FloatRect(
            (r.left - dx).coerceAtLeast(0f), (r.top - dy).coerceAtLeast(0f),
            (r.right + dx).coerceAtMost(1f), (r.bottom + dy).coerceAtMost(1f),
        )
    }

    fun iou(a: FloatRect, b: FloatRect): Float {
        val l = maxOf(a.left, b.left)
        val t = maxOf(a.top, b.top)
        val r = minOf(a.right, b.right)
        val btm = minOf(a.bottom, b.bottom)
        if (r <= l || btm <= t) return 0f
        val inter = (r - l) * (btm - t)
        val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter
        return if (union <= 0f) 0f else inter / union
    }
}
