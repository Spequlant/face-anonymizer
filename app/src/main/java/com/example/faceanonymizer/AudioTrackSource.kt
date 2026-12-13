package com.example.faceanonymizer

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Zdroj zvukových vzorků pro muxer při offline zpracování (od 1.7):
 * buď passthrough z [MediaExtractor], nebo předem převedené AAC ([AudioTranscoder]).
 */
interface AudioSampleSource : AutoCloseable {
    val format: MediaFormat

    /** Čas dalšího vzorku v µs, nebo -1 na konci. */
    fun peekTimeUs(): Long

    /** Načte další vzorek do [buffer] a vyplní [info]; false na konci. */
    fun read(buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean
}

/** Passthrough: vzorky přímo z extraktoru (vybraná zvuková stopa). */
class ExtractorAudioSource(private val extractor: MediaExtractor, override val format: MediaFormat) : AudioSampleSource {
    // Od 2.0.2: jeden release a žádné čtení po něm (použití uvolněného nativního extraktoru).
    private val releaser = ReleaseOnce { extractor.release() }

    override fun peekTimeUs(): Long = if (releaser.isReleased) -1L else extractor.sampleTime

    override fun read(buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean {
        if (releaser.isReleased) return false
        val time = extractor.sampleTime
        if (time < 0) return false
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) return false
        val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        info.set(0, size, time, flags)
        extractor.advance()
        return true
    }

