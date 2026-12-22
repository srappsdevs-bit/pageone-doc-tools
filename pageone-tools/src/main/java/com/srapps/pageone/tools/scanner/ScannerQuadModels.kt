package com.srapps.pageone.tools.scanner

import kotlin.math.hypot

data class NormalizedPoint(
    val x: Float,
    val y: Float
) {
    fun clamped(): NormalizedPoint = NormalizedPoint(
        x = x.coerceIn(0.01f, 0.99f),
        y = y.coerceIn(0.01f, 0.99f)
    )
}

data class QuadCorners(
    val topLeft: NormalizedPoint,
    val topRight: NormalizedPoint,
    val bottomRight: NormalizedPoint,
    val bottomLeft: NormalizedPoint
) {
    fun asList(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun maxCornerDelta(other: QuadCorners): Float {
        val pairs = listOf(
            topLeft to other.topLeft,
            topRight to other.topRight,
            bottomRight to other.bottomRight,
            bottomLeft to other.bottomLeft
        )
        return pairs.maxOf { (a, b) -> hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat() }
    }

    fun updateAt(index: Int, point: NormalizedPoint): QuadCorners {
        val safe = point.clamped()
        return when (index) {
            0 -> copy(topLeft = safe)
            1 -> copy(topRight = safe)
            2 -> copy(bottomRight = safe)
            else -> copy(bottomLeft = safe)
        }
    }

    companion object {
        val FULL_FRAME = QuadCorners(
            topLeft = NormalizedPoint(0.02f, 0.02f),
            topRight = NormalizedPoint(0.98f, 0.02f),
            bottomRight = NormalizedPoint(0.98f, 0.98f),
            bottomLeft = NormalizedPoint(0.02f, 0.98f)
        )

        val DEFAULT_DOCUMENT = QuadCorners(
            topLeft = NormalizedPoint(0.08f, 0.10f),
            topRight = NormalizedPoint(0.92f, 0.10f),
            bottomRight = NormalizedPoint(0.92f, 0.90f),
            bottomLeft = NormalizedPoint(0.08f, 0.90f)
        )
    }
}
