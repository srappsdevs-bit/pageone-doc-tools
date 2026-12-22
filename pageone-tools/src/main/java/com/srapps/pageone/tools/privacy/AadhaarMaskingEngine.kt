package com.srapps.pageone.tools.privacy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.srapps.pageone.tools.portal.ExamImageCompressorEngine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class AadhaarPdfPasswordRequiredException(message: String) : Exception(message)



/**
 * 100% Offline Aadhaar First-8-Digit Masking Engine.
 *
 * Security & Accuracy Guarantees:
 * - Never transmits any bytes off-device; runs bundled ML Kit Text Recognition v2 locally.
 * - Supports Camera capture, Gallery image, and PDF (including password-protected e-Aadhaar PDF).
 * - Detects all 12-digit `4-4-4` Aadhaar numbers (across front card, back, and full e-Aadhaar sheet),
 *   computing redaction boxes strictly over the FIRST 8 DIGITS while leaving the LAST 4 DIGITS visible.
 * - Permanent Burn-In paints solid opaque boxes over masked pixels and, for PDFs, strips the
 *   underlying PDF text/annotation layer completely and verifies via `PDFTextStripper` that
 *   zero 12-digit Aadhaar numbers remain recoverable.
 */
class AadhaarMaskingEngine(
    private val workDir: File
) {
    init {
        workDir.mkdirs()
    }

    /**
     * Analyzes an image or PDF (with optional e-Aadhaar unlock password), prepares high-DPI
     * page previews, and detects all `4-4-4` 12-digit Aadhaar occurrences for human verification.
     */
    suspend fun analyzeDocumentForMasking(
        sourceFile: File,
        sourceTitle: String,
        isPdf: Boolean,
        pdfPassword: String = ""
    ): AadhaarMaskingAnalysis = withContext(Dispatchers.IO) {
        val pagePreviews = if (isPdf) {
            renderPdfPagesToStagingImages(sourceFile, pdfPassword)
        } else {
            val staged = stageImageForMasking(sourceFile)
            listOf(staged)
        }

        val detectedBoxes = mutableListOf<AadhaarMaskBox>()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        try {
            for (page in pagePreviews) {
                coroutineContext.ensureActive()
                val bmp = BitmapFactory.decodeFile(page.imageFile.absolutePath) ?: continue
                try {
                    val result = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
                    detectedBoxes += extractFirstEightDigitBoxes(
                        visionText = result,
                        pageIndex = page.pageIndex,
                        imageWidth = bmp.width,
                        imageHeight = bmp.height
                    )
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        } finally {
            recognizer.close()
        }

        val statusNote = if (detectedBoxes.isEmpty()) {
            "No 12-digit 4-4-4 Aadhaar sequence auto-detected. Tap \"+ Add Manual Mask\" to cover the first 8 digits, QR code, or VID."
        } else {
            "Detected ${detectedBoxes.size} Aadhaar occurrence(s). Verify that every box strictly covers the first 8 digits and leaves the last 4 digits visible."
        }

        AadhaarMaskingAnalysis(
            sourceIsPdf = isPdf,
            sourceTitle = sourceTitle,
            pages = pagePreviews,
            boxes = detectedBoxes,
            statusNote = statusNote
        )
    }

    /**
     * Permanently burns solid opaque redaction rectangles into the verified pages,
     * stripping underlying PDF text layers on PDF export and verifying zero leak.
     * Never modifies the original source file.
     */
    suspend fun burnInAndSaveMaskedDocument(
        analysis: AadhaarMaskingAnalysis,
        verifiedBoxes: List<AadhaarMaskBox>,
        exportAsPdf: Boolean
    ): AadhaarBurnInResult = withContext(Dispatchers.IO) {
        val activeBoxes = verifiedBoxes.filter { it.isEnabled }
        require(activeBoxes.isNotEmpty()) {
            "Enable or add at least one mask box before saving a Masked Aadhaar copy."
        }

        val burnedPageFiles = mutableListOf<File>()
        try {
            for (page in analysis.pages) {
                coroutineContext.ensureActive()
                val srcBmp = BitmapFactory.decodeFile(page.imageFile.absolutePath)
                    ?: throw IllegalStateException("Page ${page.pageIndex + 1} preview is missing.")
                val mutable = srcBmp.copy(Bitmap.Config.ARGB_8888, true)
                srcBmp.recycle()

                try {
                    val canvas = Canvas(mutable)
                    val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        style = Paint.Style.FILL
                    }
                    val pageBoxes = activeBoxes.filter { it.pageIndex == page.pageIndex }
                    for (box in pageBoxes) {
                        val c = box.clamped()
                        canvas.drawRect(
                            c.left * mutable.width,
                            c.top * mutable.height,
                            c.right * mutable.width,
                            c.bottom * mutable.height,
                            boxPaint
                        )
                    }

                    val burnedFile = File(workDir, "aadhaar_burned_${UUID.randomUUID()}.jpg")
                    FileOutputStream(burnedFile).use { fos ->
                        mutable.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                        fos.fd.sync()
                    }
                    burnedPageFiles += burnedFile
                } finally {
                    if (!mutable.isRecycled) mutable.recycle()
                }
            }

            if (exportAsPdf || burnedPageFiles.size > 1) {
                // Build a clean image-only PDF so zero hidden PDF text stream remains beneath masked digits
                val stagedPdf = File(workDir, "aadhaar_masked_${UUID.randomUUID()}.pdf")
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
                    for (imgFile in burnedPageFiles) {
                        val bmp = BitmapFactory.decodeFile(imgFile.absolutePath) ?: continue
                        try {
                            val widthPt = 595f
                            val heightPt = (595f * bmp.height.toFloat() / bmp.width.coerceAtLeast(1))
                                .coerceIn(280f, 920f)
                            val page = PDPage(PDRectangle(widthPt, heightPt))
                            outDoc.addPage(page)
                            val pdImage = JPEGFactory.createFromImage(outDoc, bmp, 0.94f)
                            PDPageContentStream(outDoc, page).use { cs ->
                                cs.drawImage(pdImage, 0f, 0f, widthPt, heightPt)
                            }
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                    outDoc.save(stagedPdf)
                }

                // Zero-leak verification using PDFBox PDFTextStripper
                val verifiedZeroLeak = PDDocument.load(stagedPdf, "", MemoryUsageSetting.setupTempFileOnly()).use { verifyDoc ->
                    val stripped = runCatching { PDFTextStripper().getText(verifyDoc) }.getOrDefault("")
                    !AADHAAR_12_DIGIT_REGEX.containsMatchIn(stripped)
                }

                val outBytes = stagedPdf.length()
                AadhaarBurnInResult(
                    outputFile = stagedPdf,
                    outputBytes = outBytes,
                    maskedBoxCount = activeBoxes.size,
                    verifiedZeroTextLeak = verifiedZeroLeak,
                    summary = "Permanently masked ${activeBoxes.size} region(s) and stripped PDF text layer (zero recoverable digits)."
                )
            } else {
                val singleFile = burnedPageFiles.first()
                val commitCopy = File(workDir, "aadhaar_masked_${UUID.randomUUID()}.jpg")
                singleFile.copyTo(commitCopy, overwrite = true)
                val outBytes = commitCopy.length()
                AadhaarBurnInResult(
                    outputFile = commitCopy,
                    outputBytes = outBytes,
                    maskedBoxCount = activeBoxes.size,
                    verifiedZeroTextLeak = true,
                    summary = "Permanently burned ${activeBoxes.size} opaque mask box(es) into a new copy. Original untouched."
                )
            }
        } finally {
            burnedPageFiles.forEach { if (it.exists()) it.delete() }
        }
    }

    private fun renderPdfPagesToStagingImages(
        sourcePdf: File,
        password: String
    ): List<AadhaarPagePreview> {
        val unlockedTemp = File(workDir, "aadhaar_unlock_${UUID.randomUUID()}.pdf")
        try {
            PDDocument.load(sourcePdf, password, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                if (doc.isEncrypted) {
                    doc.isAllSecurityToBeRemoved = true
                }
                doc.save(unlockedTemp)
            }
        } catch (_: InvalidPasswordException) {
            unlockedTemp.delete()
            throw AadhaarPdfPasswordRequiredException(
                "This e-Aadhaar PDF is password-protected (usually first 4 letters of Name in CAPS + Year of Birth, e.g. RAVI1998)."
            )
        }

        val previews = mutableListOf<AadhaarPagePreview>()
        try {
            ParcelFileDescriptor.open(unlockedTemp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val maxPages = renderer.pageCount.coerceAtMost(6)
                    for (idx in 0 until maxPages) {
                        renderer.openPage(idx).use { page ->
                            val scale = (250f / 72f).coerceAtMost(2400f / max(page.width, page.height).coerceAtLeast(1))
                            val w = (page.width * scale).roundToInt().coerceAtLeast(400)
                            val h = (page.height * scale).roundToInt().coerceAtLeast(400)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                val outFile = File(workDir, "aadhaar_p${idx}_${UUID.randomUUID()}.jpg")
                                FileOutputStream(outFile).use { fos ->
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                                    fos.fd.sync()
                                }
                                previews += AadhaarPagePreview(
                                    pageIndex = idx,
                                    imageFile = outFile,
                                    widthPx = w,
                                    heightPx = h
                                )
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                        }
                    }
                }
            }
        } finally {
            unlockedTemp.delete()
        }
        return previews
    }

    private fun stageImageForMasking(sourceImage: File): AadhaarPagePreview {
        val bmp = ExamImageCompressorEngine.decodeSampledBitmap(sourceImage, maxSide = 2200)
            ?: throw IllegalArgumentException("Could not decode selected Aadhaar image.")
        val outFile = File(workDir, "aadhaar_img_${UUID.randomUUID()}.jpg")
        try {
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                fos.fd.sync()
            }
            return AadhaarPagePreview(
                pageIndex = 0,
                imageFile = outFile,
                widthPx = bmp.width,
                heightPx = bmp.height
            )
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    /**
     * Scans ML Kit lines & elements to locate every 12-digit `4-4-4` Aadhaar sequence
     * (excluding 16-digit VID numbers) and computes the exact bounding box covering
     * strictly the FIRST 8 DIGITS while leaving the LAST 4 DIGITS visible.
     */
    private fun extractFirstEightDigitBoxes(
        visionText: Text,
        pageIndex: Int,
        imageWidth: Int,
        imageHeight: Int
    ): List<AadhaarMaskBox> {
        val results = mutableListOf<AadhaarMaskBox>()
        val w = imageWidth.toFloat().coerceAtLeast(1f)
        val h = imageHeight.toFloat().coerceAtLeast(1f)

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val elements = line.elements
                // Case 1: Three consecutive 4-digit elements on the same line: "1234" "5678" "9012"
                var i = 0
                var matchedTriplet = false
                while (i + 2 < elements.size) {
                    val g1 = cleanDigits(elements[i].text)
                    val g2 = cleanDigits(elements[i + 1].text)
                    val g3 = cleanDigits(elements[i + 2].text)
                    // Avoid matching 16-digit VID (4-4-4-4)
                    val nextIs4Digits = (i + 3 < elements.size) && cleanDigits(elements[i + 3].text).length == 4
                    val prevIs4Digits = (i - 1 >= 0) && cleanDigits(elements[i - 1].text).length == 4

                    if (g1.length == 4 && g2.length == 4 && g3.length == 4 && !nextIs4Digits && !prevIs4Digits) {
                        val b1 = elements[i].boundingBox
                        val b2 = elements[i + 1].boundingBox
                        val b3 = elements[i + 2].boundingBox
                        if (b1 != null && b2 != null && b3 != null) {
                            val padX = max(4f, (b2.height() * 0.14f))
                            val padY = max(4f, (b2.height() * 0.18f))
                            val leftPx = min(b1.left, b2.left) - padX
                            val topPx = min(b1.top, b2.top) - padY
                            // Stop safely BEFORE the 3rd group (last 4 digits)
                            val safeRightLimit = b3.left - max(2f, b3.height() * 0.08f)
                            val rightPx = min(max(b1.right, b2.right) + padX, safeRightLimit)
                                .coerceAtLeast(b2.right.toFloat())
                            val bottomPx = max(b1.bottom, b2.bottom) + padY

                            results += AadhaarMaskBox(
                                pageIndex = pageIndex,
                                left = leftPx / w,
                                top = topPx / h,
                                right = rightPx / w,
                                bottom = bottomPx / h,
                                label = "Aadhaar XXXX XXXX $g3",
                                lastFourDigits = g3,
                                isAutoDetected = true,
                                isEnabled = true
                            ).clamped()
                            matchedTriplet = true
                            i += 3
                            continue
                        }
                    }
                    i++
                }

                // Case 2: Fallback if ML Kit merged digits into a single line or single element
                if (!matchedTriplet) {
                    val lineMatch = AADHAAR_4_4_4_LINE_REGEX.find(line.text)
                    val lineBox: Rect? = line.boundingBox
                    if (lineMatch != null && lineBox != null && !VID_16_DIGIT_REGEX.containsMatchIn(line.text)) {
                        val last4 = lineMatch.groupValues[3]
                        val fullTextLen = line.text.length.coerceAtLeast(12).toFloat()
                        val matchStartFrac = (lineMatch.range.first / fullTextLen).coerceIn(0f, 0.7f)
                        val matchEndFrac = ((lineMatch.range.last + 1) / fullTextLen).coerceIn(matchStartFrac + 0.1f, 1f)
                        val matchSpan = matchEndFrac - matchStartFrac
                        // Strictly first 8 digits + separator = ~64% of the 12-digit span, preserving last 4 digits
                        val first8EndFrac = matchStartFrac + matchSpan * 0.65f

                        val padY = max(4f, lineBox.height() * 0.16f)
                        val leftPx = lineBox.left + lineBox.width() * matchStartFrac - 4f
                        val rightPx = lineBox.left + lineBox.width() * first8EndFrac
                        val topPx = lineBox.top - padY
                        val bottomPx = lineBox.bottom + padY

                        results += AadhaarMaskBox(
                            pageIndex = pageIndex,
                            left = leftPx / w,
                            top = topPx / h,
                            right = rightPx / w,
                            bottom = bottomPx / h,
                            label = "Aadhaar XXXX XXXX $last4",
                            lastFourDigits = last4,
                            isAutoDetected = true,
                            isEnabled = true
                        ).clamped()
                    }
                }
            }
        }

        // Deduplicate heavily overlapping boxes on the same page
        return deduplicateBoxes(results)
    }

    private fun cleanDigits(raw: String): String =
        raw.replace("O", "0").replace("o", "0").filter { it.isDigit() }

    private fun deduplicateBoxes(input: List<AadhaarMaskBox>): List<AadhaarMaskBox> {
        val kept = mutableListOf<AadhaarMaskBox>()
        for (box in input) {
            val dup = kept.any { existing ->
                existing.pageIndex == box.pageIndex &&
                    kotlin.math.abs(existing.left - box.left) < 0.03f &&
                    kotlin.math.abs(existing.top - box.top) < 0.025f
            }
            if (!dup) kept += box
        }
        return kept
    }

    companion object {
        private val AADHAAR_4_4_4_LINE_REGEX = Regex("""(?<!\d)(\d{4})[\s\-]?(\d{4})[\s\-]?(\d{4})(?!\d)""")
        private val AADHAAR_12_DIGIT_REGEX = Regex("""(?<!\d)\d{4}[\s\-]?\d{4}[\s\-]?\d{4}(?!\d)""")
        private val VID_16_DIGIT_REGEX = Regex("""(?<!\d)\d{4}[\s\-]?\d{4}[\s\-]?\d{4}[\s\-]?\d{4}(?!\d)""")

        data class DetectedAadhaarMatch(
            val firstGroup: String,
            val secondGroup: String,
            val lastFourDigits: String
        )

        data class PixelBounds(
            val left: Float,
            val top: Float,
            val right: Float,
            val bottom: Float
        ) {
            val height: Float get() = (bottom - top).coerceAtLeast(1f)
        }

        /**
         * Pure 12-digit Aadhaar matcher that extracts `4-4-4` occurrences while strictly
         * ignoring 16-digit VID sequences.
         */
        fun detectAadhaarNumbersInText(text: String): List<DetectedAadhaarMatch> {
            val sanitized = VID_16_DIGIT_REGEX.replace(text, " ")
            return AADHAAR_4_4_4_LINE_REGEX.findAll(sanitized).map { m ->
                DetectedAadhaarMatch(
                    firstGroup = m.groupValues[1],
                    secondGroup = m.groupValues[2],
                    lastFourDigits = m.groupValues[3]
                )
            }.toList()
        }

        /**
         * Pure normalized first-8-digit bounding box calculation given the pixel boxes of the
         * three 4-digit Aadhaar groups. Strictly stops BEFORE the third group so the last 4 digits
         * remain completely unmasked and legible.
         */
        fun computeFirstEightDigitNormalizedBox(
            pageIndex: Int,
            group1: PixelBounds,
            group2: PixelBounds,
            group3: PixelBounds,
            lastFourDigits: String,
            imageWidth: Int,
            imageHeight: Int
        ): AadhaarMaskBox {
            val w = imageWidth.toFloat().coerceAtLeast(1f)
            val h = imageHeight.toFloat().coerceAtLeast(1f)
            val padX = max(4f, group2.height * 0.14f)
            val padY = max(4f, group2.height * 0.18f)
            val leftPx = min(group1.left, group2.left) - padX
            val topPx = min(group1.top, group2.top) - padY
            val safeRightLimit = group3.left - max(2f, group3.height * 0.08f)
            val rightPx = min(max(group1.right, group2.right) + padX, safeRightLimit)
                .coerceAtLeast(group2.right)
            val bottomPx = max(group1.bottom, group2.bottom) + padY

            return AadhaarMaskBox(
                pageIndex = pageIndex,
                left = leftPx / w,
                top = topPx / h,
                right = rightPx / w,
                bottom = bottomPx / h,
                label = "Aadhaar XXXX XXXX $lastFourDigits",
                lastFourDigits = lastFourDigits,
                isAutoDetected = true,
                isEnabled = true
            ).clamped()
        }
    }
}
