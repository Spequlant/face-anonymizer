package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min

/**
 * Sloučení tváří z Face Landmarkeru s boxy z doplňkového detektoru.
 *
 * Landmarker při velkém natočení hlavy (profil, > ~60°) selhává, detektor ne. Box detektoru, který se
 * dostatečně nepřekrývá s žádnou tváří landmarkeru, se stává další tváří ([extras]) a jde dál do
 * [FaceTracker]u jako „pseudo-landmarky“ ([PseudoFace]). Vše v normalizovaných souřadnicích 0–1.
 */
object FaceFusion {
    /** Box detektoru je duplikát tváře landmarkeru při IoU ≥ této hodnoty… */
    const val DUPLICATE_IOU = 0.30f

    /** …nebo když z jeho plochy leží uvnitř tváře landmarkeru alespoň tolik. */
    const val DUPLICATE_CONTAINED = 0.60f

    /** Dva boxy detektoru se slučují do sjednocení, když průnik tvoří aspoň tolik menšího z nich. */
    const val MERGE_OVERLAP = 0.25f

    /** Boxy menší než tato strana (normalizovaně) jsou šum. */
    const val MIN_SIDE = 0.025f

    fun area(r: FloatRect): Float = if (r.isValid()) r.width * r.height else 0f

    fun intersection(a: FloatRect, b: FloatRect): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (w > 0f && h > 0f) w * h else 0f
    }

    fun iou(a: FloatRect, b: FloatRect): Float {
        val inter = intersection(a, b)
        if (inter <= 0f) return 0f
        val union = area(a) + area(b) - inter
        return if (union > 0f) inter / union else 0f
    }

    fun union(a: FloatRect, b: FloatRect): FloatRect =
        FloatRect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))

    /** Ohraničení všech landmarků jedné tváře (normalizovaně). */
    fun boundsOf(landmarks: List<NormPoint>): FloatRect? {
        if (landmarks.isEmpty()) return null
        return FloatRect(
            landmarks.minOf { it.x },
            landmarks.minOf { it.y },
            landmarks.maxOf { it.x },
            landmarks.maxOf { it.y },
        ).takeIf { it.isValid() }
    }

    /** Box detektoru je duplikát tváře landmarkeru (stejná hlava)? */
    fun isDuplicate(detector: FloatRect, landmarker: FloatRect): Boolean {
        val inter = intersection(detector, landmarker)
        if (inter <= 0f) return false
        if (iou(detector, landmarker) >= DUPLICATE_IOU) return true
        val own = area(detector)
        return own > 0f && inter / own >= DUPLICATE_CONTAINED
    }

    /**
     * Sloučí překrývající se boxy detektoru do sjednocení (v profilu detektor často vrací dva
     * částečné boxy jedné hlavy – obličej a ucho/vlasy). Klíčové body očí se u sloučených boxů zahodí.
     */
    fun mergeDetections(faces: List<DetectorFace>): List<DetectorFace> {
        val work = faces
            .filter { it.rect.isValid() && it.rect.width >= MIN_SIDE && it.rect.height >= MIN_SIDE }
            .toMutableList()
        var changed = true
        while (changed) {
            changed = false
            loop@ for (i in work.indices) {
                for (j in i + 1 until work.size) {
                    val a = work[i]
                    val b = work[j]
                    val smaller = min(area(a.rect), area(b.rect))
                    if (smaller > 0f && intersection(a.rect, b.rect) / smaller >= MERGE_OVERLAP) {
                        val merged = DetectorFace(union(a.rect, b.rect), max(a.score, b.score))
                        work.removeAt(j)
                        work[i] = merged
                        changed = true
                        break@loop
                    }
                }
            }
        }
        return work
    }

    /** Boxy detektoru, které NEpatří žádné tváři landmarkeru (po sloučení překrývajících se boxů). */
    fun extras(landmarkerBounds: List<FloatRect>, detections: List<DetectorFace>): List<DetectorFace> =
        mergeDetections(detections).filter { det ->
            landmarkerBounds.none { isDuplicate(det.rect, it) }
        }

    /**
     * Výsledná množina tváří pro [FaceTracker]: všechny tváře landmarkeru + pseudo-landmarky
     * doplňkových tváří z detektoru.
     */
    fun fuse(landmarkerFaces: List<List<NormPoint>>, detections: List<DetectorFace>): List<List<NormPoint>> {
        if (detections.isEmpty()) return landmarkerFaces
        val bounds = landmarkerFaces.mapNotNull { boundsOf(it) }
        val added = extras(bounds, detections).map { PseudoFace.fromDetector(it) }
        return landmarkerFaces + added
    }
}
