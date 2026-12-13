package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.roundToInt

/** Jak naložit se zvukovou stopou zdrojového videa při offline zpracování (od 1.7). */
enum class AudioRoute {
    /** Beze změny do MP4 (AAC, AMR, od Androidu 10 Opus). */
    PASSTHROUGH,

    /** Dekódovat a znovu zakódovat do AAC (MP3, Vorbis, FLAC, PCM, AC-3…, nebo když muxer stopu odmítne). */
    TRANSCODE,

    /** Bez zvuku (žádná stopa, nebo ji nelze ani dekódovat). */
    NONE,
}

/** Rozhodování o zvuku pro MP4 výstup – čistě JVM, testované. */
object AudioPlan {
    const val MIME_AAC = "audio/mp4a-latm"

    /** Vzorkovací frekvence, které AAC (MPEG-4 AudioSpecificConfig) zná. Výstup omezujeme na ≤ 48 kHz. */
    val AAC_RATES = intArrayOf(48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000)

    /** Formáty, které MediaMuxer (MPEG-4) přijme beze změny. */
    fun mp4Passthrough(mime: String?, sdkInt: Int): Boolean = when (mime?.lowercase()) {
        MIME_AAC, "audio/3gpp", "audio/amr-wb" -> true
        "audio/opus" -> sdkInt >= 29
        else -> false
    }

    /**
     * @param muxerRejected muxer už passthrough stopu jednou odmítl (pak jen převod).
     * @param hasDecoder zařízení má dekodér pro [mime].
     * @param needsPcm zvuk se musí upravit v PCM (změna hlasu, od 2.0) – passthrough nepřipadá v úvahu;
     *   když nejde dekódovat, video bude raději bez zvuku než s původním hlasem.
     */
    fun decide(
        mime: String?,
        sdkInt: Int,
        hasDecoder: Boolean,
        muxerRejected: Boolean = false,
        needsPcm: Boolean = false,
    ): AudioRoute = when {
        mime.isNullOrBlank() || !mime.startsWith("audio/") -> AudioRoute.NONE
        !needsPcm && !muxerRejected && mp4Passthrough(mime, sdkInt) -> AudioRoute.PASSTHROUGH
        hasDecoder -> AudioRoute.TRANSCODE
        else -> AudioRoute.NONE
    }

    /** Frekvence pro kodér AAC: stejná jako vstup, když ji AAC zná; jinak nejbližší (nad 48 kHz → 48 kHz). */
    fun encoderRate(inputRate: Int): Int {
        if (inputRate <= 0) return 44_100
        if (inputRate in AAC_RATES) return inputRate
        if (inputRate > 48_000) return 48_000
        return AAC_RATES.minByOrNull { abs(it - inputRate) } ?: 44_100
    }

    /** Výstup nejvýš stereo (vícekanálový zvuk se smíchá). */
    fun encoderChannels(inputChannels: Int): Int = if (inputChannels >= 2) 2 else 1

    fun aacBitrate(channels: Int): Int = if (channels >= 2) 128_000 else 64_000
}

/** Úpravy PCM 16 bit (prokládané kanály) pro převod zvuku – čistě JVM, testované. */
object PcmMath {
    /** Smíchání [inCh] kanálů do [outCh] (1 nebo 2). Při stereu: sudé kanály → L, liché → R. */
    fun downmix(input: ShortArray, frames: Int, inCh: Int, outCh: Int): ShortArray {
        require(inCh >= 1 && outCh in 1..2)
        if (inCh == outCh) return input.copyOf(frames * inCh)
        val out = ShortArray(frames * outCh)
        for (f in 0 until frames) {
            val base = f * inCh
            if (outCh == 1) {
                var sum = 0
                for (c in 0 until inCh) sum += input[base + c]
                out[f] = clamp(sum / inCh)
            } else if (inCh == 1) {
                out[2 * f] = input[base]
                out[2 * f + 1] = input[base]
            } else {
                var l = 0
                var r = 0
                var nl = 0
                var nr = 0
                for (c in 0 until inCh) {
                    if (c % 2 == 0) {
                        l += input[base + c]; nl++
                    } else {
                        r += input[base + c]; nr++
                    }
                }
                out[2 * f] = clamp(l / maxOf(1, nl))
                out[2 * f + 1] = clamp(r / maxOf(1, nr))
            }
        }
        return out
    }

    fun floatToPcm16(input: FloatArray, count: Int = input.size): ShortArray =
        ShortArray(count) { i -> clamp((input[i].coerceIn(-1f, 1f) * 32767f).roundToInt()) }

    fun clamp(v: Int): Short = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

/**
 * Proudové převzorkování lineární interpolací (stav mezi bloky se zachová, takže na hranicích
 * bloků nevznikají cvaknutí). Pro anonymizované video stačí; není to studiová kvalita.
 */
class LinearResampler(private val channels: Int, private val inRate: Int, private val outRate: Int) {
    private val step = inRate.toDouble() / outRate
    private var position = 0.0
    private val last = ShortArray(channels)
    private var hasLast = false

    val passthrough: Boolean get() = inRate == outRate

    /** [input] prokládané vzorky, [frames] počet rámců; vrací převzorkované rámce. */
    fun process(input: ShortArray, frames: Int): ShortArray {
        if (passthrough || frames <= 0) return input.copyOf(frames * channels)
        // Virtuální signál = [last] + input; index 0 = last (když existuje).
        val offset = if (hasLast) 1 else 0
        val total = frames + offset
        fun sample(index: Int, c: Int): Int =
            if (hasLast && index == 0) last[c].toInt() else input[(index - offset) * channels + c].toInt()
        val maxFrames = if (position + 1 >= total) 0 else ((total - 1 - position) / step).toInt() + 2
        val out = ShortArray(maxFrames * channels)
        var n = 0
        while (position + 1 < total) {
            val i = position.toInt()
            val frac = position - i
            for (c in 0 until channels) {
                val a = sample(i, c)
                val b = sample(i + 1, c)
                out[n++] = PcmMath.clamp((a + (b - a) * frac).roundToInt())
            }
            position += step
        }
        // Posun pozice tak, aby index 0 příštího bloku byl poslední rámec tohoto.
        position -= (total - 1)
        for (c in 0 until channels) last[c] = input[(frames - 1) * channels + c]
        hasLast = true
        return out.copyOf(n)
    }
}

/** Kandidáti pro AudioRecord u živého záznamu (od 1.7) – zkouší se postupně, čistě JVM. */
object AudioCapturePlan {
    /** Hodnoty MediaRecorder.AudioSource (konstanty Androidu, tady bez závislosti). */
    const val SOURCE_DEFAULT = 0
    const val SOURCE_MIC = 1
    const val SOURCE_CAMCORDER = 5

    data class Config(val source: Int, val sampleRate: Int)

    /** Nejdřív dosavadní nastavení (MIC 44,1 kHz), pak 48 kHz, kamera, 16 kHz, výchozí zdroj. */
    fun candidates(): List<Config> = listOf(
        Config(SOURCE_MIC, 44_100),
        Config(SOURCE_MIC, 48_000),
        Config(SOURCE_CAMCORDER, 48_000),
        Config(SOURCE_CAMCORDER, 44_100),
        Config(SOURCE_MIC, 16_000),
        Config(SOURCE_DEFAULT, 44_100),
        Config(SOURCE_DEFAULT, 16_000),
    )
}
