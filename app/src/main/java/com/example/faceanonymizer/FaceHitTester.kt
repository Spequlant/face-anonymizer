package com.example.faceanonymizer

/**
 * Určení tváře pod prstem. Souřadnice dotyku jsou v pixelech [OverlayView]; tváře ve
 * pixelech vzpřímeného snímku. U přední kamery je snímek zrcadlený už při přípravě
 * (stejně jako PreviewView), takže stačí obrácené mapování FILL_CENTER.
 */
object FaceHitTester {
    /**
     * @param slopViewPx tolerance kolem tváře v pixelech view (ruka netrefí přesně)
     * @return id tváře, nebo null
     */
    fun hit(
        tapX: Float,
        tapY: Float,
        faces: List<FaceBox>,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        slopViewPx: Float = 0f,
    ): Int? {
        if (faces.isEmpty() || imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        val (ix, iy) = FillCenterMapper.inversePoint(tapX, tapY, imageWidth, imageHeight, viewWidth, viewHeight)
        val scale = FillCenterMapper.scale(imageWidth, imageHeight, viewWidth, viewHeight)
        val slop = if (scale > 0f) slopViewPx / scale else 0f

        // 1) Přesný zásah (nejmenší tvář, když se překrývají), 2) zásah s tolerancí (nejbližší střed).
        val exact = faces.filter { contains(it.rect, ix, iy, 0f) }
        if (exact.isNotEmpty()) return exact.minByOrNull { it.rect.width * it.rect.height }?.id
        val near = faces.filter { contains(it.rect, ix, iy, slop) }
        return near.minByOrNull { distanceToCenter(it.rect, ix, iy) }?.id
    }

    private fun contains(r: FloatRect, x: Float, y: Float, slop: Float): Boolean =
        x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop

    private fun distanceToCenter(r: FloatRect, x: Float, y: Float): Float {
        val dx = x - (r.left + r.right) / 2f
        val dy = y - (r.top + r.bottom) / 2f
        return dx * dx + dy * dy
    }
}
