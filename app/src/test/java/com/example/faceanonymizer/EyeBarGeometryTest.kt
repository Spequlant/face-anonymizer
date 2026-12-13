package com.example.faceanonymizer

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EyeBarGeometryTest {

    private val size = 1000

    /** Všechny body očí/obočí do středu, koutky očí 33 a 263 na přímce se sklonem [angleDeg]. */
    private fun landmarksWithEyeLine(angleDeg: Float, halfDistance: Float = 100f, mirrored: Boolean = false): MutableList<NormPoint> {
        val list = MutableList(478) { NormPoint(0.5f, 0.5f) }
        val rad = Math.toRadians(angleDeg.toDouble())
        val dx = (cos(rad) * halfDistance).toFloat()
        val dy = (sin(rad) * halfDistance).toFloat()
        val sign = if (mirrored) -1f else 1f
        list[LandmarkIndices.RIGHT_EYE_OUTER] = NormPoint((500f - sign * dx) / size, (500f - sign * dy) / size)
        list[LandmarkIndices.LEFT_EYE_OUTER] = NormPoint((500f + sign * dx) / size, (500f + sign * dy) / size)
        return list
    }

    @Test
    fun normalizeAngleKeepsBarUpright() {
        assertEquals(0f, LandmarkRegionCalculator.normalizeAngle(0f), 0.001f)
        assertEquals(0f, LandmarkRegionCalculator.normalizeAngle(180f), 0.001f)
        assertEquals(-20f, LandmarkRegionCalculator.normalizeAngle(160f), 0.001f)
        assertEquals(20f, LandmarkRegionCalculator.normalizeAngle(-160f), 0.001f)
        assertEquals(90f, LandmarkRegionCalculator.normalizeAngle(-90f), 0.001f)
        assertEquals(90f, LandmarkRegionCalculator.normalizeAngle(90f), 0.001f)
    }

    @Test
    fun horizontalEyeLineGivesZeroAngleAndExpectedSize() {
        val bar = LandmarkRegionCalculator.eyeBar(landmarksWithEyeLine(0f), size, size)
        assertNotNull(bar)
        bar!!
        assertEquals(0f, bar.angleDeg, 0.01f)
        assertEquals(500f, bar.cx, 0.1f)
        assertEquals(500f, bar.cy, 0.1f)
        // délka: 200 px mezi koutky * (1 + 2 * 0,12)
        assertEquals(200f * (1f + 2f * LandmarkRegionCalculator.BAR_PAD_X), bar.length, 0.1f)
        // tloušťka: žádná výška očí → minimum 25 % vzdálenosti koutků
        assertEquals(200f * LandmarkRegionCalculator.BAR_MIN_THICKNESS_RATIO, bar.thickness, 0.1f)
    }

    @Test
    fun tiltedEyeLineRotatesBarAlongEyeLine() {
        val bar = LandmarkRegionCalculator.eyeBar(landmarksWithEyeLine(20f), size, size)!!
        assertEquals(20f, bar.angleDeg, 0.05f)
        assertEquals(500f, bar.cx, 0.2f)
        assertEquals(500f, bar.cy, 0.2f)
        // koutky očí leží uvnitř pruhu: promítnuté do osy u mají vzdálenost ≤ length / 2
        val rad = Math.toRadians(20.0)
        val corner = Pt(500f + (cos(rad) * 100).toFloat(), 500f + (sin(rad) * 100).toFloat())
        val rel = Pt(corner.x - bar.cx, corner.y - bar.cy)
        val u = rel.x * cos(rad) + rel.y * sin(rad)
        val v = -rel.x * sin(rad) + rel.y * cos(rad)
        assertTrue(kotlin.math.abs(u) <= bar.length / 2f)
        assertTrue(kotlin.math.abs(v) <= bar.thickness / 2f)
    }

    @Test
    fun mirroredFrameStillGivesUprightAngle() {
        // Zrcadlený snímek přední kamery: koutek 33 je napravo od 263 → atan2 ≈ 180° → po normalizaci 0.
        val bar = LandmarkRegionCalculator.eyeBar(landmarksWithEyeLine(0f, mirrored = true), size, size)!!
        assertEquals(0f, bar.angleDeg, 0.01f)
        val tilted = LandmarkRegionCalculator.eyeBar(landmarksWithEyeLine(-15f, mirrored = true), size, size)!!
        assertEquals(-15f, tilted.angleDeg, 0.05f)
    }

    @Test
    fun eyebrowsAndEyelidsIncreaseThicknessAndShiftCenter() {
        val list = landmarksWithEyeLine(0f)
        // Obočí 80 px nad linií očí (y = 420), oční víčko 10 px pod (y = 510).
        list[LandmarkIndices.LEFT_EYEBROW[0]] = NormPoint(0.5f, 0.42f)
        list[LandmarkIndices.LEFT_EYE[3]] = NormPoint(0.5f, 0.51f)
        val bar = LandmarkRegionCalculator.eyeBar(list, size, size)!!
        val rawThickness = 90f
        assertEquals(rawThickness * (1f + 2f * LandmarkRegionCalculator.BAR_PAD_Y), bar.thickness, 0.2f)
        // střed svisle mezi 420 a 510
        assertEquals(465f, bar.cy, 0.2f)
    }

    @Test
    fun barBoundsContainAllCornersAndGrowWhenRotated() {
        val flat = RegionShape.Bar(cx = 100f, cy = 100f, length = 100f, thickness = 20f, angleDeg = 0f)
        val fb = flat.bounds
        assertEquals(50f, fb.left, 0.01f)
        assertEquals(150f, fb.right, 0.01f)
        assertEquals(90f, fb.top, 0.01f)
        assertEquals(110f, fb.bottom, 0.01f)

        val rotated = flat.copy(angleDeg = 90f)
        val rb = rotated.bounds
        assertEquals(90f, rb.left, 0.01f)
        assertEquals(110f, rb.right, 0.01f)
        assertEquals(50f, rb.top, 0.01f)
        assertEquals(150f, rb.bottom, 0.01f)

        val diag = flat.copy(angleDeg = 45f).bounds
        assertTrue(diag.width < flat.length && diag.width > flat.thickness)
        flat.copy(angleDeg = 33f).corners().forEach { c ->
            val b = flat.copy(angleDeg = 33f).bounds
            assertTrue(c.x >= b.left - 0.001f && c.x <= b.right + 0.001f)
            assertTrue(c.y >= b.top - 0.001f && c.y <= b.bottom + 0.001f)
        }
    }

    @Test
    fun cornersAreRotatedRectangleWithConstantSideLengths() {
        val bar = RegionShape.Bar(50f, 60f, 80f, 30f, 37f)
        val c = bar.corners()
        assertEquals(4, c.size)
        assertEquals(80f, hypot(c[1].x - c[0].x, c[1].y - c[0].y), 0.01f)
        assertEquals(30f, hypot(c[2].x - c[1].x, c[2].y - c[1].y), 0.01f)
        val cx = c.sumOf { it.x.toDouble() } / 4
        val cy = c.sumOf { it.y.toDouble() } / 4
        assertEquals(50.0, cx, 0.01)
        assertEquals(60.0, cy, 0.01)
    }

    @Test
    fun missingOrDegenerateEyesReturnNull() {
        assertNull(LandmarkRegionCalculator.eyeBar(emptyList(), size, size))
        assertNull(LandmarkRegionCalculator.eyeBar(MutableList(300) { NormPoint(0.5f, 0.5f) }, size, size))
        // oba koutky ve stejném bodě → žádná osa
        assertNull(LandmarkRegionCalculator.eyeBar(MutableList(478) { NormPoint(0.5f, 0.5f) }, size, size))
    }

    @Test
    fun angleIsComputedInPixelsNotNormalizedUnits() {
        // Obraz 2000×1000, koutky se liší o 0,1 v x (200 px) a 0,1 v y (100 px) → atan(100/200) ≈ 26,565°
        val list = MutableList(478) { NormPoint(0.5f, 0.5f) }
        list[LandmarkIndices.RIGHT_EYE_OUTER] = NormPoint(0.45f, 0.45f)
        list[LandmarkIndices.LEFT_EYE_OUTER] = NormPoint(0.55f, 0.55f)
        val angle = LandmarkRegionCalculator.eyeLineAngle(list, 2000, 1000)!!
        assertEquals(26.565f, angle, 0.01f)
    }

    @Test
    fun shapesForUsesBarForEyeBarRegardlessOfTarget() {
        val list = landmarksWithEyeLine(5f)
        for (target in AnonymizationTarget.values()) {
            val shapes = LandmarkRegionCalculator.shapesFor(list, size, size, AnonymizationMode.EYE_BAR, target)
            assertEquals(1, shapes.size)
            assertTrue(shapes[0] is RegionShape.Bar)
        }
    }

    private val boxModes = listOf(
        AnonymizationMode.SOLID_COLOR,
        AnonymizationMode.BLUR,
        AnonymizationMode.PIXELATE,
        AnonymizationMode.BLACKOUT,
        AnonymizationMode.GLITCH,
    )

    @Test
    fun eyesTargetIsSingleBarInAllModesThatUseTarget() {
        val list = landmarksWithEyeLine(18f)
        for (mode in boxModes) {
            val shapes = LandmarkRegionCalculator.shapesFor(list, size, size, mode, AnonymizationTarget.EYES)
            assertEquals("režim $mode má mít jeden pruh", 1, shapes.size)
            val bar = shapes.single() as RegionShape.Bar
            assertEquals(18f, bar.angleDeg, 0.05f)
            // vnější koutky leží uvnitř pruhu
            val rad = Math.toRadians(18.0)
            val c = kotlin.math.cos(rad)
            val s = kotlin.math.sin(rad)
            for (sign in doubleArrayOf(-1.0, 1.0)) {
                val px = 500.0 + c * 100 * sign
                val py = 500.0 + s * 100 * sign
                val u = (px - bar.cx) * c + (py - bar.cy) * s
                val v = -(px - bar.cx) * s + (py - bar.cy) * c
                assertTrue(kotlin.math.abs(u) <= bar.length / 2f + 0.01f)
                assertTrue(kotlin.math.abs(v) <= bar.thickness / 2f + 0.01f)
            }
        }
    }

    @Test
    fun bothTargetIsFaceBoxThenEyeBar() {
        val list = landmarksWithEyeLine(0f)
        // ovál obličeje, ať vznikne i box tváře
        val n = LandmarkIndices.FACE_OVAL.size
        LandmarkIndices.FACE_OVAL.forEachIndexed { i, index ->
            val a = 2.0 * Math.PI * i / n
            list[index] = NormPoint(((500 + 180 * kotlin.math.cos(a)) / size).toFloat(), ((500 + 220 * kotlin.math.sin(a)) / size).toFloat())
        }
        for (mode in boxModes) {
            val shapes = LandmarkRegionCalculator.shapesFor(list, size, size, mode, AnonymizationTarget.BOTH)
            assertEquals("režim $mode", 2, shapes.size)
            assertTrue(shapes[0] is RegionShape.Box)
            assertTrue(shapes[1] is RegionShape.Bar)
            val face = shapes[0].bounds
            val bar = shapes[1] as RegionShape.Bar
            assertTrue(bar.length < face.width * 1.2f)
            assertTrue(bar.thickness < face.height)
        }
    }
}
