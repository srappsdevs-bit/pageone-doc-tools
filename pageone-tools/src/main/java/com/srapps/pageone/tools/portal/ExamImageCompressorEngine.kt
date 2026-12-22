package com.srapps.pageone.tools.portal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline Exam Photo & Signature Compressor + Parallel Batch Image Compressor.
 *
 * Features:
 * - Deterministic binary-search JPEG quality solver for exact KB limits (e.g., 15 KB, 20 KB, 50 KB, 100 KB).
 * - Exact pixel-dimension resizing (center-crop preserving aspect ratio) for UPSC, SSC, IBPS, PAN, Passport portals.
 * - Automatic Clean White Background + Dark Ink Boost filter for paper signatures photographed on mobile.
 * - Parallel batch compression (bounded concurrency of 3) exporting JPG, PNG, or merged PDF.
 */
class ExamImageCompressorEngine(
    private val workDir: File
) {
    init {
        workDir.mkdirs()
    }

    /**
     * Compresses a single photo or signature to exact optional pixel dimensions and exact target KB.
     */
    suspend fun compressForExamPortal(
        sourceFile: File,
        targetKb: Int,
        targetWidthPx: Int?,
        targetHeightPx: Int?,
        applySignatureBoost: Boolean
    ): ExamImageCompressResult = withContext(Dispatchers.IO) {
        val originalBytes = sourceFile.length().coerceAtLeast(1L)
        val clampedTargetKb = targetKb.coerceIn(5, 5000)
        val targetBytes = clampedTargetKb * 1024

        val decoded = decodeSampledBitmap(sourceFile, maxSide = 2200)
            ?: throw IllegalArgumentException("Unable to decode selected image.")

        var working: Bitmap = decoded
        try {
            if (applySignatureBoost) {
                val boosted = cleanSignatureToWhitePaperAndDarkInk(working)
                if (boosted !== working) {
                    working.recycle()
                    working = boosted
                }
            }

            // Resize to exact requested portal pixel dimensions using clean aspect-fill center crop
            val exactW = targetWidthPx?.takeIf { it in 40..4000 }
            val exactH = targetHeightPx?.takeIf { it in 40..4000 }
            if (exactW != null && exactH != null) {
                val resized = centerCropToExactSize(working, exactW, exactH, fillWhite = applySignatureBoost)
                if (resized !== working) {
                    working.recycle()
                    working = resized
                }
            }

            // Binary-search JPEG quality between 18..96 to sit right below targetBytes with maximum sharpness
            var bestBytes = compressJpegBytes(working, 92)
            var bestQuality = 92
            var finalWidth = working.width
            var finalHeight = working.height

            if (bestBytes.size > targetBytes) {
                var lo = 18
                var hi = 95
                var foundFit = false
                var fitBytes: ByteArray? = null
                var fitQuality = 18

                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val candidate = compressJpegBytes(working, mid)
                    if (candidate.size <= targetBytes) {
                        fitBytes = candidate
                        fitQuality = mid
                        foundFit = true
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }

                if (foundFit && fitBytes != null) {
                    bestBytes = fitBytes
                    bestQuality = fitQuality
                } else {
                    // Only scale down if exact pixel dimensions were NOT locked by user
                    val lockedPixels = exactW != null && exactH != null
                    if (!lockedPixels) {
                        var scaleFactor = 0.85f
                        var scaledBest = compressJpegBytes(working, 28)
                        var scaledQ = 28
                        while (scaledBest.size > targetBytes && scaleFactor >= 0.30f) {
                            val nw = (working.width * scaleFactor).roundToInt().coerceAtLeast(120)
                            val nh = (working.height * scaleFactor).roundToInt().coerceAtLeast(120)
                            val scaled = working.scale(nw, nh, filter = true)
                            try {
                                val probe = compressJpegBytes(scaled, 68)
                                if (probe.size <= targetBytes) {
                                    scaledBest = probe
                                    scaledQ = 68
                                    finalWidth = nw
                                    finalHeight = nh
                                    break
                                } else {
                                    val lowProbe = compressJpegBytes(scaled, 38)
                                    scaledBest = lowProbe
                                    scaledQ = 38
                                    finalWidth = nw
                                    finalHeight = nh
                                }
                            } finally {
                                if (!scaled.isRecycled) scaled.recycle()
                            }
                            scaleFactor *= 0.82f
                        }
                        bestBytes = scaledBest
                        bestQuality = scaledQ
                    } else {
                        bestBytes = compressJpegBytes(working, 18)
                        bestQuality = 18
                    }
                }
            }

            val stagedOut = File(workDir, "exam_${UUID.randomUUID()}.jpg")
            FileOutputStream(stagedOut).use { out ->
                out.write(bestBytes)
                out.fd.sync()
            }

            val metTarget = stagedOut.length() <= targetBytes
            val outKb = ((stagedOut.length() + 1023L) / 1024L).toInt().coerceAtLeast(1)
            val note = if (metTarget) {
                "Ready for portal upload: ${finalWidth}×${finalHeight} px · $outKb KB (JPEG Q$bestQuality)."
            } else {
                "Reached $outKb KB at locked ${finalWidth}×${finalHeight} px to preserve legibility."
            }

            ExamImageCompressResult(
                outputFile = stagedOut,
                originalBytes = originalBytes,
                outputBytes = stagedOut.length(),
                targetKb = clampedTargetKb,
                widthPx = finalWidth,
                heightPx = finalHeight,
                jpegQuality = bestQuality,
                metTarget = metTarget,
                signatureBoostApplied = applySignatureBoost,
                note = note
            )
        } finally {
            if (!working.isRecycled) working.recycle()
        }
    }

    data class BatchCompressFileResult(
        val outputFiles: List<File>,
        val totalOriginalBytes: Long,
        val totalOutputBytes: Long,
        val summaryText: String
    )

    suspend fun compressBatchImagesToFiles(
        sourceFiles: List<File>,
        useTargetKb: Boolean,
        targetKbPerImage: Int,
        qualityPercent: Int,
        outputFormat: BatchOutputFormat,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): BatchCompressFileResult = withContext(Dispatchers.IO) {
        require(sourceFiles.isNotEmpty()) { "Select at least 1 gallery image." }
        val totalOriginal = sourceFiles.sumOf { it.length() }
        val completedCount = AtomicInteger(0)
        val semaphore = Semaphore(permits = 3)

        val stagedOutputs: List<File> = coroutineScope {
            sourceFiles.mapIndexed { index, file ->
                async(Dispatchers.Default) {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        val out = compressSingleBatchFile(
                            sourceFile = file,
                            useTargetKb = useTargetKb,
                            targetKb = targetKbPerImage.coerceIn(15, 3000),
                            qualityPercent = qualityPercent.coerceIn(25, 95),
                            asPng = outputFormat == BatchOutputFormat.PNG
                        )
                        val done = completedCount.incrementAndGet()
                        onProgress(
                            (done.toFloat() / sourceFiles.size) * 0.85f,
                            "Compressed $done of ${sourceFiles.size} image(s)..."
                        )
                        index to out
                    }
                }
            }.awaitAll().sortedBy { it.first }.map { it.second }
        }

        val finalFiles = if (outputFormat == BatchOutputFormat.MERGED_PDF) {
            val mergedPdf = buildMergedImagePdf(stagedOutputs)
            stagedOutputs.forEach { it.delete() }
            listOf(mergedPdf)
        } else {
            stagedOutputs
        }
        val totalOutput = finalFiles.sumOf { it.length() }
        val savedKb = ((totalOutput + 1023L) / 1024L).toInt().coerceAtLeast(1)
        val origKb = ((totalOriginal + 1023L) / 1024L).toInt().coerceAtLeast(1)
        onProgress(1f, "Batch compression complete.")
        BatchCompressFileResult(
            outputFiles = finalFiles,
            totalOriginalBytes = totalOriginal,
            totalOutputBytes = totalOutput,
            summaryText = "Compressed ${sourceFiles.size} image(s): $origKb KB -> $savedKb KB (${outputFormat.label})."
        )
    }

    private fun compressSingleBatchFile(
        sourceFile: File,
        useTargetKb: Boolean,
        targetKb: Int,
        qualityPercent: Int,
        asPng: Boolean
    ): File {
        val bmp = decodeSampledBitmap(sourceFile, maxSide = 2000)
            ?: throw IllegalArgumentException("Could not decode ${sourceFile.name}")
        var working = bmp
        try {
            if (asPng) {
                val out = File(workDir, "batch_${UUID.randomUUID()}.png")
                FileOutputStream(out).use { fos ->
                    working.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    fos.fd.sync()
                }
                return out
            }

            val bytes = if (useTargetKb) {
                val targetBytes = targetKb * 1024
                var lo = 22
                var hi = 92
                var best = compressJpegBytes(working, 22)
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val probe = compressJpegBytes(working, mid)
                    if (probe.size <= targetBytes) {
                        best = probe
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                if (best.size > targetBytes && max(working.width, working.height) > 1000) {
                    val scale = 0.7f
                    val resized = working.scale(
                        (working.width * scale).roundToInt().coerceAtLeast(160),
                        (working.height * scale).roundToInt().coerceAtLeast(160),
                        filter = true
                    )
                    working.recycle()
                    working = resized
                    compressJpegBytes(working, 48)
                } else {
                    best
                }
            } else {
                compressJpegBytes(working, qualityPercent)
            }

            val out = File(workDir, "batch_${UUID.randomUUID()}.jpg")
            FileOutputStream(out).use { fos ->
                fos.write(bytes)
                fos.fd.sync()
            }
            return out
        } finally {
            if (!working.isRecycled) working.recycle()
        }
    }

    private fun buildMergedImagePdf(imageFiles: List<File>): File {
        val outFile = File(workDir, "batch_merged_${UUID.randomUUID()}.pdf")
        val pdfDoc = PdfDocument()
        try {
            val a4W = 595
            val a4H = 842
            val margin = 24f
            imageFiles.forEachIndexed { idx, file ->
                val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@forEachIndexed
                try {
                    val pageInfo = PdfDocument.PageInfo.Builder(a4W, a4H, idx + 1).create()
                    val page = pdfDoc.startPage(pageInfo)
                    val canvas = page.canvas
                    canvas.drawColor(Color.WHITE)

                    val availW = a4W - margin * 2f
                    val availH = a4H - margin * 2f
                    val scale = min(availW / bmp.width.coerceAtLeast(1), availH / bmp.height.coerceAtLeast(1))
                    val drawW = bmp.width * scale
                    val drawH = bmp.height * scale
                    val left = (a4W - drawW) / 2f
                    val top = (a4H - drawH) / 2f
                    canvas.drawBitmap(bmp, null, RectF(left, top, left + drawW, top + drawH), null)
                    pdfDoc.finishPage(page)
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            FileOutputStream(outFile).use { fos ->
                pdfDoc.writeTo(fos)
                fos.fd.sync()
            }
        } finally {
            pdfDoc.close()
        }
        return outFile
    }

    companion object {
        /**
         * Clean White Background + Dark Ink Boost for phone photos of handwritten signatures.
         * Automatically estimates paper background brightness and suppresses warm/gray shadows
         * to pure white (#FFFFFF) while deepening ink strokes for crisp portal readability.
         */
        fun cleanSignatureToWhitePaperAndDarkInk(source: Bitmap): Bitmap {
            val w = source.width
            val h = source.height
            val pixels = IntArray(w * h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)

            // Estimate paper luminance using the 82nd percentile histogram bin
            val hist = IntArray(256)
            for (p in pixels) {
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val luma = ((299 * r + 587 * g + 114 * b) / 1000).coerceIn(0, 255)
                hist[luma]++
            }
            val targetCount = (pixels.size * 0.80f).toInt()
            var acc = 0
            var paperLuma = 215
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= targetCount) {
                    paperLuma = i.coerceIn(135, 245)
                    break
                }
            }

            val whiteCutoff = (paperLuma * 0.88f).roundToInt().coerceIn(115, 228)
            val inkDarkenFloor = (whiteCutoff * 0.48f).roundToInt().coerceAtLeast(35)

            val outPixels = IntArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val luma = (299 * r + 587 * g + 114 * b) / 1000

                if (luma >= whiteCutoff) {
                    outPixels[i] = Color.WHITE
                } else {
                    // Normalize ink stroke contrast and preserve subtle blue/black pen hue
                    val t = ((luma - inkDarkenFloor).toFloat() / (whiteCutoff - inkDarkenFloor).coerceAtLeast(1))
                        .coerceIn(0f, 1f)
                    val boostedScale = 0.25f + t * 0.75f
                    val nr = (r * boostedScale * 0.72f).roundToInt().coerceIn(0, 255)
                    val ng = (g * boostedScale * 0.72f).roundToInt().coerceIn(0, 255)
                    val nb = (b * boostedScale * 0.80f).roundToInt().coerceIn(0, 255)
                    outPixels[i] = Color.rgb(nr, ng, nb)
                }
            }

            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPixels, 0, w, 0, 0, w, h)
            }
        }

        fun centerCropToExactSize(
            source: Bitmap,
            targetWidth: Int,
            targetHeight: Int,
            fillWhite: Boolean = false
        ): Bitmap {
            val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(if (fillWhite) Color.WHITE else Color.WHITE)

            val scale = if (fillWhite) {
                // For signatures, fit inside cleanly with white padding so no ink stroke is clipped
                min(targetWidth.toFloat() / source.width, targetHeight.toFloat() / source.height) * 0.94f
            } else {
                // For photos, fill frame cleanly without distortion
                max(targetWidth.toFloat() / source.width, targetHeight.toFloat() / source.height)
            }

            val drawW = source.width * scale
            val drawH = source.height * scale
            val left = (targetWidth - drawW) / 2f
            val top = (targetHeight - drawH) / 2f
            val matrix = Matrix().apply {
                postScale(scale, scale)
                postTranslate(left, top)
            }
            canvas.drawBitmap(source, matrix, null)
            return out
        }

        fun decodeSampledBitmap(file: File, maxSide: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeFile(file.absolutePath, opts)
        }

        fun compressJpegBytes(bitmap: Bitmap, quality: Int): ByteArray {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(15, 100), baos)
            return baos.toByteArray()
        }
    }
}
