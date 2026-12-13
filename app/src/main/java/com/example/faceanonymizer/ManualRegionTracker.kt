package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Sledování ručně přidaných oblastí ([ManualRegion]) snímek po snímku (od 1.9; čistě JVM).
 *
 * Metoda: **porovnání šablony** na zmenšeném jasovém snímku. Při startu oblasti se uloží šablona
 * ([GRID] × [GRID] vzorků jasu uvnitř oblasti). V dalších snímcích se hledá posun v okolí (nejdřív hrubě,
 * pak jemně) s nejmenším průměrným rozdílem jasu po odečtení průměru (odolné vůči změně expozice).
 * Šablona se pomalu přizpůsobuje ([TEMPLATE_BLEND]).
 *
 * **Přichycení k detekci:** když automatická detekce najde tvář, která se s oblastí výrazně překrývá,
 * střed oblasti se k ní přitáhne (šablona nepluje po pozadí).
 *
 * **Ztráta:** když shoda nestačí ([MATCH_MAX]), oblast zůstane na posledním místě a pomalu se zvětšuje
 * až na [LOST_MAX_GROWTH]× – soukromí má přednost; uživatel může oblasti v editoru nastavit konec.
 */
class ManualRegionTracker(regions: List<ManualRegion>) {
    private class State(val region: ManualRegion) {
        var rect: FloatRect = region.rect
        var template: FloatArray? = null
        var lostFrames = 0
        var growth = 1f
    }

    private val states = regions.map { State(it) }

    val isEmpty: Boolean get() = states.isEmpty()

    /** Je v čase [tsUs] aktivní nějaká oblast? (Volající pak nemusí počítat jas.) */
    fun anyActive(tsUs: Long): Boolean = states.any { it.region.activeAt(tsUs) }

    /**
     * Posune aktivní oblasti na snímek [luma] ([w] × [h], hodnoty 0–255) v čase [tsUs].
     * [anchors] = normalizované boxy tváří z automatické detekce téhož snímku.
     * Vrací normalizované obdélníky ke kreslení.
     */
    fun update(tsUs: Long, luma: IntArray, w: Int, h: Int, anchors: List<FloatRect> = emptyList()): List<FloatRect> {
        val out = ArrayList<FloatRect>()
        for (s in states) {
            if (!s.region.activeAt(tsUs)) continue
            val template = s.template
            if (template == null) {
                s.rect = s.region.rect
                s.template = sample(luma, w, h, s.rect, 0f, 0f)
                out += s.rect
                continue
            }
            val anchor = anchors.filter { overlaps(it, s.rect) }.maxByOrNull { FaceFusion.iou(it, s.rect) }
            val match = search(luma, w, h, s.rect, template)
            if (match != null && match.cost <= MATCH_MAX) {
                s.rect = shift(s.rect, match.dx, match.dy)
                s.lostFrames = 0
                s.growth = max(1f, s.growth - LOST_GROWTH_PER_FRAME)
            } else {
                s.lostFrames++
                if (s.lostFrames > LOST_GRACE_FRAMES) s.growth = min(LOST_MAX_GROWTH, s.growth + LOST_GROWTH_PER_FRAME)
            }
            if (anchor != null) {
                // Přichycení: střed se přitáhne k detekované tváři, velikost zůstane uživatelova.
                val ax = (anchor.left + anchor.right) / 2f
                val ay = (anchor.top + anchor.bottom) / 2f
                val cx = (s.rect.left + s.rect.right) / 2f
                val cy = (s.rect.top + s.rect.bottom) / 2f
                s.rect = shift(s.rect, (ax - cx) * ANCHOR_PULL, (ay - cy) * ANCHOR_PULL)
                s.lostFrames = 0
            }
            // Šablonu obnovit jen při dobré shodě (jinak by se naučila pozadí).
            if (s.lostFrames == 0) {
                val fresh = sample(luma, w, h, s.rect, 0f, 0f)
                for (i in template.indices) template[i] = template[i] * (1f - TEMPLATE_BLEND) + fresh[i] * TEMPLATE_BLEND
            }
            out += grown(s.rect, s.growth)
        }
        return out
    }

    private class Match(val dx: Float, val dy: Float, val cost: Float)

