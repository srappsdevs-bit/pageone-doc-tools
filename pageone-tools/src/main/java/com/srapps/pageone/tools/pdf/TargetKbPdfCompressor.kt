package com.srapps.pageone.tools.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Intelligent 100% Offline Target-KB PDF Compressor designed for Indian government
 * & exam portals (UPSC, SSC, IBPS, NEET, JEE, PAN, Passport, State portals).
 *
 * Pipeline:
 * - Step 1: Remove unused PDF objects, page thumbnails (`/Thumb`), XMP metadata,
 *   and verbose document info via PDFBox.
 * - Step 2: Adaptive binary-search compression over the quality/DPI ladder:
 *   DPI: 220 -> 180 -> 150 -> 120 -> 96 (guardrail min 90),
 *   JPEG Quality: 82 -> 70 -> 58 -> 45 -> 35 (guardrail min 32).
 *   Evaluates real output byte sizes at each pass and refines quality with binary search
 *   so the final PDF maximizes visual sharpness while staying at or under target KB.
 * - Step 3 (Legibility Guardrail): Never drops below `MIN_READABLE_DPI = 90` or
 *   `MIN_READABLE_QUALITY = 32`. If the document physically cannot fit without destroying
 *   text legibility, returns the cleanest legible result with an honest advisory tip.
 */
data class TargetKbPdfResult(
    val outputFile: File,
    val originalBytes: Long,
    val outputBytes: Long,
    val targetKb: Int,
    val metTarget: Boolean,
    val achievedDpi: Int,
    val achievedQuality: Int,
    val pageCount: Int,
    val reencodedImageCount: Int,
    val honestTip: String,
    val passLog: List<String>
) {
    val originalKb: Int get() = ((originalBytes + 1023L) / 1024L).toInt().coerceAtLeast(1)
    val outputKb: Int get() = ((outputBytes + 1023L) / 1024L).toInt().coerceAtLeast(1)
}

