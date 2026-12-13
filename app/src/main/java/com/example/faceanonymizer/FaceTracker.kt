package com.example.faceanonymizer

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sledování tváří mezi snímky: stabilní přiřazení (IoU, záložně vzdálenost středů),
 * vyhlazení landmarků filtrem One Euro, odhad rychlosti a podržení tváře při výpadku detekce.
 *
 * - [smoothing] = false: landmarky se předávají beze změny (zůstává přiřazení a podržení).
 * - Podržení: tvář, která se přestane detekovat, se vrací ještě [holdMs] ms od posledního spatření
 *   (ochrana proti probliknutí neanonymizovaného obličeje).
 * - Mizení (od 1.7, [fadeMs] > 0): po podržení se efekt ještě [fadeMs] ms plynule ztrácí ([TrackedFace.alpha]).
 *   Nová tvář se naopak anonymizuje hned naplno.
 * - Znovurozpoznání (od 1.7, [reidMs] > 0): ztracená stopa se pamatuje ještě [reidMs] ms (nekreslí se).
 *   Nová detekce, kterou nešlo přiřadit podle polohy, se k ní může vrátit – podle přibližné polohy
 *   (tolerance roste s dobou ztráty), poměru velikostí a podpisu vzhledu ([AppearanceSignature]).
 *   Stopa si tak ponechá id (a s ním i vyřazení klepnutím). U stop označených jako „přísné“
 *   (vyřazené – chybné navázání by odkrylo jinou osobu) je nutný podpis a vyšší shoda.
 *
 * Třída je čistě JVM a synchronizovaná (volá se z vlákna výsledků MediaPipe / z vlákna zpracování).
 */
