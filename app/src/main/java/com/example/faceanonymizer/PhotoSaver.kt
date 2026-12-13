package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Poslední zpracovaný snímek z analýzy: vzpřímený (u přední kamery zrcadlený) bitmap + oblasti. */
class FrameCapture(
    val bitmap: Bitmap,
    /** Oblasti bez předpovědi polohy (snímek i landmarky jsou ze stejného okamžiku). */
    val regions: List<AnonymizedRegion>,
    /** SystemClock.uptimeMillis() v okamžiku výsledku. */
    val uptimeMs: Long,
    /** Normalizované boxy tváří, které živá detekce anonymizovala (pro „Kontrolu před uložením“, od 1.8). */
    val liveFaces: List<FloatRect> = emptyList(),
    /** Normalizované boxy tváří vyřazených klepnutím / „Jen já“ – kontrola je nesmí zakrýt. */
    val excludedFaces: List<FloatRect> = emptyList(),
    /** Nastavení v okamžiku snímku (režim, citlivost…). */
    val settings: AnonymizationSettings = AnonymizationSettings(),
)

/** „Kontrola před uložením“ fotky (od 1.8): důkladná detekce na čistém snímku a oblasti pro nové tváře. */
object PhotoCheck {
    class Outcome(
        /** Oblasti pro tváře, které živá detekce přehlédla (kreslí se navíc k živým). */
        val regions: List<AnonymizedRegion>,
        val added: Int,
        /** false = kontrolu nešlo spustit (modely se nenačetly) – fotka se uloží s živou detekcí. */
        val available: Boolean,
    )

    /** Volat z pracovního vlákna. Při zrušení vyhodí [FrameVerifier.Cancelled]. */
    fun run(context: Context, capture: FrameCapture, cancelled: () -> Boolean, onStep: (Float) -> Unit): Outcome {
        val s = capture.settings
        if (s.mode == AnonymizationMode.NONE) return Outcome(emptyList(), 0, true)
        val verifier = FrameVerifier.create(context, s.sensitivity) ?: return Outcome(emptyList(), 0, false)
        val candidates = verifier.use { it.detectAll(capture.bitmap, cancelled, onStep) }
        if (cancelled()) throw FrameVerifier.Cancelled()
        val bmp = capture.bitmap
        val merged = VerificationMerge.merge(
            candidates,
            live = capture.liveFaces,
            excluded = capture.excludedFaces,
            imageAspect = bmp.width / bmp.height.toFloat(),
            minScore = s.sensitivity.secondaryMinScore,
        )
        // SPZ důkladně (model na celém snímku i dlaždicích, jinak heuristika ve vyšším rozlišení); bez OCR z Play služeb.
        val plateRegions = if (s.textMode != TextMode.OFF) {
            val plates = try {
                PlateScanner(context, PlateScanner.PHOTO_WORK_WIDTH, thorough = true).use { it.scan(bmp) }
            } catch (e: Exception) {
                emptyList()
            }
            RegionBuilder.buildText(bmp, plates, s, capture.uptimeMs)
        } else {
            emptyList()
        }
        if (merged.newFaces.isEmpty()) return Outcome(plateRegions, 0, true)
        val faces = merged.newFaces.mapIndexed { i, lm -> FaceTracker.TrackedFace(-(i + 1), lm, 0f, 0f, held = false) }
        // Bez vyhlazování a rozšíření podle rychlosti: statická fotka.
        val regions = RegionBuilder.flatten(RegionBuilder.build(bmp, faces, s.copy(smoothing = false), capture.uptimeMs))
        return Outcome(plateRegions + regions, faces.size, true)
    }
}

/** Uloží anonymizovanou fotku (JPEG) do Pictures/FaceAnonymizer. */
object PhotoSaver {
    const val JPEG_QUALITY = 92

    class Saved(val uri: Uri?, val location: String)

    /** Volat z pracovního vlákna (ne z hlavního, ne z vlákna analýzy). */
    fun save(context: Context, capture: FrameCapture, extraRegions: List<AnonymizedRegion> = emptyList()): Saved {
        val burned = render(capture.bitmap, capture.regions + extraRegions)
        try {
            // Fotka z kamery nemá žádný zdroj s EXIF: výstup je vždy bez metadat.
            return writeJpeg(context, burned, keepExifFrom = null)
        } finally {
            burned.recycle()
        }
    }

    /** Nová bitmapa = [source] + vypálené oblasti. Kreslí se vždy z ČISTÉHO snímku. */
    fun render(source: Bitmap, regions: List<AnonymizedRegion>): Bitmap {
        val burned = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(burned)
        canvas.drawBitmap(source, 0f, 0f, null)
        RegionPainter().draw(canvas, regions)
        return burned
    }

    /**
     * Zakóduje JPEG a uloží ho. Od 2.0 se výstup vždy projde [JpegMetadata.strip] (pojistka i pro kodéry,
     * které by EXIF přidaly); [keepExifFrom] = původní JPEG, jehož EXIF se má zachovat (volba
     * „Odstranit metadata“ vypnutá) – orientace se nastaví na 1 a náhled se vynechá.
     */
    fun writeJpeg(context: Context, bitmap: Bitmap, keepExifFrom: ByteArray?, name: String = defaultName()): Saved {
        val encoded = ByteArrayOutputStream(bitmap.width * bitmap.height / 4)
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, encoded)) throw IOException("JPEG encoding failed.")
        val bytes = JpegMetadata.strip(encoded.toByteArray(), keepExifFrom)
        val store = OutputStore(context)
        val target = store.create(name, OutputStore.Kind.IMAGE)
        try {
            val stream = target.pfd?.let { FileOutputStream(it.fileDescriptor) }
                ?: FileOutputStream(target.file ?: throw IOException("Missing target file."))
            stream.use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            val uri = store.publish(target)
            return Saved(uri, target.label)
        } catch (e: Exception) {
            store.discard(target)
            throw e
        }
    }

    fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun defaultName(): String = "FaceAnonymizer_" + stamp() + ".jpg"
}
