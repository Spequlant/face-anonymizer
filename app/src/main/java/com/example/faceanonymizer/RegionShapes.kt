package com.example.faceanonymizer

import kotlin.math.cos
import kotlin.math.sin

/** Tvar anonymizované oblasti ve pixelových souřadnicích vzpřímeného snímku (bez android.graphics). */
sealed class RegionShape {
    /** Osově zarovnaný obal tvaru. */
    abstract val bounds: FloatRect

    /** Tvar posunutý o ([dx], [dy]) pixelů. */
    abstract fun translated(dx: Float, dy: Float): RegionShape

    /** Tvar zvětšený [factor]× kolem vlastního středu (rychlostní rozšíření oblasti). */
    abstract fun scaled(factor: Float): RegionShape

    data class Box(override val bounds: FloatRect) : RegionShape() {
        override fun translated(dx: Float, dy: Float): RegionShape =
            Box(FloatRect(bounds.left + dx, bounds.top + dy, bounds.right + dx, bounds.bottom + dy))

        override fun scaled(factor: Float): RegionShape {
            val cx = (bounds.left + bounds.right) / 2f
            val cy = (bounds.top + bounds.bottom) / 2f
            val hw = bounds.width / 2f * factor
            val hh = bounds.height / 2f * factor
            return Box(FloatRect(cx - hw, cy - hh, cx + hw, cy + hh))
        }
    }

    /** Natočený obdélník (pruh přes oči). Úhel ve stupních, po směru hodinových ručiček (osa y dolů). */
    data class Bar(
        val cx: Float,
        val cy: Float,
        val length: Float,
        val thickness: Float,
        val angleDeg: Float,
    ) : RegionShape() {
        fun corners(): List<Pt> {
            val rad = Math.toRadians(angleDeg.toDouble())
            val c = cos(rad).toFloat()
            val s = sin(rad).toFloat()
            val hl = length / 2f
            val ht = thickness / 2f
            return listOf(Pt(-hl, -ht), Pt(hl, -ht), Pt(hl, ht), Pt(-hl, ht)).map {
                Pt(cx + it.x * c - it.y * s, cy + it.x * s + it.y * c)
            }
        }

        override fun translated(dx: Float, dy: Float): RegionShape = copy(cx = cx + dx, cy = cy + dy)

        override fun scaled(factor: Float): RegionShape =
            copy(length = length * factor, thickness = thickness * factor)

        override val bounds: FloatRect
            get() {
                val cs = corners()
                return FloatRect(
                    cs.minOf { it.x },
                    cs.minOf { it.y },
                    cs.maxOf { it.x },
                    cs.maxOf { it.y },
                )
            }
    }

    /** Polygon (ovál obličeje). */
    data class Oval(val points: List<Pt>) : RegionShape() {
        override fun translated(dx: Float, dy: Float): RegionShape =
            Oval(points.map { Pt(it.x + dx, it.y + dy) })

        override fun scaled(factor: Float): RegionShape {
            val b = bounds
            val cx = (b.left + b.right) / 2f
            val cy = (b.top + b.bottom) / 2f
            return Oval(points.map { Pt(cx + (it.x - cx) * factor, cy + (it.y - cy) * factor) })
        }

        override val bounds: FloatRect
            get() = FloatRect(
                points.minOf { it.x },
                points.minOf { it.y },
                points.maxOf { it.x },
                points.maxOf { it.y },
            )
    }

    /** Kruh natočený o úhel hlavy (smajlík). */
    data class Disc(val cx: Float, val cy: Float, val radius: Float, val angleDeg: Float) : RegionShape() {
        override fun translated(dx: Float, dy: Float): RegionShape = copy(cx = cx + dx, cy = cy + dy)

        override fun scaled(factor: Float): RegionShape = copy(radius = radius * factor)

        override val bounds: FloatRect
            get() = FloatRect(cx - radius, cy - radius, cx + radius, cy + radius)
    }
}
