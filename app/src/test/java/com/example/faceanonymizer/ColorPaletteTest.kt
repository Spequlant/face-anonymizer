package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPaletteTest {
    @Test
    fun blackIsFirstAndDefaultBlueIsStillInPalette() {
        assertEquals(ColorPalette.BLACK, ColorPalette.COLORS[0])
        assertEquals(0xFF000000.toInt(), ColorPalette.BLACK)
        assertEquals(AnonymizationSettings.DEFAULT_COLOR, ColorPalette.BLUE)
        assertTrue(ColorPalette.COLORS.contains(AnonymizationSettings.DEFAULT_COLOR))
        assertEquals(8, ColorPalette.COLORS.size)
        assertEquals(ColorPalette.COLORS.size, ColorPalette.NAME_IDS.size)
        assertEquals(ColorPalette.COLORS.size, ColorPalette.COLORS.distinct().size)
    }

    @Test
    fun indexOfKeepsSavedColorAfterBlackWasInsertedFirst() {
        assertEquals(0, ColorPalette.indexOf(ColorPalette.BLACK))
        assertEquals(1, ColorPalette.indexOf(ColorPalette.BLUE))
        assertEquals(2, ColorPalette.indexOf(ColorPalette.RED))
        // neznámá uložená hodnota → výchozí (modrá), ne černá
        assertEquals(1, ColorPalette.indexOf(0xFF123456.toInt()))
    }
}
