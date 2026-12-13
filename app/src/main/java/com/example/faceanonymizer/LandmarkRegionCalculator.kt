package com.example.faceanonymizer

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * Indexové sady 478bodového Face Landmarkeru (MediaPipe).
 *
 * Odpovídají oficiálním konstantám FaceLandmarker.FACE_LANDMARKS_FACE_OVAL,
 * FACE_LANDMARKS_LEFT_EYE / LEFT_EYE_BROW, FACE_LANDMARKS_RIGHT_EYE / RIGHT_EYE_BROW
 * (viz mediapipe/tasks/.../face_landmarks_connections).
 *
 * Poznámka: „left/right“ je z pohledu subjektu, ne diváka. Po zrcadlení přední
 * kamery se typicky prohodí na obrazovce, boxy ale zůstanou správně.
 */
object LandmarkIndices {
    val FACE_OVAL: IntArray = intArrayOf(
        10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365,
        379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93,
        234, 127, 162, 21, 54, 103, 67, 109,
    )

    val LEFT_EYE: IntArray = intArrayOf(
        263, 249, 390, 373, 374, 380, 381, 382, 362, 466, 388, 387, 386, 385, 384, 398,
    )

    val LEFT_EYEBROW: IntArray = intArrayOf(
        276, 283, 282, 295, 285, 300, 293, 334, 296, 336,
    )

    val RIGHT_EYE: IntArray = intArrayOf(
        33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246,
    )

    val RIGHT_EYEBROW: IntArray = intArrayOf(
        46, 53, 52, 65, 55, 70, 63, 105, 66, 107,
    )

    val LEFT_EYE_WITH_BROW: IntArray = LEFT_EYE + LEFT_EYEBROW
    val RIGHT_EYE_WITH_BROW: IntArray = RIGHT_EYE + RIGHT_EYEBROW

    /** Vnější koutek pravého oka subjektu (v landmarkách očí je to index 33). */
    const val RIGHT_EYE_OUTER = 33

    /** Vnější koutek levého oka subjektu (index 263). */
    const val LEFT_EYE_OUTER = 263
}

/** Výpočet ohraničujících boxů obličeje a očí z normalizovaných landmarků. */
object LandmarkRegionCalculator {
    /** Vnější okraj okolo oválu tváře (podíl šířky/výšky boxu). */
    const val FACE_PAD_X = 0.08f
    const val FACE_PAD_Y = 0.10f

    /** Dodatečný okraj okolo oka + obočí, aby zmizely i víčka. */
    const val EYE_PAD_X = 0.18f
    const val EYE_PAD_Y = 0.28f

