package com.srapps.pageone.tools.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AadhaarMaskingEngineTest {

    @Test
    fun detectAadhaarNumbersInText_matchesValid12DigitPatternsAndIgnores16DigitVid() {
        val sampleText = """
            Government of India
            Your Aadhaar No.: 2345 6789 0123
            VID : 9123 4567 8901 2345
            Duplicate print: 9876-5432-1098
            Reference ID: 12345678901234567
        """.trimIndent()

        val matches = AadhaarMaskingEngine.detectAadhaarNumbersInText(sampleText)

        assertEquals(2, matches.size)
        assertEquals("2345", matches[0].firstGroup)
        assertEquals("6789", matches[0].secondGroup)
        assertEquals("0123", matches[0].lastFourDigits)

        assertEquals("9876", matches[1].firstGroup)
        assertEquals("5432", matches[1].secondGroup)
        assertEquals("1098", matches[1].lastFourDigits)
    }

    @Test
    fun computeFirstEightDigitNormalizedBox_coversFirstTwoGroupsAndPreservesLastFourDigits() {
        val imageWidth = 1000
        val imageHeight = 1400

        val group1 = AadhaarMaskingEngine.Companion.PixelBounds(left = 200f, top = 600f, right = 340f, bottom = 650f)
        val group2 = AadhaarMaskingEngine.Companion.PixelBounds(left = 370f, top = 600f, right = 510f, bottom = 650f)
        val group3 = AadhaarMaskingEngine.Companion.PixelBounds(left = 540f, top = 600f, right = 680f, bottom = 650f)

        val box = AadhaarMaskingEngine.computeFirstEightDigitNormalizedBox(
            pageIndex = 0,
            group1 = group1,
            group2 = group2,
            group3 = group3,
            lastFourDigits = "0123",
            imageWidth = imageWidth,
            imageHeight = imageHeight
        )

        val leftPx = box.left * imageWidth
        val rightPx = box.right * imageWidth
        val topPx = box.top * imageHeight
        val bottomPx = box.bottom * imageHeight

        assertTrue("Mask must start at or left of group 1", leftPx <= group1.left)
        assertTrue("Mask must cover all of group 2", rightPx >= group2.right)
        assertTrue(
            "Mask right edge ($rightPx) MUST stop before group 3 (${group3.left}) to preserve last 4 digits",
            rightPx < group3.left
        )
        assertTrue("Mask must vertically cover digits", topPx <= group1.top && bottomPx >= group1.bottom)
        assertEquals("0123", box.lastFourDigits)
        assertEquals("Aadhaar XXXX XXXX 0123", box.label)
    }
}