class FaceTracker(
    @Volatile var smoothing: Boolean = true,
    private val holdMs: Long = DEFAULT_HOLD_MS,
    private val minCutoff: Float = 1.5f,
    private val beta: Float = 30f,
    private val dCutoff: Float = 1f,
    private val fadeMs: Long = 0L,
    private val reidMs: Long = 0L,
) {
    class TrackedFace(
        val id: Int,
        val landmarks: List<NormPoint>,
        /** Rychlost středu tváře (normalizované jednotky za sekundu); 0 při vypnutém vyhlazování. */
        val vx: Float,
        val vy: Float,
        val held: Boolean,
        /** Neprůhlednost efektu 0–1 (1 = plná anonymizace; méně jen při mizení po ztrátě). */
        val alpha: Float = 1f,
        /** Podpis vzhledu stopy (od 2.1; pro následování vyřazené tváře), nebo null. */
        val signature: FloatArray? = null,
    ) {
        val speed: Float get() = hypot(vx, vy)

        /** Obdélník kolem všech landmarků (normalizovaný 0–1). */
        val bounds: FloatRect by lazy(LazyThreadSafetyMode.NONE) {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (p in landmarks) {
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
            }
            FloatRect(minX, minY, maxX, maxY)
        }
    }

    data class Result(
        /** Nejdřív aktuálně detekované tváře, potom podržené. */
        val faces: List<TrackedFace>,
        val detectedCount: Int,
        val heldCount: Int,
    )

    private class Box(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
        val centerX: Float get() = (minX + maxX) / 2f
        val centerY: Float get() = (minY + maxY) / 2f
        val size: Float get() = max(maxX - minX, maxY - minY)
        val area: Float get() = max(0f, maxX - minX) * max(0f, maxY - minY)
    }

    private class Track(val id: Int, var raw: List<NormPoint>, var box: Box, var lastSeenMs: Long) {
        var out: List<NormPoint> = raw
        var filters: Array<OneEuroFilter>? = null
        var hasCenter = false
        var smCx = 0f
        var smCy = 0f
        var smTimeMs = 0L
        var vx = 0f
        var vy = 0f
        var signature: FloatArray? = null
    }

    private val tracks = ArrayList<Track>()
    private var nextId = 1

    @Synchronized
    fun reset() {
        tracks.clear()
    }

    /** Počet stop v paměti (včetně ztracených čekajících na znovurozpoznání) – pro testy. */
    @get:Synchronized
    val trackCount: Int get() = tracks.size

    /**
     * @param signatures podpis vzhledu ke každé tváři v [detected] (stejné pořadí), nebo null.
     * @param strict stopy, u kterých se znovurozpoznání smí jen s podpisem a vysokou shodou.
     */
    @Synchronized
    fun update(
        nowMs: Long,
        detected: List<List<NormPoint>>,
        signatures: List<FloatArray?>? = null,
        strict: (Int) -> Boolean = { false },
    ): Result {
        // Čas šel zpět (restart kamery / nové video) → staré stopy neplatí.
        if (tracks.any { nowMs < it.lastSeenMs }) tracks.clear()

        val keptIdx = detected.indices.filter { detected[it].isNotEmpty() }
        val faces = keptIdx.map { detected[it] }
        val sigs = keptIdx.map { signatures?.getOrNull(it) }
        val boxes = faces.map { boundsOf(it) }
        val visibleWindow = holdMs + max(0L, fadeMs)

        // Kandidátní dvojice: IoU má přednost před vzdáleností středů.
        class Candidate(val face: Int, val track: Int, val score: Float)
        val pairs = ArrayList<Candidate>()
        for (i in faces.indices) {
            for (j in tracks.indices) {
                // Stopy ztracené déle než podržení + mizení se přiřazují jen znovurozpoznáním (níže).
                if (nowMs - tracks[j].lastSeenMs > visibleWindow) continue
                // Od 1.7.1: stopa se nepřetahuje na box o řád jiné velikosti (falešný obří box nesmí „pohltit“
                // skutečnou malou tvář a naopak) – takový box dostane novou stopu.
                if (scaleRatio(boxes[i], tracks[j].box) > MAX_MATCH_SCALE) continue
                val iou = iou(boxes[i], tracks[j].box)
                if (iou >= MIN_IOU) {
                    pairs += Candidate(i, j, 1f + iou)
                } else {
                    val distance = hypot(
                        boxes[i].centerX - tracks[j].box.centerX,
                        boxes[i].centerY - tracks[j].box.centerY,
                    )
                    val limit = MATCH_FACTOR * max(boxes[i].size, tracks[j].box.size)
                    if (limit > 0f && distance <= limit) pairs += Candidate(i, j, 1f - distance / limit)
                }
            }
        }
        pairs.sortByDescending { it.score }

        val faceToTrack = IntArray(faces.size) { -1 }
        val trackMatched = BooleanArray(tracks.size)
        for (p in pairs) {
            if (faceToTrack[p.face] >= 0 || trackMatched[p.track]) continue
            faceToTrack[p.face] = p.track
            trackMatched[p.track] = true
        }

        // Znovurozpoznání: nepřiřazené tváře × nepřiřazené stopy (i dávno ztracené do reidMs).
        val reidentified = BooleanArray(faces.size)
        if (reidMs > 0L) {
            val reid = ArrayList<Candidate>()
            for (i in faces.indices) {
                if (faceToTrack[i] >= 0) continue
                for (j in tracks.indices) {
                    if (trackMatched[j]) continue
                    val score = reidScore(tracks[j], boxes[i], sigs[i], nowMs, strict(tracks[j].id))
                    if (score > 0f) reid += Candidate(i, j, score)
                }
            }
            reid.sortByDescending { it.score }
            for (p in reid) {
                if (faceToTrack[p.face] >= 0 || trackMatched[p.track]) continue
                faceToTrack[p.face] = p.track
                trackMatched[p.track] = true
                reidentified[p.face] = true
            }
        }

        val resultFaces = ArrayList<TrackedFace>()
        val fresh = ArrayList<Track>()
        for (i in faces.indices) {
            val index = faceToTrack[i]
            val track = if (index >= 0) {
                tracks[index]
            } else {
                Track(nextId++, faces[i], boxes[i], nowMs).also { fresh += it }
            }
            if (reidentified[i]) {
                // Po delší ztrátě nesmí filtr táhnout oblast ze staré polohy (odkryl by obličej).
                track.filters = null
                track.hasCenter = false
            }
            track.signature = AppearanceSignature.blend(track.signature, sigs[i])
            updateTrack(track, faces[i], boxes[i], nowMs)
            resultFaces += TrackedFace(track.id, track.out, outVx(track), outVy(track), held = false, signature = track.signature)
        }

        var held = 0
        val iterator = tracks.iterator()
        var index = 0
        while (iterator.hasNext()) {
            val track = iterator.next()
            if (!trackMatched[index]) {
                val lost = nowMs - track.lastSeenMs
                val alpha = TrackFade.alpha(lost, holdMs, fadeMs)
                if (lost <= holdMs || alpha > 0f) {
                    resultFaces += TrackedFace(track.id, track.out, outVx(track), outVy(track), held = true, alpha = alpha, signature = track.signature)
                    held++
                } else if (lost > max(visibleWindow, reidMs)) {
                    iterator.remove()
                }
                // Jinak: stopa se nekreslí, jen čeká na znovurozpoznání.
            }
            index++
        }
        tracks.addAll(fresh)

        return Result(resultFaces, detectedCount = faces.size, heldCount = held)
    }

    /**
     * Skóre znovurozpoznání (0 = nelze). Poloha: střed blíž než (MATCH_FACTOR + REID_SPREAD × s ztráty)
     * × velikost; velikost v poměru do [REID_MAX_SCALE]; podpis vzhledu nad prahem.
     */
    private fun reidScore(track: Track, box: Box, signature: FloatArray?, nowMs: Long, strict: Boolean): Float {
        val lostMs = nowMs - track.lastSeenMs
        if (lostMs < 0L || lostMs > max(reidMs, holdMs + fadeMs)) return 0f
        val size = max(box.size, track.box.size)
        if (size <= 0f) return 0f
        if (scaleRatio(box, track.box) > REID_MAX_SCALE) return 0f
        val distance = hypot(box.centerX - track.box.centerX, box.centerY - track.box.centerY)
        val limit = (MATCH_FACTOR + REID_SPREAD_PER_S * lostMs / 1000f) * size
        if (distance > limit) return 0f
        val similarity = AppearanceSignature.similarity(track.signature, signature)
        val hasSignatures = track.signature != null && signature != null
        return when {
            hasSignatures -> {
                val threshold = if (strict) REID_STRICT_SIMILARITY else REID_SIMILARITY
                if (similarity >= threshold) similarity + (1f - distance / limit) * 0.1f else 0f
            }
            // Bez podpisu jen nevyřazené stopy a jen blízko (bez rozšířené tolerance).
            strict -> 0f
            distance <= MATCH_FACTOR * size * REID_NO_SIGNATURE_FACTOR -> 0.5f * (1f - distance / limit)
            else -> 0f
        }
    }

    private fun scaleRatio(a: Box, b: Box): Float =
        max(a.size, b.size) / max(1e-6f, min(a.size, b.size))

    private fun outVx(track: Track): Float = if (speedOf(track) < MotionPrediction.VELOCITY_DEADZONE) 0f else track.vx

    private fun outVy(track: Track): Float = if (speedOf(track) < MotionPrediction.VELOCITY_DEADZONE) 0f else track.vy

    private fun speedOf(track: Track): Float = hypot(track.vx, track.vy)

    private fun updateTrack(track: Track, face: List<NormPoint>, box: Box, nowMs: Long) {
        track.raw = face
        track.box = box
        track.lastSeenMs = nowMs

        if (!smoothing) {
            track.out = face
            track.filters = null
            track.hasCenter = false
            track.vx = 0f
            track.vy = 0f
            return
        }

        var filters = track.filters
        if (filters == null || filters.size != face.size * 2) {
            filters = Array(face.size * 2) { OneEuroFilter(minCutoff, beta, dCutoff) }
            track.filters = filters
            track.hasCenter = false
        }
        val smoothed = ArrayList<NormPoint>(face.size)
        for (k in face.indices) {
            smoothed += NormPoint(
                filters[2 * k].filter(face[k].x, nowMs),
                filters[2 * k + 1].filter(face[k].y, nowMs),
            )
        }
        track.out = smoothed

        val sBox = boundsOf(smoothed)
        val cx = sBox.centerX
        val cy = sBox.centerY
        if (track.hasCenter) {
            val dt = (nowMs - track.smTimeMs) / 1000f
            if (dt > 0f) {
                val rawVx = (cx - track.smCx) / dt
                val rawVy = (cy - track.smCy) / dt
                track.vx += VELOCITY_ALPHA * (rawVx - track.vx)
                track.vy += VELOCITY_ALPHA * (rawVy - track.vy)
            }
        } else {
            track.vx = 0f
            track.vy = 0f
        }
        track.smCx = cx
        track.smCy = cy
        track.smTimeMs = nowMs
        track.hasCenter = true
    }

    private fun boundsOf(face: List<NormPoint>): Box {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in face) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        return Box(minX, minY, maxX, maxY)
    }

    private fun iou(a: Box, b: Box): Float {
        val ix = max(0f, min(a.maxX, b.maxX) - max(a.minX, b.minX))
        val iy = max(0f, min(a.maxY, b.maxY) - max(a.minY, b.minY))
        val inter = ix * iy
        val union = a.area + b.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        /** Jak dlouho se po ztrátě tváře drží poslední známá poloha. */
        const val DEFAULT_HOLD_MS = 300L

        /** Střed nové tváře musí být blíž než tento násobek větší z velikostí tváří. */
        const val MATCH_FACTOR = 0.75f

        /** Od tohoto překryvu (IoU) se stopa přiřadí podle překryvu, ne podle vzdálenosti. */
        const val MIN_IOU = 0.10f

        /** Vyhlazení odhadu rychlosti středu tváře. */
        const val VELOCITY_ALPHA = 0.5f

        /** Mizení efektu po podržení (od 1.7). */
        const val DEFAULT_FADE_MS = 250L

        /** Jak dlouho se ztracená stopa pamatuje pro znovurozpoznání (od 1.7). */
        const val DEFAULT_REID_MS = 2_000L

        /** O kolik (násobek velikosti tváře za sekundu ztráty) se smí střed při znovurozpoznání posunout. */
        const val REID_SPREAD_PER_S = 1.0f

        /** Největší poměr velikostí tváře a stopy při běžném přiřazení mezi snímky (od 1.7.1). */
        const val MAX_MATCH_SCALE = 2.5f

        /** Největší poměr velikostí tváře před a po ztrátě. */
        const val REID_MAX_SCALE = 1.8f

        /** Minimální shoda podpisu vzhledu (Bhattacharyya) pro znovurozpoznání. */
        const val REID_SIMILARITY = 0.80f

        /** Shoda pro „přísné“ stopy (vyřazené z anonymizace). */
        const val REID_STRICT_SIMILARITY = 0.90f

        /** Bez podpisu jen do tohoto násobku běžné tolerance polohy. */
        const val REID_NO_SIGNATURE_FACTOR = 1.0f

        /** Nastavení pro živý náhled a offline zpracování (podržení + mizení + znovurozpoznání). */
        fun live(smoothing: Boolean = true): FaceTracker =
            FaceTracker(smoothing = smoothing, fadeMs = DEFAULT_FADE_MS, reidMs = DEFAULT_REID_MS)
    }
}
