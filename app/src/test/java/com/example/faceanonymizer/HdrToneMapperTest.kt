package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrToneMapperTest {
    private fun px(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun map(argb: Int, transfer: HdrTransfer): IntArray {
        val a = intArrayOf(argb)
        HdrToneMapper.toSdr(a, 1, transfer)
        return intArrayOf((a[0] shr 16) and 0xFF, (a[0] shr 8) and 0xFF, a[0] and 0xFF)
    }

    @Test
    fun transferCodesMapToHdrTypes() {
        assertEquals(HdrTransfer.PQ, HdrToneMapper.transferOf(6))
        assertEquals(HdrTransfer.HLG, HdrToneMapper.transferOf(7))
        assertNull(HdrToneMapper.transferOf(3))
        assertNull(HdrToneMapper.transferOf(null))
    }

    @Test
    fun pqReferenceValuesMatchTheStandard() {
        assertEquals(0f, HdrToneMapper.pqToLinear(0f), 1e-6f)
        // 10 000 cd/m² při signálu 1,0, 203 cd/m² (SDR bílá) při signálu ≈ 0,5807.
        assertEquals(10000f / HdrToneMapper.SDR_WHITE_NITS, HdrToneMapper.pqToLinear(1f), 0.5f)
        assertEquals(1f, HdrToneMapper.pqToLinear(0.5807f), 0.02f)
    }

    @Test
    fun hlgReferencePoints() {
        assertEquals(0f, HdrToneMapper.hlgToLinear(0f), 1e-6f)
        // Signál 1,0 = nominální vrchol 1000 cd/m².
        assertEquals(1000f / HdrToneMapper.SDR_WHITE_NITS, HdrToneMapper.hlgToLinear(1f), 0.05f)
        // Signál 0,5 ≈ scéna 1/12 → ~26 cd/m² (1000 · (1/12)^1,2).
        assertEquals(1000f * Math.pow(1.0 / 12.0, 1.2).toFloat() / HdrToneMapper.SDR_WHITE_NITS, HdrToneMapper.hlgToLinear(0.5f), 0.01f)
    }

    @Test
    fun blackStaysBlackAndPeakBecomesWhite() {
        for (t in HdrTransfer.values()) {
            assertEquals(listOf(0, 0, 0), map(px(0, 0, 0), t).toList())
            val white = map(px(255, 255, 255), t)
            assertTrue("bílá musí zůstat světlá: ${white.toList()}", white.all { it >= 250 })
        }
    }

    @Test
    fun grayRampIsNeutralAndMonotonic() {
        for (t in HdrTransfer.values()) {
            var previous = -1
            for (v in 0..255 step 5) {
                val (r, g, b) = map(px(v, v, v), t).toList()
                assertTrue("šedá musí zůstat neutrální (v=$v): $r $g $b", maxOf(r, g, b) - minOf(r, g, b) <= 1)
                assertTrue("rampa musí neklesat (v=$v): $r < $previous", r >= previous)
                previous = r
            }
        }
    }

    @Test
    fun pqMidtonesAreBrightenedComparedToRawHdrSignal() {
        // PQ signál 0,58 = SDR bílá (203 cd/m²) → po převodu je to velmi světlá šedá, ne střední (což by byl surový 8bit 148).
        val v = (0.5807f * 255f).toInt()
        val out = map(px(v, v, v), HdrTransfer.PQ)
        assertTrue("očekávána světlá šedá, je ${out.toList()}", out[0] in 190..250)
    }

    @Test
    fun saturatedBt2020RedStaysInGamutAndKeepsHue() {
        val out = map(px(200, 20, 20), HdrTransfer.PQ)
        assertTrue(out.all { it in 0..255 })
        assertTrue("červená musí zůstat červená: ${out.toList()}", out[0] > out[1] && out[0] > out[2])
    }

    @Test
    fun outputIsAlwaysOpaqueAndCountIsRespected() {
        val a = intArrayOf(px(100, 100, 100), px(10, 20, 30), 0x00123456)
        HdrToneMapper.toSdr(a, 2, HdrTransfer.HLG)
        assertEquals(0xFF, (a[0] ushr 24) and 0xFF)
        assertEquals(0xFF, (a[1] ushr 24) and 0xFF)
        assertEquals(0x00123456, a[2]) // mimo [count] se nesahá
    }

    @Test
    fun toneMapKeepsShadowsAndCompressesHighlightsMonotonically() {
        assertEquals(0f, HdrToneMapper.toneMap(0f), 0f)
        assertEquals(0.3f, HdrToneMapper.toneMap(0.3f), 1e-6f)
        assertEquals(HdrToneMapper.KNEE, HdrToneMapper.toneMap(HdrToneMapper.KNEE), 1e-6f)
        var prev = 0f
        for (i in 0..200) {
            val m = HdrToneMapper.toneMap(i / 10f)
            assertTrue(m >= prev - 1e-6f && m <= 1f)
            prev = m
        }
        // Difuzní bílá zůstane světlá, vrchol 1000 cd/m² se blíží bílé.
        assertTrue(HdrToneMapper.toneMap(1f) > 0.8f)
        assertTrue(HdrToneMapper.toneMap(1000f / HdrToneMapper.SDR_WHITE_NITS) > 0.99f)
    }
}
