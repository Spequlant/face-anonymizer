package com.example.faceanonymizer

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Natočený obdélník: střed, rozměry (před otočením) a úhel po směru hodinových ručiček. */
data class MaskRect(val cx: Float, val cy: Float, val width: Float, val height: Float, val angleDeg: Float)

/** Geometrie masky přes obličej (čistě JVM). */
object MaskGeometry {
    /** Rezerva kolem oválu obličeje, aby maska kryla i okraje. */
    const val PAD = 1.12f

    /**
     * Orientovaný obal bodů oválu: osy podle sklonu hlavy ([angleDeg]), takže natočená maska
     * těsně sedí na natočenou hlavu.
     */
    fun orientedBounds(points: List<Pt>, angleDeg: Float): MaskRect? {
        if (points.size < 3) return null
        val rad = Math.toRadians(angleDeg.toDouble())
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        val vx = -uy
        val vy = ux
        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY
        for (p in points) {
            val u = p.x * ux + p.y * uy
            val v = p.x * vx + p.y * vy
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        val w = maxU - minU
        val h = maxV - minV
        if (w <= 0f || h <= 0f) return null
        val midU = (minU + maxU) / 2f
        val midV = (minV + maxV) / 2f
        return MaskRect(midU * ux + midV * vx, midU * uy + midV * vy, w, h, angleDeg)
    }

    /**
     * Rozměr masky s poměrem stran obrázku [imageAspect] (šířka/výška), který **plně pokrývá**
     * obdélník [boxWidth]×[boxHeight] (bez deformace obrázku).
     */
    fun cover(boxWidth: Float, boxHeight: Float, imageAspect: Float): Pair<Float, Float> {
        val aspect = if (imageAspect > 0f) imageAspect else 1f
        val w = max(boxWidth, boxHeight * aspect)
        return w to w / aspect
    }

    /** Výsledný natočený obdélník masky pro tvář; null, když nejde spočítat. */
    fun maskFor(points: List<Pt>, angleDeg: Float, imageAspect: Float, pad: Float = PAD): MaskRect? {
        val box = orientedBounds(points, angleDeg) ?: return null
        val (w, h) = cover(box.width * pad, box.height * pad, imageAspect)
        return MaskRect(box.cx, box.cy, w, h, angleDeg)
    }
}
