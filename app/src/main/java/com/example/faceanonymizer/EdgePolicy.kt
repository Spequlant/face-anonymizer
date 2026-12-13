package com.example.faceanonymizer

import kotlin.math.max

/**
 * Tváře na okraji snímku (od 1.9; čistě JVM).
 *
 * Tvář, která do záběru teprve vchází, je useknutá: detektor ji vidí později, s nižším skóre a s jiným
 * poměrem stran (užší). Proto:
 * 1. **Brána detektoru** ([SecondaryFaceGate]) u boxů dotýkajících se okraje povolí širší poměr stran
 *    ([EDGE_MIN_ASPECT]…[EDGE_MAX_ASPECT]) a nečeká na potvrzení v dalším běhu, pokud je skóre aspoň
 *    [EDGE_FAST_SCORE] (místo 0,80). Minimální skóre podle citlivosti a strop velikosti zůstávají –
 *    obří falešné boxy z 1.7.0 tím neprojdou.
 * 2. **Prodloužení oblasti k okraji:** tvář blízko okraje dostane navíc obdélník od své oblasti až k okraji
 *    ([extendToBorder]) – useknutá část tváře u okraje nezůstane odkrytá.
 */
object EdgePolicy {
    /** Box (normalizovaný) se „dotýká okraje“, když je od něj blíž než tolik (podíl rozměru snímku). */
    const val EDGE_MARGIN = 0.02f

    /** Oblast se prodlouží k okraji, když je od něj blíž než tolik. */
    const val EXTEND_MARGIN = 0.06f

    const val EDGE_FAST_SCORE = 0.60f
    const val EDGE_MIN_ASPECT = 0.25f
    const val EDGE_MAX_ASPECT = 2.6f

    fun touchesEdge(r: FloatRect, margin: Float = EDGE_MARGIN): Boolean =
        r.left <= margin || r.top <= margin || r.right >= 1f - margin || r.bottom >= 1f - margin

    /**
     * Obdélník (pixely) prodloužený k okrajům snímku, ke kterým má blíž než [EXTEND_MARGIN] rozměru snímku,
     * nebo null, když žádnému okraji blízko není.
     */
    fun extendToBorder(px: FloatRect, frameW: Float, frameH: Float, margin: Float = EXTEND_MARGIN): FloatRect? {
        if (!px.isValid() || frameW <= 0f || frameH <= 0f) return null
        val mx = margin * frameW
        val my = margin * frameH
        var l = px.left
        var t = px.top
        var r = px.right
        var b = px.bottom
        var changed = false
        if (l <= mx) { l = 0f; changed = true }
        if (t <= my) { t = 0f; changed = true }
        if (r >= frameW - mx) { r = frameW; changed = true }
        if (b >= frameH - my) { b = frameH; changed = true }
        if (!changed) return null
        return FloatRect(max(0f, l), max(0f, t), r.coerceAtMost(frameW), b.coerceAtMost(frameH))
    }
}
