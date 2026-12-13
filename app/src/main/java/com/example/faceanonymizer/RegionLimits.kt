package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min

/**
 * Strop velikosti anonymizované oblasti tváře (od 1.7.1; čistě JVM).
 *
 * Oblast tváře vzniká z naměřeného boxu tváře několika zvětšeními (okraj, natočení hlavy, čtvercová maska,
 * zvětšení podle rychlosti). Žádné z nich nesmí oblast zvětšit nad [MAX_SCALE]× naměřený box tváře
 * a oblast nesmí přesáhnout [MAX_FRAME_FACTOR]× rozměr snímku. Strop je jen pojistka proti utečení:
 * běžné oblasti (maska ≈ 1,6–2,1× box) se nemění, takže skutečná tvář zůstane zakrytá celá.
 */
object RegionLimits {
    /** Největší poměr strany oblasti k straně naměřeného boxu tváře. */
    const val MAX_SCALE = 2.4f

    /** Největší rozměr oblasti jako násobek rozměru snímku. */
    const val MAX_FRAME_FACTOR = 1.15f

    /**
     * Činitel (≤ 1), kterým se musí oblast [shape] zmenšit kolem středu, aby splnila strop.
     * [face] je naměřený box tváře v pixelech.
     */
    fun factor(shape: FloatRect, face: FloatRect, frameW: Float, frameH: Float): Float {
        if (!shape.isValid() || !face.isValid()) return 1f
        var f = 1f
        val maxW = max(face.width, face.height) * MAX_SCALE
        // Strop podle velikosti tváře (delší strana boxu tváře, aby šla úzká tvář v profilu zakrýt celá).
        if (shape.width > maxW) f = min(f, maxW / shape.width)
        if (shape.height > maxW) f = min(f, maxW / shape.height)
        if (frameW > 0f && shape.width > frameW * MAX_FRAME_FACTOR) f = min(f, frameW * MAX_FRAME_FACTOR / shape.width)
        if (frameH > 0f && shape.height > frameH * MAX_FRAME_FACTOR) f = min(f, frameH * MAX_FRAME_FACTOR / shape.height)
        return f
    }

    /** Oblast zmenšená na strop (beze změny, když ho nepřekračuje). */
    fun clamp(shape: RegionShape, face: FloatRect, frameW: Float, frameH: Float): RegionShape {
        val f = factor(shape.bounds, face, frameW, frameH)
        return if (f < 1f) shape.scaled(f) else shape
    }
}
