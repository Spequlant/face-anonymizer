package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.StringRes
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline anonymizace videa z galerie.
 *
 * Postup pro každý snímek: dekodér (MediaCodec, ByteBuffer) → YUV→ARGB s rotací a škálováním →
 * FaceLandmarker v režimu VIDEO → [FaceTracker] (vyhlazení bez předpovědi) → [RegionBuilder] +
 * [RegionPainter] do bitmapy → ARGB→YUV → H.264 kodér s původním časovým razítkem →
 * MediaMuxer. Zvuk se kopíruje beze změny (bez překódování) a prokládá se podle časových razítek.
 *
 * Běží synchronně na volajícím vlákně (služba mu dává vlastní vlákno).
 */
class OfflineVideoProcessor(
    private val context: Context,
    private val source: Uri,
    private val settings: AnonymizationSettings,
    private val cancelled: AtomicBoolean,
    /** Ruční úpravy z editoru (od 1.9): přidané sledované oblasti a odebrané tváře. */
    private val edits: VideoEdits = VideoEdits(),
    private val onProgress: (progress: Float, etaSeconds: Long?) -> Unit,
) {
    /** [report] (od 2.1): úseky videa, kde si detekce nebyla jistá; null, když se nesbíralo. */
    class Result(val uri: Uri?, val location: String, val warning: String?, val report: ProcessingReport? = null)

    /** Chyba se srozumitelnou zprávou pro uživatele (už přeloženou). */
    class ProcessingException(message: String, cause: Throwable? = null) : Exception(message, cause)

    class CancelledException : Exception("Cancelled")

    private fun str(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    private val store = OutputStore(context)
    private val painter = RegionPainter()

    // Zdroje k uvolnění.
    private var videoExtractor: MediaExtractor? = null
    private var videoExtractorRelease: ReleaseOnce? = null
    private val softwareCodecs: Boolean = CrashReporter.safeMode(context).softwareCodecs()
    private var audioSource: AudioSampleSource? = null
    private var audioMime: String? = null
    private var decoder: MediaCodec? = null
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var landmarker: FaceLandmarker? = null
    private var secondary: SecondaryFaceDetector? = null
    private var personDetector: PersonDetector? = null
    private val personTracker = PersonTracker()
    private val pads = PadSmoother()
    private var personEvery = 2
    private var personFrame = 0
    private var scheduler = DetectorScheduler(DetectionSensitivity.DEFAULT.detectorEveryNth)
    private var secondaryGate = SecondaryFaceGate(DetectionSensitivity.DEFAULT.secondaryMinScore)

    /** „Kontrola“ (od 1.8): detektor i na zrcadle a dlaždicích; boxy pak potvrzuje brána v čase. */
    private var verifier: FrameVerifier? = null
    private var textClient: TextRecognizerClient? = null

    /** SPZ bez modelu a bez Play služeb (od 1.9); běží i když OCR chybí nebo selže. */
    private var plateScanner: PlateScanner? = null
    private val manualTracker = ManualRegionTracker(edits.added)
    private val exclusionBinder = ExclusionBinder(edits.removed, followAppearance = settings.followExcluded)
    private val reportBuilder = ReportBuilder()

    /** HDR zdroj (od 2.1): snímky se po převodu z YUV tone-mapují na SDR BT.709; null = SDR. */
    private var hdrTransfer: HdrTransfer? = null
    private var trackLuma = IntArray(0)
    private val textHold = TextRegionHold(TextRegionHold.DEFAULT_HOLD_MS)
    private var ocrEveryFrames = 6
    private var ocrFailures = 0
    private var frameIndex = 0
    private var output: OutputStore.Target? = null

    private var muxerStarted = false
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var audioBuffer: ByteBuffer? = null
    private var warning: String? = null
    private var encoderEos = false
    private var lastVideoPtsUs = Long.MIN_VALUE

    // Konfigurace.
    private var outW = 0
    private var outH = 0
    private var rotation = 0
    private var durationUs = 0L
    private var yuvToArgb: YuvToArgb? = null
    private var argbToYuv: ArgbToYuv? = null
    private var encoderStandard = ColorStandard.BT709
    private var encoderFullRange = false

    // Pracovní paměť.
    private var yBytes = ByteArray(0)
    private var uBytes = ByteArray(0)
    private var vBytes = ByteArray(0)
    private lateinit var argb: IntArray
    private lateinit var bitmap: Bitmap
    private lateinit var canvas: Canvas
    private lateinit var outY: ByteArray
    private lateinit var outU: ByteArray
    private lateinit var outV: ByteArray

    private var lastLandmarkTsMs = -1L
    private var cropLeft = 0
    private var cropTop = 0
    private var cropW = 0
    private var cropH = 0
    private var decStandardCode: Int? = null
    private var decRangeCode: Int? = null

    fun run(): Result {
        try {
            return process()
        } catch (e: CancelledException) {
            store.discard(output)
            output = null
            throw e
        } catch (e: ProcessingException) {
            store.discard(output)
            output = null
            throw e
        } catch (e: Throwable) {
            store.discard(output)
            output = null
            Log.e(TAG, "Zpracování selhalo.", e)
            throw ProcessingException(friendly(e), e)
        } finally {
            releaseAll()
        }
    }

    // ------------------------------------------------------------------ hlavní průběh

    private val trace = CrashReporter.trace(context)

    private fun process(): Result {
        // Od 2.0.2: otevření zdroje, dotazy na kodeky a příprava zvuku běží pod zámkem [MediaNativeLock]
        // (miniatura z UI vlákna se s nimi nepřekrývá).
        val src = MediaNativeLock.runAlways(MEDIA_LOCK_MS) { openSource() }
        val extractor = src.extractor
        val inFormat = src.inFormat
        val mime = src.mime
        val fps = src.fps
        val bitrate = src.bitrate

        trace.stage("načtení modelu tváří")
        landmarker = createLandmarker()
        // Doplňkový detektor (profil) v režimu VIDEO; bez modelu se jede jen na landmarkeru.
        scheduler = DetectorScheduler(settings.sensitivity.detectorEveryNth)
        secondaryGate = SecondaryFaceGate(settings.sensitivity.secondaryMinScore)
        secondary = SecondaryFaceDetector.create(context, settings.sensitivity, video = true)
        trace.stage("načtení dalších detektorů (profil, kontrola)")
        if (settings.verifyVideo && settings.mode != AnonymizationMode.NONE) {
            verifier = FrameVerifier.create(context, settings.sensitivity, withLandmarker = false)
        }
        if (settings.textMode != TextMode.OFF && settings.mode != AnonymizationMode.NONE) {
            trace.stage("načtení OCR a detektoru SPZ")
            if (TextRecognizerClient.AVAILABLE) {
                textClient = TextRecognizerClient(context)
            } else if (settings.textMode == TextMode.ALL) {
                addWarning(str(R.string.off_warn_no_ocr_strict))
            }
            plateScanner = PlateScanner(context)
            // OCR zhruba 5× za sekundu videa (každý N-tý snímek), mezi běhy platí podržení 500 ms.
            ocrEveryFrames = maxOf(1, Math.round(fps / OCR_HZ))
        }
        if (settings.wholeBody && settings.mode != AnonymizationMode.NONE) {
            personDetector = PersonDetector.create(context, settings.sensitivity, video = true)
            personEvery = settings.sensitivity.personEveryNth.coerceAtLeast(1)
            if (personDetector == null) addWarning(str(R.string.err_person_unavailable, PersonDetector.MODEL_ASSET))
        }
        // Od 1.7: podržení + mizení + znovurozpoznání po zakrytí (jako v živém náhledu).
        val tracker = FaceTracker.live(smoothing = settings.smoothing)

        val displayName = queryDisplayName()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outName = if (settings.stripMetadata) {
            OfflineConfig.neutralName(stamp, "mp4")
        } else {
            OfflineConfig.outputName(displayName, stamp)
        }
        trace.stage("vytvoření výstupního souboru")
        val target = store.create(outName)
        output = target
        muxer = createMuxer(target)

        allocateBuffers()
        if (hdrTransfer != null) {
            // Výstup po tone-mappingu je SDR BT.709 s omezeným rozsahem (zdrojové BT.2020 / PQ / HLG už neplatí).
            encoderStandard = ColorStandard.BT709
            encoderFullRange = false
        } else {
            encoderStandard = ColorStandard.fromCode(
                intOrNull(inFormat, MediaFormat.KEY_COLOR_STANDARD), outW, outH,
            )
            encoderFullRange = ColorStandard.isFullRange(intOrNull(inFormat, MediaFormat.KEY_COLOR_RANGE))
        }
        argbToYuv = ArgbToYuv(encoderStandard, encoderFullRange)
        trace.stage("kodér + dekodér: spuštění")
        startEncoder(fps, bitrate)
        startDecoder(inFormat, mime)
        trace.stage("zpracování snímků")

        val startedAt = SystemClock.elapsedRealtime()
        var lastReport = 0L
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var decoderDone = false
        var frames = 0
        var lastPtsUs = 0L
        val dec = decoder!!
        val localExtractor = extractor

        while (!decoderDone) {
            checkCancelled()
            if (!inputDone) {
                val inIndex = dec.dequeueInputBuffer(TIMEOUT_US)
                if (inIndex >= 0) {
                    val buffer = dec.getInputBuffer(inIndex)!!
                    val sampleSize = localExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(inIndex, 0, sampleSize, localExtractor.sampleTime, 0)
                        localExtractor.advance()
                    }
                }
            }

            val outIndex = dec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> readDecoderFormat(dec.outputFormat)
                outIndex >= 0 -> {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0) {
                        val image = dec.getOutputImage(outIndex)
                            ?: throw ProcessingException(
                                str(R.string.off_err_decoder_format),
                            )
                        try {
                            processFrame(image, info.presentationTimeUs, tracker)
                        } finally {
                            image.close()
                        }
                        frames++
                        lastPtsUs = info.presentationTimeUs
                    }
                    dec.releaseOutputBuffer(outIndex, false)
                    if (eos) decoderDone = true
                }
            }
            drainEncoder(0)

            val now = SystemClock.elapsedRealtime()
            if (now - lastReport >= REPORT_INTERVAL_MS && frames > 0) {
                lastReport = now
                reportProgress(lastPtsUs, now - startedAt)
            }
        }

        if (frames == 0) throw ProcessingException(str(R.string.off_err_no_frames))

        // Konec: EOS do kodéru a dočerpání.
        signalEncoderEos()
        while (!encoderEos) {
            checkCancelled()
            drainEncoder(TIMEOUT_US)
        }
        trace.stage("dokončení zvuku")
        pumpAudio(Long.MAX_VALUE)
        if (!muxerStarted) throw ProcessingException(str(R.string.off_err_no_output))

        trace.stage("uzavření MP4 (muxer.stop)")
        muxer?.stop()
        muxer?.release()
        muxer = null
        trace.stage("úklid metadat")
        if (settings.stripMetadata) MetadataCleaner.cleanVideo(context, target.uri, target.file, target.pfd)
        trace.stage("zveřejnění v galerii")
        val uri = store.publish(target)
        output = null
        onProgress(1f, 0L)
        return Result(uri, target.label, warning, reportBuilder.build())
    }

    private class SourceInfo(
        val extractor: MediaExtractor,
        val inFormat: MediaFormat,
        val mime: String,
        val fps: Int,
        val bitrate: Int,
    )

    /** Otevře zdroj, vybere velikost výstupu a připraví zvuk (volá se pod [MediaNativeLock]). */
    private fun openSource(): SourceInfo {
        trace.stage("otevření zdroje (MediaExtractor)")
        val extractor = MediaExtractor()
        videoExtractor = extractor
        videoExtractorRelease = ReleaseOnce { extractor.release() }
        try {
            extractor.setDataSource(context, source, null)
        } catch (e: Exception) {
            throw ProcessingException(str(R.string.off_err_open, e.message ?: e.javaClass.simpleName), e)
        }
        val videoIndex = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: throw ProcessingException("Soubor neobsahuje video stopu.")
        val inFormat = extractor.getTrackFormat(videoIndex)
        val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
        configureColor(mime, inFormat)

        val codedW = inFormat.getInteger(MediaFormat.KEY_WIDTH)
        val codedH = inFormat.getInteger(MediaFormat.KEY_HEIGHT)
        rotation = OfflineConfig.normalizeRotation(intOrNull(inFormat, MediaFormat.KEY_ROTATION) ?: 0)
        val (upW, upH) = OfflineConfig.uprightSize(codedW, codedH, rotation)
        trace.stage("chooseEncoderSize (${upW}x$upH)")
        val size = chooseEncoderSize(upW, upH)
        outW = size.first
        outH = size.second
        durationUs = longOrNull(inFormat, MediaFormat.KEY_DURATION) ?: 0L
        val fps = OfflineConfig.frameRate(floatOrNull(inFormat, MediaFormat.KEY_FRAME_RATE))
        val bitrate = OfflineConfig.bitrate(outW, outH, fps, intOrNull(inFormat, MediaFormat.KEY_BIT_RATE))

        setupAudio()
        extractor.selectTrack(videoIndex)
        return SourceInfo(extractor, inFormat, mime, fps, bitrate)
    }

    // ------------------------------------------------------------------ jedním snímkem

    private var traceFirstFrame = true
    private var traceFirstPlate = true

    private fun processFrame(image: Image, ptsUs: Long, tracker: FaceTracker) {
        if (traceFirstFrame) {
            traceFirstFrame = false
            trace.stage("první snímek (převod, detekce)")
        }
        val converter = yuvToArgb ?: YuvToArgb(
            // HDR bez údaje o standardu je prakticky vždy BT.2020 (PQ / HLG).
            ColorStandard.fromCode(decStandardCode ?: if (hdrTransfer != null) ColorStandard.CODE_BT2020 else null, outW, outH),
            ColorStandard.isFullRange(decRangeCode),
        ).also { yuvToArgb = it }

        val crop = image.cropRect
        cropLeft = crop.left
        cropTop = crop.top
        cropW = crop.width()
        cropH = crop.height()

        val planes = image.planes
        yBytes = readPlane(planes[0], yBytes)
        uBytes = readPlane(planes[1], uBytes)
        vBytes = readPlane(planes[2], vBytes)
        converter.convert(
            yBytes, planes[0].rowStride, planes[0].pixelStride,
            uBytes, vBytes, planes[1].rowStride, planes[1].pixelStride,
            cropLeft, cropTop, cropW, cropH, rotation, outW, outH, argb,
        )
        hdrTransfer?.let { HdrToneMapper.toSdr(argb, outW * outH, it) }
        bitmap.setPixels(argb, 0, outW, 0, 0, outW, outH)

        // MediaPipe VIDEO vyžaduje ostře rostoucí časová razítka v ms.
        var tsMs = ptsUs / 1000L
        if (tsMs <= lastLandmarkTsMs) tsMs = lastLandmarkTsMs + 1
        lastLandmarkTsMs = tsMs

        val result = landmarker!!.detectForVideo(BitmapImageBuilder(bitmap).build(), tsMs)
        val landmarkerFaces = result.faceLandmarks().map { face -> face.map { NormPoint(it.x(), it.y()) } }
        val extraFaces = secondaryFaces(tsMs)
        val detected = FaceFusion.fuse(landmarkerFaces, extraFaces)
        // Slabé nálezy (jen doplňkový detektor, skóre pod „jistou tváří“) jdou do reportu ke kontrole.
        val landmarkerBounds = landmarkerFaces.mapNotNull { FaceFusion.boundsOf(it) }
        val weakScores = extraFaces
            .filter { d -> d.score < SecondaryFaceGate.STRONG_SCORE && landmarkerBounds.none { FaceFusion.isDuplicate(d.rect, it) } }
            .map { it.score }
        val signatures = detected.map { AppearanceSampler.sample(bitmap, AppearanceSampler.bounds(it)) }
        val tracked = tracker.update(tsMs, detected, signatures) { id -> exclusionBinder.isExcluded(id) }
        // Ruční odebrání (od 1.9): značka z editoru se naváže na stopu, která je v tu chvíli na místě klepnutí.
        exclusionBinder.update(ptsUs, tracked.faces.map { FaceCandidate(it.id, it.bounds, it.signature, it.held) })
        reportBuilder.add(
            FrameObs(
                tsMs,
                tracked.faces.map {
                    val b = it.bounds
                    TrackObs(
                        it.id, it.held, (b.left + b.right) / 2f, (b.top + b.bottom) / 2f,
                        excluded = exclusionBinder.isExcluded(it.id),
                        inferred = exclusionBinder.isInferred(it.id),
                    )
                },
                weakScores,
            ),
        )
        val toAnonymize = tracked.faces.filter { !exclusionBinder.isExcluded(it.id) }
        val excludedBounds = tracked.faces.filter { exclusionBinder.isExcluded(it.id) }.map { it.bounds }
        pads.retain(tracked.faces.mapTo(HashSet()) { it.id })
        val perFace = RegionBuilder.build(bitmap, toAnonymize, settings, tsMs, pads, tsMs)
        val personRegions = personRegionsFor(tsMs, toAnonymize, excludedBounds)
        val manualRegions = manualRegionsFor(ptsUs, tsMs, toAnonymize)
        val textRegions = textRegionsFor(tsMs)
        val regions = personRegions + RegionBuilder.flatten(perFace) + manualRegions + textRegions
        if (regions.isNotEmpty()) {
            painter.draw(canvas, regions)
            for (region in regions) if (region.ownsBitmap) region.bitmap?.recycle()
            bitmap.getPixels(argb, 0, outW, 0, 0, outW, outH)
        }

        argbToYuv!!.convert(argb, outW, outH, outY, outU, outV)
        queueToEncoder(ptsUs)
    }

    /** Celé postavy (od 1.7): detektor osob na každém n-tém snímku, mezi tím podržení v [PersonTracker]. */
    private fun personRegionsFor(
        tsMs: Long,
        faces: List<FaceTracker.TrackedFace>,
        excludedFaces: List<FloatRect>,
    ): List<AnonymizedRegion> {
        val detector = personDetector ?: return emptyList()
        val boxes = if (personFrame++ % personEvery == 0) {
            try {
                detector.detect(bitmap, tsMs)
            } catch (e: Exception) {
                Log.w(TAG, "Detektor osob selhal na snímku.", e)
                null
            }
        } else {
            null
        }
        val persons = personTracker.update(tsMs, boxes)
        return RegionBuilder.buildPersons(bitmap, persons, settings, tsMs, excludedFaces, faces.map { it.bounds })
    }

    /** Ručně přidané oblasti (od 1.9): sledování šablonou na zmenšeném jasu + přichycení k detekovaným tvářím. */
    private fun manualRegionsFor(ptsUs: Long, tsMs: Long, faces: List<FaceTracker.TrackedFace>): List<AnonymizedRegion> {
        if (manualTracker.isEmpty || settings.mode == AnonymizationMode.NONE || !manualTracker.anyActive(ptsUs)) {
            return emptyList()
        }
        val (luma, lh) = ManualRegionTracker.downscaleLuma(argb, outW, outH, ManualRegionTracker.WORK_WIDTH, trackLuma)
        trackLuma = luma
        val lw = minOf(ManualRegionTracker.WORK_WIDTH, outW)
        val rects = manualTracker.update(ptsUs, luma, lw, lh, faces.map { it.bounds })
        return RegionBuilder.buildBoxes(bitmap, rects, settings, tsMs)
    }

    /** OCR každého N-tého snímku (synchronně, před kreslením) + podržení; chyby OCR video nezastaví. */
    private fun textRegionsFor(tsMs: Long): List<AnonymizedRegion> {
        if (textClient == null && plateScanner == null) return emptyList()
        val client = textClient
        val run = frameIndex++ % ocrEveryFrames == 0
        if (run) {
            plateScanner?.let { scanner ->
                try {
                    if (traceFirstPlate) {
                        traceFirstPlate = false
                        trace.stage("první běh detektoru SPZ")
                    }
                    val plates = scanner.scan(bitmap)
                    if (plates.isNotEmpty()) textHold.update(tsMs, plates)
                } catch (e: Exception) {
                    Log.w(TAG, "Detektor SPZ selhal na snímku.", e)
                }
            }
        }
        if (run && client != null) {
            try {
                val lines = client.recognizeBlocking(bitmap)
                textHold.update(tsMs, TextRegionPlanner.plan(lines, settings.textMode, outW, outH))
                ocrFailures = 0
            } catch (e: Exception) {
                Log.w(TAG, "OCR snímku selhalo.", e)
                if (++ocrFailures >= MAX_OCR_FAILURES) {
                    textClient?.close()
                    textClient = null
                    addWarning(
                        str(R.string.off_warn_ocr, e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
        return RegionBuilder.buildText(bitmap, textHold.active(tsMs), settings, tsMs)
    }

    private fun queueToEncoder(ptsUs: Long) {
        val enc = encoder!!
        var waited = 0L
        var index = enc.dequeueInputBuffer(0)
        while (index < 0) {
            checkCancelled()
            drainEncoder(TIMEOUT_US)
            index = enc.dequeueInputBuffer(0)
            waited += TIMEOUT_US / 1000
            if (waited > ENCODER_STALL_MS && index < 0) {
                throw ProcessingException(str(R.string.off_err_encoder_stalled))
            }
        }
        val image = enc.getInputImage(index)
            ?: throw ProcessingException(str(R.string.off_err_encoder_input))
        val planes = image.planes
        fillPlane(planes[0], outY, outW, outH)
        fillPlane(planes[1], outU, (outW + 1) / 2, (outH + 1) / 2)
        fillPlane(planes[2], outV, (outW + 1) / 2, (outH + 1) / 2)
        image.close()
        // Pevný rostoucí PTS: kodér dostane PTS zdroje, při kolizi se posune o 1 µs.
        val pts = if (ptsUs <= lastQueuedPtsUs) lastQueuedPtsUs + 1 else ptsUs
        lastQueuedPtsUs = pts
        enc.queueInputBuffer(index, 0, outW * outH * 3 / 2, pts, 0)
    }

    private var lastQueuedPtsUs = Long.MIN_VALUE

    private fun fillPlane(plane: Image.Plane, src: ByteArray, w: Int, h: Int) {
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride == 1) {
            for (row in 0 until h) {
                buf.position(row * rowStride)
                buf.put(src, row * w, w)
            }
        } else {
            for (row in 0 until h) {
                val base = row * rowStride
                val s = row * w
                for (col in 0 until w) buf.put(base + col * pixelStride, src[s + col])
            }
        }
    }

    private fun readPlane(plane: Image.Plane, reuse: ByteArray): ByteArray {
        val buf = plane.buffer.duplicate()
        val n = buf.remaining()
        val arr = if (reuse.size >= n + 2) reuse else ByteArray(n + 2)
        buf.get(arr, 0, n)
        return arr
    }

    private fun readDecoderFormat(format: MediaFormat) {
        decStandardCode = intOrNull(format, MediaFormat.KEY_COLOR_STANDARD)
        decRangeCode = intOrNull(format, MediaFormat.KEY_COLOR_RANGE)
        yuvToArgb = null
    }

    // ------------------------------------------------------------------ nastavení

    /**
     * HDR (PQ / HLG) a 10bitové profily (od 2.1): dekodér pro `ByteBuffer` vrací 8bitové YUV, takže se zpracují;
     * HDR snímky se po převodu na ARGB tone-mapují na SDR BT.709 ([HdrToneMapper]) a výstup je 8bitový SDR H.264.
     * Uživatel dostane upozornění, že původní HDR se v souboru nezachová.
     */
    private fun configureColor(mime: String, format: MediaFormat) {
        val transfer = HdrToneMapper.transferOf(intOrNull(format, MediaFormat.KEY_COLOR_TRANSFER))
        hdrTransfer = transfer
        if (transfer != null) {
            addWarning(str(R.string.off_warn_hdr_tonemapped))
        } else if (OfflineConfig.isTenBitProfile(mime, intOrNull(format, MediaFormat.KEY_PROFILE))) {
            addWarning(str(R.string.off_warn_10bit_reduced))
        }
    }

    /**
     * Vybere rozměry, které kodér H.264 podporuje (od 2.0.2 jen bezpečné dotazy): požadované → zarovnané na 16 →
     * zmenšené se stejným poměrem → 1280×720 → 640×360. Dotazy na neexistující capabilities se přeskočí;
     * když je seznam kodérů prázdný, je to chyba, když jen neznáme schopnosti, zkusí se požadovaná velikost.
     */
    private fun chooseEncoderSize(upW: Int, upH: Int): Pair<Int, Int> {
        val wanted = OfflineConfig.outputSize(upW, upH)
        var infos = CodecFactory.infos(MIME_AVC, encoder = true)
        if (softwareCodecs) infos = infos.filter { CodecFallback.isSoftwareName(it.name) }.ifEmpty { infos }
        if (infos.isEmpty()) throw ProcessingException(str(R.string.off_err_no_encoder))
        val caps = infos.mapNotNull { CodecFactory.videoCapabilities(it, MIME_AVC) }
        if (caps.isEmpty()) return wanted
        return EncoderSizing.choose(wanted.first, wanted.second) { w, h -> caps.any { it.isSizeSupported(w, h) } }
            ?: throw ProcessingException(str(R.string.off_err_encoder_size, wanted.first, wanted.second))
    }

    private fun allocateBuffers() {
        argb = IntArray(outW * outH)
        bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        canvas = Canvas(bitmap)
        outY = ByteArray(outW * outH)
        val chroma = ((outW + 1) / 2) * ((outH + 1) / 2)
        outU = ByteArray(chroma)
        outV = ByteArray(chroma)
    }

    /** Obličeje z doplňkového detektoru pro snímek [tsMs] (každý, nebo každý n-tý s přenosem). */
    private fun secondaryFaces(tsMs: Long): List<DetectorFace> {
        val extra = verifier
        if (extra != null) {
            return try {
                // Všechny pohledy jednoho snímku se sloučí; potvrzení mezi sousedními snímky dělá brána z 1.7.1.
                val combined = VerificationMerge.combineViews(extra.detectExtraViews(bitmap))
                secondaryGate.filter(combined, bitmap.width / bitmap.height.toFloat())
            } catch (error: Exception) {
                emptyList()
            }
        }
        val detector = secondary ?: return emptyList()
        return try {
            if (scheduler.shouldRun()) {
                secondaryGate.filter(detector.detect(bitmap, tsMs), bitmap.width / bitmap.height.toFloat())
                    .also { scheduler.record(tsMs, it) }
            } else {
                scheduler.carried(tsMs)
            }
        } catch (error: Exception) {
            // Selhání doplňkového detektoru nesmí zastavit zpracování videa.
            emptyList()
        }
    }

    private fun createLandmarker(): FaceLandmarker {
        if (!FaceAnonymizerHelper.modelAssetAvailable(context)) {
            throw ProcessingException(FaceAnonymizerHelper.missingModelMessage(context))
        }
        // CPU: deterministické a bez závislosti na GL vláknu; samostatná instance od živého náhledu.
        val base = BaseOptions.builder()
            .setModelAssetPath(FaceAnonymizerHelper.MODEL_ASSET)
            .setDelegate(Delegate.CPU)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(FaceAnonymizerHelper.MAX_FACES)
            .setMinFaceDetectionConfidence(settings.sensitivity.landmarkerDetection)
            .setMinFacePresenceConfidence(settings.sensitivity.landmarkerPresence)
            .setMinTrackingConfidence(settings.sensitivity.landmarkerTracking)
            .setOutputFaceBlendshapes(false)
            .build()
        return FaceLandmarker.createFromOptions(context, options)
    }

    private fun startDecoder(format: MediaFormat, mime: String) {
        try {
            decoder = CodecFactory.open(mime, false, softwareCodecs, emptyList(), { trace.stage(it) }) { codec ->
                codec.configure(format, null, null, 0)
                codec.start()
            }
        } catch (e: Exception) {
            if (CodecFactory.infos(mime, encoder = false).isEmpty()) throw ProcessingException(str(R.string.off_err_no_decoder, mime), e)
            throw ProcessingException(str(R.string.off_err_decoder_start, mime, e.message ?: e.javaClass.simpleName), e)
        }
    }

    private fun startEncoder(fps: Int, bitrate: Int) {
        val format = MediaFormat.createVideoFormat(MIME_AVC, outW, outH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(
                MediaFormat.KEY_COLOR_STANDARD,
                when (encoderStandard) {
                    ColorStandard.BT601 -> MediaFormat.COLOR_STANDARD_BT601_NTSC
                    ColorStandard.BT709 -> MediaFormat.COLOR_STANDARD_BT709
                    ColorStandard.BT2020 -> MediaFormat.COLOR_STANDARD_BT2020
                },
            )
            setInteger(
                MediaFormat.KEY_COLOR_RANGE,
                if (encoderFullRange) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED,
            )
            // Po tone-mappingu je výstup SDR (křivka BT.709), ne zdrojové PQ / HLG.
            if (hdrTransfer != null) setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        try {
            // Výchozí (často hardwarový MediaTek) kodér, při výjimce c2.android.avc.encoder / OMX.google.h264.encoder;
            // po opakovaném nativním pádu v tomto kroku rovnou software ([SafeMode]).
            encoder = CodecFactory.open(MIME_AVC, true, softwareCodecs, CodecFallback.SW_VIDEO_ENCODERS, { trace.stage(it) }) { codec ->
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
            }
        } catch (e: Exception) {
            throw ProcessingException(str(R.string.off_err_encoder_start, e.message ?: e.javaClass.simpleName), e)
        }
    }

    private fun createMuxer(target: OutputStore.Target): MediaMuxer {
        val pfd = target.pfd
        if (pfd != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
        val file = target.file ?: throw IOException("Missing target file.")
        return MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    // ------------------------------------------------------------------ zvuk (passthrough / převod do AAC)

    /**
     * Od 1.7: AAC / AMR / Opus (Android 10+) jdou beze změny; ostatní formáty (MP3, Vorbis, FLAC,
     * PCM, AC-3…) se předem převedou do AAC ([AudioTranscoder]). Bez zvuku jen když to opravdu nejde.
     */
    private fun setupAudio() {
        trace.stage("setupAudio: start")
        val extractor = MediaExtractor()
        // Jediné místo, které extraktor uvolní; po předání do ExtractorAudioSource ho uvolňuje zdroj (taky přes ReleaseOnce).
        val release = ReleaseOnce { extractor.release() }
        var handedOver = false
        try {
            trace.stage("setupAudio: otevření extraktoru")
            extractor.setDataSource(context, source, null)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (index == null) {
                trace.stage("setupAudio: bez zvukové stopy")
                return
            }
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME)
            audioMime = mime
            val route = AudioPlan.decide(
                mime, Build.VERSION.SDK_INT, AudioTranscoder.hasDecoder(mime), needsPcm = settings.voice.active,
            )
            Log.i(TAG, "Zvuk $mime → $route")
            trace.stage("setupAudio: trasa $route ($mime)")
            when (route) {
                AudioRoute.PASSTHROUGH -> {
                    extractor.selectTrack(index)
                    audioSource = ExtractorAudioSource(extractor, format)
                    handedOver = true
                }
                AudioRoute.TRANSCODE -> {
                    release.release()
                    trace.stage("setupAudio: převod do AAC")
                    audioSource = transcodeAudio()
                }
                AudioRoute.NONE -> {
                    release.release()
                    addWarning(
                        if (settings.voice.active) str(R.string.off_warn_voice) else str(R.string.off_warn_audio_transcode, mime.orEmpty()),
                    )
                }
            }
            audioSource?.let { allocateAudioBuffer(it.format) }
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            // Bez zvuku radši než bez výsledku (změna hlasu se při tom nepoužije); chyba se zapíše do „Poslední chyba“.
            Log.e(TAG, "Zvuk se nepodařilo otevřít.", e)
            CrashReporter.recordCaught(context, "příprava zvuku (setupAudio)", e)
            runQuietly { audioSource?.close() }
            audioSource = null
            handedOver = false
            addWarning(str(R.string.off_warn_audio_read))
        } finally {
            if (!handedOver) release.release()
            trace.stage("setupAudio: hotovo")
        }
    }

    private fun allocateAudioBuffer(format: MediaFormat) {
        val maxSize = intOrNull(format, MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
        audioBuffer = ByteBuffer.allocateDirect(maxOf(maxSize, AUDIO_BUFFER_BYTES))
    }

    /** Převod do AAC; null (a varování) při selhání. Zrušení se propaguje. */
    private fun transcodeAudio(): AudioSampleSource? =
        try {
            AudioTranscoder(context, source, settings.voice) { checkCancelled() }.transcode()
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Převod zvuku (${audioMime}) do AAC selhal.", e)
            // Se změnou hlasu se původní zvuk nikdy nepoužije (raději video bez zvuku).
            addWarning(
                if (settings.voice.active) str(R.string.off_warn_voice) else str(R.string.off_warn_audio_transcode, audioMime.orEmpty()),
            )
            null
        }

    /** Zapisuje vzorky zvuku s časem ≤ [upToUs] (prokládání s videem). */
    private fun pumpAudio(upToUs: Long) {
        val src = audioSource ?: return
        if (!muxerStarted || audioTrackIndex < 0) return
        val buffer = audioBuffer ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val time = src.peekTimeUs()
            if (time < 0 || time > upToUs) return
            if (!src.read(buffer, info)) return
            muxer!!.writeSampleData(audioTrackIndex, buffer, info)
        }
    }

    // ------------------------------------------------------------------ kodér výstup

    private fun signalEncoderEos() {
        val enc = encoder!!
        var index = enc.dequeueInputBuffer(0)
        var tries = 0
        while (index < 0 && tries < 1000) {
            checkCancelled()
            drainEncoder(TIMEOUT_US)
            index = enc.dequeueInputBuffer(0)
            tries++
        }
        if (index < 0) throw ProcessingException(str(R.string.off_err_eos))
        enc.queueInputBuffer(index, 0, 0, maxOf(lastQueuedPtsUs, 0L), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    private fun drainEncoder(timeoutUs: Long) {
        val enc = encoder ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = enc.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxerStarted) throw ProcessingException(str(R.string.off_err_format_changed))
                    startMuxer(enc.outputFormat)
                }
                index >= 0 -> {
                    val data = enc.getOutputBuffer(index)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (data != null && info.size > 0 && !isConfig) {
                        if (!muxerStarted) throw ProcessingException(str(R.string.off_err_data_before_format))
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        // Muxer nesnáší nemonotónní časy; kodér bez B-snímků je dodržuje, pojistka navíc.
                        if (info.presentationTimeUs <= lastVideoPtsUs) {
                            info.presentationTimeUs = lastVideoPtsUs + 1
                        }
                        lastVideoPtsUs = info.presentationTimeUs
                        muxer!!.writeSampleData(videoTrackIndex, data, info)
                        pumpAudio(info.presentationTimeUs + AUDIO_LEAD_US)
                    }
                    enc.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        encoderEos = true
                        return
                    }
                }
                else -> return
            }
        }
    }

    private fun startMuxer(videoFormat: MediaFormat) {
        val m = muxer!!
        videoTrackIndex = m.addTrack(videoFormat)
        val src = audioSource
        if (src != null) {
            try {
                audioTrackIndex = m.addTrack(src.format)
            } catch (e: Exception) {
                // Muxer passthrough odmítl (formát, profil, chybějící csd): ještě před startem převedeme do AAC.
                Log.w(TAG, "MP4 nepřijal zvuk ${audioMime} beze změny, převádím do AAC.", e)
                audioTrackIndex = -1
                runQuietly { src.close() }
                audioSource = null
                val transcoded = if (src is ExtractorAudioSource) transcodeAudio() else null
                if (transcoded != null) {
                    try {
                        audioTrackIndex = m.addTrack(transcoded.format)
                        audioSource = transcoded
                        allocateAudioBuffer(transcoded.format)
                    } catch (e2: Exception) {
                        Log.e(TAG, "MP4 nepřijal ani převedené AAC.", e2)
                        runQuietly { transcoded.close() }
                        addWarning(str(R.string.off_warn_audio_transcode, audioMime.orEmpty()))
                    }
                } else if (src !is ExtractorAudioSource) {
                    addWarning(str(R.string.off_warn_audio_transcode, audioMime.orEmpty()))
                }
            }
        }
        m.start()
        muxerStarted = true
    }

    // ------------------------------------------------------------------ pomocné

    private fun reportProgress(ptsUs: Long, elapsedMs: Long) {
        trace.stage("zpracování snímků (${ptsUs / 1000} ms videa)")
        if (durationUs <= 0L) {
            onProgress(-1f, null)
            return
        }
        val progress = (ptsUs.toFloat() / durationUs).coerceIn(0f, 0.99f)
        val eta = if (progress > 0.02f) {
            ((elapsedMs / 1000f) * (1f - progress) / progress).toLong()
        } else {
            null
        }
        onProgress(progress, eta)
    }

    private fun checkCancelled() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancelledException()
    }

    private fun addWarning(text: String) {
        warning = if (warning == null) text else "$warning $text"
    }

    private fun queryDisplayName(): String? =
        try {
            context.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }

    private fun friendly(e: Throwable): String = when {
        e is OutOfMemoryError -> str(R.string.err_oom)
        e is SecurityException -> str(R.string.err_security)
        e is IOException -> str(R.string.err_io, e.message ?: e.javaClass.simpleName)
        else -> str(R.string.err_processing, e.message ?: e.javaClass.simpleName)
    }

    private fun releaseAll() {
        runQuietly { decoder?.stop() }
        runQuietly { decoder?.release() }
        runQuietly { encoder?.stop() }
        runQuietly { encoder?.release() }
        if (muxer != null) {
            // Při chybě nebo zrušení: stop může selhat (prázdný soubor) – ignorujeme, soubor se maže.
            runQuietly { if (muxerStarted) muxer?.stop() }
            runQuietly { muxer?.release() }
        }
        runQuietly { landmarker?.close() }
        runQuietly { secondary?.close() }
        secondary = null
        runQuietly { verifier?.close() }
        verifier = null
        runQuietly { personDetector?.close() }
        personDetector = null
        runQuietly { plateScanner?.close() }
        plateScanner = null
        runQuietly { textClient?.close() }
        textClient = null
        videoExtractorRelease?.release()
        runQuietly { audioSource?.close() }
        if (this::bitmap.isInitialized) runQuietly { bitmap.recycle() }
        decoder = null
        encoder = null
        muxer = null
        landmarker = null
        videoExtractor = null
        audioSource = null
    }

    private inline fun runQuietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Uvolnění zdroje selhalo.", e)
        }
    }

    private fun intOrNull(f: MediaFormat, key: String): Int? = if (f.containsKey(key)) f.getInteger(key) else null

    private fun longOrNull(f: MediaFormat, key: String): Long? = if (f.containsKey(key)) f.getLong(key) else null

    private fun floatOrNull(f: MediaFormat, key: String): Float? =
        if (f.containsKey(key)) {
            try {
                f.getFloat(key)
            } catch (e: ClassCastException) {
                f.getInteger(key).toFloat()
            }
        } else {
            null
        }

    companion object {
        private const val TAG = "OfflineVideo"
        private const val MIME_AVC = "video/avc"
        private const val MEDIA_LOCK_MS = 15_000L
        private const val TIMEOUT_US = 10_000L
        private const val OCR_HZ = 5f
        private const val MAX_OCR_FAILURES = 3
        private const val REPORT_INTERVAL_MS = 500L
        private const val ENCODER_STALL_MS = 15_000L
        private const val AUDIO_BUFFER_BYTES = 1 shl 20
        private const val AUDIO_LEAD_US = 500_000L
    }
}