    /** Nejlepší posun (normalizovaně) šablony v okolí; hrubé hledání a pak jemné kolem nejlepšího. */
    private fun search(luma: IntArray, w: Int, h: Int, rect: FloatRect, template: FloatArray): Match? {
        val rwPx = rect.width * w
        val rhPx = rect.height * h
        val radius = (max(rwPx, rhPx) * SEARCH_FRACTION).coerceIn(MIN_RADIUS_PX, MAX_RADIUS_PX)
        val coarse = max(1, (radius / COARSE_STEPS).roundToInt())
        var best: Match? = null
        fun tryAt(px: Int, py: Int) {
            val dx = px / w.toFloat()
            val dy = py / h.toFloat()
            val cost = cost(template, sample(luma, w, h, rect, dx, dy))
            if (best == null || cost < best!!.cost) best = Match(dx, dy, cost)
        }
        // Nulový posun první: při shodné ceně (plochá scéna) oblast zůstane na místě.
        tryAt(0, 0)
        val r = radius.roundToInt()
        var y = -r
        while (y <= r) {
            var x = -r
            while (x <= r) {
                tryAt(x, y)
                x += coarse
            }
            y += coarse
        }
        val b = best ?: return null
        val bx = (b.dx * w).roundToInt()
        val by = (b.dy * h).roundToInt()
        for (fy in by - coarse + 1 until by + coarse) for (fx in bx - coarse + 1 until bx + coarse) tryAt(fx, fy)
        return best
    }

    companion object {
        const val GRID = 16
        const val MATCH_MAX = 18f
        const val TEMPLATE_BLEND = 0.15f
        const val SEARCH_FRACTION = 0.6f
        const val MIN_RADIUS_PX = 4f
        const val MAX_RADIUS_PX = 40f
        const val COARSE_STEPS = 6f
        const val ANCHOR_PULL = 0.6f
        const val LOST_GRACE_FRAMES = 3
        const val LOST_GROWTH_PER_FRAME = 0.02f
        const val LOST_MAX_GROWTH = 1.6f

        /** Šířka zmenšeného jasového snímku, na kterém se sleduje. */
        const val WORK_WIDTH = 320

        /** Vzorky jasu [GRID]×[GRID] v oblasti [rect] posunuté o ([dx], [dy]) (normalizovaně), mimo snímek = okraj. */
        fun sample(luma: IntArray, w: Int, h: Int, rect: FloatRect, dx: Float, dy: Float): FloatArray {
            val out = FloatArray(GRID * GRID)
            var i = 0
            for (gy in 0 until GRID) {
                val ny = rect.top + dy + (gy + 0.5f) / GRID * rect.height
                val py = (ny * h).toInt().coerceIn(0, h - 1)
                for (gx in 0 until GRID) {
                    val nx = rect.left + dx + (gx + 0.5f) / GRID * rect.width
                    val px = (nx * w).toInt().coerceIn(0, w - 1)
                    out[i++] = luma[py * w + px].toFloat()
                }
            }
            return out
        }

        /** Průměrný absolutní rozdíl po odečtení průměrů (odolné vůči změně jasu celé scény). */
        fun cost(a: FloatArray, b: FloatArray): Float {
            val ma = a.average().toFloat()
            val mb = b.average().toFloat()
            var sum = 0f
            for (i in a.indices) sum += abs((a[i] - ma) - (b[i] - mb))
            return sum / a.size
        }

        fun shift(r: FloatRect, dx: Float, dy: Float): FloatRect {
            // Oblast se drží uvnitř snímku (posun, ne ořez – velikost zůstává).
            val sx = dx.coerceIn(-r.left, 1f - r.right)
            val sy = dy.coerceIn(-r.top, 1f - r.bottom)
            return FloatRect(r.left + sx, r.top + sy, r.right + sx, r.bottom + sy)
        }

        fun grown(r: FloatRect, factor: Float): FloatRect {
            if (factor <= 1f) return r
            val px = r.width * (factor - 1f) / 2f
            val py = r.height * (factor - 1f) / 2f
            return FloatRect(
                (r.left - px).coerceAtLeast(0f), (r.top - py).coerceAtLeast(0f),
                (r.right + px).coerceAtMost(1f), (r.bottom + py).coerceAtMost(1f),
            )
        }

        private fun overlaps(a: FloatRect, b: FloatRect): Boolean = FaceFusion.iou(a, b) >= 0.25f

        /** Zmenšený jasový snímek z ARGB (nejbližší soused) – pro sledování stačí. */
        fun downscaleLuma(argb: IntArray, srcW: Int, srcH: Int, dstW: Int, out: IntArray? = null): Pair<IntArray, Int> {
            val dw = min(dstW, srcW).coerceAtLeast(1)
            val dh = max(1, (srcH * dw / srcW.toFloat()).roundToInt())
            val buf = if (out != null && out.size == dw * dh) out else IntArray(dw * dh)
            for (y in 0 until dh) {
                val sy = min(srcH - 1, y * srcH / dh)
                for (x in 0 until dw) {
                    val c = argb[sy * srcW + min(srcW - 1, x * srcW / dw)]
                    buf[y * dw + x] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                }
            }
            return buf to dh
        }
    }
}
