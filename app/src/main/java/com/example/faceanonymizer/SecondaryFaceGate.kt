package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min

/**
 * Brána pro obličeje, které našel JEN doplňkový detektor (BlazeFace) a landmarker je nepotvrdil (od 1.7.1).
 *
 * V 1.7.0 se každý box detektoru s prahem 0,2 (výchozí „Vysoká“ citlivost) bral jako tvář bez ohledu na skóre,
 * velikost i opakování. V rozmazané místnosti bez obličejů to dávalo falešné boxy až přes celou šířku snímku
 * a z nich obří masky. Brána po každém spuštění detektoru propustí jen věrohodné boxy:
 *
 * 1. **Skóre** ≥ [minScore] (podle citlivosti).
 * 2. **Rozumná velikost a tvar:** strana boxu (v pixelech) nejvýš [MAX_SIDE_FRACTION] kratšího rozměru snímku,
 *    aspoň [MIN_SIDE] a poměr stran šířka/výška v pixelech [MIN_ASPECT]…[MAX_ASPECT].
 * 3. **Potvrzení v čase:** box musí být vidět aspoň ve 2 ze 3 po sobě jdoucích spuštění detektoru
 *    (překryv IoU ≥ [CONFIRM_IOU] s boxem z předchozích [HISTORY] běhů). Box se skóre ≥ [STRONG_SCORE] projde hned
 *    (jistá tvář se nesmí zdržet – soukromí má přednost).
 *
 * Od 1.9 mají boxy u okraje snímku mírnější podmínky ([EdgePolicy]).
 *
 * Tváře, které potvrdil landmarker, touto branou NEprocházejí. Čistě JVM, stavová (jedno vlákno detekce).
 */
class SecondaryFaceGate(
    private val minScore: Float,
    private val strongScore: Float = STRONG_SCORE,
    private val confirmIou: Float = CONFIRM_IOU,
    private val history: Int = HISTORY,
) {
    /** Věrohodné boxy z posledních běhů (nejnovější poslední) – k potvrzení v čase. */
    private val recent = ArrayDeque<List<FloatRect>>()

    /**
     * Propustí věrohodné tváře z jednoho běhu detektoru. [imageAspect] = šířka / výška snímku
     * (boxy jsou normalizované, poměr stran a velikost se posuzují v pixelech).
     */
    @Synchronized
    fun filter(faces: List<DetectorFace>, imageAspect: Float): List<DetectorFace> {
        val plausible = faces.filter { isPlausible(it, imageAspect, minScore) }
        val out = plausible.filter { face ->
            // Od 1.9: useknutá tvář na okraji projde hned už od EDGE_FAST_SCORE (vchází do záběru – nečekat).
            val fast = if (EdgePolicy.touchesEdge(face.rect)) min(strongScore, EdgePolicy.EDGE_FAST_SCORE) else strongScore
            face.score >= fast || recent.any { run -> run.any { FaceFusion.iou(it, face.rect) >= confirmIou } }
        }
        recent.addLast(plausible.map { it.rect })
        while (recent.size > history) recent.removeFirst()
        return out
    }

    @Synchronized
    fun reset() = recent.clear()

    companion object {
        /** Box se skóre od této hodnoty projde bez potvrzení v čase (jistá tvář). */
        const val STRONG_SCORE = 0.80f

        /** Překryv potvrzující stejný box v následujícím běhu. */
        const val CONFIRM_IOU = 0.30f

        /** Kolik předchozích běhů se pamatuje (box ve 2 ze 3 = aktuální + 1 z předchozích 2). */
        const val HISTORY = 2

        /** Strana boxu nejvýš tolik z kratšího rozměru snímku (obličej přes dvě třetiny obrazovky detektor nevidí spolehlivě; obří falešné boxy). */
        const val MAX_SIDE_FRACTION = 0.65f

        /** Nejmenší strana (normalizovaně) – menší je šum. */
        const val MIN_SIDE = FaceFusion.MIN_SIDE

        /** Povolený poměr stran boxu v pixelech (šířka / výška); profil bývá užší než čelní pohled. */
        const val MIN_ASPECT = 0.45f
        const val MAX_ASPECT = 1.9f

        /** Statické posouzení jednoho boxu (skóre, velikost, tvar) bez historie. */
        fun isPlausible(face: DetectorFace, imageAspect: Float, minScore: Float): Boolean {
            val r = face.rect
            if (!r.isValid() || face.score < minScore) return false
            if (r.width < MIN_SIDE || r.height < MIN_SIDE) return false
            val aspect = if (imageAspect > 0f) imageAspect else 1f
            // Jednotky: výška snímku = 1; šířka snímku = aspect.
            val wPx = r.width * aspect
            val hPx = r.height
            val shortSide = min(aspect, 1f)
            if (max(wPx, hPx) > MAX_SIDE_FRACTION * shortSide) return false
            val ratio = wPx / hPx
            // Useknutá tvář na okraji bývá užší (nebo širší) než celá – širší povolené rozmezí (od 1.9).
            return if (EdgePolicy.touchesEdge(r)) {
                ratio in EdgePolicy.EDGE_MIN_ASPECT..EdgePolicy.EDGE_MAX_ASPECT
            } else {
                ratio in MIN_ASPECT..MAX_ASPECT
            }
        }
    }
}
