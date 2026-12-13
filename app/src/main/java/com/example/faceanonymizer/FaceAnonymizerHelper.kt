package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapExtractor
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Obal kolem MediaPipe Face Landmarkeru v režimu LIVE_STREAM:
 * převod snímku z CameraX, detekce, výpočet oblastí a anonymizace výřezů.
 */
class FaceAnonymizerHelper(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onResult(frame: AnonymizedFrame)
        fun onError(message: String, exception: Exception? = null)
    }

    sealed class SetupResult {
        data object Ok : SetupResult()
        data object MissingModel : SetupResult()
        data class Failed(val exception: Exception) : SetupResult()
    }

    /** Aktuální nastavení (režim, cíl, síla, barva); čte se při každém výsledku. */
    @Volatile
    var settings: AnonymizationSettings = AnonymizationSettings()

    /** Pokud je nastavený a nahrává, dostane každý zpracovaný snímek i s anonymizovanými oblastmi. */
    @Volatile
    var recorder: VideoRecorder? = null

    private val tracker = FaceTracker.live()
    private val exclusions = ExclusionStore(ExclusionStore.LIVE_FORGET_MS, ExclusionStore.DEFAULT_FORGET_MS)
    private val pads = PadSmoother()

    // Celá postava (od 1.7): detektor osob jen na každém n-tém snímku, mezi tím drží PersonTracker.
    private val personTracker = PersonTracker()
    private val personDetector = AtomicReference<PersonDetector?>(null)
    private val personResults = LinkedHashMap<Long, List<FloatRect>>()
    private var personFrame = 0
    @Volatile
    private var personFailed = false
    private val textHold = TextRegionHold()

    /** Offline detektor SPZ bez modelu (od 1.9) – běží vedle OCR, i když OCR model z Play služeb chybí. */
    /** Detektor SPZ (model, když je v APK, jinak heuristika); vzniká až při prvním použití. */
    private val plateScanner = AtomicReference<PlateScanner?>(null)
    private val plateLock = Any()

    /** close() po sobě detektor SPZ znovu nevytváří (snímek z analýzy může dorazit i po zavření). */
    @Volatile
    private var plateClosed = false
    private var plateNextAllowedMs = 0L

    @Volatile
    private var textClient: TextRecognizerClient? = null

    @Volatile
    private var ocrInFlight = false

    @Volatile
    private var ocrNextAllowedMs = 0L

    @Volatile
    private var ocrErrorReported = false

    /** Poslední zpracovaný snímek (pro fotku). */
    @Volatile
    var lastCapture: FrameCapture? = null
        private set

    /** Byla během nahrávání vidět vyřazená tvář? (Kontrolní průchod videa by ji zakryl – od 1.8.) */
    @Volatile
    var excludedWhileRecording = false

    /** Čas pořízení (µs, nanoTime) podle časového razítka MediaPipe, než dorazí výsledek detekce. */
    private val captureTimes = LinkedHashMap<Long, Long>()

    /** Poslední sledované tváře (pro „Jen já“). */
    @Volatile
    private var lastFaces: List<FaceCandidate> = emptyList()

    /** Výsledky doplňkového detektoru podle časového razítka snímku, než dorazí výsledek landmarkeru. */
    private val detectorResults = LinkedHashMap<Long, List<DetectorFace>>()

    private val landmarker = AtomicReference<FaceLandmarker?>(null)
    private val secondary = AtomicReference<SecondaryFaceDetector?>(null)
    @Volatile
    private var scheduler = DetectorScheduler(DetectionSensitivity.DEFAULT.detectorEveryNth)

    /** Brána pro boxy doplňkového detektoru (skóre, velikost, potvrzení v čase; od 1.7.1). */
    @Volatile
    private var secondaryGate = SecondaryFaceGate(DetectionSensitivity.DEFAULT.secondaryMinScore)
    private var lastTimestampMs = 0L

    /** Zámek živé detekce (od 2.0.2): drží ho analyzér po dobu snímku a také close/setup/applySensitivity. */
    private val liveLock = Any()

    /** GPU delegát už úspěšně vrátil první výsledek (pojistka [PlateGuard] „gpu_landmarker“ je smazaná). */
    @Volatile
    private var gpuVerified = true

    private class GpuDisabledException : Exception("GPU delegát je vypnutý pojistkou.")

    /** Citlivost, se kterou jsou právě vytvořené detektory, a použitý delegát landmarkeru. */
    @Volatile
    private var appliedSensitivity: DetectionSensitivity = DetectionSensitivity.DEFAULT
    private var landmarkerDelegate: Delegate = Delegate.GPU
    private var secondaryWarned = false

    fun isReady(): Boolean = landmarker.get() != null

    fun hasModelAsset(): Boolean = modelAssetAvailable(context)

    /**
     * Vytvoří FaceLandmarker. Nejdřív zkusí GPU, při selhání spadne na CPU.
     * Volat z vlákna, které bude posílat snímky (nebo před startem kamery).
     */
    @Synchronized
    fun setup(): SetupResult = synchronized(liveLock) { setupLocked() }

    private fun setupLocked(): SetupResult {
        plateClosed = false
        closeLandmarker()
        tracker.reset()
        exclusions.clear()
        pads.reset()
        personTracker.reset()
        personFailed = false
        secondary.getAndSet(null)?.close()
        if (!hasModelAsset()) {
            listener.onError(missingModelMessage(context), null)
            return SetupResult.MissingModel
        }
        val sensitivity = settings.sensitivity
        // Od 2.0.2: GPU jen když ho nevypnula pojistka (pád při načtení / smrt procesu při zpracování videa).
        val gpuGuard = CrashReporter.gpuGuard(context)
        val gpuAllowed = CrashReporter.gpuAllowed(context)
        gpuVerified = !gpuAllowed
        val result = try {
            if (!gpuAllowed) throw GpuDisabledException()
            gpuGuard.markPending()
            landmarkerDelegate = Delegate.GPU
            landmarker.set(createLandmarker(Delegate.GPU, sensitivity))
            SetupResult.Ok
        } catch (gpuError: Exception) {
            if (gpuError !is GpuDisabledException) Log.w(TAG, "GPU delegát selhal, zkouším CPU.", gpuError)
            gpuGuard.markVerified()
            gpuVerified = true
            try {
                landmarkerDelegate = Delegate.CPU
                landmarker.set(createLandmarker(Delegate.CPU, sensitivity))
                SetupResult.Ok
            } catch (cpuError: Exception) {
                listener.onError(cpuError.message ?: cpuError.toString(), cpuError)
                SetupResult.Failed(cpuError)
            }
        }
        if (result is SetupResult.Ok) createSecondary(sensitivity)
        return result
    }

    /**
     * Přenastaví prahy landmarkeru a detektoru po změně citlivosti (bez ztráty sledování tváří
     * a výjimek). Volat z libovolného vlákna po změně [settings].
     */
    @Synchronized
    fun applySensitivity() = synchronized(liveLock) { applySensitivityLocked() }

    private fun applySensitivityLocked() {
        val wanted = settings.sensitivity
        if (wanted == appliedSensitivity || landmarker.get() == null) return
        try {
            val fresh = createLandmarker(landmarkerDelegate, wanted)
            landmarker.getAndSet(fresh)?.close()
        } catch (error: Exception) {
            Log.w(TAG, "Změna citlivosti landmarkeru selhala.", error)
            listener.onError(error.message ?: error.toString(), error)
            return
        }
        createSecondary(wanted)
        // Práh detektoru osob se řídí citlivostí: při dalším snímku se vytvoří znovu.
        personDetector.getAndSet(null)?.close()
    }

    private fun createSecondary(sensitivity: DetectionSensitivity) {
        secondary.getAndSet(null)?.close()
        synchronized(detectorResults) { detectorResults.clear() }
        scheduler = DetectorScheduler(sensitivity.detectorEveryNth)
        secondaryGate = SecondaryFaceGate(sensitivity.secondaryMinScore)
        appliedSensitivity = sensitivity
        val detector = SecondaryFaceDetector.create(context, sensitivity, video = false)
        secondary.set(detector)
        if (detector == null && !secondaryWarned) {
            secondaryWarned = true
            listener.onError(context.getString(R.string.err_detector_unavailable, SecondaryFaceDetector.MODEL_ASSET))
        }
    }

    private fun createLandmarker(delegate: Delegate, sensitivity: DetectionSensitivity): FaceLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .setDelegate(delegate)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumFaces(MAX_FACES)
            .setMinFaceDetectionConfidence(sensitivity.landmarkerDetection)
            .setMinFacePresenceConfidence(sensitivity.landmarkerPresence)
            .setMinTrackingConfidence(sensitivity.landmarkerTracking)
            .setOutputFaceBlendshapes(false)
            .setResultListener(::onLivestreamResult)
            .setErrorListener { error ->
                listener.onError(error.message ?: error.toString(), error)
            }
            .build()
        return FaceLandmarker.createFromOptions(context, options)
    }

    /**
     * Převede ImageProxy (RGBA_8888) na vzpřímený bitmap, u přední kamery zrcadlí
     * vodorovně (aby seděl s PreviewView) a pošle ho do detectAsync.
     * ImageProxy vždy zavře.
     */
    fun detectLiveStream(imageProxy: ImageProxy, isFrontCamera: Boolean) {
        // Od 2.0.2: celý snímek pod zámkem, který drží i close()/setup()/applySensitivity() – detektory se nezavřou
        // uprostřed snímku (use-after-close nativního MediaPipe) a po close() se detectAsync nevolá.
        synchronized(liveLock) { detectLiveStreamLocked(imageProxy, isFrontCamera) }
    }

    private fun detectLiveStreamLocked(imageProxy: ImageProxy, isFrontCamera: Boolean) {
        val marker = landmarker.get()
        if (marker == null) {
            imageProxy.close()
            return
        }
        try {
            // Čas pořízení snímku na hodinách nanoTime (stejné jako u zvuku) – před zdlouhavým převodem.
            val captureUs = ClockMapper.toMonotonicUs(
                imageProxy.imageInfo.timestamp,
                System.nanoTime(),
                SystemClock.elapsedRealtimeNanos(),
            )
            val upright = toUprightBitmap(imageProxy, isFrontCamera)
            var timestamp = SystemClock.uptimeMillis()
            // LIVE_STREAM vyžaduje ostře rostoucí časová razítka.
            if (timestamp <= lastTimestampMs) {
                timestamp = lastTimestampMs + 1
            }
            lastTimestampMs = timestamp
            rememberCaptureTime(timestamp, captureUs)
            runSecondary(upright, timestamp)
            runPersons(upright, timestamp)
            maybeRunOcr(upright, timestamp)
            maybeRunPlates(upright, timestamp)
            val mpImage = BitmapImageBuilder(upright).build()
            marker.detectAsync(mpImage, timestamp)
        } catch (error: Exception) {
            listener.onError(error.message ?: error.toString(), error)
        } finally {
            imageProxy.close()
        }
    }

    private fun rememberCaptureTime(timestampMs: Long, captureUs: Long) {
        synchronized(captureTimes) {
            captureTimes[timestampMs] = captureUs
            // Snímky, na které detekce nikdy neodpoví, se nehromadí.
            while (captureTimes.size > CAPTURE_TIMES_MAX) {
                captureTimes.remove(captureTimes.keys.first())
            }
        }
    }

    /**
     * Pustí doplňkový detektor (každý snímek, nebo každý n-tý podle citlivosti; mezitím se výsledek
     * krátce přenáší) a uloží ho k časovému razítku snímku pro sloučení s výsledkem landmarkeru.
     */
    private fun runSecondary(frame: Bitmap, timestampMs: Long) {
        val detector = secondary.get() ?: return
        val faces = try {
            if (scheduler.shouldRun()) {
                // Slabé, příliš velké nebo jednorázové boxy se zahodí dřív, než z nich vznikne maska (1.7.1).
                val aspect = frame.width / frame.height.toFloat()
                secondaryGate.filter(detector.detect(frame, timestampMs), aspect)
                    .also { scheduler.record(timestampMs, it) }
            } else {
                scheduler.carried(timestampMs)
            }
        } catch (error: Exception) {
            // Selhání doplňkového detektoru nesmí shodit anonymizaci: pokračuje landmarker.
            Log.w(TAG, "Doplňkový detektor selhal.", error)
            emptyList()
        }
        synchronized(detectorResults) {
            detectorResults[timestampMs] = faces
            while (detectorResults.size > CAPTURE_TIMES_MAX) {
                detectorResults.remove(detectorResults.keys.first())
            }
        }
    }

    /** Detektor osob (jen při zapnuté „Celé postavě“) na každém n-tém snímku. */
    private fun runPersons(frame: Bitmap, timestampMs: Long) {
        val current = settings
        if (!current.wholeBody || current.mode == AnonymizationMode.NONE) {
            personDetector.getAndSet(null)?.close()
            return
        }
        val every = current.sensitivity.personEveryNth.coerceAtLeast(1)
        if (personFrame++ % every != 0) return
        var detector = personDetector.get()
        if (detector == null) {
            if (personFailed) return
            detector = PersonDetector.create(context, current.sensitivity, video = false)
            if (detector == null) {
                personFailed = true
                listener.onError(context.getString(R.string.err_person_unavailable, PersonDetector.MODEL_ASSET))
                return
            }
            personDetector.set(detector)
        }
        val boxes = try {
            detector.detect(frame, timestampMs)
        } catch (error: Exception) {
            Log.w(TAG, "Detektor osob selhal.", error)
            return
        }
        synchronized(personResults) {
            personResults[timestampMs] = boxes
            while (personResults.size > CAPTURE_TIMES_MAX) personResults.remove(personResults.keys.first())
        }
    }

    private fun takePersonResult(timestampMs: Long): List<FloatRect>? =
        synchronized(personResults) { personResults.remove(timestampMs) }

    private fun takeDetectorResult(timestampMs: Long): List<DetectorFace> =
        synchronized(detectorResults) { detectorResults.remove(timestampMs) } ?: emptyList()

    private fun takeCaptureTime(timestampMs: Long): Long =
        synchronized(captureTimes) { captureTimes.remove(timestampMs) } ?: 0L

    private fun toUprightBitmap(imageProxy: ImageProxy, isFrontCamera: Boolean): Bitmap {
        val source = imageProxy.toBitmap()
        val rotation = imageProxy.imageInfo.rotationDegrees
        if (rotation == 0 && !isFrontCamera) {
            return source
        }
        val matrix = Matrix().apply {
            // Otočení + zrcadlení u přední kamery (čistá matematika v FrameOrientation, testovaná na JVM).
            setValues(FrameOrientation.matrix(source.width, source.height, rotation, isFrontCamera))
        }
        val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (upright !== source) {
            source.recycle()
        }
        return upright
    }

    /** Zapomene podržené tváře (např. po přepnutí kamery). */
    fun resetTracking() {
        tracker.reset()
        exclusions.clear()
        pads.reset()
        personTracker.reset()
        synchronized(personResults) { personResults.clear() }
        textHold.clear()
        lastFaces = emptyList()
        scheduler.reset()
        secondaryGate.reset()
    }

    private fun onLivestreamResult(result: FaceLandmarkerResult, input: MPImage) {
        if (!gpuVerified) {
            gpuVerified = true
            CrashReporter.gpuGuard(context).markVerified()
        }
        val nowUptime = SystemClock.uptimeMillis()
        val inferenceMs = (nowUptime - result.timestampMs()).coerceAtLeast(0L)
        val current = settings
        val resolvedTarget = current.mode.resolveTarget(current.target)
        val bitmap = extractBitmap(input)
        val w = input.width
        val h = input.height

        val landmarkerFaces = result.faceLandmarks().map { face -> face.map { NormPoint(it.x(), it.y()) } }
        // Sloučení: tváře landmarkeru + boxy doplňkového detektoru, které žádnou z nich nepřekrývají
        // (hlava v profilu); ty jdou do trackeru jako pseudo-landmarky.
        val detected = FaceFusion.fuse(landmarkerFaces, takeDetectorResult(result.timestampMs()))
        // Přiřazení tváří, vyhlazení (One Euro), podržení při výpadku (~300 ms) a rychlost.
        tracker.smoothing = current.smoothing
        // Podpis vzhledu ke každé tváři (znovurozpoznání stopy po zakrytí, od 1.7).
        val signatures = if (bitmap != null) {
            detected.map { AppearanceSampler.sample(bitmap, AppearanceSampler.bounds(it)) }
        } else {
            null
        }
        val tracked = tracker.update(result.timestampMs(), detected, signatures) { id -> exclusions.isExcluded(id) }

        // Vyřazené tváře (klepnutím) se neanonymizují; vyřazení se váže na id stopy.
        val candidates = tracked.faces.map { FaceCandidate(it.id, it.bounds) }
        exclusions.update(result.timestampMs(), candidates)
        lastFaces = tracked.faces.filter { !it.held }.map { FaceCandidate(it.id, it.bounds) }
        val toAnonymize = tracked.faces.filter { !exclusions.isExcluded(it.id) }
        pads.retain(tracked.faces.mapTo(HashSet()) { it.id })

        val perFace = if (bitmap != null) {
            RegionBuilder.build(bitmap, toAnonymize, current, result.timestampMs(), pads, result.timestampMs())
        } else {
            emptyList()
        }

        // Celé postavy (od 1.7): kreslí se pod tváře.
        val personRegions = if (current.wholeBody && current.mode != AnonymizationMode.NONE) {
            val persons = personTracker.update(result.timestampMs(), takePersonResult(result.timestampMs()))
            if (bitmap != null) {
                val excludedBounds = tracked.faces.filter { exclusions.isExcluded(it.id) }.map { it.bounds }
                val otherBounds = toAnonymize.map { it.bounds }
                RegionBuilder.buildPersons(bitmap, persons, current, result.timestampMs(), excludedBounds, otherBounds)
            } else {
                emptyList()
            }
        } else {
            personTracker.reset()
            emptyList()
        }

        // Text / SPZ: oblasti z posledních běhů OCR (platí ~500 ms).
        val textRegions = if (bitmap != null && current.textMode != TextMode.OFF) {
            RegionBuilder.buildText(bitmap, textHold.active(nowUptime), current, result.timestampMs())
        } else {
            emptyList()
        }

        val recordRegions = personRegions + RegionBuilder.flatten(perFace) + textRegions
        val boxes = if (current.mode == AnonymizationMode.NONE) {
            emptyList()
        } else {
            tracked.faces.map { face ->
                val b = face.bounds
                FaceBox(
                    face.id,
                    FloatRect(b.left * w, b.top * h, b.right * w, b.bottom * h),
                    exclusions.isExcluded(face.id),
                )
            }
        }
        val frame = AnonymizedFrame(
            imageWidth = w,
            imageHeight = h,
            regions = recordRegions,
            inferenceMs = inferenceMs,
            timestampMs = result.timestampMs(),
            mode = current.mode,
            target = resolvedTarget,
            // Počet tváří, které se opravdu kreslí (od 1.7.1 i podržené; dřív jen čerstvě detekované → „0“ při viditelné masce).
            faceCount = tracked.faces.size,
            heldCount = tracked.heldCount,
            faces = boxes,
            textCount = textRegions.size,
            captureUs = takeCaptureTime(result.timestampMs()),
            personCount = personRegions.size,
        )
        // Do záznamu a do fotky jde snímek, u kterého máme bitmapu i výsledek detekce; bez předpovědi,
        // protože snímek i landmarky jsou ze stejného okamžiku.
        if (bitmap != null) {
            lastCapture = FrameCapture(
                bitmap,
                recordRegions,
                nowUptime,
                liveFaces = toAnonymize.map { it.bounds },
                excludedFaces = tracked.faces.filter { exclusions.isExcluded(it.id) }.map { it.bounds },
                settings = current,
            )
            if (recorder?.isRecording == true && tracked.faces.any { exclusions.isExcluded(it.id) }) {
                excludedWhileRecording = true
            }
            recorder?.takeIf { it.isRecording }?.submitFrame(bitmap, frame)
        }
        // Náhled: výsledek je o 1–3 snímky pozadu, proto se oblasti posunou o předpověď polohy.
        val lead = if (current.smoothing) MotionPrediction.leadMs(inferenceMs) else 0L
        val overlay = if (lead > 0L && tracked.faces.isNotEmpty()) {
            val shifted = personRegions + RegionBuilder.predicted(perFace, lead, w, h) + textRegions
            val shiftedBoxes = boxes.map { box ->
                val face = tracked.faces.firstOrNull { it.id == box.id }
                if (face == null || face.held) {
                    box
                } else {
                    val dx = MotionPrediction.shift(face.vx, lead) * w
                    val dy = MotionPrediction.shift(face.vy, lead) * h
                    box.copy(rect = FloatRect(box.rect.left + dx, box.rect.top + dy, box.rect.right + dx, box.rect.bottom + dy))
                }
            }
            frame.copy(regions = shifted, faces = shiftedBoxes)
        } else {
            frame
        }
        listener.onResult(overlay)
    }

    // ------------------------------------------------------------------ výběr tváří

    /** Přepne vyřazení tváře [id] (klepnutí v náhledu). Vrací true, pokud je teď vyřazena. */
    fun toggleExclusion(id: Int): Boolean = exclusions.toggle(id, SystemClock.uptimeMillis())

    /** „Jen já“: vyřadí největší (nejbližší) tvář, ostatní se anonymizují. Vrací false, když není žádná tvář. */
    fun excludeLargest(): Boolean {
        val id = ExclusionStore.largestId(lastFaces) ?: return false
        exclusions.excludeOnly(id, SystemClock.uptimeMillis())
        return true
    }

    fun clearExclusions() = exclusions.clear()

    // ------------------------------------------------------------------ OCR (text, SPZ)

    /** Předem požádá Play services o stažení modelu OCR (po zapnutí režimu Text). */
    fun prepareText(onResult: (success: Boolean, message: String?) -> Unit) {
        ocrClient().requestModelDownload(onResult)
    }

    @Synchronized
    private fun ocrClient(): TextRecognizerClient =
        textClient ?: TextRecognizerClient(context).also { textClient = it }

    /** Spustí OCR asynchronně nejvýš ~5× za sekundu a nejvýš jedno naráz. */
    private fun maybeRunOcr(frame: Bitmap, timestampMs: Long) {
        val mode = settings.textMode
        if (mode == TextMode.OFF || settings.mode == AnonymizationMode.NONE) {
            textHold.clear()
            return
        }
        if (ocrInFlight || timestampMs < ocrNextAllowedMs) return
        ocrInFlight = true
        ocrNextAllowedMs = timestampMs + OCR_INTERVAL_MS
        val width = frame.width
        val height = frame.height
        ocrClient().recognizeAsync(
            frame,
            onResult = { lines ->
                val boxes = TextRegionPlanner.plan(lines, mode, width, height)
                textHold.update(SystemClock.uptimeMillis(), boxes)
                ocrErrorReported = false
                ocrInFlight = false
            },
            onError = { error ->
                Log.w(TAG, "OCR selhalo.", error)
                // Např. model ještě není stažen: zkusíme to znovu až za chvíli a ohlásíme jen jednou.
                ocrNextAllowedMs = SystemClock.uptimeMillis() + OCR_RETRY_MS
                ocrInFlight = false
                if (!ocrErrorReported) {
                    ocrErrorReported = true
                    listener.onError(
                        context.getString(R.string.err_ocr_unavailable, error.message ?: error.javaClass.simpleName),
                        error,
                    )
                }
            },
        )
    }

    /** SPZ (model nebo heuristika; synchronně na vlákně analýzy, ~5× za sekundu). */
    private fun maybeRunPlates(frame: Bitmap, timestampMs: Long) {
        val current = settings
        if (current.textMode == TextMode.OFF || current.mode == AnonymizationMode.NONE) return
        if (timestampMs < plateNextAllowedMs) return
        plateNextAllowedMs = timestampMs + PlateScanner.LIVE_INTERVAL_MS
        // Pod zámkem proti close(): model SPZ se nesmí uvolnit uprostřed snímku a po close() se nevytváří znovu.
        val plates = synchronized(plateLock) {
            if (plateClosed) return
            val scanner = plateScanner.get() ?: PlateScanner(context).also { plateScanner.set(it) }
            try {
                scanner.scan(frame)
            } catch (error: Throwable) {
                Log.w(TAG, "Detektor SPZ selhal.", error)
                return
            }
        }
        if (plates.isNotEmpty()) textHold.update(SystemClock.uptimeMillis(), plates)
    }

    private fun extractBitmap(input: MPImage): Bitmap? =
        try {
            BitmapExtractor.extract(input)
        } catch (error: Exception) {
            Log.w(TAG, "Nepodařilo se vytáhnout bitmap z MPImage.", error)
            null
        }

    @Synchronized
    fun close() = synchronized(liveLock) { closeLocked() }

    private fun closeLocked() {
        recorder = null
        closeLandmarker()
        secondary.getAndSet(null)?.close()
        personDetector.getAndSet(null)?.close()
        synchronized(plateLock) {
            plateClosed = true
            plateScanner.getAndSet(null)?.close()
        }
        textClient?.close()
        textClient = null
        textHold.clear()
        lastCapture = null
        // Zavření proběhlo bez pádu: pojistka GPU už nemá co hlídat.
        CrashReporter.gpuGuard(context).markVerified()
    }

    private fun closeLandmarker() {
        landmarker.getAndSet(null)?.close()
    }

    companion object {
        private const val TAG = "FaceAnonymizer"
        const val MODEL_ASSET = "face_landmarker.task"
        const val MAX_FACES = 4
        private const val OCR_INTERVAL_MS = 200L
        private const val OCR_RETRY_MS = 5_000L
        private const val CAPTURE_TIMES_MAX = 64
        const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"

        fun modelAssetAvailable(context: Context): Boolean =
            try {
                context.assets.open(MODEL_ASSET).use { input -> input.available() > 0 }
            } catch (_: IOException) {
                false
            }

        fun missingModelMessage(context: Context): String =
            context.getString(R.string.err_model_missing, MODEL_ASSET, MODEL_URL)
    }
}
