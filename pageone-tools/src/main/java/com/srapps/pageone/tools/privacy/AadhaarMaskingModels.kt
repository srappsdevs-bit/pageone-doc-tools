package com.srapps.pageone.tools.privacy

import java.io.File
import java.util.UUID

data class AadhaarMaskBox(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val label: String,
    val lastFourDigits: String = "",
    val isAutoDetected: Boolean = true,
    val isEnabled: Boolean = true
) {
    fun clamped(): AadhaarMaskBox {
        val l = left.coerceIn(0f, 0.96f)
        val t = top.coerceIn(0f, 0.96f)
        val r = right.coerceIn((l + 0.03f).coerceAtMost(1f), 1f)
        val b = bottom.coerceIn((t + 0.02f).coerceAtMost(1f), 1f)
        return copy(left = l, top = t, right = r, bottom = b)
    }
}

data class AadhaarPagePreview(
    val pageIndex: Int,
    val imageFile: File,
    val widthPx: Int,
    val heightPx: Int
)

data class AadhaarMaskingAnalysis(
    val sourceIsPdf: Boolean,
    val sourceTitle: String,
    val pages: List<AadhaarPagePreview>,
    val boxes: List<AadhaarMaskBox>,
    val statusNote: String
)

data class AadhaarBurnInResult(
    val outputFile: File,
    val outputBytes: Long,
    val maskedBoxCount: Int,
    val verifiedZeroTextLeak: Boolean,
    val summary: String
)
