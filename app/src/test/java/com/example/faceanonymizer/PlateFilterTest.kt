package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateFilterTest {
    @Test
    fun normalizeKeepsOnlyAsciiLettersAndDigits() {
        assertEquals("1AB2345", PlateFilter.normalize("1ab 2345"))
        assertEquals("ABC1234", PlateFilter.normalize("ABC-12.34"))
        assertEquals("", PlateFilter.normalize(" --- "))
    }

    @Test
    fun czechCurrentFormat() {
        assertTrue(PlateFilter.isPlateText("1AB 2345"))
        assertTrue(PlateFilter.isPlateText("1AB2345"))
        assertTrue(PlateFilter.isPlateText("5T6 1234"))
        assertTrue(PlateFilter.isPlateText("9ZZ 0001"))
    }

    @Test
    fun countryPrefixFromEuStripIsIgnored() {
        assertTrue(PlateFilter.isPlateText("CZ 1AB 2345"))
        assertTrue(PlateFilter.isPlateText("D B AB 1234"))
    }

    @Test
    fun otherEuStyleFormats() {
        assertTrue(PlateFilter.isPlateText("BA 123 AB")) // SK
        assertTrue(PlateFilter.isPlateText("WX 12345")) // PL
        assertTrue(PlateFilter.isPlateText("B-AB 1234")) // DE
        assertTrue(PlateFilter.isPlateText("ABC 12-34")) // starší CZ
    }

    @Test
    fun lengthBoundaries() {
        assertTrue(PlateFilter.matches("AB123"))
        assertFalse(PlateFilter.matches("AB12"))
        assertTrue(PlateFilter.matches("ABC12345"))
        assertFalse(PlateFilter.matches("ABC123456"))
    }

    @Test
    fun plainWordsNumbersAndShortCodesAreRejected() {
        assertFalse(PlateFilter.isPlateText("STOP"))
        assertFalse(PlateFilter.isPlateText("PRODEJNA"))
        assertFalse(PlateFilter.isPlateText("12345678"))
        assertFalse(PlateFilter.isPlateText("ABCDEFG"))
        assertFalse(PlateFilter.isPlateText("A1B"))
        assertFalse(PlateFilter.isPlateText("Parkoviště zdarma 24"))
        assertFalse(PlateFilter.isPlateText(""))
        assertFalse(PlateFilter.isPlateText("   "))
    }

    @Test
    fun requiresAtLeastTwoDigitsAndOneLetterForGenericFormat() {
        assertFalse(PlateFilter.matches("ABCDE1"))
        assertTrue(PlateFilter.matches("ABC123"))
        assertFalse(PlateFilter.matches("1234567"))
    }

    @Test
    fun tooManyWordsAreRejected() {
        assertFalse(PlateFilter.isPlateText("A B C D 1234 5"))
    }

    @Test
    fun aspectRatioMustLookLikePlate() {
        assertTrue(PlateFilter.aspectOk(300f, 60f))
        assertTrue(PlateFilter.aspectOk(180f, 100f))
        assertFalse(PlateFilter.aspectOk(100f, 100f))
        assertFalse(PlateFilter.aspectOk(1200f, 60f))
        assertFalse(PlateFilter.aspectOk(0f, 60f))
        assertFalse(PlateFilter.aspectOk(100f, 0f))
    }

    @Test
    fun looksLikePlateNeedsBothTextAndShape() {
        assertTrue(PlateFilter.looksLikePlate("1AB 2345", 300f, 60f))
        assertFalse(PlateFilter.looksLikePlate("1AB 2345", 60f, 60f))
        assertFalse(PlateFilter.looksLikePlate("PRODEJNA", 300f, 60f))
    }
}
