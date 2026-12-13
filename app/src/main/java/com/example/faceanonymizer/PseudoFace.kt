package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Tvář nalezená jen doplňkovým detektorem (typicky pohled z boku, kdy Face Landmarker selže).
 *
 * Aby šla stejně jako běžná tvář do [FaceTracker]u (vyhlazení, držení, předpověď, výjimka klepnutím),
 * kóduje se jako krátký seznam „pseudo-landmarků“: 4 rohy boxu (vlevo nahoře, vpravo nahoře, vpravo
 * dole, vlevo dole) a volitelně 2 ověřené klíčové body očí (vlevo, vpravo na snímku). 478bodový
 * landmarker má vždy víc bodů, takže rozlišení je jednoznačné ([isPseudo]).
 *
 * Tvary: obličej = rozšířený box / ovál; oči = box kolem klíčových bodů, a když chybějí, spolehlivě
 * zakryjeme horní část boxu hlavy (bezpečná výchozí varianta); pruh přes oči = pruh přes odhadnutou
 * linii očí.
 */
object PseudoFace {
    const val CORNER_COUNT = 4
    const val WITH_EYES_COUNT = 6

    /** Okraj kolem boxu detektoru (podíl šířky / výšky): detektor v profilu box často podhodnotí. */
    const val PAD_X = 0.22f
    const val PAD_TOP = 0.30f
    const val PAD_BOTTOM = 0.12f

    /** Box oka z klíčového bodu (podíl šířky a výšky boxu obličeje). */
    const val EYE_BOX_W = 0.40f
    const val EYE_BOX_H = 0.28f

    /** Bez klíčových bodů: zakrytý horní pás rozšířeného boxu (podíl výšky) – pokrývá i oko při náklonu. */
    const val EYE_BAND_FRACTION = 0.62f

    /** Odhad linie očí bez klíčových bodů (podíl výšky boxu od horního okraje) a tloušťka pruhu. */
    const val EYE_LINE_FRACTION = 0.40f
    const val BAR_THICKNESS_FRACTION = 0.34f
    const val BAR_LENGTH_FRACTION = 1.15f

    /** Zvětšení elipsy vepsané do boxu, aby pokryla i rohy obličeje. */
    const val ELLIPSE_SCALE = 1.15f

    /** Klíčové body očí se použijí, jen když dávají smysl (jinak ignorovat – v profilu lžou). */
    private const val EYE_MIN_SPACING = 0.20f
    private const val EYE_MAX_SPACING = 0.90f
    private const val EYE_MAX_TILT = 0.35f
    private const val EYE_ZONE_BOTTOM = 0.65f
    private const val EYE_ZONE_TOLERANCE = 0.10f
    private const val MAX_BAR_TILT_DEG = 35f

    fun isPseudo(landmarks: List<NormPoint>): Boolean =
        landmarks.size == CORNER_COUNT || landmarks.size == WITH_EYES_COUNT

    fun hasEyes(landmarks: List<NormPoint>): Boolean = landmarks.size == WITH_EYES_COUNT

    /** Dávají klíčové body očí z detektoru smysl vzhledem k boxu? */
    fun eyesUsable(face: DetectorFace): Boolean {
        val a = face.eyeA ?: return false
        val b = face.eyeB ?: return false
        val r = face.rect
        if (!r.isValid()) return false
        val dx = abs(b.x - a.x)
        val dy = abs(b.y - a.y)
        if (dx < EYE_MIN_SPACING * r.width || dx > EYE_MAX_SPACING * r.width) return false
        if (dy > EYE_MAX_TILT * dx) return false
        val tolX = EYE_ZONE_TOLERANCE * r.width
        val tolY = EYE_ZONE_TOLERANCE * r.height
        for (p in listOf(a, b)) {
            if (p.x < r.left - tolX || p.x > r.right + tolX) return false
            if (p.y < r.top - tolY || p.y > r.top + EYE_ZONE_BOTTOM * r.height) return false
        }
        return true
    }

    /** Pseudo-landmarky: rohy boxu (+ oči, pokud jsou použitelné). */
    fun fromDetector(face: DetectorFace): List<NormPoint> {
        val r = face.rect
        val corners = listOf(
            NormPoint(r.left, r.top),
            NormPoint(r.right, r.top),
            NormPoint(r.right, r.bottom),
            NormPoint(r.left, r.bottom),
        )
        if (!eyesUsable(face)) return corners
        val (left, right) = listOf(face.eyeA!!, face.eyeB!!).sortedBy { it.x }
        return corners + left + right
    }

    /** Pixelový box (bez okraje) z rohů, oříznutý na snímek. */
    fun rawBox(landmarks: List<NormPoint>, w: Int, h: Int): FloatRect? {
        if (!isPseudo(landmarks) || w <= 0 || h <= 0) return null
        val corners = landmarks.take(CORNER_COUNT)
        val r = FloatRect(
            corners.minOf { it.x } * w,
            corners.minOf { it.y } * h,
            corners.maxOf { it.x } * w,
            corners.maxOf { it.y } * h,
        ).clip(w.toFloat(), h.toFloat())
        return r.takeIf { it.isValid() }
    }

    /** Box s okrajem ([PAD_X] / [PAD_TOP] / [PAD_BOTTOM]), oříznutý na snímek. */
    fun paddedBox(landmarks: List<NormPoint>, w: Int, h: Int): FloatRect? {
        val raw = rawBox(landmarks, w, h) ?: return null
        val padded = FloatRect(
            raw.left - raw.width * PAD_X,
            raw.top - raw.height * PAD_TOP,
            raw.right + raw.width * PAD_X,
            raw.bottom + raw.height * PAD_BOTTOM,
        ).clip(w.toFloat(), h.toFloat())
        return padded.takeIf { it.isValid() }
    }

