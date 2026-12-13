package com.example.faceanonymizer

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sledování celých postav (boxy z detektoru osob) mezi snímky – pro režim „Celá postava“ (od 1.7).
 *
 * - Přiřazení podle IoU (záložně vzdálenost středů), stabilní id.
 * - Vyhlazení boxu bez „chvění“: hrana, která se rozšiřuje, se posune hned (soukromí – nová část
 *   postavy se zakryje okamžitě), hrana, která se zužuje, se dotahuje pozvolna ([shrinkMs]).
 * - Podržení [holdMs] při výpadku detekce (detektor nemusí běžet na každém snímku) a potom
 *   plynulé mizení [fadeMs]. Nová postava se zakryje hned naplno.
 *
 * Souřadnice jsou normalizované 0–1. Čistě JVM, vláknově bezpečné.
 */
class PersonTracker(
    private val holdMs: Long = DEFAULT_HOLD_MS,
    private val fadeMs: Long = DEFAULT_FADE_MS,
    private val shrinkMs: Long = DEFAULT_SHRINK_MS,
) {
    data class Person(val id: Int, val box: FloatRect, val alpha: Float, val held: Boolean)

    private class Track(val id: Int, var box: FloatRect, var lastSeenMs: Long, var updatedMs: Long)

    private val tracks = ArrayList<Track>()
    private var nextId = 1

    @Synchronized
    fun reset() {
        tracks.clear()
    }

    /**
     * [boxes] = výsledek detektoru v tomto okamžiku, nebo null, když detektor na tomto snímku neběžel
     * (stopy se jen vrátí podle stáří; neběžící detektor se nepočítá jako „postava zmizela“ dřív).
     */
    @Synchronized
    fun update(nowMs: Long, boxes: List<FloatRect>?): List<Person> {
        if (tracks.any { nowMs < it.lastSeenMs }) tracks.clear()
        val out = ArrayList<Person>()
        val matched = BooleanArray(tracks.size)
        if (boxes != null) {
            val valid = boxes.filter { it.isValid() }
            class Candidate(val box: Int, val track: Int, val score: Float)
            val pairs = ArrayList<Candidate>()
            for (i in valid.indices) {
                for (j in tracks.indices) {
                    if (nowMs - tracks[j].lastSeenMs > holdMs + fadeMs) continue
                    val iou = iou(valid[i], tracks[j].box)
                    if (iou >= MIN_IOU) {
                        pairs += Candidate(i, j, 1f + iou)
                    } else {
                        val a = valid[i]
                        val b = tracks[j].box
                        val d = hypot(cx(a) - cx(b), cy(a) - cy(b))
                        val limit = MATCH_FACTOR * max(max(a.width, a.height), max(b.width, b.height))
                        if (limit > 0f && d <= limit) pairs += Candidate(i, j, 1f - d / limit)
                    }
                }
            }
            pairs.sortByDescending { it.score }
            val boxUsed = BooleanArray(valid.size)
            for (p in pairs) {
                if (boxUsed[p.box] || matched[p.track]) continue
                boxUsed[p.box] = true
                matched[p.track] = true
                val t = tracks[p.track]
                t.box = smooth(t.box, valid[p.box], nowMs - t.updatedMs)
                t.lastSeenMs = nowMs
                t.updatedMs = nowMs
            }
            for (i in valid.indices) {
                if (boxUsed[i]) continue
                tracks += Track(nextId++, valid[i], nowMs, nowMs)
            }
        }
        val iterator = tracks.iterator()
        while (iterator.hasNext()) {
            val t = iterator.next()
            val lost = nowMs - t.lastSeenMs
            val alpha = TrackFade.alpha(lost, holdMs, fadeMs)
            if (lost > holdMs && alpha <= 0f) {
                iterator.remove()
                continue
            }
            out += Person(t.id, t.box, alpha, held = lost > 0L)
        }
        return out
    }

    private fun smooth(old: FloatRect, raw: FloatRect, dtMs: Long): FloatRect {
        val k = if (shrinkMs <= 0L) 1f else (1f - exp(-max(0L, dtMs).toFloat() / shrinkMs))
        fun shrinkTo(o: Float, r: Float) = o + (r - o) * k
        return FloatRect(
            left = if (raw.left < old.left) raw.left else shrinkTo(old.left, raw.left),
            top = if (raw.top < old.top) raw.top else shrinkTo(old.top, raw.top),
            right = if (raw.right > old.right) raw.right else shrinkTo(old.right, raw.right),
            bottom = if (raw.bottom > old.bottom) raw.bottom else shrinkTo(old.bottom, raw.bottom),
        )
    }

    private fun cx(r: FloatRect) = (r.left + r.right) / 2f

    private fun cy(r: FloatRect) = (r.top + r.bottom) / 2f

    private fun iou(a: FloatRect, b: FloatRect): Float {
        val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val inter = ix * iy
        val union = a.width * a.height + b.width * b.height - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        const val DEFAULT_HOLD_MS = 500L
        const val DEFAULT_FADE_MS = 250L
        const val DEFAULT_SHRINK_MS = 300L
        const val MIN_IOU = 0.2f
        const val MATCH_FACTOR = 0.5f
    }
}

/** Pravidla pro oblasti celých postav (čistě JVM, testovaná). */
object PersonRegions {
    /** Okraj kolem boxu postavy (vlasy, ruce, nepřesnost detektoru). */
    const val PAD = 0.06f

    /** Box postavy v pixelech s okrajem, oříznutý na snímek; null, když je po oříznutí prázdný. */
    fun pixelBox(norm: FloatRect, width: Int, height: Int, pad: Float = PAD): FloatRect? {
        val w = width.toFloat()
        val h = height.toFloat()
        val px = FloatRect(norm.left * w, norm.top * h, norm.right * w, norm.bottom * h)
        val padded = px.padded(px.width * pad, px.height * pad).clip(w, h)
        return padded.takeIf { it.isValid() }
    }

    /**
     * Postavu nezakrývat, když v ní je střed VYŘAZENÉ tváře („Jen já“) a žádná jiná tvář.
     * Jakákoli nevyřazená tvář uvnitř → postava se zakryje (soukromí má přednost).
     * Všechno v normalizovaných souřadnicích.
     */
    fun shouldSkip(person: FloatRect, excludedFaces: List<FloatRect>, otherFaces: List<FloatRect>): Boolean {
        if (excludedFaces.none { contains(person, it) }) return false
        return otherFaces.none { contains(person, it) }
    }

    /** Režim kreslení postavy: tvary vázané na obličej (pruh, smajlík, maska, ovál) → pixelace. */
    fun renderMode(mode: AnonymizationMode): AnonymizationMode = TextRegionPlanner.textRenderMode(mode)

    private fun contains(box: FloatRect, face: FloatRect): Boolean {
        val x = (face.left + face.right) / 2f
        val y = (face.top + face.bottom) / 2f
        return x >= box.left && x <= box.right && y >= box.top && y <= box.bottom
    }
}