class TargetKbPdfCompressor(
    private val workDir: File
) {
    init {
        workDir.mkdirs()
    }
    private data class CompressionTier(
        val dpi: Int,
        val jpegQuality: Int,
        val label: String
    )

    private val compressionLadder: List<CompressionTier> = listOf(
        CompressionTier(dpi = 220, jpegQuality = 82, label = "220 DPI · Q82"),
        CompressionTier(dpi = 180, jpegQuality = 70, label = "180 DPI · Q70"),
        CompressionTier(dpi = 150, jpegQuality = 58, label = "150 DPI · Q58"),
        CompressionTier(dpi = 120, jpegQuality = 45, label = "120 DPI · Q45"),
        CompressionTier(dpi = 96, jpegQuality = 35, label = "96 DPI · Q35"),
        CompressionTier(dpi = MIN_READABLE_DPI, jpegQuality = MIN_READABLE_QUALITY, label = "90 DPI · Q32 (Legibility Floor)")
    )

    /**
     * Runs the smart compression search against a working copy and returns a staged preview result.
     * The user can inspect the live Before vs After Zoom Preview before committing to Library.
     */
    suspend fun compressToTargetKbPreview(
        sourceFile: File,
        targetKb: Int,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): TargetKbPdfResult = withContext(Dispatchers.IO) {
        val clampedTargetKb = targetKb.coerceIn(20, 25_000)
        val targetBytes = clampedTargetKb * 1024L
        val originalBytes = sourceFile.length().coerceAtLeast(1L)
        val workingCopy = File(workDir, "work_${UUID.randomUUID()}.pdf").also { sourceFile.copyTo(it, overwrite = true) }
        val passLog = mutableListOf<String>()

        var bestPassFile: File? = null
        var bestPassBytes = Long.MAX_VALUE
        var bestPassDpi = 220
        var bestPassQuality = 82
        var bestReencodedCount = 0
        var pageCount = 1

        try {
            // Step 1: Structure & metadata cleanup pass (lossless first)
            onProgress(0.10f, "Step 1: Removing unused PDF objects, thumbnails & metadata...")
            val cleanResult = runMetadataAndObjectCleanup(workingCopy)
            pageCount = cleanResult.pageCount
            passLog += "Cleanup pass: ${formatKb(cleanResult.file.length())} (${cleanResult.pageCount} page(s))"

            if (cleanResult.file.length() <= targetBytes) {
                onProgress(1f, "Target ${clampedTargetKb} KB achieved via lossless cleanup!")
                return@withContext TargetKbPdfResult(
                    outputFile = cleanResult.file,
                    originalBytes = originalBytes,
                    outputBytes = cleanResult.file.length(),
                    targetKb = clampedTargetKb,
                    metTarget = true,
                    achievedDpi = 300,
                    achievedQuality = 100,
                    pageCount = pageCount,
                    reencodedImageCount = 0,
                    honestTip = "Target achieved with zero image degradation by stripping unused PDF objects and metadata.",
                    passLog = passLog
                )
            }

            bestPassFile = cleanResult.file
            bestPassBytes = cleanResult.file.length()

            // Step 2: Binary search over the DPI/Quality ladder to find the highest-quality tier <= targetBytes
            var lo = 0
            var hi = compressionLadder.lastIndex
            var passingTierIdx = -1
            var passCounter = 0

            while (lo <= hi) {
                coroutineContext.ensureActive()
                val mid = (lo + hi) ushr 1
                val tier = compressionLadder[mid]
                passCounter++
                onProgress(
                    (0.18f + passCounter * 0.14f).coerceAtMost(0.76f),
                    "Testing ${tier.label} (pass $passCounter)..."
                )

                val candidate = runReencodePass(
                    sourcePdf = workingCopy,
                    targetDpi = tier.dpi,
                    jpegQuality = tier.jpegQuality
                )
                val size = candidate.file.length()
                passLog += "${tier.label} -> ${formatKb(size)}"

                if (size < bestPassBytes && passingTierIdx == -1) {
                    bestPassFile?.delete()
                    bestPassFile = candidate.file
                    bestPassBytes = size
                    bestPassDpi = tier.dpi
                    bestPassQuality = tier.jpegQuality
                    bestReencodedCount = candidate.reencodedCount
                }

                if (size <= targetBytes) {
                    // This tier fits! Keep it as best valid fit and try higher-quality (lower index) tiers.
                    if (bestPassFile != candidate.file) {
                        bestPassFile?.delete()
                        bestPassFile = candidate.file
                    }
                    bestPassBytes = size
                    bestPassDpi = tier.dpi
                    bestPassQuality = tier.jpegQuality
                    bestReencodedCount = candidate.reencodedCount
                    passingTierIdx = mid
                    hi = mid - 1
                } else {
                    if (bestPassFile != candidate.file) {
                        candidate.file.delete()
                    }
                    lo = mid + 1
                }
            }

            // Step 2b: If we found a passing tier (not the very top tier), refine JPEG quality upward
            // between passingTier and the next higher tier so we use the available KB budget for crispness.
            if (passingTierIdx > 0) {
                val passTier = compressionLadder[passingTierIdx]
                val upperTier = compressionLadder[passingTierIdx - 1]
                var qLo = passTier.jpegQuality + 1
                var qHi = (upperTier.jpegQuality - 1).coerceAtLeast(qLo)
                var refineTries = 0

                while (qLo <= qHi && refineTries < 2) {
                    coroutineContext.ensureActive()
                    val qMid = (qLo + qHi) ushr 1
                    refineTries++
                    onProgress(
                        (0.78f + refineTries * 0.08f).coerceAtMost(0.94f),
                        "Refining sharpness at ${passTier.dpi} DPI · Q$qMid..."
                    )
                    val refined = runReencodePass(
                        sourcePdf = workingCopy,
                        targetDpi = passTier.dpi,
                        jpegQuality = qMid
                    )
                    val rSize = refined.file.length()
                    passLog += "Refine ${passTier.dpi} DPI · Q$qMid -> ${formatKb(rSize)}"
                    if (rSize <= targetBytes) {
                        bestPassFile?.delete()
                        bestPassFile = refined.file
                        bestPassBytes = rSize
                        bestPassDpi = passTier.dpi
                        bestPassQuality = qMid
                        bestReencodedCount = refined.reencodedCount
                        qLo = qMid + 1
                    } else {
                        refined.file.delete()
                        qHi = qMid - 1
                    }
                }
            }

            // If embedded image re-encoding couldn't shrink a vector/hybrid heavy PDF to target,
            // try one controlled rasterized fallback strictly respecting the legibility floor (90 DPI / Q32)
            // only if it actually produces a smaller file.
            if (bestPassBytes > targetBytes && bestReencodedCount == 0) {
                onProgress(0.88f, "Checking compact legible raster pass (min $MIN_READABLE_DPI DPI)...")
                val rasterFallback = runLegibleRasterFallback(
                    sourcePdf = workingCopy,
                    dpi = MIN_READABLE_DPI,
                    jpegQuality = 42
                )
                if (rasterFallback != null) {
                    val rSize = rasterFallback.length()
                    passLog += "Compact legible pass ($MIN_READABLE_DPI DPI · Q42) -> ${formatKb(rSize)}"
                    if (rSize < bestPassBytes) {
                        bestPassFile?.delete()
                        bestPassFile = rasterFallback
                        bestPassBytes = rSize
                        bestPassDpi = MIN_READABLE_DPI
                        bestPassQuality = 42
                    } else {
                        rasterFallback.delete()
                    }
                }
            }

            val finalFile = bestPassFile
                ?: throw IllegalStateException("Compression did not produce a valid PDF output.")
            val metTarget = bestPassBytes <= targetBytes
            val achievedKb = ((bestPassBytes + 1023L) / 1024L).toInt().coerceAtLeast(1)

            val honestTip = if (metTarget) {
                "Target ${clampedTargetKb} KB met at ${bestPassDpi} DPI (JPEG Q$bestPassQuality). Inspect the zoom preview to confirm text sharpness."
            } else {
                "Achieved $achievedKb KB at the legibility floor ($MIN_READABLE_DPI DPI / Q$MIN_READABLE_QUALITY) to keep text sharp and readable; split pages if the portal strictly requires <${clampedTargetKb} KB."
            }

            onProgress(1f, if (metTarget) "Target achieved ($achievedKb KB)." else "Best legible size ready ($achievedKb KB).")
            TargetKbPdfResult(
                outputFile = finalFile,
                originalBytes = originalBytes,
                outputBytes = bestPassBytes,
                targetKb = clampedTargetKb,
                metTarget = metTarget,
                achievedDpi = bestPassDpi,
                achievedQuality = bestPassQuality,
                pageCount = pageCount,
                reencodedImageCount = bestReencodedCount,
                honestTip = honestTip,
                passLog = passLog
            )
        } catch (t: Throwable) {
            bestPassFile?.delete()
            throw t
        } finally {
            workingCopy.delete()
        }
    }

    /**
     * Renders a single page of a PDF file to a crisp Bitmap for the Before vs After Zoom Preview.
     */
    suspend fun renderPreviewBitmap(
        pdfFile: File,
        pageIndex: Int,
        maxDimensionPx: Int = 1400
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pdfFile.length() == 0L) return@withContext null
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount <= 0) return@withContext null
                val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(safeIdx).use { page ->
                    val scale = (maxDimensionPx.toFloat() / max(page.width, page.height).coerceAtLeast(1))
                        .coerceIn(0.6f, 2.5f)
                    val outW = (page.width * scale).roundToInt().coerceAtLeast(120)
                    val outH = (page.height * scale).roundToInt().coerceAtLeast(120)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }
    }

    private data class CleanupPassResult(
        val file: File,
        val pageCount: Int
    )

    private fun runMetadataAndObjectCleanup(sourcePdf: File): CleanupPassResult {
        val outFile = File(workDir, "clean_${UUID.randomUUID()}.pdf")
        var pages = 1
        PDDocument.load(sourcePdf, "", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            pages = doc.numberOfPages.coerceAtLeast(1)
            stripUnusedPdfOverhead(doc)
            doc.save(outFile)
        }
        return CleanupPassResult(file = outFile, pageCount = pages)
    }

    private data class ReencodePassResult(
        val file: File,
        val reencodedCount: Int
    )

    private fun runReencodePass(
        sourcePdf: File,
        targetDpi: Int,
        jpegQuality: Int
    ): ReencodePassResult {
        val safeDpi = targetDpi.coerceAtLeast(MIN_READABLE_DPI)
        val safeQuality = jpegQuality.coerceIn(MIN_READABLE_QUALITY, 92)
        val outFile = File(workDir, "pass_${safeDpi}_${safeQuality}_${UUID.randomUUID()}.pdf")
        var reencodedImages = 0

        PDDocument.load(sourcePdf, "", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            stripUnusedPdfOverhead(doc)
            val seenCosObjects = mutableSetOf<Any>()

            for (pageIndex in 0 until doc.numberOfPages) {
                val page = doc.getPage(pageIndex)
                val pageBox = page.cropBox ?: page.mediaBox ?: PDRectangle.A4
                // Compute max image pixel budget from page physical inches * targetDpi
                val pageMaxInches = max(pageBox.width, pageBox.height) / 72f
                val maxImageDimPx = (pageMaxInches * safeDpi)
                    .roundToInt()
                    .coerceIn(720, 2600)

                val resources = page.resources ?: continue
                for (name in resources.xObjectNames) {
                    val xObj = runCatching { resources.getXObject(name) }.getOrNull() ?: continue
                    if (xObj is PDImageXObject && seenCosObjects.add(xObj.cosObject)) {
                        val rawBitmap = runCatching { xObj.image }.getOrNull() ?: continue
                        var scaled: Bitmap? = null
                        try {
                            val maxSide = max(rawBitmap.width, rawBitmap.height).coerceAtLeast(1)
                            val scale = (maxImageDimPx.toFloat() / maxSide).coerceAtMost(1f)
                            val targetBmp = if (scale < 0.98f) {
                                val nw = (rawBitmap.width * scale).roundToInt().coerceAtLeast(64)
                                val nh = (rawBitmap.height * scale).roundToInt().coerceAtLeast(64)
                                Bitmap.createScaledBitmap(rawBitmap, nw, nh, true).also { scaled = it }
                            } else {
                                rawBitmap
                            }
                            val reencoded = JPEGFactory.createFromImage(doc, targetBmp, safeQuality / 100f)
                            resources.put(name, reencoded)
                            reencodedImages++
                        } catch (_: Throwable) {
                            // Preserve exotic/masked images intact instead of risking corruption
                        } finally {
                            scaled?.takeIf { !it.isRecycled }?.recycle()
                            if (!rawBitmap.isRecycled) rawBitmap.recycle()
                        }
                    }
                }
            }

            doc.save(outFile)
        }
        return ReencodePassResult(file = outFile, reencodedCount = reencodedImages)
    }

    private fun runLegibleRasterFallback(
        sourcePdf: File,
        dpi: Int,
        jpegQuality: Int
    ): File? {
        val safeDpi = dpi.coerceAtLeast(MIN_READABLE_DPI)
        val safeQuality = jpegQuality.coerceIn(MIN_READABLE_QUALITY, 85)
        val outFile = File(workDir, "raster_${UUID.randomUUID()}.pdf")
        return runCatching {
            ParcelFileDescriptor.open(sourcePdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { outDoc ->
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { page ->
                                val widthPt = page.width.toFloat().coerceAtLeast(72f)
                                val heightPt = page.height.toFloat().coerceAtLeast(72f)
                                val scale = safeDpi / 72f
                                val pxW = (widthPt * scale).roundToInt().coerceIn(320, 2200)
                                val pxH = (heightPt * scale).roundToInt().coerceIn(320, 2800)

                                val bmp = Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888)
                                try {
                                    Canvas(bmp).drawColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    val pdPage = PDPage(PDRectangle(widthPt, heightPt))
                                    outDoc.addPage(pdPage)
                                    val imgObj = JPEGFactory.createFromImage(outDoc, bmp, safeQuality / 100f)
                                    PDPageContentStream(outDoc, pdPage).use { cs ->
                                        cs.drawImage(imgObj, 0f, 0f, widthPt, heightPt)
                                    }
                                } finally {
                                    if (!bmp.isRecycled) bmp.recycle()
                                }
                            }
                        }
                        outDoc.save(outFile)
                    }
                }
            }
            outFile
        }.onFailure {
            outFile.delete()
        }.getOrNull()
    }

    private fun stripUnusedPdfOverhead(doc: PDDocument) {
        doc.documentInformation = PDDocumentInformation()
        doc.documentCatalog.metadata = null
        doc.documentCatalog.cosObject.removeItem(COSName.PIECE_INFO)
        doc.documentCatalog.cosObject.removeItem(COSName.STRUCT_TREE_ROOT)
        for (i in 0 until doc.numberOfPages) {
            val pageDict = doc.getPage(i).cosObject
            pageDict.removeItem(COSName.getPDFName("Thumb"))
            pageDict.removeItem(COSName.PIECE_INFO)
        }
    }

    private fun formatKb(bytes: Long): String {
        val kb = ((bytes + 1023L) / 1024L).coerceAtLeast(1L)
        return "$kb KB"
    }

    companion object {
        const val MIN_READABLE_DPI = 90
        const val MIN_READABLE_QUALITY = 32

        data class LadderSpec(
            val dpi: Int,
            val jpegQuality: Int,
            val label: String
        )

        data class LadderSearchResult(
            val chosenTier: LadderSpec,
            val achievedBytes: Long,
            val metTarget: Boolean,
            val evaluations: Int
        )

        val DEFAULT_LADDER: List<LadderSpec> = listOf(
            LadderSpec(dpi = 220, jpegQuality = 82, label = "220 DPI · Q82"),
            LadderSpec(dpi = 180, jpegQuality = 70, label = "180 DPI · Q70"),
            LadderSpec(dpi = 150, jpegQuality = 58, label = "150 DPI · Q58"),
            LadderSpec(dpi = 120, jpegQuality = 45, label = "120 DPI · Q45"),
            LadderSpec(dpi = 96, jpegQuality = 35, label = "96 DPI · Q35"),
            LadderSpec(dpi = MIN_READABLE_DPI, jpegQuality = MIN_READABLE_QUALITY, label = "90 DPI · Q32 (Legibility Floor)")
        )

        /**
         * Pure binary-search convergence solver over [ladder] (ordered highest quality -> smallest size).
         * Returns the highest-quality tier whose output bytes are <= [targetBytes], or the legibility
         * floor tier if even the lowest legible setting exceeds [targetBytes].
         */
        fun solveLadderBinarySearch(
            targetBytes: Long,
            ladder: List<LadderSpec> = DEFAULT_LADDER,
            measureBytesForTier: (LadderSpec) -> Long
        ): LadderSearchResult {
            require(ladder.isNotEmpty()) { "Compression ladder cannot be empty" }
            var lo = 0
            var hi = ladder.lastIndex
            var bestPassingTier: LadderSpec? = null
            var bestPassingBytes = Long.MAX_VALUE
            var smallestSeenTier = ladder.last()
            var smallestSeenBytes = Long.MAX_VALUE
            var evaluations = 0

            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val tier = ladder[mid]
                val size = measureBytesForTier(tier)
                evaluations++

                if (size < smallestSeenBytes) {
                    smallestSeenBytes = size
                    smallestSeenTier = tier
                }

                if (size <= targetBytes) {
                    bestPassingTier = tier
                    bestPassingBytes = size
                    hi = mid - 1
                } else {
                    lo = mid + 1
                }
            }

            return if (bestPassingTier != null) {
                LadderSearchResult(
                    chosenTier = bestPassingTier,
                    achievedBytes = bestPassingBytes,
                    metTarget = true,
                    evaluations = evaluations
                )
            } else {
                LadderSearchResult(
                    chosenTier = smallestSeenTier,
                    achievedBytes = smallestSeenBytes,
                    metTarget = false,
                    evaluations = evaluations
                )
            }
        }
    }
}
