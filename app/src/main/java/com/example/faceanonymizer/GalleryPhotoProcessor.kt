package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.IOException

/**
 * Anonymizace fotky z galerie nebo sdílené z jiné aplikace (od 2.0, dávka a sdílení).
 *
 * Fotka projde stejnou důkladnou detekcí jako „Kontrola před uložením“ ([FrameVerifier]: celý snímek,
 * zrcadlo, dlaždice), volitelně detektorem postav a SPZ/textem. Výstup je nový JPEG s vypáleným otočením;
 * metadata podle [AnonymizationSettings.stripMetadata] ([JpegMetadata]). Originál se nikam nekopíruje.
 * Volat z pracovního vlákna.
 */
class GalleryPhotoProcessor(
    private val context: Context,
    private val source: Uri,
    private val settings: AnonymizationSettings,
    private val cancelled: () -> Boolean,
    private val onProgress: (Float) -> Unit = {},
) {
    class Result(val uri: Uri?, val location: String, val faces: Int, val warning: String?)

    /** Výsledek bez uložení (pro porovnání před/po). Bitmapy uvolní volající. */
    class Rendered(val original: Bitmap, val anonymized: Bitmap, val faces: Int, val warning: String?, val sourceBytes: ByteArray)

    class Cancelled : Exception("Cancelled")

    fun run(): Result {
        val rendered = render()
        try {
            return save(rendered)
        } finally {
            rendered.original.recycle()
            rendered.anonymized.recycle()
        }
    }

    fun save(r: Rendered): Result {
        val keep = if (!settings.stripMetadata && JpegMetadata.isJpeg(r.sourceBytes)) r.sourceBytes else null
        val name = OfflineConfig.neutralName(PhotoSaver.stamp(), "jpg")
        val saved = PhotoSaver.writeJpeg(context, r.anonymized, keep, name)
        onProgress(1f)
        return Result(saved.uri, saved.location, r.faces, r.warning)
    }

    fun render(): Rendered {
        val bytes = readSource()
        check()
        val bitmap = decode(bytes) ?: throw IOException(context.getString(R.string.photo_err_decode))
        onProgress(0.1f)
        val warnings = ArrayList<String>()
        val regions = ArrayList<AnonymizedRegion>()
        var faces = 0
        try {
            if (settings.mode != AnonymizationMode.NONE) {
                val seed = System.currentTimeMillis()
                // Tváře: důkladná detekce (bez živé detekce = všechny nálezy jsou „nové“).
                val verifier = FrameVerifier.create(context, settings.sensitivity)
                if (verifier == null) {
                    warnings += context.getString(R.string.verify_unavailable)
                } else {
                    val candidates = try {
                        verifier.use { v -> v.detectAll(bitmap, cancelled) { f -> onProgress(0.1f + 0.6f * f) } }
                    } catch (e: FrameVerifier.Cancelled) {
                        throw Cancelled()
                    }
                    val merged = VerificationMerge.merge(
                        candidates, live = emptyList(), excluded = emptyList(),
                        imageAspect = bitmap.width / bitmap.height.toFloat(), minScore = settings.sensitivity.secondaryMinScore,
                    )
                    val tracked = merged.newFaces.mapIndexed { i, lm -> FaceTracker.TrackedFace(-(i + 1), lm, 0f, 0f, held = false) }
                    faces = tracked.size
                    regions += RegionBuilder.flatten(RegionBuilder.build(bitmap, tracked, settings.copy(smoothing = false), seed))
                    check()
                    if (settings.wholeBody) {
                        val detector = PersonDetector.create(context, settings.sensitivity, video = false)
                        if (detector == null) {
                            warnings += context.getString(R.string.err_person_unavailable, PersonDetector.MODEL_ASSET)
                        } else {
                            val boxes = detector.use { it.detect(bitmap, 0L) }
                            val persons = boxes.mapIndexed { i, b -> PersonTracker.Person(i, b, 1f, false) }
                            val faceBoxes = tracked.map { it.bounds }
                            regions += RegionBuilder.buildPersons(bitmap, persons, settings, seed, emptyList(), faceBoxes)
                        }
                    }
                }
                onProgress(0.8f)
                check()
                if (settings.textMode != TextMode.OFF) {
                    val rects = ArrayList<FloatRect>()
                    try {
                        rects += PlateScanner(context, PlateScanner.PHOTO_WORK_WIDTH, thorough = true).use { it.scan(bitmap) }
                    } catch (e: Exception) {
                        Log.w(TAG, "Detektor SPZ selhal.", e)
                    }
                    // OCR z Play služeb (doplněk, hlavně pro „Veškerý text“); bez nich se pokračuje.
                    val client = TextRecognizerClient(context)
                    try {
                        rects += TextRegionPlanner.plan(client.recognizeBlocking(bitmap), settings.textMode, bitmap.width, bitmap.height)
                    } catch (e: Exception) {
                        Log.w(TAG, "OCR fotky selhalo.", e)
                        if (settings.textMode == TextMode.ALL) warnings += context.getString(R.string.photo_warn_ocr)
                    } finally {
                        client.close()
                    }
                    regions += RegionBuilder.buildText(bitmap, rects, settings, seed)
                }
            }
            check()
            val anonymized = PhotoSaver.render(bitmap, regions)
            onProgress(0.95f)
            return Rendered(bitmap, anonymized, faces, warnings.joinToString("\n").ifEmpty { null }, bytes)
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        } finally {
            for (r in regions) if (r.ownsBitmap) r.bitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun check() {
        if (cancelled()) throw Cancelled()
    }

    private fun readSource(): ByteArray {
        val stream = context.contentResolver.openInputStream(source) ?: throw IOException(context.getString(R.string.photo_err_open))
        return stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_SOURCE_BYTES) throw IOException(context.getString(R.string.photo_err_too_big))
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /** Dekóduje se zmenšením na ≤ [MAX_SIDE] a s otočením podle EXIF (výstup je pak vzpřímený). */
    private fun decode(bytes: ByteArray): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    val long = maxOf(info.size.width, info.size.height)
                    if (long > MAX_SIDE) {
                        val scale = MAX_SIDE / long.toFloat()
                        decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                    }
                }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false).also { _ -> it.recycle() } }
            } catch (e: Exception) {
                Log.w(TAG, "ImageDecoder selhal, zkouším BitmapFactory.", e)
                decodeLegacy(bytes)
            }
        }
        return decodeLegacy(bytes)
    }

    private fun decodeLegacy(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        // Vlastní čtení EXIF (bez android.media.ExifInterface, který je na starých verzích chybový).
        val orientation = JpegMetadata.orientation(bytes)
        val matrix = ExifOrientation.matrix(orientation) ?: return raw
        val m = Matrix().apply { setValues(matrix) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
    }

    companion object {
        private const val TAG = "FaceAnonymizer"
        const val MAX_SIDE = 4096
        const val MAX_SOURCE_BYTES = 80L * 1024 * 1024
    }
}

/** Matice 3×3 (Android Matrix.setValues) pro EXIF orientaci 2–8; null pro 1/neznámou. Čistě JVM, testované. */
object ExifOrientation {
    fun matrix(orientation: Int): FloatArray? = when (orientation) {
        2 -> floatArrayOf(-1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f) // zrcadlo vodorovně
        3 -> floatArrayOf(-1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 1f) // 180°
        4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 1f) // zrcadlo svisle
        5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f) // transpozice
        6 -> floatArrayOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f) // 90° po směru
        7 -> floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f) // transverze
        8 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f) // 90° proti směru
        else -> null
    }

    /** Rozměr po otočení (orientace 5–8 prohodí šířku a výšku). */
    fun swapsSides(orientation: Int): Boolean = orientation in 5..8
}
