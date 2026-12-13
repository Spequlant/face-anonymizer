package com.example.faceanonymizer

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max

/**
 * Záznam anonymizovaného videa do MP4 (H.264 + volitelně AAC).
 *
 * Princip: neukládá se obraz z kamery. Každý snímek, který MediaPipe zpracoval, se spolu se
 * svými anonymizovanými oblastmi (těmi samými, které se kreslí v náhledu) vykreslí do vstupního
 * Surface H.264 kodéru. Soubor tedy obsahuje jen už anonymizované snímky.
 *
 * Konstantní FPS (od 1.4): zpracované snímky přicházejí nepravidelně, proto se zapisují na pevnou
 * časovou osu po 1/30 s ([CfrTimeline]). Pro každý tick se vybere nejbližší snímek podle času
 * pořízení: chybí-li nový, předchozí se zdvojí, přebývající se zahodí. Tick se zpracuje s krátkou
 * prodlevou, aby k němu stihl dorazit výsledek detekce.
 *
 * Synchronizace: video i zvuk se časují na stejných hodinách System.nanoTime v okamžiku pořízení.
 * Čas snímku z kamery se na ně převádí ([ClockMapper]), čas zvuku z AudioRecord.getTimestamp
 * ([AudioSync]); zvuk před prvním snímkem videa se zahodí. Ověření na zařízení stále chybí (viz README).
 *
 * Snímky, které MediaPipe zahodil (byl zaneprázdněný), se nezaznamenají – nikdy se nezapíše
 * „surový“ snímek bez výsledku detekce.
 */
