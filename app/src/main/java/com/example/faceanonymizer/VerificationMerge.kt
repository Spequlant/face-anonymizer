package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min

/**
 * „Kontrola před uložením“ (od 1.8): pomalejší a důkladnější detekce na čistém snímku před uložením.
 * Tady je čistě JVM část – geometrie pohledů (celý snímek, zrcadlený snímek, překrývající se dlaždice)
 * a sloučení nálezů s tím, co už anonymizoval živý náhled. Android část je v [FrameVerifier].
 */

/** Jeden nález z jednoho pohledu, už převedený do normalizovaných souřadnic CELÉHO snímku. */
data class ViewCandidate(
    val rect: FloatRect,
    val score: Float,
    /** Id pohledu (0 = celý snímek, 1 = zrcadlený, 2+ = dlaždice). */
    val view: Int,
    /** Landmarky z Face Landmarkeru (už v souřadnicích celého snímku), nebo null u boxu detektoru. */
    val landmarks: List<NormPoint>? = null,
) {
    val fromLandmarker: Boolean get() = landmarks != null
}

/** Pohledy na snímek a převod souřadnic zpět do celého snímku. */
object ViewGeometry {
    const val VIEW_FULL = 0
    const val VIEW_FLIPPED = 1
    const val FIRST_TILE_VIEW = 2

    /** Strana dlaždice (podíl snímku) – mřížka 2×2 s překryvem 20 %, aby obličej na švu nevypadl. */
    const val TILE_FRACTION = 0.6f

    /** Normalizované obdélníky dlaždic 2×2 (vlevo nahoře, vpravo nahoře, vlevo dole, vpravo dole). */
    fun tiles(fraction: Float = TILE_FRACTION): List<FloatRect> {
        val f = fraction.coerceIn(0.5f, 1f)
        val offsets = listOf(0f, 1f - f)
        return offsets.flatMap { top -> offsets.map { left -> FloatRect(left, top, left + f, top + f) } }
    }

    /** Box nalezený v dlaždici [tile] (normalizovaný vůči dlaždici) → normalizovaně v celém snímku. */
    fun fromTile(rect: FloatRect, tile: FloatRect): FloatRect = FloatRect(
        tile.left + rect.left * tile.width,
        tile.top + rect.top * tile.height,
        tile.left + rect.right * tile.width,
        tile.top + rect.bottom * tile.height,
    )

    fun pointFromTile(p: NormPoint, tile: FloatRect): NormPoint =
        NormPoint(tile.left + p.x * tile.width, tile.top + p.y * tile.height)

    /** Box nalezený ve vodorovně zrcadleném snímku → původní snímek. */
    fun fromFlipped(rect: FloatRect): FloatRect = FloatRect(1f - rect.right, rect.top, 1f - rect.left, rect.bottom)

    fun pointFromFlipped(p: NormPoint): NormPoint = NormPoint(1f - p.x, p.y)

    /** Je box nalezený v dlaždici useknutý jejím vnitřním okrajem (obličej na švu)? Takový box se nebere. */
    fun touchesInnerEdge(rect: FloatRect, tile: FloatRect, margin: Float = 0.01f): Boolean {
        val leftInner = tile.left > 0f && rect.left <= tile.left + margin
        val topInner = tile.top > 0f && rect.top <= tile.top + margin
        val rightInner = tile.right < 1f && rect.right >= tile.right - margin
        val bottomInner = tile.bottom < 1f && rect.bottom >= tile.bottom - margin
        return leftInner || topInner || rightInner || bottomInner
    }
}

object VerificationMerge {
    /** Dva nálezy patří k jedné tváři při IoU od této hodnoty (nebo když jeden leží převážně v druhém). */
    const val CLUSTER_IOU = 0.30f

    /** Nález se považuje za tvář, kterou už živý náhled kryje, při tomto překryvu. */
    const val LIVE_IOU = 0.25f

    /** Vyřazené tváře („Jen já“) se nesmí zakrýt: nález, který se jich dotkne aspoň takto, se zahodí. */
    const val EXCLUDED_IOU = 0.10f

    /** Výsledek: nové tváře k anonymizaci (landmarky nebo pseudo-landmarky z [PseudoFace]). */
    data class Result(val newFaces: List<List<NormPoint>>, val clusters: Int, val rejected: Int)

    private class Cluster(val members: MutableList<ViewCandidate>) {
        val rect: FloatRect get() = members.map { it.rect }.reduce(FaceFusion::union)
        val views: Int get() = members.map { it.view }.distinct().size
        val maxScore: Float get() = members.maxOf { it.score }
        val landmarker: ViewCandidate? get() = members.filter { it.fromLandmarker }.maxByOrNull { FaceFusion.area(it.rect) }
    }