    /** Oči: boxy kolem klíčových bodů, jinak jediný pás přes horní část hlavy. */
    fun eyeBoxes(landmarks: List<NormPoint>, w: Int, h: Int): List<FloatRect> {
        val raw = rawBox(landmarks, w, h) ?: return emptyList()
        val padded = paddedBox(landmarks, w, h) ?: raw
        if (hasEyes(landmarks)) {
            val ew = raw.width * EYE_BOX_W
            val eh = raw.height * EYE_BOX_H
            return landmarks.subList(CORNER_COUNT, WITH_EYES_COUNT).mapNotNull { p ->
                val cx = p.x * w
                val cy = p.y * h
                FloatRect(cx - ew / 2f, cy - eh / 2f, cx + ew / 2f, cy + eh / 2f)
                    .clip(w.toFloat(), h.toFloat())
                    .takeIf { it.isValid() }
            }
        }
        val band = FloatRect(padded.left, padded.top, padded.right, padded.top + padded.height * EYE_BAND_FRACTION)
        return listOf(band.clip(w.toFloat(), h.toFloat())).filter { it.isValid() }
    }

    /** Pruh přes oči: podle klíčových bodů, jinak odhad linie očí v boxu. */
    fun eyeBar(landmarks: List<NormPoint>, w: Int, h: Int): RegionShape.Bar? {
        val raw = rawBox(landmarks, w, h) ?: return null
        if (hasEyes(landmarks)) {
            val a = landmarks[CORNER_COUNT]
            val b = landmarks[CORNER_COUNT + 1]
            val dx = (b.x - a.x) * w
            val dy = (b.y - a.y) * h
            val spacing = hypot(dx, dy)
            val angle = LandmarkRegionCalculator.normalizeAngle(
                Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat(),
            ).let { if (abs(it) > MAX_BAR_TILT_DEG) 0f else it }
            return RegionShape.Bar(
                cx = (a.x + b.x) / 2f * w,
                cy = (a.y + b.y) / 2f * h,
                length = max(spacing + raw.width * 0.5f, raw.width * 0.9f),
                thickness = raw.height * 0.30f,
                angleDeg = angle,
            )
        }
        return RegionShape.Bar(
            cx = (raw.left + raw.right) / 2f,
            cy = raw.top + raw.height * EYE_LINE_FRACTION,
            length = raw.width * BAR_LENGTH_FRACTION,
            thickness = raw.height * BAR_THICKNESS_FRACTION,
            angleDeg = 0f,
        )
    }

    private fun ellipsePoints(box: FloatRect, w: Int, h: Int): List<Pt> {
        val cx = (box.left + box.right) / 2f
        val cy = (box.top + box.bottom) / 2f
        val a = box.width / 2f * ELLIPSE_SCALE
        val b = box.height / 2f * ELLIPSE_SCALE
        val n = 28
        return List(n) { i ->
            val t = 2.0 * Math.PI * i / n
            Pt(
                (cx + a * cos(t).toFloat()).coerceIn(0f, w.toFloat()),
                (cy + b * sin(t).toFloat()).coerceIn(0f, h.toFloat()),
            )
        }
    }

    /** Tvary pro jednu pseudo-tvář podle režimu a cíle (stejné pořadí/logika jako u landmarkerových tváří). */
    fun shapesFor(
        landmarks: List<NormPoint>,
        w: Int,
        h: Int,
        mode: AnonymizationMode,
        target: AnonymizationTarget,
        maskAspect: Float = 1f,
    ): List<RegionShape> {
        if (mode == AnonymizationMode.NONE) return emptyList()
        val padded = paddedBox(landmarks, w, h) ?: return emptyList()
        return when (mode) {
            AnonymizationMode.EYE_BAR -> listOf(eyeBar(landmarks, w, h) ?: RegionShape.Box(padded))
            AnonymizationMode.EMOJI -> listOf(
                RegionShape.Disc(
                    cx = (padded.left + padded.right) / 2f,
                    cy = (padded.top + padded.bottom) / 2f,
                    radius = max(padded.width, padded.height) / 2f * LandmarkRegionCalculator.DISC_SCALE,
                    angleDeg = 0f,
                ),
            )
            AnonymizationMode.OVAL_BLUR -> listOf(RegionShape.Oval(ellipsePoints(padded, w, h)))
            AnonymizationMode.MASK_IMAGE -> {
                val rect = MaskGeometry.maskFor(ellipsePoints(padded, w, h), 0f, maskAspect)
                listOf(
                    if (rect != null) {
                        RegionShape.Bar(rect.cx, rect.cy, length = rect.width, thickness = rect.height, angleDeg = rect.angleDeg)
                    } else {
                        RegionShape.Box(padded)
                    },
                )
            }
            else -> {
                val resolved = mode.resolveTarget(target)
                val result = ArrayList<RegionShape>(3)
                if (resolved == AnonymizationTarget.FACE || resolved == AnonymizationTarget.BOTH) {
                    result += RegionShape.Box(padded)
                }
                if (resolved == AnonymizationTarget.EYES || resolved == AnonymizationTarget.BOTH) {
                    // Stejně jako u landmarkeru: jeden pruh, ne dva boxy kolem očí.
                    val bar = eyeBar(landmarks, w, h)
                    if (bar != null) result += bar
                    else eyeBoxes(landmarks, w, h).forEach { result += RegionShape.Box(it) }
                }
                result
            }
        }
    }
}
