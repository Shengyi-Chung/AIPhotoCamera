package com.aiaa4435.camera.detect

import kotlin.math.abs

/** Conservative fallback for a tapped region with a clear rim and an unreliable color fill. */
internal object TapEdgeBox {
    private data class Boundary(val at: Int, val support: Float, val strength: Float)

    fun detect(frame: ColorSamples, point: SubjectPoint): Subject? {
        val w = frame.width
        val h = frame.height
        val x = (point.x * w).toInt().coerceIn(0, w - 1)
        val y = (point.y * h).toInt().coerceIn(0, h - 1)
        val luma = frame.luma(x, y)
        val u = frame.blueChroma(x, y)
        val v = frame.redChroma(x, y)

        fun distance(px: Int, py: Int): Float =
            abs(frame.luma(px, py) - luma) +
                0.65f * (abs(frame.blueChroma(px, py) - u) + abs(frame.redChroma(px, py) - v))

        val left = edge(x, y, w, h, -1) { i, j -> distance(i, j) } ?: return null
        val right = edge(x, y, w, h, 1) { i, j -> distance(i, j) } ?: return null
        val top = edge(y, x, h, w, -1) { i, j -> distance(j, i) } ?: return null
        val bottom = edge(y, x, h, w, 1) { i, j -> distance(j, i) } ?: return null
        val subject = Subject(
            left.at.toFloat() / w, top.at.toFloat() / h,
            (right.at + 1f) / w, (bottom.at + 1f) / h,
            label = "点选主体",
            confidence = minOf(left.support, right.support, top.support, bottom.support)
        )
        return subject.takeIf { it.area in 0.006f..0.24f }
    }

    private fun edge(
        center: Int, crossCenter: Int, size: Int, crossSize: Int, direction: Int,
        distance: (Int, Int) -> Float
    ): Boundary? {
        val reach = (size * 0.19f).toInt()
        val halfBand = (crossSize * 0.038f).toInt().coerceAtLeast(3)
        val crossStart = (crossCenter - halfBand).coerceAtLeast(0)
        val crossEnd = (crossCenter + halfBand).coerceAtMost(crossSize - 1)
        val stride = (halfBand / 5).coerceAtLeast(1)
        val offset = (size / 120).coerceAtLeast(2)
        var clusterStart = -1
        var best: Boundary? = null
        val clusterSpan = (size / 45).coerceAtLeast(3)

        for (step in (size * 0.022f).toInt().coerceAtLeast(3)..reach) {
            if (clusterStart >= 0 && step - clusterStart > clusterSpan) break
            val at = center + direction * step
            val inside = at - direction * offset
            val outside = at + direction * offset
            if (inside !in 0 until size || outside !in 0 until size) break
            var total = 0
            var supported = 0
            var strength = 0f
            for (cross in crossStart..crossEnd step stride) {
                total++
                val incoming = distance(inside, cross)
                val separation = distance(outside, cross) - incoming
                if (incoming <= 32f && separation >= 16f) {
                    supported++
                    strength += separation.coerceAtMost(65f)
                }
            }
            val support = supported.toFloat() / total
            val value = strength / total
            if (support < 0.62f || value < 17f) continue
            if (clusterStart < 0) clusterStart = step
            if (value > (best?.strength ?: 0f)) best = Boundary(at, support, value)
        }
        return best
    }
}
