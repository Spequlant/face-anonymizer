package com.example.faceanonymizer

import kotlin.math.cos
import kotlin.math.sin

/** Syntetické tváře pro testy fúze, profilu a trackeru. */
object TestFaces {
    /**
     * 478bodová „tvář“ na čtvercovém snímku: ovál (elipsa o půlosách [halfW], [halfH]) kolem ([cx], [cy]),
     * okraje obličeje 234 / 454 na levém / pravém konci, nos posunutý o [noseOffset] poloviční šířky
     * (0 = přímo, ±1 = profil) a vnější koutky očí.
     */
    fun mesh(
        cx: Float,
        cy: Float,
        halfW: Float = 0.1f,
        halfH: Float = 0.13f,
        noseOffset: Float = 0f,
    ): List<NormPoint> {
        val pts = MutableList(478) { NormPoint(cx, cy) }
        val oval = LandmarkIndices.FACE_OVAL
        for ((k, index) in oval.withIndex()) {
            val t = 2.0 * Math.PI * k / oval.size
            pts[index] = NormPoint(cx + halfW * cos(t).toFloat(), cy + halfH * sin(t).toFloat())
        }
        pts[HeadPose.CONTOUR_A] = NormPoint(cx - halfW, cy)
        pts[HeadPose.CONTOUR_B] = NormPoint(cx + halfW, cy)
        pts[HeadPose.NOSE_TIP] = NormPoint(cx + noseOffset * halfW, cy + 0.02f)
        pts[LandmarkIndices.RIGHT_EYE_OUTER] = NormPoint(cx - 0.4f * halfW, cy - 0.3f * halfH)
        pts[LandmarkIndices.LEFT_EYE_OUTER] = NormPoint(cx + 0.4f * halfW, cy - 0.3f * halfH)
        return pts
    }

    fun detector(
        cx: Float,
        cy: Float,
        half: Float = 0.08f,
        score: Float = 0.8f,
        eyes: Boolean = false,
    ): DetectorFace {
        val rect = FloatRect(cx - half, cy - half, cx + half, cy + half)
        return if (eyes) {
            DetectorFace(
                rect,
                score,
                NormPoint(cx - 0.3f * half, cy - 0.25f * half),
                NormPoint(cx + 0.3f * half, cy - 0.25f * half),
            )
        } else {
            DetectorFace(rect, score)
        }
    }
}
