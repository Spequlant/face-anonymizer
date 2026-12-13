package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Kandidát registrační značky z [PlateHeuristic] (normalizovaný obdélník 0–1, skóre 0–1). */
data class PlateCandidate(val rect: FloatRect, val score: Float, val euStrip: Boolean)

/**
 * Offline detektor SPZ bez modelu, bez Play služeb a bez internetu (od 1.9; čistě JVM).
 *
 * Klasické počítačové vidění na zmenšeném snímku (šířka ~[WORK_WIDTH] px):
 * 1. **Svislé hrany** – znaky SPZ dávají husté svislé přechody tmavá/světlá.
 * 2. **Vodorovné slití** – hranové body blízko sebe v řádku se slijí do pruhů (jako „closing“).
 * 3. **Souvislé oblasti** a filtr tvaru: poměr stran 2–8 (EU značka 520 × 110 mm ≈ 4,7, šikmý pohled méně),
 *    rozumná výška.
 * 4. **Ověření uvnitř boxu**: počet přechodů v řádcích (znaky), kontrast, nízká sytost barev
 *    (bílá/žlutá značka s černými znaky) a bonus za **modrý EU pruh** vlevo.
 *
 * Je to heuristika: najde většinu čitelných značek zepředu/zezadu, ale dělá i falešné poplachy na textu
 * (cedule, nápisy) a mine značky malé, rozmazané nebo silně šikmé. Pro soukromí je falešný poplach
 * (zbytečně rozmazaný nápis) menší zlo než odkrytá SPZ. Měření na vzorcích je v CHANGELOG (1.9.0).
 */
object PlateHeuristic {
    /** Šířka pracovního snímku (adaptér zmenšuje bitmapu na tuto šířku). */
    const val WORK_WIDTH = 640

    /** Práh svislého gradientu jasu (0–255) pro hranový bod. */
    const val EDGE_THRESHOLD = 56

    /** Nejmenší a největší výška značky v pracovních pixelech / jako podíl výšky snímku. */
    const val MIN_HEIGHT_PX = 7
    const val MAX_HEIGHT_FRACTION = 0.18f

    /** Povolený poměr stran boxu (šířka / výška). */
    const val MIN_ASPECT = 2.0f
    const val MAX_ASPECT = 8.0f

    /** Nejmenší skóre kandidáta, který se vrátí. */
    const val MIN_SCORE = 0.55f

    /** Kolik se box nakonec zvětší (rezerva, aby zakrytí nepřesahovalo jen těsně). */
    const val OUTPUT_PAD = 0.12f

    const val MAX_RESULTS = 6

    /** Jen pro ladění na JVM (měření na vzorcích): důvod odmítnutí kandidáta. V aplikaci null. */
    @Volatile
    var debugReject: ((box: IntArray, reason: String) -> Unit)? = null

    private fun reject(l: Int, t: Int, r: Int, b: Int, reason: String): PlateCandidate? {
        debugReject?.invoke(intArrayOf(l, t, r, b), reason)
        return null
    }

