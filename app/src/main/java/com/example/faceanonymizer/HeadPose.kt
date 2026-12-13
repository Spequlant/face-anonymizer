package com.example.faceanonymizer

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Odhad natočení hlavy (yaw) z geometrie 478 landmarků a rozšíření oblasti na odvrácené straně.
 *
 * Když se hlava otáčí do profilu, ovál obličeje se zužuje na viditelnou polovinu a ucho + vlasy na
 * odvrácené straně zůstanou mimo oblast. Poměr [yawRatio] porovnává polohu špičky nosu s polohou
 * okrajů obličeje podél linie očí: 0 = přímo, ±1 = profil. Oblast se pak rozšíří na straně, od které
 * se nos odvrací ([expansion]).
 */
object HeadPose {
    /** Špička nosu a okraje obličeje (nad ušima) v topologii 478 landmarků. */
    const val NOSE_TIP = 1
    const val CONTOUR_A = 234
    const val CONTOUR_B = 454

    /** Do tohoto |poměru| se nerozšiřuje (běžné natočení do ~25°). */
    const val DEAD_ZONE = 0.30f

    /** Maximální rozšíření odvrácené strany jako podíl šířky obličeje (při plném profilu). */
    const val MAX_FRACTION = 0.5f

    /** Tvar rozšíření: směr (+1 / −1 podél osy u, tj. linie očí) a podíl šířky. */
    data class Expansion(val farSign: Int, val fraction: Float, val angleDeg: Float)

    /**
     * Poměr posunu nosu k poloviční šířce obličeje podél linie očí, oříznutý na −1…1.
     * Kladný = nos posunut ve směru +u (na snímku doprava při vodorovné linii očí).
     */
    fun yawRatio(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int, angleDeg: Float = 0f): Float? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        val maxIndex = max(NOSE_TIP, max(CONTOUR_A, CONTOUR_B))
        if (landmarks.size <= maxIndex) return null
        val rad = Math.toRadians(angleDeg.toDouble())
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        fun u(i: Int) = landmarks[i].x * imageWidth * ux + landmarks[i].y * imageHeight * uy
        val a = u(CONTOUR_A)
        val b = u(CONTOUR_B)
        val half = abs(b - a) / 2f
        if (half < 1f) return null
        val mid = (a + b) / 2f
        return ((u(NOSE_TIP) - mid) / half).coerceIn(-1f, 1f)
    }

    /** Podíl rozšíření podle |poměru| (hladký přechod mezi [DEAD_ZONE] a profilem). */
    fun fractionFor(ratio: Float): Float {
        val t = ((abs(ratio) - DEAD_ZONE) / (1f - DEAD_ZONE)).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return MAX_FRACTION * smooth
    }

    /** Rozšíření oblasti na odvrácené straně, nebo null, když hlava není výrazně natočená. */
    fun expansion(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): Expansion? {
        val angle = LandmarkRegionCalculator.eyeLineAngle(landmarks, imageWidth, imageHeight) ?: 0f
        val ratio = yawRatio(landmarks, imageWidth, imageHeight, angle) ?: return null
        val fraction = fractionFor(ratio)
        if (fraction < 0.01f) return null
        return Expansion(farSign = if (ratio > 0f) -1 else 1, fraction = fraction, angleDeg = angle)
    }

    /** Posune body odvrácené poloviny od středu podél osy u tak, aby se ta strana prodloužila o [Expansion.fraction] šířky. */
    fun expandPoints(points: List<Pt>, e: Expansion): List<Pt> {
        if (points.isEmpty()) return points
        val rad = Math.toRadians(e.angleDeg.toDouble())
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        val us = points.map { it.x * ux + it.y * uy }
        val mid = (us.min() + us.max()) / 2f
        return points.mapIndexed { i, p ->
            val off = us[i] - mid
            if (e.farSign * off <= 0f) {
                p
            } else {
                val shift = off * 2f * e.fraction
                Pt(p.x + ux * shift, p.y + uy * shift)
            }
        }
    }

    /** Rozšíření osově zarovnaného boxu na odvrácené straně (vodorovně), oříznuté na snímek. */
    fun expandBox(box: FloatRect, e: Expansion, imageWidth: Int, imageHeight: Int): FloatRect {
        val extra = box.width * e.fraction
        val expanded = if (e.farSign < 0) {
            FloatRect(box.left - extra, box.top, box.right, box.bottom)
        } else {
            FloatRect(box.left, box.top, box.right + extra, box.bottom)
        }
        return FloatRect(
            max(0f, expanded.left),
            expanded.top,
            min(imageWidth.toFloat(), expanded.right),
            expanded.bottom,
        )
    }
}