    fun boxFor(
        landmarks: List<NormPoint>,
        indices: IntArray,
        imageWidth: Int,
        imageHeight: Int,
        padXRatio: Float,
        padYRatio: Float,
    ): FloatRect? {
        if (landmarks.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var found = 0
        for (index in indices) {
            if (index !in landmarks.indices) continue
            val p = landmarks[index]
            val x = p.x * imageWidth
            val y = p.y * imageHeight
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            found++
        }
        if (found == 0 || maxX <= minX || maxY <= minY) return null
        val raw = FloatRect(minX, minY, maxX, maxY)
        val padded = raw.padded(raw.width * padXRatio, raw.height * padYRatio)
        val clipped = padded.clip(imageWidth.toFloat(), imageHeight.toFloat())
        return clipped.takeIf { it.isValid() }
    }

    fun faceBox(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): FloatRect? =
        boxFor(landmarks, LandmarkIndices.FACE_OVAL, imageWidth, imageHeight, FACE_PAD_X, FACE_PAD_Y)

    fun leftEyeBox(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): FloatRect? =
        boxFor(
            landmarks,
            LandmarkIndices.LEFT_EYE_WITH_BROW,
            imageWidth,
            imageHeight,
            EYE_PAD_X,
            EYE_PAD_Y,
        )

    fun rightEyeBox(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): FloatRect? =
        boxFor(
            landmarks,
            LandmarkIndices.RIGHT_EYE_WITH_BROW,
            imageWidth,
            imageHeight,
            EYE_PAD_X,
            EYE_PAD_Y,
        )

    /**
     * Vrátí oblasti k anonymizaci podle cíle. U BOTH je nejdřív obličej a pak oči
     * (oči se kreslí navrch, u rozostření/pixelace jsou výraznější).
     */
    fun regionsFor(
        landmarks: List<NormPoint>,
        imageWidth: Int,
        imageHeight: Int,
        target: AnonymizationTarget,
    ): List<FloatRect> {
        val result = ArrayList<FloatRect>(3)
        if (target == AnonymizationTarget.FACE || target == AnonymizationTarget.BOTH) {
            faceBox(landmarks, imageWidth, imageHeight)?.let { box ->
                // Natočená hlava: ovál se zužuje, proto rozšíříme odvrácenou stranu (ucho, vlasy).
                val e = HeadPose.expansion(landmarks, imageWidth, imageHeight)
                result += if (e != null) HeadPose.expandBox(box, e, imageWidth, imageHeight) else box
            }
        }
        if (target == AnonymizationTarget.EYES || target == AnonymizationTarget.BOTH) {
            leftEyeBox(landmarks, imageWidth, imageHeight)?.let { result += it }
            rightEyeBox(landmarks, imageWidth, imageHeight)?.let { result += it }
        }
        return result
    }

    // ---------------------------------------------------------------- pruh přes oči, ovál, kruh

    /** Okraj pruhu přes oči (podíl délky / tloušťky). */
    const val BAR_PAD_X = 0.12f
    const val BAR_PAD_Y = 0.20f

    /** Minimální tloušťka pruhu jako podíl vzdálenosti vnějších koutků očí. */
    const val BAR_MIN_THICKNESS_RATIO = 0.25f

    /** Zvětšení oválu obličeje kolem těžiště. */
    const val OVAL_SCALE = 1.08f

    /** Zvětšení kruhu (smajlíku) oproti poloviční delší straně obalu obličeje. */
    const val DISC_SCALE = 1.10f

    /** Úhel do rozsahu (−90, 90], aby pruh nebyl otočený „vzhůru nohama“ u zrcadlené kamery. */
    fun normalizeAngle(deg: Float): Float {
        var a = deg
        while (a > 90f) a -= 180f
        while (a <= -90f) a += 180f
        return a
    }

    /**
     * Sklon linie očí ve stupních podle vnějších koutků (33 a 263), počítáno v pixelech
     * (ne v normalizovaných souřadnicích, aby poměr stran nezkresloval úhel).
     */
    fun eyeLineAngle(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): Float? {
        if (landmarks.size <= max(LandmarkIndices.RIGHT_EYE_OUTER, LandmarkIndices.LEFT_EYE_OUTER)) return null
        val a = landmarks[LandmarkIndices.RIGHT_EYE_OUTER]
        val b = landmarks[LandmarkIndices.LEFT_EYE_OUTER]
        val dx = (b.x - a.x) * imageWidth
        val dy = (b.y - a.y) * imageHeight
        if (hypot(dx, dy) < 1f) return null
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return normalizeAngle(deg)
    }

    /**
     * Pruh přes obě oči: osa podle koutků očí, délka a tloušťka z průmětu bodů očí a obočí
     * do natočené soustavy (u, v) + okraj. Funguje i při nakloněné hlavě.
     */
    fun eyeBar(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): RegionShape.Bar? {
        val angle = eyeLineAngle(landmarks, imageWidth, imageHeight) ?: return null
        val a = landmarks[LandmarkIndices.RIGHT_EYE_OUTER]
        val b = landmarks[LandmarkIndices.LEFT_EYE_OUTER]
        val cornerDistance = hypot((b.x - a.x) * imageWidth, (b.y - a.y) * imageHeight)

        val rad = Math.toRadians(angle.toDouble())
        val ux = kotlin.math.cos(rad).toFloat()
        val uy = kotlin.math.sin(rad).toFloat()
        val vx = -uy
        val vy = ux

        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY
        var found = 0
        fun project(indices: IntArray) {
            for (index in indices) {
                if (index !in landmarks.indices) continue
                val px = landmarks[index].x * imageWidth
                val py = landmarks[index].y * imageHeight
                val u = px * ux + py * uy
                val v = px * vx + py * vy
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
                found++
            }
        }
        project(LandmarkIndices.LEFT_EYE_WITH_BROW)
        project(LandmarkIndices.RIGHT_EYE_WITH_BROW)
        if (found == 0) return null

        val rawLength = maxU - minU
        val rawThickness = maxV - minV
        val length = rawLength * (1f + 2f * BAR_PAD_X)
        val thickness = max(rawThickness * (1f + 2f * BAR_PAD_Y), cornerDistance * BAR_MIN_THICKNESS_RATIO)
        if (length <= 0f || thickness <= 0f) return null

        val midU = (minU + maxU) / 2f
        val midV = (minV + maxV) / 2f
        return RegionShape.Bar(
            cx = midU * ux + midV * vx,
            cy = midU * uy + midV * vy,
            length = length,
            thickness = thickness,
            angleDeg = angle,
        )
    }

    private fun ovalPixelPoints(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): List<Pt> {
        if (imageWidth <= 0 || imageHeight <= 0) return emptyList()
        val points = LandmarkIndices.FACE_OVAL
            .filter { it in landmarks.indices }
            .map { Pt(landmarks[it].x * imageWidth, landmarks[it].y * imageHeight) }
        val e = HeadPose.expansion(landmarks, imageWidth, imageHeight) ?: return points
        return HeadPose.expandPoints(points, e)
    }

    /** Ovál obličeje (polygon z bodů FACE_OVAL zvětšený kolem těžiště a oříznutý na snímek). */
    fun faceOval(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): RegionShape.Oval? {
        val raw = ovalPixelPoints(landmarks, imageWidth, imageHeight)
        if (raw.size < 3) return null
        val cx = raw.sumOf { it.x.toDouble() }.toFloat() / raw.size
        val cy = raw.sumOf { it.y.toDouble() }.toFloat() / raw.size
        val scaled = raw.map {
            Pt(
                (cx + (it.x - cx) * OVAL_SCALE).coerceIn(0f, imageWidth.toFloat()),
                (cy + (it.y - cy) * OVAL_SCALE).coerceIn(0f, imageHeight.toFloat()),
            )
        }
        val oval = RegionShape.Oval(scaled)
        return oval.takeIf { it.bounds.isValid() }
    }

    /** Kruh přes celý obličej (smajlík), natočený podle sklonu hlavy (úhel linie očí). */
    fun faceDisc(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int): RegionShape.Disc? {
        val raw = ovalPixelPoints(landmarks, imageWidth, imageHeight)
        if (raw.size < 3) return null
        val minX = raw.minOf { it.x }
        val maxX = raw.maxOf { it.x }
        val minY = raw.minOf { it.y }
        val maxY = raw.maxOf { it.y }
        val radius = max(maxX - minX, maxY - minY) / 2f * DISC_SCALE
        if (radius <= 0f) return null
        return RegionShape.Disc(
            cx = (minX + maxX) / 2f,
            cy = (minY + maxY) / 2f,
            radius = radius,
            angleDeg = eyeLineAngle(landmarks, imageWidth, imageHeight) ?: 0f,
        )
    }

    /**
     * Maska přes obličej: natočený obdélník podle sklonu hlavy, který pokrývá ovál obličeje
     * (poměr stran obrázku masky se zachová, viz [MaskGeometry]).
     */
    fun faceMask(landmarks: List<NormPoint>, imageWidth: Int, imageHeight: Int, maskAspect: Float): RegionShape.Bar? {
        val raw = ovalPixelPoints(landmarks, imageWidth, imageHeight)
        if (raw.size < 3) return null
        val angle = eyeLineAngle(landmarks, imageWidth, imageHeight) ?: 0f
        val rect = MaskGeometry.maskFor(raw, angle, maskAspect) ?: return null
        return RegionShape.Bar(rect.cx, rect.cy, length = rect.width, thickness = rect.height, angleDeg = rect.angleDeg)
    }

    /** Všechny tvary pro jednu tvář podle režimu (cíl se u režimů s pevným cílem přepíše). */
    fun shapesFor(
        landmarks: List<NormPoint>,
        imageWidth: Int,
        imageHeight: Int,
        mode: AnonymizationMode,
        target: AnonymizationTarget,
        maskAspect: Float = 1f,
    ): List<RegionShape> {
        // Tvář nalezená jen doplňkovým detektorem (pseudo-landmarky) má vlastní tvary.
        if (PseudoFace.isPseudo(landmarks)) {
            return PseudoFace.shapesFor(landmarks, imageWidth, imageHeight, mode, target, maskAspect)
        }
        val special: RegionShape? = when (mode) {
            AnonymizationMode.EYE_BAR -> eyeBar(landmarks, imageWidth, imageHeight)
            AnonymizationMode.EMOJI -> faceDisc(landmarks, imageWidth, imageHeight)
            AnonymizationMode.OVAL_BLUR -> faceOval(landmarks, imageWidth, imageHeight)
            AnonymizationMode.MASK_IMAGE -> faceMask(landmarks, imageWidth, imageHeight, maskAspect)
            else -> null
        }
        return when (mode) {
            AnonymizationMode.NONE -> emptyList()
            AnonymizationMode.EYE_BAR, AnonymizationMode.EMOJI, AnonymizationMode.OVAL_BLUR,
            AnonymizationMode.MASK_IMAGE,
            ->
                // Když tvar nelze spočítat, raději zakryjeme celý obličej obdélníkem, než ho nechat odkrytý.
                if (special != null) {
                    listOf(special)
                } else {
                    listOfNotNull(faceBox(landmarks, imageWidth, imageHeight)?.let { RegionShape.Box(it) })
                }
            else -> shapesForTarget(landmarks, imageWidth, imageHeight, mode.resolveTarget(target))
        }
    }

    /**
     * Režimy s volitelným cílem (Barva, Rozostření, Pixelace, Černá, Glitch):
     * obličej = box, oči = jeden souvislý pruh přes obě oči (ne dva samostatné obdélníky).
     * Cíl „Obě“ = box obličeje a nad ním pruh. Stejná geometrie pro živý náhled, fotku i video.
     */
    fun shapesForTarget(
        landmarks: List<NormPoint>,
        imageWidth: Int,
        imageHeight: Int,
        target: AnonymizationTarget,
    ): List<RegionShape> {
        val result = ArrayList<RegionShape>(2)
        if (target == AnonymizationTarget.FACE || target == AnonymizationTarget.BOTH) {
            faceBox(landmarks, imageWidth, imageHeight)?.let { box ->
                val e = HeadPose.expansion(landmarks, imageWidth, imageHeight)
                result += RegionShape.Box(if (e != null) HeadPose.expandBox(box, e, imageWidth, imageHeight) else box)
            }
        }
        if (target == AnonymizationTarget.EYES || target == AnonymizationTarget.BOTH) {
            val bar = eyeBar(landmarks, imageWidth, imageHeight)
            if (bar != null) {
                result += bar
            } else {
                // Bez linie očí (chybí koutky) raději dva boxy než odkrytá oči.
                leftEyeBox(landmarks, imageWidth, imageHeight)?.let { result += RegionShape.Box(it) }
                rightEyeBox(landmarks, imageWidth, imageHeight)?.let { result += RegionShape.Box(it) }
            }
        }
        return result
    }
}