class VideoRecorder(
    context: Context,
    @Volatile var callback: Callback?,
) {
    /** Skutečně použité parametry záznamu (po případném snížení rozlišení / výběru kodéru). */
    data class RecordingSummary(
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val encoderName: String,
        val hardwareEncoder: Boolean,
        val audio: Boolean,
        /** Rozlišení je nižší než požadovaná kvalita (kamera nebo kodér nedokáže víc). */
        val belowRequestedQuality: Boolean,
    )

    interface Callback {
        /** Volá se v hlavním vlákně po spuštění záznamu se skutečnými parametry. */
        fun onRecordingStarted(summary: RecordingSummary)

        /** Volá se v hlavním vlákně po úspěšném uložení. [location] je čitelná cesta. */
        fun onRecordingFinished(location: String, uri: Uri?)

        fun onRecordingFailed(message: String)

        fun onRecordingWarning(message: String)
    }

    private enum class State { IDLE, RECORDING, STOPPING }

    private class OutputTarget(
        val uri: Uri?,
        val file: File?,
        val pfd: ParcelFileDescriptor?,
        val displayPath: String,
    )

    private class PendingSample(val data: ByteArray, val flags: Int, val ptsUs: Long)

    private class TrackState(val isVideo: Boolean) {
        var index = -1
        var lastPtsUs = -1L
        val pending = ArrayDeque<PendingSample>()
        var pendingBytes = 0
    }

    private class Job(val bitmap: Bitmap, val frame: AnonymizedFrame)

    private class AudioChunk(val firstIndex: Long, val bytes: ByteArray)

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var state = State.IDLE

    val isRecording: Boolean get() = state == State.RECORDING

    private var width = 0
    private var height = 0

    private var output: OutputTarget? = null
    private var videoEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var audioRecord: AudioRecord? = null
    private var audioEncoder: MediaCodec? = null

    /** Skutečná frekvence zvuku (od 1.7 se volí podle zařízení, viz [AudioCapturePlan]). */
    @Volatile
    private var audioRate = 44_100
    private var muxer: MediaMuxer? = null

    private var tickThread: Thread? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private val painter = RegionPainter()
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val timeline = CfrTimeline()
    private val ring = FrameRing<Job>(RING_CAPACITY)
    private val ptsMapper = PtsMapper()
    private val originLock = Any()

    @Volatile
    private var lastSubmittedUs = 0L

    @Volatile
    private var tickStopRequested = false
    private var lastJob: Job? = null
    private var duplicatedTicks = 0L
    private var skippedTicks = 0L

    private val muxLock = ReentrantLock()
    private var expectedTracks = 1
    private var tracksAdded = 0

    @Volatile
    private var muxerStarted = false
    private var pendingSampleBytes = 0
    private val samplesWritten = AtomicInteger(0)

    private var videoTrack = TrackState(isVideo = true)
    private var audioTrack = TrackState(isVideo = false)

    @Volatile
    private var audioStopRequested = false

    /** Od 2.0: vynulovat časy a skrýt boxy udta/meta v hotovém MP4 ([MetadataCleaner]). */
    @Volatile
    private var stripMetadata = true

    /** Od 2.0: posun výšky hlasu v PCM před kodérem AAC. */
    @Volatile
    private var voice = VoiceEffect.OFF

    @Volatile
    private var fatalError: String? = null

    /**
     * Spustí záznam. [frameWidth]×[frameHeight] je velikost vzpřímeného analytického snímku;
     * rozměr souboru se z ní odvodí podle schopností kodéru (zarovnání na 16, případné zmenšení).
     * Volat z hlavního vlákna. Vrací false při chybě (důvod přijde přes [Callback.onRecordingFailed]).
     */
    fun start(
        frameWidth: Int,
        frameHeight: Int,
        withAudio: Boolean,
        quality: RecordingQuality,
        preset: BitratePreset,
        stripMetadata: Boolean = true,
        voice: VoiceEffect = VoiceEffect.OFF,
    ): Boolean {
        if (state != State.IDLE) {
            postFailed(text(R.string.rec_err_busy))
            return false
        }
        var target: OutputTarget? = null
        try {
            val encoders = avcEncoders()
            val size = EncoderPlanner.chooseSize(frameWidth, frameHeight) { w, h ->
                encoders.any { it.candidate(w, h).let { c -> c.supportsSurfaceInput && c.supportsSize && c.supportsFrameRate } }
            } ?: throw IOException(text(R.string.rec_err_no_size, frameWidth, frameHeight))
            width = size.width
            height = size.height

            target = createOutput()
            output = target

            val ranked = EncoderPlanner.rankCodecs(encoders.map { it.candidate(width, height) })
            val wantedBitrate = RecordingConfig.bitrate(width, height, preset)
            val opened = openEncoder(ranked, wantedBitrate)
            val encoder = opened.encoder
            videoEncoder = encoder
            inputSurface = opened.surface
            encoder.start()

            this.stripMetadata = stripMetadata
            this.voice = voice
            val audioOk = withAudio && setupAudio()
            expectedTracks = if (audioOk) 2 else 1
            tracksAdded = 0
            muxerStarted = false
            pendingSampleBytes = 0
            samplesWritten.set(0)
            videoTrack = TrackState(isVideo = true)
            audioTrack = TrackState(isVideo = false)
            audioStopRequested = false
            tickStopRequested = false
            fatalError = null
            ring.clear()
            ptsMapper.clear()
            lastJob = null
            lastSubmittedUs = 0L
            duplicatedTicks = 0L
            skippedTicks = 0L
            timeline.reset()

            muxer = createMuxer(target)
            state = State.RECORDING

            videoThread = Thread({ videoDrainLoop() }, "fa-video-drain").also { it.start() }
            tickThread = Thread({ tickLoop() }, "fa-cfr-ticker").also { it.start() }
            if (audioOk) {
                audioThread = Thread({ audioLoop() }, "fa-audio").also { it.start() }
            }
            postStarted(
                RecordingSummary(
                    width = width,
                    height = height,
                    fps = RecordingConfig.FPS,
                    bitrate = opened.bitrate,
                    encoderName = opened.name,
                    hardwareEncoder = opened.hardware,
                    audio = audioOk,
                    belowRequestedQuality = EncoderPlanner.downgradeNote(quality, width, height) != null,
                ),
            )
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Recording start failed.", e)
            releaseResources()
            discardOutput(target)
            output = null
            state = State.IDLE
            postFailed(text(R.string.rec_err_start, e.message ?: e.javaClass.simpleName))
            return false
        }
    }

    /**
     * Předá zpracovaný snímek (s časem pořízení v [AnonymizedFrame.captureUs]) do krátké historie,
     * ze které ticker vybírá snímky na pevnou časovou osu. Volá se z vlákna MediaPipe.
     */
    fun submitFrame(bitmap: Bitmap, frame: AnonymizedFrame) {
        if (state != State.RECORDING) return
        val captureUs = if (frame.captureUs > 0L) frame.captureUs else System.nanoTime() / 1000L
        synchronized(originLock) {
            if (!timeline.started) timeline.start(captureUs)
        }
        if (captureUs > lastSubmittedUs) lastSubmittedUs = captureUs
        ring.add(captureUs, Job(bitmap, frame))
    }

    /** Ukončí záznam. Dokončení (flush kodérů, zápis MP4) běží na pozadí, výsledek přijde v callbacku. */
    fun stop() {
        if (state != State.RECORDING) return
        state = State.STOPPING
        Thread({ finalizeRecording() }, "fa-finalize").start()
    }

    // ------------------------------------------------------------------ výběr kodéru

    private class EncoderInfo(val info: MediaCodecInfo) {
        private val caps = info.getCapabilitiesForType(MIME_VIDEO)
        private val video = caps.videoCapabilities

        val hardware: Boolean = isHardware(info)

        fun candidate(w: Int, h: Int): EncoderPlanner.CodecCandidate {
            val surface = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            val sizeOk = try {
                video.isSizeSupported(w, h)
            } catch (_: Exception) {
                false
            }
            val rateOk = sizeOk && try {
                video.areSizeAndRateSupported(w, h, RecordingConfig.FPS.toDouble())
            } catch (_: Exception) {
                false
            }
            return EncoderPlanner.CodecCandidate(
                name = info.name,
                hardware = hardware,
                supportsSurfaceInput = surface,
                supportsSize = sizeOk,
                supportsFrameRate = rateOk,
                bitrateMin = video.bitrateRange.lower,
                bitrateMax = video.bitrateRange.upper,
            )
        }

        companion object {
            fun isHardware(info: MediaCodecInfo): Boolean =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated && !info.isSoftwareOnly
                } else {
                    val n = info.name.lowercase(Locale.ROOT)
                    !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw."))
                }
        }
    }

    private fun avcEncoders(): List<EncoderInfo> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MIME_VIDEO, ignoreCase = true) } }
            .mapNotNull { info -> try { EncoderInfo(info) } catch (_: Exception) { null } }

    private class OpenedEncoder(
        val encoder: MediaCodec,
        val surface: Surface,
        val name: String,
        val hardware: Boolean,
        val bitrate: Int,
    )

    /** Zkusí kodéry v pořadí preference; první, který jde nakonfigurovat, vyhrává. */
    private fun openEncoder(ranked: List<EncoderPlanner.CodecCandidate>, wantedBitrate: Int): OpenedEncoder {
        var lastError: Exception? = null
        for (candidate in ranked) {
            val bitrate = RecordingConfig.clampBitrate(wantedBitrate, candidate.bitrateMin, candidate.bitrateMax)
            var encoder: MediaCodec? = null
            try {
                encoder = MediaCodec.createByCodecName(candidate.name)
                encoder.configure(videoFormat(bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = encoder.createInputSurface()
                return OpenedEncoder(encoder, surface, candidate.name, candidate.hardware, bitrate)
            } catch (e: Exception) {
                Log.w(TAG, "Encoder ${candidate.name} failed, trying next.", e)
                lastError = e
                runQuietly { encoder?.release() }
            }
        }
        // Poslední záchrana: systémová volba kodéru (starý postup do 1.3).
        var encoder: MediaCodec? = null
        try {
            val bitrate = wantedBitrate
            encoder = MediaCodec.createEncoderByType(MIME_VIDEO)
            encoder.configure(videoFormat(bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            return OpenedEncoder(encoder, surface, encoder.name, false, bitrate)
        } catch (e: Exception) {
            runQuietly { encoder?.release() }
            throw IOException(text(R.string.rec_err_encoder, (lastError ?: e).message ?: ""), e)
        }
    }

    private fun videoFormat(bitrate: Int): MediaFormat =
        MediaFormat.createVideoFormat(MIME_VIDEO, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, RecordingConfig.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

    // ------------------------------------------------------------------ pevná časová osa

    private fun nowUs(): Long = System.nanoTime() / 1000L

    /** Vlákno ticker: na každý tick osy vybere nejbližší snímek a vykreslí ho do kodéru. */
    private fun tickLoop() {
        var next = 0L
        try {
            while (!tickStopRequested) {
                if (!timeline.started) {
                    Thread.sleep(5)
                    continue
                }
                var due = timeline.dueTicks(nowUs(), TICK_DELAY_US, next)
                if (due <= 0L) {
                    val waitUs = timeline.dueTimeUs(next, TICK_DELAY_US) - nowUs()
                    Thread.sleep((waitUs / 1000L).coerceIn(1L, 20L))
                    continue
                }
                if (due > MAX_CATCHUP_TICKS) {
                    // Zasekli jsme se: pozdní ticky se přeskočí (v časové ose vznikne mezera), ať se nezačne „dohánět“.
                    val skip = due - MAX_CATCHUP_TICKS
                    next += skip
                    skippedTicks += skip
                    due = MAX_CATCHUP_TICKS
                }
                repeat(due.toInt()) {
                    renderTick(next)
                    next++
                }
            }
            // Po stopu dopsat ticky, pro které už máme snímky (posledních ~150 ms).
            val limit = lastSubmittedUs
            var guard = 0
            while (timeline.started && timeline.contentTimeUs(next) <= limit && guard++ < 60) {
                renderTick(next)
                next++
            }
        } catch (_: InterruptedException) {
            // Konec záznamu.
        } catch (e: Exception) {
            Log.e(TAG, "CFR ticker failed.", e)
            fatalError = text(R.string.rec_err_encoder, e.message ?: e.javaClass.simpleName)
        }
        Log.i(TAG, "CFR: ticks=$next duplicated=$duplicatedTicks skipped=$skippedTicks")
    }

    private fun renderTick(tick: Long) {
        val picked = ring.pickNearest(timeline.contentTimeUs(tick))?.item ?: lastJob ?: return
        if (picked === lastJob) duplicatedTicks++
        lastJob = picked
        renderFrame(picked.bitmap, picked.frame, timeline.ptsUs(tick))
    }

    private fun renderFrame(bitmap: Bitmap, frame: AnonymizedFrame, ptsUs: Long) {
        val surface = inputSurface ?: return
        val canvas: Canvas = try {
            surface.lockHardwareCanvas()
        } catch (_: Exception) {
            try {
                surface.lockCanvas(null)
            } catch (e: Exception) {
                Log.w(TAG, "Encoder surface cannot be locked.", e)
                return
            }
        }
        try {
            canvas.drawColor(Color.BLACK)
            val fit = FrameFit.compute(bitmap.width, bitmap.height, width, height)
            canvas.save()
            canvas.translate(fit.dx, fit.dy)
            canvas.scale(fit.sx, fit.sy)
            canvas.drawBitmap(bitmap, 0f, 0f, framePaint)
            painter.draw(canvas, frame.regions)
            canvas.restore()
        } catch (e: Exception) {
            Log.w(TAG, "Drawing a frame into the encoder failed.", e)
        }
        val before = nowUs()
        try {
            surface.unlockCanvasAndPost(canvas)
            // Kodér označí snímek časem vložení do fronty; zapamatujeme si ho pro převod na PTS osy.
            ptsMapper.register((before + nowUs()) / 2L, ptsUs)
        } catch (e: Exception) {
            Log.w(TAG, "unlockCanvasAndPost failed.", e)
        }
    }

    // ------------------------------------------------------------------ kodéry a muxer

    private fun videoDrainLoop() {
        val encoder = videoEncoder ?: return
        try {
            var eos = false
            while (!eos) {
                eos = drain(encoder, videoTrack, 10_000L)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Video encoder failed.", e)
            fatalError = text(R.string.rec_err_encoder, e.message ?: e.javaClass.simpleName)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudio(): Boolean {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            postWarning(text(R.string.rec_warn_no_mic))
            return false
        }
        // Od 1.7: několik kombinací zdroje a frekvence (některá zařízení 44,1 kHz z MIC neumí,
        // jiná mají mikrofon obsazený); zvuk se vzdá, jen když selžou všechny.
        var lastError: Exception? = null
        for (config in AudioCapturePlan.candidates()) {
            var record: AudioRecord? = null
            var encoder: MediaCodec? = null
            try {
                val rate = config.sampleRate
                val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) throw IOException("getMinBufferSize($rate) = $minBuffer")
                record = AudioRecord(
                    config.source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    // ~1 s zásoby: zvuk se čte i během čekání na první snímek videa.
                    max(minBuffer * 2, rate * 2),
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw IOException("AudioRecord(source=${config.source}, $rate Hz) failed to initialize.")
                }
                val format = MediaFormat.createAudioFormat(MIME_AUDIO, rate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                }
                encoder = MediaCodec.createEncoderByType(MIME_AUDIO)
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                audioRecord = record
                audioEncoder = encoder
                audioRate = rate
                Log.i(TAG, "Audio: source=${config.source}, $rate Hz")
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Audio setup failed for $config.", e)
                lastError = e
                runQuietly { encoder?.release() }
                runQuietly { record?.release() }
            }
        }
        Log.e(TAG, "Audio setup failed for all configurations.", lastError)
        postWarning(text(R.string.rec_warn_audio_unavailable))
        return false
    }

    /**
     * Zvuková smyčka: čas prvního vzorku (t0) se určí z AudioRecord.getTimestamp na hodinách
     * nanoTime (jinak odhadem podle příchodu dat), zvuk se drží, dokud není znám začátek videa,
     * a vzorky před ním se zahodí.
     */
    private fun audioLoop() {
        val record = audioRecord ?: return
        val encoder = audioEncoder ?: return
        val buffer = ByteArray(AUDIO_CHUNK_BYTES)
        val timestamp = AudioTimestamp()
        val held = ArrayList<AudioChunk>()
        // Mono PCM 16 bit; délka bloku se nemění, takže časování zvuku zůstává.
        val shifter = PitchShifter.forEffect(voice, audioRate, 1)
        var heldBytes = 0
        var totalSamples = 0L
        var t0Us = Long.MIN_VALUE
        var reads = 0
        var inputEos = false
        var outputEos = false
        try {
            record.startRecording()
            while (!outputEos) {
                if (!inputEos) {
                    if (audioStopRequested) {
                        val index = encoder.dequeueInputBuffer(10_000L)
                        if (index >= 0) {
                            val endPts = if (t0Us != Long.MIN_VALUE && timeline.started) {
                                max(0L, AudioSync.relativePtsUs(t0Us, totalSamples, timeline.originUs, audioRate))
                            } else {
                                0L
                            }
                            encoder.queueInputBuffer(index, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        }
                    } else {
                        val read = record.read(buffer, 0, buffer.size)
                        if (read < 0) throw IOException("AudioRecord.read returned $read")
                        if (read > 0) {
                            reads++
                            val firstIndex = totalSamples
                            totalSamples += read / 2
                            if (t0Us == Long.MIN_VALUE) {
                                if (record.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                                    t0Us = AudioSync.t0FromTimestamp(timestamp.nanoTime, timestamp.framePosition, audioRate)
                                } else if (reads >= AUDIO_TIMESTAMP_READS) {
                                    t0Us = AudioSync.t0FromArrival(nowUs(), totalSamples, audioRate)
                                }
                            }
                            held += AudioChunk(firstIndex, shifter?.processBytes(buffer, read) ?: buffer.copyOf(read))
                            heldBytes += read
                            while (heldBytes > MAX_PENDING_AUDIO_BYTES && held.size > 1) {
                                heldBytes -= held.removeAt(0).bytes.size
                            }
                        }
                    }
                    if (t0Us != Long.MIN_VALUE && timeline.started && held.isNotEmpty()) {
                        for (chunk in held) queueAudio(encoder, chunk, t0Us, timeline.originUs)
                        held.clear()
                        heldBytes = 0
                    }
                }
                outputEos = drain(encoder, audioTrack, 0L)
                if (inputEos && !outputEos) Thread.sleep(5)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio branch failed, video continues without sound.", e)
            abandonAudioTrack()
        } finally {
            runQuietly { record.stop() }
        }
    }

    /** Pošle blok zvuku do kodéru bez vzorků před začátkem videa. */
    private fun queueAudio(encoder: MediaCodec, chunk: AudioChunk, t0Us: Long, originUs: Long) {
        val samples = chunk.bytes.size / 2
        val drop = AudioSync.samplesToDrop(chunk.firstIndex, t0Us, originUs, audioRate)
        if (drop >= samples) return
        val skipBytes = (drop * 2).toInt()
        val pts = AudioSync.relativePtsUs(t0Us, chunk.firstIndex + drop, originUs, audioRate)
        val index = encoder.dequeueInputBuffer(20_000L)
        if (index < 0) {
            Log.w(TAG, "Audio encoder input is full, dropping a chunk.")
            return
        }
        val input = encoder.getInputBuffer(index) ?: return
        input.clear()
        input.put(chunk.bytes, skipBytes, chunk.bytes.size - skipBytes)
        encoder.queueInputBuffer(index, 0, chunk.bytes.size - skipBytes, max(0L, pts), 0)
    }

    /** Zvuk selhal: muxer na něj nemá čekat (video dál nahrává). */
    private fun abandonAudioTrack() {
        muxLock.withLock {
            if (audioTrack.index < 0 && expectedTracks == 2) {
                expectedTracks = 1
                startMuxerIfReady()
            }
        }
        postWarning(text(R.string.rec_warn_audio_interrupted))
    }

    /** Vyprázdní výstup kodéru do muxeru. Vrací true po END_OF_STREAM. */
    private fun drain(encoder: MediaCodec, track: TrackState, timeoutUs: Long): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> registerTrack(track, encoder.outputFormat)
                index >= 0 -> {
                    val data = encoder.getOutputBuffer(index)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && data != null && track.index >= 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        val pts = mapPts(track, info.presentationTimeUs)
                        writeSample(track, data, info, pts)
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true
                }
            }
        }
    }

    /** PTS vzorku: video přes spárování s časem vložení snímku (osa CFR), zvuk už je na ose hotový. */
    private fun mapPts(track: TrackState, encoderPtsUs: Long): Long {
        var pts = if (track.isVideo) {
            ptsMapper.map(encoderPtsUs) ?: (track.lastPtsUs + 1_000_000L / RecordingConfig.FPS).coerceAtLeast(0L)
        } else {
            encoderPtsUs
        }
        if (pts <= track.lastPtsUs) pts = track.lastPtsUs + 1
        track.lastPtsUs = pts
        return pts
    }

    /** Zapíše vzorek, nebo ho (než se muxer rozběhne) uschová, aby kodéry nemusely čekat. */
    private fun writeSample(track: TrackState, data: ByteBuffer, info: MediaCodec.BufferInfo, ptsUs: Long) {
        muxLock.withLock {
            if (muxerStarted) {
                flushPending(track)
                writeNow(track, data, info.flags, info.size, ptsUs, info.offset)
            } else if (pendingSampleBytes < MAX_PENDING_SAMPLE_BYTES) {
                val copy = ByteArray(info.size)
                data.get(copy)
                track.pending.addLast(PendingSample(copy, info.flags, ptsUs))
                track.pendingBytes += copy.size
                pendingSampleBytes += copy.size
            } else {
                Log.w(TAG, "Muxer not started and pending buffer is full, dropping a sample.")
            }
        }
    }

    private fun writeNow(track: TrackState, data: ByteBuffer, flags: Int, size: Int, ptsUs: Long, offset: Int) {
        val m = muxer ?: return
        val bi = MediaCodec.BufferInfo()
        bi.set(offset, size, ptsUs, flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
        m.writeSampleData(track.index, data, bi)
        samplesWritten.incrementAndGet()
    }

    private fun flushPending(track: TrackState) {
        while (track.pending.isNotEmpty()) {
            val s = track.pending.removeFirst()
            track.pendingBytes -= s.data.size
            pendingSampleBytes -= s.data.size
            if (track.index >= 0) {
                writeNow(track, ByteBuffer.wrap(s.data), s.flags, s.data.size, s.ptsUs, 0)
            }
        }
    }

    private fun registerTrack(track: TrackState, format: MediaFormat) {
        muxLock.withLock {
            val m = muxer ?: return
            track.index = m.addTrack(format)
            tracksAdded++
            startMuxerIfReady()
        }
    }

    /** Volat pod [muxLock]: rozjede muxer, jakmile jsou přidané všechny očekávané stopy. */
    private fun startMuxerIfReady() {
        val m = muxer ?: return
        if (muxerStarted || tracksAdded < expectedTracks || tracksAdded == 0) return
        m.start()
        muxerStarted = true
        flushPending(videoTrack)
        flushPending(audioTrack)
    }

    // ------------------------------------------------------------------ dokončení

    private fun finalizeRecording() {
        var message: String? = null
        var ok = false
        try {
            tickStopRequested = true
            tickThread?.join(JOIN_TIMEOUT_MS)
            runQuietly { videoEncoder?.signalEndOfInputStream() }
            videoThread?.join(JOIN_TIMEOUT_MS)
            audioStopRequested = true
            audioThread?.join(JOIN_TIMEOUT_MS)
            // Zvuk se nestihl rozjet (velmi krátký záznam): ulož aspoň video.
            muxLock.withLock {
                if (!muxerStarted && videoTrack.index >= 0 && audioTrack.index < 0) {
                    expectedTracks = 1
                    startMuxerIfReady()
                }
            }

            ok = muxerStarted && samplesWritten.get() > 0
            if (muxerStarted) {
                try {
                    muxLock.withLock { muxer?.stop() }
                } catch (e: Exception) {
                    ok = false
                    message = text(R.string.rec_err_mp4, e.message ?: e.javaClass.simpleName)
                }
            }
            if (!ok && message == null) {
                message = fatalError ?: text(R.string.rec_err_empty)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Finalizing the recording failed.", e)
            ok = false
            message = text(R.string.rec_err_finalize, e.message ?: e.javaClass.simpleName)
        }

        val target = output
        releaseResources()
        var location = target?.displayPath.orEmpty()
        var savedUri: Uri? = null
        if (ok && target != null) {
            if (stripMetadata) MetadataCleaner.cleanVideo(appContext, target.uri, target.file)
            try {
                savedUri = publishOutput(target)
            } catch (e: Exception) {
                Log.w(TAG, "Publishing the file failed.", e)
                location = target.displayPath
            }
        } else {
            discardOutput(target)
        }
        output = null
        state = State.IDLE
        if (ok) postFinished(location, savedUri) else postFailed(message ?: text(R.string.rec_err_generic))
    }

    private fun releaseResources() {
        runQuietly { videoEncoder?.stop() }
        runQuietly { videoEncoder?.release() }
        runQuietly { inputSurface?.release() }
        runQuietly { audioEncoder?.stop() }
        runQuietly { audioEncoder?.release() }
        runQuietly { audioRecord?.release() }
        runQuietly { muxer?.release() }
        runQuietly { output?.pfd?.close() }
        videoEncoder = null
        inputSurface = null
        audioEncoder = null
        audioRecord = null
        muxer = null
        tickThread = null
        videoThread = null
        audioThread = null
        ring.clear()
        lastJob = null
    }

    // ------------------------------------------------------------------ výstupní soubor

    private fun createOutput(): OutputTarget {
        val name = "FaceAnonymizer_" +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, MIME_MP4)
                put(MediaStore.Video.Media.RELATIVE_PATH, "$RELATIVE_DIR/$SUBDIR")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore returned no URI for the new file.")
            val pfd = resolver.openFileDescriptor(uri, "rw")
            if (pfd == null) {
                resolver.delete(uri, null, null)
                throw IOException("Cannot open the MediaStore file.")
            }
            return OutputTarget(uri, null, pfd, "$RELATIVE_DIR/$SUBDIR/$name")
        }
        @Suppress("DEPRECATION")
        val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        val dir = File(movies, SUBDIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create directory ${dir.path}")
        val file = File(dir, name)
        return OutputTarget(null, file, null, file.absolutePath)
    }

    private fun createMuxer(target: OutputTarget): MediaMuxer {
        val pfd = target.pfd
        if (pfd != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
        val file = target.file ?: throw IOException("Missing target file.")
        return MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    /** Zveřejní soubor v galerii; vrací content:// URI pro sdílení / otevření (nebo null). */
    private fun publishOutput(target: OutputTarget): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            target.uri?.let { uri ->
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                appContext.contentResolver.update(uri, values, null, null)
                return uri
            }
        } else {
            target.file?.let {
                val latch = CountDownLatch(1)
                var scanned: Uri? = null
                MediaScannerConnection.scanFile(appContext, arrayOf(it.absolutePath), arrayOf(MIME_MP4)) { _, uri ->
                    scanned = uri
                    latch.countDown()
                }
                latch.await(5, TimeUnit.SECONDS)
                return scanned
            }
        }
        return null
    }

    private fun discardOutput(target: OutputTarget?) {
        if (target == null) return
        runQuietly { target.pfd?.close() }
        target.uri?.let { uri -> runQuietly { appContext.contentResolver.delete(uri, null, null) } }
        target.file?.let { file -> runQuietly { file.delete() } }
    }

    // ------------------------------------------------------------------ pomocné

    private fun postFinished(location: String, uri: Uri?) {
        mainHandler.post { callback?.onRecordingFinished(location, uri) }
    }

    private fun postFailed(message: String) {
        mainHandler.post { callback?.onRecordingFailed(message) }
    }

    private fun postStarted(summary: RecordingSummary) {
        mainHandler.post { callback?.onRecordingStarted(summary) }
    }

    private fun text(@StringRes id: Int, vararg args: Any): String = appContext.getString(id, *args)

    private fun postWarning(message: String) {
        mainHandler.post { callback?.onRecordingWarning(message) }
    }

    private inline fun runQuietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Releasing a resource failed.", e)
        }
    }

    companion object {
        private const val TAG = "VideoRecorder"
        private const val MIME_VIDEO = "video/avc"
        private const val MIME_AUDIO = "audio/mp4a-latm"
        private const val MIME_MP4 = "video/mp4"
        private const val RELATIVE_DIR = "Movies"
        private const val SUBDIR = "FaceAnonymizer"
        private const val AUDIO_BITRATE = 64_000
        private const val AUDIO_CHUNK_BYTES = 2048

        /** Kolik zdrojových snímků se drží pro výběr na pevnou časovou osu. */
        private const val RING_CAPACITY = 8

        /** Tick osy se zpracuje až po této prodlevě od svého obsahového času (stihne dorazit detekce). */
        private const val TICK_DELAY_US = 150_000L

        /** Po zaseknutí se doženou nejvýš takto tolik ticků, zbytek se přeskočí (mezera v časové ose). */
        private const val MAX_CATCHUP_TICKS = 6L

        /** Bez časové značky z mikrofonu se t0 odhadne podle příchodu dat až po tolika čteních. */
        private const val AUDIO_TIMESTAMP_READS = 20

        /** Strop zvuku čekajícího na začátek videa. */
        private const val MAX_PENDING_AUDIO_BYTES = 1_000_000

        /** Strop zakódovaných vzorků čekajících na start muxeru (kolem 16 MB). */
        private const val MAX_PENDING_SAMPLE_BYTES = 16_000_000

        private const val JOIN_TIMEOUT_MS = 5_000L
    }
}
