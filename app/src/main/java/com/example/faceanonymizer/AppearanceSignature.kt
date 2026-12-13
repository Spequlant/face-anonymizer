package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Jednoduchý „podpis vzhledu“ tváře pro znovurozpoznání stopy po krátkém zakrytí:
 * normalizovaný histogram odstínu × sytosti (8 × 4 přihrádky) + 4 přihrádky jasu pro šedé pixely.
 *
 * Není to biometrie (nerozliší dva lidi s podobnou pletí a osvětlením) – slouží jen k tomu,
 * aby se po výpadku detekce stopa navázala na stejnou osobu raději než na náhodnou novou.
 * Čistě JVM (vstup jsou ARGB pixely), testované.
 */
object AppearanceSignature {
    const val HUE_BINS = 8
    const val SAT_BINS = 4
    const val GRAY_BINS = 4
    const val SIZE = HUE_BINS * SAT_BINS + GRAY_BINS

    /** Pod touto sytostí se pixel počítá jako šedý (odstín je pak jen šum). */
    private const val GRAY_SAT = 0.15f

    /** Histogram z ARGB pixelů; null, když není dost pixelů. */
    fun fromArgb(pixels: IntArray, count: Int = pixels.size): FloatArray? {
        val n = min(count, pixels.size)
        if (n < MIN_PIXELS) return null
        val hist = FloatArray(SIZE)
        for (i in 0 until n) {
            val c = pixels[i]
            val r = ((c shr 16) and 0xFF) / 255f
            val g = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val v = mx
            val s = if (mx <= 0f) 0f else (mx - mn) / mx
            if (s < GRAY_SAT || v < 0.08f) {
                val bin = (v * GRAY_BINS).toInt().coerceIn(0, GRAY_BINS - 1)
                hist[HUE_BINS * SAT_BINS + bin] += 1f
            } else {
                val d = mx - mn
                var h = when (mx) {
                    r -> ((g - b) / d) % 6f
                    g -> (b - r) / d + 2f
                    else -> (r - g) / d + 4f
                } / 6f
                if (h < 0f) h += 1f
                val hb = (h * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
                val sb = (s * SAT_BINS).toInt().coerceIn(0, SAT_BINS - 1)
                hist[hb * SAT_BINS + sb] += 1f
            }
        }
        return normalize(hist)
    }

    /** Bhattacharyyův koeficient 0–1 (1 = stejné rozložení barev). */
    fun similarity(a: FloatArray?, b: FloatArray?): Float {
        if (a == null || b == null || a.size != b.size) return 0f
        var sum = 0f
        for (i in a.indices) sum += sqrt(a[i] * b[i])
        return sum.coerceIn(0f, 1f)
    }

    /** Plynulá aktualizace podpisu stopy (staré váží [keep]). */
    fun blend(old: FloatArray?, fresh: FloatArray?, keep: Float = 0.8f): FloatArray? {
        if (old == null) return fresh?.copyOf()
        if (fresh == null || fresh.size != old.size) return old
        val out = FloatArray(old.size) { i -> old[i] * keep + fresh[i] * (1f - keep) }
        return normalize(out)
    }

    private fun normalize(hist: FloatArray): FloatArray? {
        val total = hist.sum()
        if (total <= 0f) return null
        for (i in hist.indices) hist[i] /= total
        return hist
    }

    const val MIN_PIXELS = 16
}

/** Plynulé mizení efektu po ztrátě stopy (soukromí: nikdy dřív než po podržení). */
object TrackFade {
    /**
     * Neprůhlednost efektu podle doby od posledního spatření. Do [holdMs] vždy 1 (plná anonymizace),
     * potom lineárně k 0 během [fadeMs]; 0 znamená „už nekreslit“.
     */
    fun alpha(lostMs: Long, holdMs: Long, fadeMs: Long): Float {
        if (lostMs <= holdMs) return 1f
        if (fadeMs <= 0L) return 0f
        val t = (lostMs - holdMs).toFloat() / fadeMs
        return (1f - t).coerceIn(0f, 1f)
    }
}

/**
 * Vyhlazení zvětšení oblasti podle rychlosti (aby oblast „nepulzovala“):
 * růst se projeví hned (soukromí), zmenšení pozvolna s časovou konstantou [releaseMs].
 */
class PadSmoother(private val releaseMs: Long = 250L) {
    private class State(var pad: Float, var timeMs: Long)

    private val states = HashMap<Int, State>()

    @Synchronized
    fun smooth(id: Int, target: Float, nowMs: Long): Float {
        val s = states[id]
        if (s == null || nowMs < s.timeMs) {
            states[id] = State(target, nowMs)
            return target
        }
        val dt = (nowMs - s.timeMs).coerceAtLeast(0L)
        s.pad = if (target >= s.pad) {
            target
        } else {
            val k = if (releaseMs <= 0L) 1f else (1f - kotlin.math.exp(-dt.toFloat() / releaseMs))
            s.pad + (target - s.pad) * k
        }
        s.timeMs = nowMs
        return s.pad
    }

    /** Zapomene stopy, které už nejsou ve [keep]. */
    @Synchronized
    fun retain(keep: Set<Int>) {
        states.keys.retainAll(keep)
    }

    @Synchronized
    fun reset() = states.clear()
}
