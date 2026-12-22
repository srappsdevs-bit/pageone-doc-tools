package com.srapps.pageone.tools.portal

import java.io.File

enum class ExamPortalPreset(
    val id: String,
    val label: String,
    val isSignature: Boolean,
    val defaultWidthPx: Int,
    val defaultHeightPx: Int,
    val defaultTargetKb: Int,
    val physicalSpec: String
) {
    UPSC_PHOTO("upsc_photo", "UPSC Photo", false, 450, 450, 100, "350x350 to 550x550 px · 20-300 KB"),
    UPSC_SIGNATURE("upsc_signature", "UPSC Signature", true, 450, 450, 60, "350x350 to 550x550 px · 20-300 KB"),
    SSC_PHOTO("ssc_photo", "SSC Photo", false, 413, 531, 42, "3.5 x 4.5 cm (300 DPI) · 20-50 KB"),
    SSC_SIGNATURE("ssc_signature", "SSC Signature", true, 472, 236, 18, "4.0 x 2.0 cm · 10-20 KB"),
    IBPS_PHOTO("ibps_photo", "IBPS / Banking Photo", false, 200, 230, 40, "200 x 230 px · 20-50 KB"),
    IBPS_SIGNATURE("ibps_signature", "IBPS / Banking Signature", true, 140, 60, 16, "140 x 60 px · 10-20 KB"),
    PAN_PHOTO("pan_photo", "PAN Card Photo", false, 213, 213, 26, "213 x 213 px · <30 KB"),
    PAN_SIGNATURE("pan_signature", "PAN Card Signature", true, 400, 200, 45, "200-600 DPI · <60 KB"),
    PASSPORT_VISA("passport_visa", "Passport / Visa Photo", false, 413, 531, 180, "35 x 45 mm JPG"),
    CUSTOM("custom", "Custom KB / Pixels", false, 0, 0, 50, "Exact custom target KB and pixels")
}

enum class BatchOutputFormat(val label: String, val extension: String, val mimeType: String) {
    JPEG("Individual JPGs", "jpg", "image/jpeg"),
    PNG("Individual PNGs", "png", "image/png"),
    MERGED_PDF("Merged PDF", "pdf", "application/pdf")
}

data class ExamImageCompressResult(
    val outputFile: File,
    val originalBytes: Long,
    val outputBytes: Long,
    val targetKb: Int,
    val widthPx: Int,
    val heightPx: Int,
    val jpegQuality: Int,
    val metTarget: Boolean,
    val signatureBoostApplied: Boolean,
    val note: String
)