    override fun close() {
        releaser.release()
    }
}

/** Převedené AAC uložené v dočasném souboru (index: posun, velikost, čas, příznaky). */
class TranscodedAudioSource(
    private val file: File,
    override val format: MediaFormat,
    private val offsets: LongArray,
    private val sizes: IntArray,
    private val times: LongArray,
    private val count: Int,
) : AudioSampleSource {
    private val raf = RandomAccessFile(file, "r")
    private var index = 0
    private var scratch = ByteArray(0)

    override fun peekTimeUs(): Long = if (index < count) times[index] else -1L

    override fun read(buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean {
        if (index >= count) return false
        val size = sizes[index]
        if (scratch.size < size) scratch = ByteArray(size)
        raf.seek(offsets[index])
        raf.readFully(scratch, 0, size)
        buffer.clear()
        buffer.put(scratch, 0, size)
        buffer.flip()
        info.set(0, size, times[index], MediaCodec.BUFFER_FLAG_KEY_FRAME)
        index++
        return true
    }

    override fun close() {
        try {
            raf.close()
        } catch (_: Exception) {
        }
        file.delete()
    }
}

/**
 * Převod zvukové stopy do AAC-LC (≤ 48 kHz, ≤ stereo) před zpracováním videa – pro formáty,
 * které MP4 muxer nepřijme beze změny (MP3, Vorbis, FLAC, PCM, AC-3, Opus pod Androidem 10…).
 * Výsledek se uloží do dočasného souboru v cache; volá se z vlákna zpracování.
 */
class AudioTranscoder(
    private val context: Context,
    private val source: Uri,
    /** Od 2.0: posun výšky hlasu v PCM (po převzorkování, před kodérem). */
    private val voice: VoiceEffect = VoiceEffect.OFF,
    private val checkCancelled: () -> Unit,
) {
    class Failed(message: String, cause: Throwable? = null) : IOException(message, cause)

    fun transcode(): TranscodedAudioSource {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        val extractorRelease = ReleaseOnce { extractor.release() }
        val file = File.createTempFile("fa_audio_", ".aac", context.cacheDir)
        var ok = false
        var outFile: RandomAccessFile? = null
        val softwareOnly = CrashReporter.safeMode(context).softwareCodecs()
        try {
            extractor.setDataSource(context, source, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw Failed("no audio track")
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            decoder = CodecFactory.open(mime, false, softwareOnly, emptyList(), { CrashReporter.trace(context).stage("zvuk: $it") }) {
                it.configure(inFormat, null, null, 0)
                it.start()
            }

            val out = RandomAccessFile(file, "rw")
            outFile = out
            var offsets = LongArray(1024)
            var sizes = IntArray(1024)
            var times = LongArray(1024)
            var count = 0
            var outFormat: MediaFormat? = null

            var inRate = intOr(inFormat, MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var inCh = intOr(inFormat, MediaFormat.KEY_CHANNEL_COUNT, 2)
            var floatPcm = false
            var outRate = 0
            var outCh = 0
            var resampler: LinearResampler? = null
            var shifter: PitchShifter? = null
            var basePtsUs = -1L
            var framesQueued = 0L
            var pendingPcm: ShortArray? = null
            var pendingPos = 0

            val info = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderInputDone = false
            var encoderDone = false

            fun ensureEncoder() {
                if (encoder != null) return
                outRate = AudioPlan.encoderRate(inRate)
                outCh = AudioPlan.encoderChannels(inCh)
                resampler = LinearResampler(outCh, inRate, outRate)
                shifter = PitchShifter.forEffect(voice, outRate, outCh)
                val f = MediaFormat.createAudioFormat(AudioPlan.MIME_AAC, outRate, outCh).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AudioPlan.aacBitrate(outCh))
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                // AAC: výchozí kodek, při selhání c2.android.aac.encoder / OMX.google.aac.encoder.
                encoder = CodecFactory.open(
                    AudioPlan.MIME_AAC, true, softwareOnly, CodecFallback.SW_AAC_ENCODERS,
                    { CrashReporter.trace(context).stage("zvuk: $it") },
                ) {
                    it.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    it.start()
                }
            }

            /** Pošle čekající PCM do kodéru (po kouscích podle velikosti vstupního bufferu). */
            fun feedEncoder(eos: Boolean) {
                val enc = encoder ?: return
                while (true) {
                    val pcm = pendingPcm
                    val remaining = if (pcm == null) 0 else pcm.size - pendingPos
                    if (remaining <= 0 && !eos) return
                    if (remaining <= 0 && encoderInputDone) return
                    val index = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (index < 0) return
                    val buf = enc.getInputBuffer(index)!!
                    buf.clear()
                    val pts = basePtsUs.coerceAtLeast(0L) + framesQueued * 1_000_000L / outRate
                    if (remaining <= 0) {
                        enc.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderInputDone = true
                        return
                    }
                    val maxShorts = (buf.capacity() / 2 / outCh) * outCh
                    val n = minOf(remaining, maxShorts)
                    buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm!!, pendingPos, n)
                    pendingPos += n
                    if (pendingPos >= pcm.size) {
                        pendingPcm = null
                        pendingPos = 0
                    }
                    enc.queueInputBuffer(index, 0, n * 2, pts, 0)
                    framesQueued += n / outCh
                }
            }

            fun drainEncoder() {
                val enc = encoder ?: return
                while (true) {
                    val index = enc.dequeueOutputBuffer(info, 0)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outFormat = enc.outputFormat
                        index >= 0 -> {
                            val data = enc.getOutputBuffer(index)
                            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (data != null && info.size > 0 && !config) {
                                if (count == offsets.size) {
                                    offsets = offsets.copyOf(count * 2)
                                    sizes = sizes.copyOf(count * 2)
                                    times = times.copyOf(count * 2)
                                }
                                val bytes = ByteArray(info.size)
                                data.position(info.offset)
                                data.get(bytes)
                                offsets[count] = out.filePointer
                                sizes[count] = info.size
                                val prev = if (count > 0) times[count - 1] else -1L
                                times[count] = if (info.presentationTimeUs <= prev) prev + 1 else info.presentationTimeUs
                                out.write(bytes)
                                count++
                            }
                            enc.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                encoderDone = true
                                return
                            }
                        }
                        else -> return
                    }
                }
            }

            val dec = decoder
            var idle = 0
            while (!encoderDone) {
                checkCancelled()
                var progressed = false
                if (!extractorDone) {
                    val index = dec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buf = dec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            dec.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                if (!decoderDone && pendingPcm == null) {
                    val index = dec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = dec.outputFormat
                            inRate = intOr(f, MediaFormat.KEY_SAMPLE_RATE, inRate)
                            inCh = intOr(f, MediaFormat.KEY_CHANNEL_COUNT, inCh)
                            floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            progressed = true
                        }
                        index >= 0 -> {
                            val buf = dec.getOutputBuffer(index)
                            if (buf != null && info.size > 0) {
                                ensureEncoder()
                                if (basePtsUs < 0) basePtsUs = info.presentationTimeUs.coerceAtLeast(0L)
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                val ordered = buf.slice().order(ByteOrder.nativeOrder())
                                val raw: ShortArray = if (floatPcm) {
                                    val fb = ordered.asFloatBuffer()
                                    val fa = FloatArray(fb.remaining())
                                    fb.get(fa)
                                    PcmMath.floatToPcm16(fa)
                                } else {
                                    val sb = ordered.asShortBuffer()
                                    ShortArray(sb.remaining()).also { sb.get(it) }
                                }
                                val frames = raw.size / maxOf(1, inCh)
                                if (frames > 0) {
                                    val mixed = PcmMath.downmix(raw, frames, inCh, outCh)
                                    val resampled = resampler!!.process(mixed, frames)
                                    val voiced = shifter?.process(resampled) ?: resampled
                                    pendingPcm = voiced.takeIf { it.isNotEmpty() }
                                    pendingPos = 0
                                }
                            }
                            dec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                            progressed = true
                        }
                    }
                }
                if (decoderDone && encoder == null) throw Failed("decoder produced no audio")
                feedEncoder(eos = decoderDone && pendingPcm == null)
                drainEncoder()
                idle = if (progressed) 0 else idle + 1
                if (idle > MAX_IDLE_LOOPS) throw Failed("audio transcoding stalled")
            }
            out.close()
            val format = outFormat ?: throw Failed("encoder returned no format")
            if (count == 0) throw Failed("encoder returned no samples")
            ok = true
            return TranscodedAudioSource(file, format, offsets, sizes, times, count)
        } catch (e: Failed) {
            throw e
        } catch (e: OfflineVideoProcessor.CancelledException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Převod zvuku do AAC selhal.", e)
            throw Failed(e.message ?: e.javaClass.simpleName, e)
        } finally {
            val dec0 = decoder
            val enc0 = encoder
            runCatching { dec0?.stop() }
            ReleaseOnce { dec0?.release() }.release()
            runCatching { enc0?.stop() }
            ReleaseOnce { enc0?.release() }.release()
            extractorRelease.release()
            if (!ok) {
                runCatching { outFile?.close() }
                file.delete()
            }
        }
    }

    private fun intOr(f: MediaFormat, key: String, default: Int): Int =
        if (f.containsKey(key)) f.getInteger(key) else default

    companion object {
        private const val TAG = "OfflineVideo"
        private const val TIMEOUT_US = 10_000L
        private const val MAX_IDLE_LOOPS = 3_000

        /** Zda má zařízení dekodér pro daný typ (podle seznamu kodeků). */
        fun hasDecoder(mime: String?): Boolean {
            if (mime.isNullOrBlank()) return false
            return try {
                android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