    /**
     * Najde SPZ ve snímku [argb] (ARGB_8888, řádky po [width] pixelech) o rozměrech [width] × [height].
     * Vstup by měl být zmenšený na ~[WORK_WIDTH] px šířky (větší funguje, jen pomaleji).
     */
    fun detect(argb: IntArray, width: Int, height: Int): List<PlateCandidate> {
        if (width < 32 || height < 16 || argb.size < width * height) return emptyList()
        val gray = IntArray(width * height)
        for (i in 0 until width * height) {
            val c = argb[i]
            gray[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }
        val edges = verticalEdges(gray, width, height)
        val dense = closeHorizontally(edges, width, height, max(4, width / 80), 3)
        val boxes = components(dense, width, height)
        val out = ArrayList<PlateCandidate>()
        for (b in boxes) {
            val c = verify(b, argb, gray, edges, width, height) ?: continue
            out += c
        }
        return suppress(out).take(MAX_RESULTS)
    }

    /** Binární mapa svislých hran: |I(x+1) − I(x−1)| ≥ práh. */
    fun verticalEdges(gray: IntArray, w: Int, h: Int): BooleanArray {
        val e = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (abs(gray[row + x + 1] - gray[row + x - 1]) >= EDGE_THRESHOLD) e[row + x] = true
            }
        }
        return e
    }

    /** Bod je „hustý“, když je v okně ±[radius] v řádku aspoň [minCount] hranových bodů. */
    fun closeHorizontally(edges: BooleanArray, w: Int, h: Int, radius: Int, minCount: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var count = 0
            // Klouzavé okno [x - radius, x + radius].
            for (x in 0 until min(radius, w)) if (edges[row + x]) count++
            for (x in 0 until w) {
                val add = x + radius
                if (add < w && edges[row + add]) count++
                val drop = x - radius - 1
                if (drop >= 0 && edges[row + drop]) count--
                if (count >= minCount) out[row + x] = true
            }
        }
        return out
    }

    /** Ohraničení souvislých oblastí (4-sousedství) jako [left, top, right, bottom] v pixelech (včetně). */
    fun components(mask: BooleanArray, w: Int, h: Int): List<IntArray> {
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<IntArray>()
        var next = 0
        for (start in 0 until w * h) {
            if (!mask[start] || label[start] != 0) continue
            next++
            var sp = 0
            stack[sp++] = start
            label[start] = next
            var l = w
            var t = h
            var r = -1
            var b = -1
            var area = 0
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                area++
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
                if (x > 0 && mask[p - 1] && label[p - 1] == 0) { label[p - 1] = next; stack[sp++] = p - 1 }
                if (x < w - 1 && mask[p + 1] && label[p + 1] == 0) { label[p + 1] = next; stack[sp++] = p + 1 }
                if (y > 0 && mask[p - w] && label[p - w] == 0) { label[p - w] = next; stack[sp++] = p - w }
                if (y < h - 1 && mask[p + w] && label[p + w] == 0) { label[p + w] = next; stack[sp++] = p + w }
            }
            val bw = r - l + 1
            val bh = b - t + 1
            if (bh >= MIN_HEIGHT_PX && bw >= MIN_ASPECT * MIN_HEIGHT_PX && area >= bw * bh * 0.35f) {
                out += intArrayOf(l, t, r, b)
            }
        }
        return out
    }

    /** Ověření tvaru a obsahu boxu; vrátí kandidáta, nebo null. */
    private fun verify(
        box: IntArray,
        argb: IntArray,
        gray: IntArray,
        edges: BooleanArray,
        w: Int,
        h: Int,
    ): PlateCandidate? {
        // Slité pruhy přesahují znaky o poloměr slití – box zúžíme zpět o něj.
        val shrink = max(4, w / 80) / 2
        val l = (box[0] + shrink).coerceAtMost(box[2])
        val r = (box[2] - shrink).coerceAtLeast(l)
        val t = box[1]
        val b = box[3]
        val bw = r - l + 1
        val bh = b - t + 1
        if (bh < MIN_HEIGHT_PX || bh > MAX_HEIGHT_FRACTION * h) return null
        val aspect = bw / bh.toFloat()
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) return null
        if (bw > 0.6f * w) return null

        // 1) Znaky: v řádcích střední části mnoho přechodů hrana/ne-hrana.
        var goodRows = 0
        var rows = 0
        for (y in t + bh / 5..b - bh / 5) {
            rows++
            var transitions = 0
            var prev = false
            val row = y * w
            for (x in l..r) {
                val e = edges[row + x]
                if (e && !prev) transitions++
                prev = e
            }
            if (transitions >= 6) goodRows++
        }
        if (rows == 0) return reject(l, t, r, b, "rows0")
        val rowScore = goodRows / rows.toFloat()
        if (rowScore < 0.45f) return reject(l, t, r, b, "rows")

        // 2) Kontrast, světlé pozadí, sytost (bez levého pruhu EU).
        val hist = IntArray(256)
        var satSum = 0f
        var satN = 0
        var blue = 0
        var blueN = 0
        val stripEnd = l + max(1, (bw * 0.13f).toInt())
        for (y in t..b) {
            val row = y * w
            for (x in l..r) {
                val c = argb[row + x]
                val cr = (c shr 16) and 0xFF
                val cg = (c shr 8) and 0xFF
                val cb = c and 0xFF
                if (x < stripEnd) {
                    blueN++
                    if (cb > cr + 35 && cb > cg + 10) blue++
                    continue
                }
                hist[gray[row + x]]++
                val mx = max(cr, max(cg, cb))
                val mn = min(cr, min(cg, cb))
                if (mx > 90) {
                    // Jen světlé body (pozadí značky); černé znaky sytost nemají.
                    satSum += (mx - mn) / mx.toFloat()
                    satN++
                }
            }
        }
        val p10 = percentile(hist, 0.10f)
        val p85 = percentile(hist, 0.85f)
        val contrast = p85 - p10
        if (contrast < 70 || p85 < 120) return reject(l, t, r, b, "contrast")
        val saturation = if (satN > 0) satSum / satN else 1f
        // Bílá značka = nízká sytost; žlutá (NL, UK vzadu, staré značky) = vyšší, ale pak musí být žlutá.
        if (saturation > 0.42f) return reject(l, t, r, b, "sat")

        val mid = (p10 + p85) / 2
        var bright = 0
        var total = 0
        for (v in hist.indices) {
            total += hist[v]
            if (v > mid) bright += hist[v]
        }
        val brightFraction = if (total > 0) bright / total.toFloat() else 0f
        // Značka = převážně světlé pozadí se znaky; mřížka chladiče nebo okna jsou převážně tmavé.
        if (brightFraction < 0.38f || brightFraction > 0.88f) return reject(l, t, r, b, "bright")

        // 3) Mezery mezi znaky: sloupce střední části bez tmavého bodu (aspoň 4 oddělené mezery).
        val gaps = characterGaps(gray, w, l, r, t + bh / 4, b - bh / 4, mid)
        if (gaps < 5 || gaps > 14) return reject(l, t, r, b, "gaps")

        // 4) Okraj značky: nad nebo pod pruhem znaků je světlý klidný pás (rámeček značky).
        val margin = max(1, (bh * 0.18f).toInt())
        //    Uvnitř boxu (box zahrnul celou značku i s rámečkem) nebo těsně vně (box je jen pruh znaků).
        val quietBright = { st: FloatArray? -> st != null && st[0] >= mid && st[1] <= 0.12f }
        val framed = quietBright(stripStats(gray, edges, w, h, l, r, t - margin - 1, t - 2)) ||
            quietBright(stripStats(gray, edges, w, h, l, r, b + 2, b + margin + 1)) ||
            quietBright(stripStats(gray, edges, w, h, l + bw / 8, r - bw / 8, t, t + margin - 1)) ||
            quietBright(stripStats(gray, edges, w, h, l + bw / 8, r - bw / 8, b - margin + 1, b))

        // Modrý pruh bývá uvnitř boxu, nebo těsně vlevo od něj (hrana modrá/bílá je první „znak“ boxu).
        val outsideL = (l - (bw * 0.14f).toInt()).coerceAtLeast(0)
        var blueOut = 0
        var blueOutN = 0
        for (y in t..b) for (x in outsideL until l) {
            val c = argb[y * w + x]
            blueOutN++
            if ((c and 0xFF) > ((c shr 16) and 0xFF) + 35 && (c and 0xFF) > ((c shr 8) and 0xFF) + 10) blueOut++
        }
        val stripOutside = blueOutN > 0 && blueOut >= blueOutN * 0.35f
        val euStrip = (blueN > 0 && blue >= blueN * 0.25f) || stripOutside
        val aspectScore = 1f - min(1f, abs(aspect - 4.7f) / 3.5f)
        val satScore = 1f - min(1f, saturation / 0.42f)
        val contrastScore = min(1f, (contrast - 70) / 100f)
        var score = 0.30f * rowScore + 0.25f * aspectScore + 0.20f * satScore + 0.25f * contrastScore
        if (euStrip) score += 0.25f
        // Bez modrého pruhu (starší, zahraniční nebo malé značky) musí být vidět aspoň světlý rámeček –
        // jinak jsou to typicky okna, mřížky a nápisy.
        if (!euStrip && !framed) return reject(l, t, r, b, "frame")
        if (framed) score += 0.15f
        score = min(1f, score)
        if (score < MIN_SCORE) return reject(l, t, r, b, "score")

        val padX = bw * OUTPUT_PAD
        val padY = bh * OUTPUT_PAD * 2f
        val left = if (stripOutside) outsideL else l
        val rect = FloatRect(
            ((left - padX) / w).coerceIn(0f, 1f),
            ((t - padY) / h).coerceIn(0f, 1f),
            ((r + 1 + padX) / w).coerceIn(0f, 1f),
            ((b + 1 + padY) / h).coerceIn(0f, 1f),
        )
        return PlateCandidate(rect, score, euStrip)
    }

    /** Počet souvislých úseků sloupců, kde v řádcích [y0]..[y1] není bod tmavší než [threshold]. */
    private fun characterGaps(gray: IntArray, w: Int, l: Int, r: Int, y0: Int, y1: Int, threshold: Int): Int {
        if (y1 < y0) return 0
        var gaps = 0
        var inGap = false
        var seenInk = false
        for (x in l..r) {
            var dark = false
            for (y in y0..y1) {
                if (gray[y * w + x] < threshold) {
                    dark = true
                    break
                }
            }
            if (!dark && !inGap && seenInk) gaps++
            if (dark) seenInk = true
            inGap = !dark
        }
        return gaps
    }

    /** [průměrný jas, podíl hranových bodů] pásu řádků [y0]..[y1] (ořezaného do snímku), nebo null. */
    private fun stripStats(gray: IntArray, edges: BooleanArray, w: Int, h: Int, l: Int, r: Int, y0: Int, y1: Int): FloatArray? {
        val a = y0.coerceAtLeast(0)
        val b = y1.coerceAtMost(h - 1)
        if (b < a) return null
        var sum = 0L
        var e = 0
        var n = 0
        for (y in a..b) {
            for (x in l..r) {
                sum += gray[y * w + x]
                if (edges[y * w + x]) e++
                n++
            }
        }
        return if (n == 0) null else floatArrayOf(sum / n.toFloat(), e / n.toFloat())
    }

    private fun percentile(hist: IntArray, q: Float): Int {
        val total = hist.sum()
        if (total == 0) return 0
        val target = (total * q).toInt()
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return i
        }
        return 255
    }

    /** Potlačení překryvů: z překrývajících se kandidátů (IoU ≥ 0,3 nebo jeden uvnitř druhého) zůstane lepší. */
    fun suppress(candidates: List<PlateCandidate>): List<PlateCandidate> {
        val sorted = candidates.sortedByDescending { it.score }
        val kept = ArrayList<PlateCandidate>()
        for (c in sorted) {
            if (kept.none { FaceFusion.iou(it.rect, c.rect) >= 0.3f || contains(it.rect, c.rect) }) kept += c
        }
        return kept
    }

    private fun contains(outer: FloatRect, inner: FloatRect): Boolean =
        inner.left >= outer.left && inner.right <= outer.right && inner.top >= outer.top && inner.bottom <= outer.bottom
}
