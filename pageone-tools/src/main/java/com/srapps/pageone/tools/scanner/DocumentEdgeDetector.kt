package com.srapps.pageone.tools.scanner

import android.graphics.BitmapFactory
import android.media.ExifInterface
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Real-time throttled (~7 fps) OpenCV document quadrilateral detector for CameraX ImageAnalysis,
 * plus single-image edge detection for captured photos and gallery imports.
 */
class DocumentEdgeAnalyzer(
    private val minFrameIntervalMs: Long = 140L,
    private val onQuadDetected: (QuadCorners?) -> Unit
) : ImageAnalysis.Analyzer {

    @Volatile
    private var lastAnalyzedTimestampMs: Long = 0L

    override fun analyze(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastAnalyzedTimestampMs < minFrameIntervalMs || !OpenCvInitializer.ensureInitialized()) {
            imageProxy.close()
            return
        }
        lastAnalyzedTimestampMs = now

        var grayMat: Mat? = null
        try {
            grayMat = extractLuminanceMat(imageProxy)
            val rotation = imageProxy.imageInfo.rotationDegrees
            val quad = DocumentEdgeDetector.detectLargestDocumentQuad(
                grayMat = grayMat,
                rotationDegrees = rotation
            )
            onQuadDetected(quad)
        } catch (_: Throwable) {
            onQuadDetected(null)
        } finally {
            grayMat?.release()
            imageProxy.close()
        }
    }

    private fun extractLuminanceMat(imageProxy: ImageProxy): Mat {
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        val width = imageProxy.width
        val height = imageProxy.height
        val rowStride = plane.rowStride

        val mat = Mat(height, width, CvType.CV_8UC1)
        if (rowStride == width) {
            val bytes = ByteArray(width * height)
            buffer.rewind()
            buffer.get(bytes)
            mat.put(0, 0, bytes)
        } else {
            val rowBuffer = ByteArray(rowStride)
            val packed = ByteArray(width * height)
            buffer.rewind()
            for (row in 0 until height) {
                val remaining = buffer.remaining()
                val toRead = minOf(rowStride, remaining)
                buffer.get(rowBuffer, 0, toRead)
                System.arraycopy(rowBuffer, 0, packed, row * width, minOf(width, toRead))
            }
            mat.put(0, 0, packed)
        }
        return mat
    }
}

object DocumentEdgeDetector {

    fun detectEdgesFromFile(imageFile: File, rotationDegrees: Int? = null): QuadCorners {
        if (!OpenCvInitializer.ensureInitialized() || !imageFile.exists()) {
            return QuadCorners.DEFAULT_DOCUMENT
        }
        val effectiveRotation = rotationDegrees ?: readExifRotationDegrees(imageFile)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
        val maxSide = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sampleSize = 1
        while (maxSide / sampleSize > 960) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath, decodeOpts)
            ?: return QuadCorners.DEFAULT_DOCUMENT

