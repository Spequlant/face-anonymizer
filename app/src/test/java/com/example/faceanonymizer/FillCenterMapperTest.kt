package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FillCenterMapperTest {

    @Test
    fun fillsAndCropsSidesWhenViewIsTaller() {
        // Obraz 1000×1000, pohled 500×1000 → scale = max(0.5, 1.0) = 1, dx = -250
        val scale = FillCenterMapper.scale(1000, 1000, 500, 1000)
        assertEquals(1f, scale, 0f)
        assertEquals(-250f, FillCenterMapper.offsetX(1000, 1000, 500, 1000), 0f)
        assertEquals(0f, FillCenterMapper.offsetY(1000, 1000, 500, 1000), 0f)

        val mapped = FillCenterMapper.mapRect(FloatRect(0f, 0f, 1000f, 1000f), 1000, 1000, 500, 1000)
        assertEquals(-250f, mapped.left, 0f)
        assertEquals(0f, mapped.top, 0f)
        assertEquals(750f, mapped.right, 0f)
        assertEquals(1000f, mapped.bottom, 0f)
    }

    @Test
    fun fillsAndCropsTopBottomWhenViewIsWider() {
        // Obraz 1000×1000, pohled 1000×500 → scale = max(1, 0.5) = 1, dy = -250
        assertEquals(1f, FillCenterMapper.scale(1000, 1000, 1000, 500), 0f)
        assertEquals(0f, FillCenterMapper.offsetX(1000, 1000, 1000, 500), 0f)
        assertEquals(-250f, FillCenterMapper.offsetY(1000, 1000, 1000, 500), 0f)
    }

    @Test
    fun fillScaleIsAtLeastFitScale() {
        val fill = FillCenterMapper.scale(1280, 720, 400, 800)
        val fit = FillCenterMapper.fitScale(1280, 720, 400, 800)
        assertTrue(fill >= fit)
        assertEquals(800f / 720f, fill, 0.0001f)
    }

    @Test
    fun mapsCenterToViewCenter() {
        val (x, y) = FillCenterMapper.mapPoint(500f, 500f, 1000, 1000, 200, 400)
        assertEquals(100f, x, 0.01f)
        assertEquals(200f, y, 0.01f)
    }
}
