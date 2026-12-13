package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorConversionTest {
    private fun channel(argb: Int, shift: Int) = (argb shr shift) and 0xFF

    private fun assertNear(expected: Int, actual: Int, tolerance: Int) =
        assertTrue("očekáváno $expected±$tolerance, je $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test
    fun standardFromCodeWithFallbackByResolution() {
        assertEquals(ColorStandard.BT709, ColorStandard.fromCode(ColorStandard.CODE_BT709, 320, 240))
        assertEquals(ColorStandard.BT601, ColorStandard.fromCode(ColorStandard.CODE_BT601_NTSC, 1920, 1080))
        assertEquals(ColorStandard.BT601, ColorStandard.fromCode(ColorStandard.CODE_BT601_PAL, 1920, 1080))
        assertEquals(ColorStandard.BT2020, ColorStandard.fromCode(ColorStandard.CODE_BT2020, 1920, 1080))
        assertEquals(ColorStandard.BT709, ColorStandard.fromCode(null, 1920, 1080))
        assertEquals(ColorStandard.BT601, ColorStandard.fromCode(null, 640, 480))
    }

    /** Jeden pixel 2×2 videa s danou (Y,U,V); vrací ARGB. */
    private fun yuvPixel(conv: YuvToArgb, y: Int, u: Int, v: Int): Int {
        val yp = ByteArray(4) { y.toByte() }
        val out = IntArray(4)
        conv.convert(
            yp, 2, 1, byteArrayOf(u.toByte()), byteArrayOf(v.toByte()), 1, 1,
            0, 0, 2, 2, 0, 2, 2, out,
        )
        return out[0]
    }

    @Test
    fun limitedRangeBlackAndWhite() {
        val conv = YuvToArgb(ColorStandard.BT709, fullRange = false)
        val black = yuvPixel(conv, 16, 128, 128)
        val white = yuvPixel(conv, 235, 128, 128)
        assertEquals(0xFF000000.toInt(), black)
        assertEquals(0xFFFFFFFF.toInt(), white)
    }

    @Test
    fun fullRangeGrayIsIdentity() {
        val conv = YuvToArgb(ColorStandard.BT601, fullRange = true)
        val gray = yuvPixel(conv, 100, 128, 128)
        assertEquals(100, channel(gray, 16))
        assertEquals(100, channel(gray, 8))
        assertEquals(100, channel(gray, 0))
    }

    @Test
    fun bt709RedGreenBlueLimitedRange() {
        val conv = YuvToArgb(ColorStandard.BT709, fullRange = false)
        // Známé hodnoty BT.709 limited: červená (63,102,240), zelená (173,42,26), modrá (32,240,118).
        val red = yuvPixel(conv, 63, 102, 240)
        assertNear(255, channel(red, 16), 3)
        assertNear(0, channel(red, 8), 3)
        assertNear(0, channel(red, 0), 3)
        val green = yuvPixel(conv, 173, 42, 26)
        assertNear(0, channel(green, 16), 3)
        assertNear(255, channel(green, 8), 3)
        assertNear(0, channel(green, 0), 3)
        val blue = yuvPixel(conv, 32, 240, 118)
        assertNear(0, channel(blue, 16), 3)
        assertNear(0, channel(blue, 8), 3)
        assertNear(255, channel(blue, 0), 3)
    }

    @Test
    fun standardsGiveDifferentColors() {
        val a = yuvPixel(YuvToArgb(ColorStandard.BT601, false), 100, 90, 200)
        val b = yuvPixel(YuvToArgb(ColorStandard.BT709, false), 100, 90, 200)
        assertTrue(a != b)
    }

    @Test
    fun rotationPlacesPixelsAccordingToClockwiseConvention() {
        // 4×2 zdroj, Y = 20 + 10*index (U=V=128 → šedá), index = y*4+x
        val w = 4
        val h = 2
        val y = ByteArray(w * h) { (20 + 10 * it).toByte() }
        val u = ByteArray(2) { 128.toByte() }
        val v = ByteArray(2) { 128.toByte() }
        val conv = YuvToArgb(ColorStandard.BT601, fullRange = true)
        val out = IntArray(8)
        conv.convert(y, w, 1, u, v, 2, 1, 0, 0, w, h, 90, 2, 4, out)
        // Cíl 2×4. Řádek 0: zdroj (0,1) a (0,0) → indexy 4 a 0.
        val expected = listOf(4, 0, 5, 1, 6, 2, 7, 3).map { 20 + 10 * it }
        assertEquals(expected, out.map { channel(it, 0) })
    }

    @Test
    fun scalingDownPicksNearestSamples() {
        val w = 4
        val h = 4
        val y = ByteArray(w * h) { (it * 10).toByte() }
        val u = ByteArray(4) { 128.toByte() }
        val v = ByteArray(4) { 128.toByte() }
        val conv = YuvToArgb(ColorStandard.BT601, fullRange = true)
        val out = IntArray(4)
        conv.convert(y, w, 1, u, v, 2, 1, 0, 0, w, h, 0, 2, 2, out)
        // vzorky ve středech: (1,1),(3,1),(1,3),(3,3)
        assertEquals(listOf(50, 70, 130, 150), out.map { channel(it, 0) })
    }

    @Test
    fun cropAndPixelStrideAreRespected() {
        // Y plocha 6×4 se stride 8, výřez od (2,2) velký 2×2, chroma prokládaná (pixelStride 2).
        val y = ByteArray(8 * 4) { 0 }
        y[2 * 8 + 2] = 90.toByte()
        y[2 * 8 + 3] = 90.toByte()
        y[3 * 8 + 2] = 90.toByte()
        y[3 * 8 + 3] = 90.toByte()
        val u = ByteArray(16) { 128.toByte() }
        val v = ByteArray(16) { 128.toByte() }
        val conv = YuvToArgb(ColorStandard.BT601, fullRange = true)
        val out = IntArray(4)
        conv.convert(y, 8, 1, u, v, 8, 2, 2, 2, 2, 2, 0, 2, 2, out)
        assertEquals(listOf(90, 90, 90, 90), out.map { channel(it, 0) })
    }

    @Test
    fun argbToYuvLimitedRangeExtremes() {
        val conv = ArgbToYuv(ColorStandard.BT709, fullRange = false)
        val yy = ByteArray(4)
        val uu = ByteArray(1)
        val vv = ByteArray(1)
        conv.convert(IntArray(4) { 0xFF000000.toInt() }, 2, 2, yy, uu, vv)
        assertEquals(16, yy[0].toInt() and 0xFF)
        assertEquals(128, uu[0].toInt() and 0xFF)
        conv.convert(IntArray(4) { 0xFFFFFFFF.toInt() }, 2, 2, yy, uu, vv)
        assertEquals(235, yy[0].toInt() and 0xFF)
        assertEquals(128, vv[0].toInt() and 0xFF)
    }

    @Test
    fun roundTripOfSmoothImageIsClose() {
        for (standard in ColorStandard.entries) {
            for (full in listOf(false, true)) {
                val w = 8
                val h = 8
                // Plynulý přechod, aby chroma průměrování (4:2:0) nedělalo velké chyby.
                val src = IntArray(w * h) {
                    val x = it % w
                    val y = it / w
                    val r = 60 + x * 10
                    val g = 120 + y * 8
                    val b = 200 - x * 5
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                val yy = ByteArray(w * h)
                val uu = ByteArray(16)
                val vv = ByteArray(16)
                ArgbToYuv(standard, full).convert(src, w, h, yy, uu, vv)
                val back = IntArray(w * h)
                YuvToArgb(standard, full).convert(yy, w, 1, uu, vv, 4, 1, 0, 0, w, h, 0, w, h, back)
                for (i in src.indices) {
                    for (shift in intArrayOf(16, 8, 0)) {
                        val diff = kotlin.math.abs(channel(src[i], shift) - channel(back[i], shift))
                        assertTrue("$standard full=$full px=$i diff=$diff", diff <= 12)
                    }
                }
            }
        }
    }
}
