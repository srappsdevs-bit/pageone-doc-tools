package com.srapps.pageone.tools.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetKbPdfCompressorTest {

    @Test
    fun solveLadderBinarySearch_convergesToHighestQualityTierUnderTarget() {
        // Simulated monotonic file sizes for the 6-tier ladder (220 -> 90 DPI)
        val simulatedBytes = mapOf(
            220 to 620_000L,
            180 to 410_000L,
            150 to 240_000L,
            120 to 165_000L,
            96 to 118_000L,
            90 to 94_000L
        )
        val targetBytes = 200 * 1024L // 204,800 bytes

        val outcome = TargetKbPdfCompressor.solveLadderBinarySearch(
            targetBytes = targetBytes
        ) { tier -> simulatedBytes.getValue(tier.dpi) }

        assertTrue("Expected target 200 KB to be met", outcome.metTarget)
        assertEquals(120, outcome.chosenTier.dpi)
        assertEquals(45, outcome.chosenTier.jpegQuality)
        assertEquals(165_000L, outcome.achievedBytes)
        assertTrue(
            "Binary search over 6 tiers should evaluate at most 4 candidates, got ${outcome.evaluations}",
            outcome.evaluations <= 4
        )
    }

    @Test
    fun solveLadderBinarySearch_enforcesLegibilityFloorWhenTargetIsUnreachable() {
        val simulatedBytes = mapOf(
            220 to 1_200_000L,
            180 to 850_000L,
            150 to 520_000L,
            120 to 340_000L,
            96 to 230_000L,
            90 to 185_000L
        )
        val aggressiveTargetBytes = 100 * 1024L // 102,400 bytes

        val outcome = TargetKbPdfCompressor.solveLadderBinarySearch(
            targetBytes = aggressiveTargetBytes
        ) { tier -> simulatedBytes.getValue(tier.dpi) }

        assertFalse("Should honestly report target unreachable without destroying legibility", outcome.metTarget)
        assertEquals(TargetKbPdfCompressor.MIN_READABLE_DPI, outcome.chosenTier.dpi)
        assertEquals(TargetKbPdfCompressor.MIN_READABLE_QUALITY, outcome.chosenTier.jpegQuality)
        assertEquals(185_000L, outcome.achievedBytes)
    }

    @Test
    fun solveLadderBinarySearch_selectsTopTierWhenHighestQualityAlreadyFits() {
        val targetBytes = 1024 * 1024L // 1 MB
        val outcome = TargetKbPdfCompressor.solveLadderBinarySearch(
            targetBytes = targetBytes
        ) { tier -> tier.dpi * 2_000L }

        assertTrue(outcome.metTarget)
        assertEquals(220, outcome.chosenTier.dpi)
        assertEquals(82, outcome.chosenTier.jpegQuality)
    }
}
