package com.example.faceanonymizer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/** Změna hlasu ve videu (od 2.0): posun výšky tónu, délka zvuku zůstává stejná. */
enum class VoiceEffect(
    /** Poměr frekvencí (0,8 = o ~4 půltóny níž). */
    val ratio: Double,
) {
    OFF(1.0),

    /** Nižší hlas (~ −4 půltóny). */
    LOWER(0.80),

    /** Hodně hluboký hlas (~ −7 půltónů). */
    DEEP(0.67),

    /** Vyšší hlas (~ +4 půltóny). */
    HIGHER(1.26),
    ;

    val active: Boolean get() = this != OFF

    companion object {
        fun fromName(name: String?): VoiceEffect = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * Proudový posun výšky tónu v časové oblasti (zpožďovací linka se dvěma čtecími hlavami a prolínáním,
 * tzv. „delay-line“ / granulární pitch shifter). Vzorek dovnitř = vzorek ven, takže délka a časování zvuku
 * (synchronizace s obrazem) se nemění; stav se drží mezi bloky (bez cvakání na hranicích bloků).
 *
 * Kvalita odpovídá jednoduchému efektu (lehké „chvění“ u tónů), pro anonymizaci hlasu stačí. Není to
 * kryptograficky bezpečné zkreslení: posun jde zhruba vrátit opačným posunem.
 *
 * Čistě JVM, testované na syntetickém sinu.
 */
class PitchShifter(
    sampleRate: Int,
    private val channels: Int,
    private val ratio: Double,
    windowMs: Int = WINDOW_MS,
) {
    private val window = (sampleRate * windowMs / 1000.0).coerceAtLeast(64.0)
    private val size = Integer.highestOneBit((window * 2 + 8).toInt()) * 2
    private val mask = size - 1
    private val buffers = Array(channels) { FloatArray(size) }
    private var write = 0

    /** Fáze 0..1 pilovitého zpoždění; mění se o (1 − ratio) / okno za vzorek. */
    private var phase = 0.0
    private val step = (1.0 - ratio) / window

    val passthrough: Boolean get() = ratio == 1.0

    /** [input] prokládané PCM 16 bit; vrací nové pole stejné délky. */
    fun process(input: ShortArray, count: Int = input.size): ShortArray {
        if (passthrough) return input.copyOf(count)
        val frames = count / channels
        val out = ShortArray(frames * channels)
        for (f in 0 until frames) {
            for (c in 0 until channels) buffers[c][write] = input[f * channels + c].toFloat()
            val p1 = phase
            val p2 = (phase + 0.5) % 1.0
            // Zpoždění ≥ 1 vzorek (interpolace mezi dvěma už zapsanými vzorky).
            val d1 = 1.0 + p1 * window
            val d2 = 1.0 + p2 * window
            // Zesílení sin² / cos²: v bodě skoku zpoždění je hlava umlčená, součet = 1.
            val g1 = 0.5 - 0.5 * cos(2 * PI * p1)
            val g2 = 1.0 - g1
            for (c in 0 until channels) {
                val v = g1 * read(buffers[c], d1) + g2 * read(buffers[c], d2)
                out[f * channels + c] = PcmMath.clamp(v.roundToInt())
            }
            write = (write + 1) and mask
            phase += step
            phase -= floor(phase)
        }
        return out
    }

    /** Pohodlí pro AudioRecord: little-endian bajty PCM 16 bit (mono i stereo). */
    fun processBytes(bytes: ByteArray, length: Int): ByteArray {
        val n = length / 2
        val shorts = ShortArray(n) { i -> ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
        val shifted = process(shorts, n - n % channels)
        val out = ByteArray(length)
        for (i in shifted.indices) {
            val v = shifted[i].toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = (v shr 8 and 0xFF).toByte()
        }
        // Lichý zbytek (neúplný rámec) se nechá beze změny.
        for (i in shifted.size * 2 until length) out[i] = bytes[i]
        return out
    }

    private fun read(buf: FloatArray, delay: Double): Double {
        val pos = write - delay
        val base = floor(pos)
        val frac = pos - base
        val i0 = base.toInt() and mask
        val i1 = (i0 + 1) and mask
        return buf[i0] + (buf[i1] - buf[i0]) * frac
    }

    companion object {
        /** Délka okna: kratší = méně ozvěny, delší = méně „bzučení“; 40 ms je kompromis pro řeč. */
        const val WINDOW_MS = 40

        fun forEffect(effect: VoiceEffect, sampleRate: Int, channels: Int): PitchShifter? =
            if (effect.active) PitchShifter(sampleRate, channels, effect.ratio) else null
    }
}
