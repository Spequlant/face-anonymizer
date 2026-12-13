package com.example.faceanonymizer

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Přenosová funkce HDR videa (podle `MediaFormat.KEY_COLOR_TRANSFER`). */
enum class HdrTransfer {
    /** HDR10 / HDR10+ / Dolby Vision profil 8.1 (SMPTE ST 2084). */
    PQ,

    /** Hybrid Log-Gamma (ARIB STD-B67). */
    HLG,
}

/**
 * Převod HDR snímku (BT.2020, PQ nebo HLG) na SDR BT.709 (od 2.1; čistě JVM, testované).
 *
 * Offline zpracování dostává z dekodéru 8bitové YUV, které u HDR videa stále nese HDR křivku (PQ/HLG)
 * a primáry BT.2020. Kdyby se takový snímek jen zakryl a zakódoval jako SDR, výsledek by byl vybledlý
 * a šedý. Postup pro každý pixel:
 * 1. křivka PQ/HLG → lineární světlo vztažené k SDR bílé (203 cd/m²; tabulka 256 hodnot),
 * 2. primáry BT.2020 → BT.709 (matice v lineárním světle),
 * 3. tone-mapping na svítivost (do [KNEE] beze změny, nad ní měkké stlačení k bílé; difuzní bílá 203 cd/m² zůstane
 *    světlá a vrchol se přiblíží bílé), poměr barev se zachová, přetečení se vybělí (ne ořízne po kanálech),
 * 4. BT.709 OETF (tabulka) zpět na 8 bitů.
 *
 * Je to záměrně jednoduchý a rychlý převod (jedna tabulka a jedna matice na pixel), ne referenční
 * mapování BT.2408; zdroj je 8bitový, takže na hladkých přechodech může být vidět pruhování.
 */
object HdrToneMapper {
    /** Referenční SDR bílá (cd/m²). */
    const val SDR_WHITE_NITS = 203f

    /** Svítivost (vztažená k SDR bílé) do které se tone-mapping nedotýká tmavých a středních tónů. */
    const val KNEE = 0.6f

    private const val OETF_STEPS = 4096

    // Primáry BT.2020 → BT.709 v lineárním světle (ITU-R BT.2087).
    private const val M00 = 1.6605f
    private const val M01 = -0.5876f
    private const val M02 = -0.0728f
    private const val M10 = -0.1246f
    private const val M11 = 1.1329f
    private const val M12 = -0.0083f
    private const val M20 = -0.0182f
    private const val M21 = -0.1006f
    private const val M22 = 1.1187f

    /** Hodnota `MediaFormat.KEY_COLOR_TRANSFER` → typ HDR (null = SDR / neznámé). */
    fun transferOf(code: Int?): HdrTransfer? = when (code) {
        OfflineConfig.TRANSFER_ST2084 -> HdrTransfer.PQ
        OfflineConfig.TRANSFER_HLG -> HdrTransfer.HLG
        else -> null
    }

    private val linearPq: FloatArray by lazy { FloatArray(256) { pqToLinear(it / 255f) } }
    private val linearHlg: FloatArray by lazy { FloatArray(256) { hlgToLinear(it / 255f) } }
    private val oetf: ByteArray by lazy {
        ByteArray(OETF_STEPS + 1) { i -> (bt709Oetf(i / OETF_STEPS.toFloat()) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() }
    }

    /** PQ (ST 2084) signál 0–1 → lineární světlo vztažené k SDR bílé (1,0 = 203 cd/m²). */
    fun pqToLinear(signal: Float): Float {
        val e = signal.coerceIn(0f, 1f).toDouble()
        val m1 = 2610.0 / 16384.0
        val m2 = 2523.0 / 4096.0 * 128.0
        val c1 = 3424.0 / 4096.0
        val c2 = 2413.0 / 4096.0 * 32.0
        val c3 = 2392.0 / 4096.0 * 32.0
        val p = e.pow(1.0 / m2)
        val nits = 10000.0 * (max(p - c1, 0.0) / (c2 - c3 * p)).pow(1.0 / m1)
        return (nits / SDR_WHITE_NITS).toFloat()
    }

    /** HLG signál 0–1 → lineární světlo vztažené k SDR bílé (OOTF s gamou 1,2 na nominální vrchol 1000 cd/m²). */
    fun hlgToLinear(signal: Float): Float {
        val e = signal.coerceIn(0f, 1f).toDouble()
        val a = 0.17883277
        val b = 1.0 - 4.0 * a
        val c = 0.5 - a * ln(4.0 * a)
        val scene = if (e <= 0.5) e * e / 3.0 else (exp((e - c) / a) + b) / 12.0
        val nits = 1000.0 * scene.pow(1.2)
        return (nits / SDR_WHITE_NITS).toFloat()
    }

    /** BT.709 OETF: lineární 0–1 → signál 0–1. */
    fun bt709Oetf(linear: Float): Float {
        val l = linear.coerceIn(0f, 1f)
        return if (l < 0.018f) 4.5f * l else 1.099f * l.pow(0.45f) - 0.099f
    }

    /**
     * Tone-mapping svítivosti: identita do [KNEE], nad ní exponenciální stlačení, které se plynule napojí
     * (stejná směrnice) a limitně dosáhne 1. Rostoucí, ohraničená funkce.
     */
    fun toneMap(luminance: Float): Float {
        if (luminance <= 0f) return 0f
        if (luminance <= KNEE) return luminance
        val room = 1f - KNEE
        return (KNEE + room * (1f - exp(-(luminance - KNEE) / room))).coerceIn(0f, 1f)
    }

    /**
     * Převede [count] ARGB pixelů z HDR ([transfer]) na SDR BT.709 přímo v poli (alfa se nastaví na 0xFF).
     */
    fun toSdr(argb: IntArray, count: Int, transfer: HdrTransfer) {
        val table = if (transfer == HdrTransfer.PQ) linearPq else linearHlg
        val n = min(count, argb.size)
        for (i in 0 until n) {
            val c = argb[i]
            val lr = table[(c shr 16) and 0xFF]
            val lg = table[(c shr 8) and 0xFF]
            val lb = table[c and 0xFF]
            var r = M00 * lr + M01 * lg + M02 * lb
            var g = M10 * lr + M11 * lg + M12 * lb
            var b = M20 * lr + M21 * lg + M22 * lb
            if (r < 0f) r = 0f
            if (g < 0f) g = 0f
            if (b < 0f) b = 0f
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (y > 0f) {
                val scale = toneMap(y) / y
                r *= scale
                g *= scale
                b *= scale
                val m = max(r, max(g, b))
                if (m > 1f) {
                    // Vybělení místo oříznutí po kanálech: odstín se drží, přebytek jde do jasu.
                    val ty = y * scale
                    val k = if (m - ty > 1e-6f) (1f - ty) / (m - ty) else 0f
                    r = ty + (r - ty) * k
                    g = ty + (g - ty) * k
                    b = ty + (b - ty) * k
                }
            }
            argb[i] = (0xFF shl 24) or (encode(r) shl 16) or (encode(g) shl 8) or encode(b)
        }
    }

    private fun encode(linear: Float): Int {
        val idx = (linear.coerceIn(0f, 1f) * OETF_STEPS + 0.5f).toInt()
        return oetf[idx].toInt() and 0xFF
    }
}