        val rgba = Mat()
        val gray = Mat()
        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            detectLargestDocumentQuad(gray, effectiveRotation) ?: QuadCorners.DEFAULT_DOCUMENT
        } catch (_: Throwable) {
            QuadCorners.DEFAULT_DOCUMENT
        } finally {
            gray.release()
            rgba.release()
            bitmap.recycle()
        }
    }

    private fun readExifRotationDegrees(file: File): Int = runCatching {
        val exif = ExifInterface(file.absolutePath)
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private data class ScoredQuad(
        val corners: QuadCorners,
        val score: Double
    )

    /**
     * Multi-pass OpenCV quadrilateral detector:
     * 1) Morphological close removes inner text/QR/stamps before Canny edge detection.
     * 2) Otsu brightness threshold isolates light documents on darker surfaces.
     * 3) Low-threshold Canny fallback handles soft shadows/low contrast.
     * Evaluates convex hulls across multiple approxPolyDP epsilons and picks the highest-scoring
     * rectangular document quad.
     */
    fun detectLargestDocumentQuad(
        grayMat: Mat,
        rotationDegrees: Int = 0
    ): QuadCorners? {
        val srcWidth = grayMat.cols()
        val srcHeight = grayMat.rows()
        if (srcWidth < 64 || srcHeight < 64) return null

        val targetMax = 480.0
        val scale = (targetMax / max(srcWidth, srcHeight).toDouble()).coerceAtMost(1.0)
        val smallW = (srcWidth * scale).toInt().coerceAtLeast(32)
        val smallH = (srcHeight * scale).toInt().coerceAtLeast(32)

        val resized = Mat()
        val morphClosed = Mat()
        val blurred = Mat()
        val blurredSoft = Mat()
        val cannyPrimary = Mat()
        val cannySoft = Mat()
        val otsuBin = Mat()
        val otsuClosed = Mat()
        val otsuOpened = Mat()
        val closeKernel9 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        val closeKernel11 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(11.0, 11.0))
        val openKernel7 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(7.0, 7.0))
        val dilateKernel5 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        val dilateKernel7 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(7.0, 7.0))

        try {
            Imgproc.resize(grayMat, resized, Size(smallW.toDouble(), smallH.toDouble()))

            // Suppress internal document text, seals, and QR codes so outer paper boundary dominates
            Imgproc.morphologyEx(resized, morphClosed, Imgproc.MORPH_CLOSE, closeKernel9)
            Imgproc.GaussianBlur(morphClosed, blurred, Size(5.0, 5.0), 0.0)
            Imgproc.Canny(blurred, cannyPrimary, 45.0, 135.0)
            Imgproc.dilate(cannyPrimary, cannyPrimary, dilateKernel5)

            // Pass 2: Otsu bright-paper mask (very strong for paper on dark tables/desks)
            Imgproc.threshold(blurred, otsuBin, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            Imgproc.morphologyEx(otsuBin, otsuClosed, Imgproc.MORPH_CLOSE, closeKernel11)
            Imgproc.morphologyEx(otsuClosed, otsuOpened, Imgproc.MORPH_OPEN, openKernel7)

            // Pass 3: Soft Canny fallback for low-contrast lighting
            Imgproc.GaussianBlur(morphClosed, blurredSoft, Size(7.0, 7.0), 0.0)
            Imgproc.Canny(blurredSoft, cannySoft, 25.0, 85.0)
            Imgproc.dilate(cannySoft, cannySoft, dilateKernel7)

            val candidates = mutableListOf<ScoredQuad>()
            findQuadCandidatesFromBinary(
                binaryMat = cannyPrimary,
                smallW = smallW,
                smallH = smallH,
                rotationDegrees = rotationDegrees,
                strategyWeight = 1.05,
                out = candidates
            )
            findQuadCandidatesFromBinary(
                binaryMat = otsuOpened,
                smallW = smallW,
                smallH = smallH,
                rotationDegrees = rotationDegrees,
                strategyWeight = 1.00,
                out = candidates
            )
            if (candidates.isEmpty()) {
                findQuadCandidatesFromBinary(
                    binaryMat = cannySoft,
                    smallW = smallW,
                    smallH = smallH,
                    rotationDegrees = rotationDegrees,
                    strategyWeight = 0.92,
                    out = candidates
                )
            }

            return candidates.maxByOrNull { it.score }?.corners
        } finally {
            dilateKernel7.release()
            dilateKernel5.release()
            openKernel7.release()
            closeKernel11.release()
            closeKernel9.release()
            otsuOpened.release()
            otsuClosed.release()
            otsuBin.release()
            cannySoft.release()
            cannyPrimary.release()
            blurredSoft.release()
            blurred.release()
            morphClosed.release()
            resized.release()
        }
    }

    private fun findQuadCandidatesFromBinary(
        binaryMat: Mat,
        smallW: Int,
        smallH: Int,
        rotationDegrees: Int,
        strategyWeight: Double,
        out: MutableList<ScoredQuad>
    ) {
        val hierarchy = Mat()
        val contours = mutableListOf<MatOfPoint>()
        try {
            Imgproc.findContours(
                binaryMat,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            val frameArea = smallW.toDouble() * smallH.toDouble()
            val minArea = frameArea * 0.12
            val maxArea = frameArea * 0.96

            val topContours = contours
                .sortedByDescending { Imgproc.contourArea(it) }
                .take(8)

            for (contour in topContours) {
                val rawArea = Imgproc.contourArea(contour)
                if (rawArea < minArea || rawArea > maxArea) continue

                val hullIndices = MatOfInt()
                val hullPointList = mutableListOf<Point>()
                try {
                    Imgproc.convexHull(contour, hullIndices)
                    val contourPts = contour.toArray()
                    val indices = hullIndices.toArray()
                    for (idx in indices) {
                        if (idx in contourPts.indices) {
                            hullPointList += contourPts[idx]
                        }
                    }
                } finally {
                    hullIndices.release()
                }
                if (hullPointList.size < 4) continue

                val hullMat = MatOfPoint(*hullPointList.toTypedArray())
                val hull2f = MatOfPoint2f(*hullPointList.toTypedArray())
                val approx = MatOfPoint2f()
                val approxInt = MatOfPoint()
                try {
                    val hullArea = Imgproc.contourArea(hullMat)
                    if (hullArea < minArea || hullArea > maxArea) continue
                    // Skip fragmented/hollow shapes
                    val solidity = rawArea / hullArea.coerceAtLeast(1.0)
                    if (solidity < 0.72) continue

                    val minRectArea = Imgproc.minAreaRect(hull2f).size.area().coerceAtLeast(1.0)
                    val rectangularity = (hullArea / minRectArea).coerceIn(0.0, 1.0)
                    if (rectangularity < 0.65) continue

                    val peri = Imgproc.arcLength(hull2f, true)
                    var quadPts: Array<Point>? = null
                    val epsilons = doubleArrayOf(0.018, 0.025, 0.035, 0.05, 0.07)
                    for (eps in epsilons) {
                        Imgproc.approxPolyDP(hull2f, approx, eps * peri, true)
                        val pts = approx.toArray()
                        if (pts.size == 4) {
                            approxInt.fromArray(*pts)
                            if (Imgproc.isContourConvex(approxInt)) {
                                quadPts = pts
                                break
                            }
                        }
                    }

                    if (quadPts != null && isReasonableDocumentQuad(quadPts, smallW, smallH)) {
                        val normalized = quadPts.map { pt ->
                            rotateNormalizedPoint(
                                x = (pt.x / smallW.toDouble()).toFloat(),
                                y = (pt.y / smallH.toDouble()).toFloat(),
                                rotationDegrees = rotationDegrees
                            )
                        }
                        val ordered = orderQuadPoints(normalized)
                        val areaRatio = (hullArea / frameArea).coerceIn(0.0, 1.0)
                        // Favor clear documents (20%..90%) with strong rectangularity
                        val borderTouchCount = quadPts.count { pt ->
                            pt.x <= 2.0 || pt.y <= 2.0 || pt.x >= smallW - 3.0 || pt.y >= smallH - 3.0
                        }
                        val borderPenalty = if (borderTouchCount >= 3 && areaRatio > 0.90) 0.75 else 1.0
                        val score = areaRatio * rectangularity * strategyWeight * borderPenalty
                        out += ScoredQuad(corners = ordered, score = score)
                    }
                } finally {
                    approxInt.release()
                    approx.release()
                    hull2f.release()
                    hullMat.release()
                }
            }
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }

    private fun isReasonableDocumentQuad(
        pts: Array<Point>,
        frameW: Int,
        frameH: Int
    ): Boolean {
        if (pts.size != 4) return false
        val minEdge = min(frameW, frameH) * 0.14
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val bcx = c.x - b.x
            val bcy = c.y - b.y
            val len1 = hypot(abx, aby)
            val len2 = hypot(bcx, bcy)
            if (len1 < minEdge || len2 < minEdge) return false

            // Reject severely skewed triangles/bowties: interior angle cosine between [-0.60, 0.60]
            val dot = (-abx * bcx) + (-aby * bcy)
            val cosAngle = dot / (len1 * len2)
            if (abs(cosAngle) > 0.60) return false
        }
        return true
    }

    private fun rotateNormalizedPoint(
        x: Float,
        y: Float,
        rotationDegrees: Int
    ): NormalizedPoint {
        val norm = ((rotationDegrees % 360) + 360) % 360
        return when (norm) {
            90 -> NormalizedPoint(1f - y, x)
            180 -> NormalizedPoint(1f - x, 1f - y)
            270 -> NormalizedPoint(y, 1f - x)
            else -> NormalizedPoint(x, y)
        }.clamped()
    }

    private fun orderQuadPoints(points: List<NormalizedPoint>): QuadCorners {
        val topLeft = points.minBy { it.x + it.y }
        val bottomRight = points.maxBy { it.x + it.y }
        val remaining = points.filterNot { it == topLeft || it == bottomRight }
        val topRight: NormalizedPoint
        val bottomLeft: NormalizedPoint
        if (remaining.size == 2) {
            topRight = remaining.maxBy { it.x - it.y }
            bottomLeft = remaining.minBy { it.x - it.y }
        } else {
            topRight = points.maxBy { it.x - it.y }
            bottomLeft = points.minBy { it.x - it.y }
        }
        return QuadCorners(
            topLeft = topLeft.clamped(),
            topRight = topRight.clamped(),
            bottomRight = bottomRight.clamped(),
            bottomLeft = bottomLeft.clamped()
        )
    }
}