    private fun sameFace(a: FloatRect, b: FloatRect): Boolean =
        FaceFusion.iou(a, b) >= CLUSTER_IOU || FaceFusion.isDuplicate(a, b) || FaceFusion.isDuplicate(b, a)

    private fun center(r: FloatRect) = NormPoint((r.left + r.right) / 2f, (r.top + r.bottom) / 2f)

    private fun contains(r: FloatRect, p: NormPoint) = p.x in r.left..r.right && p.y in r.top..r.bottom

    /** Dotýká se nález vyřazené tváře? (překryv, nebo střed jednoho uvnitř druhého) */
    fun touchesExcluded(rect: FloatRect, excluded: List<FloatRect>): Boolean = excluded.any { ex ->
        FaceFusion.iou(rect, ex) >= EXCLUDED_IOU || contains(ex, center(rect)) || contains(rect, center(ex))
    }

    /** Kryje nález už živá oblast? */
    fun coveredByLive(rect: FloatRect, live: List<FloatRect>): Boolean = live.any { lv ->
        FaceFusion.iou(rect, lv) >= LIVE_IOU || FaceFusion.isDuplicate(rect, lv)
    }

    /** Seskupí nálezy ze všech pohledů podle překryvu (hladově, v pořadí podle skóre). */
    private fun cluster(candidates: List<ViewCandidate>): List<Cluster> {
        val clusters = ArrayList<Cluster>()
        for (c in candidates.sortedByDescending { it.score }) {
            val home = clusters.firstOrNull { cl -> cl.members.any { sameFace(it.rect, c.rect) } }
            if (home != null) home.members += c else clusters += Cluster(mutableListOf(c))
        }
        return clusters
    }

    /**
     * Sloučí nálezy kontroly s živým výsledkem.
     *
     * Přijetí shluku: obsahuje tvář z landmarkeru, NEBO ho vidí aspoň 2 různé pohledy, NEBO má skóre
     * ≥ [SecondaryFaceGate.STRONG_SCORE]. Boxy detektoru musí navíc projít statickou kontrolou z 1.7.1
     * ([SecondaryFaceGate.isPlausible]: skóre, velikost, poměr stran). Shluk, který už kryje živá oblast,
     * nebo se dotýká vyřazené tváře, se zahodí.
     */
    fun merge(
        candidates: List<ViewCandidate>,
        live: List<FloatRect>,
        excluded: List<FloatRect>,
        imageAspect: Float,
        minScore: Float,
    ): Result {
        val usable = candidates.filter { c ->
            if (!c.rect.isValid()) return@filter false
            if (c.fromLandmarker) {
                c.rect.width >= FaceFusion.MIN_SIDE && c.rect.height >= FaceFusion.MIN_SIDE
            } else {
                SecondaryFaceGate.isPlausible(DetectorFace(c.rect, c.score), imageAspect, minScore)
            }
        }
        val clusters = cluster(usable)
        val out = ArrayList<List<NormPoint>>()
        var rejected = candidates.size - usable.size
        for (cl in clusters) {
            val lm = cl.landmarker
            val accepted = lm != null || cl.views >= 2 || cl.maxScore >= SecondaryFaceGate.STRONG_SCORE
            val rect = lm?.rect ?: cl.rect
            if (!accepted || coveredByLive(rect, live) || touchesExcluded(rect, excluded)) {
                rejected++
                continue
            }
            out += lm?.landmarks ?: PseudoFace.fromDetector(DetectorFace(clip01(cl.rect), cl.maxScore))
        }
        return Result(out, clusters.size, rejected)
    }

    /**
     * Pro video: nálezy jednoho snímku z více pohledů spojí do boxů detektoru (sjednocení shluku, nejvyšší skóre).
     * Výsledek jde dál přes [SecondaryFaceGate] (potvrzení v čase mezi sousedními snímky).
     */
    fun combineViews(candidates: List<ViewCandidate>): List<DetectorFace> =
        cluster(candidates.filter { it.rect.isValid() }).map { cl ->
            // Shoda ≥ 2 pohledů na stejném snímku je silnější důkaz: skóre se mírně zvedne (max. na práh „jisté“ tváře).
            val boost = if (cl.views >= 2) MULTI_VIEW_BOOST else 0f
            DetectorFace(clip01(cl.rect), min(SecondaryFaceGate.STRONG_SCORE, cl.maxScore + boost).coerceAtLeast(cl.maxScore))
        }

    /** O kolik se zvedne skóre boxu, který na snímku vidí ≥ 2 pohledy. */
    const val MULTI_VIEW_BOOST = 0.10f

    private fun clip01(r: FloatRect) = FloatRect(
        max(0f, r.left), max(0f, r.top), min(1f, r.right), min(1f, r.bottom),
    )
}
