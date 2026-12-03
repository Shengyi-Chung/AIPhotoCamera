package com.aiaa4435.camera.detect

import kotlin.math.abs

internal data class SubjectPoint(val x: Float, val y: Float)

internal data class ColorSamples(
    val y: ByteArray,
    val width: Int,
    val height: Int,
    val u: ByteArray,
    val v: ByteArray,
    val chromaWidth: Int = width,
    val chromaHeight: Int = height
) {
    fun luma(x: Int, y: Int): Int = this.y[y * width + x].toInt() and 255
    fun blueChroma(x: Int, y: Int): Int = u[chromaIndex(x, y)].toInt() and 255
    fun redChroma(x: Int, y: Int): Int = v[chromaIndex(x, y)].toInt() and 255

    private fun chromaIndex(x: Int, y: Int): Int =
        y * chromaHeight / height * chromaWidth + x * chromaWidth / width
}

/** Color-connected foreground near a user-selected point. Runs only in the framing mode. */
internal class TappedSubjectDetector {
    private var visited = BooleanArray(0)
    private var queue = IntArray(0)
    private var rows = IntArray(0)
    private var columns = IntArray(0)

    fun detect(frame: ColorSamples, point: SubjectPoint): Subject? {
        val standard = grow(frame, point, lumaTolerance = 48, chromaTolerance = 13)
        if (standard != null && standard.confidence >= 0.42f) return standard
        // A narrower growth pass can avoid merging foreground with a similar-colored backdrop.
        val tighter = grow(frame, point, lumaTolerance = 29, chromaTolerance = 10)
        return tighter?.takeIf { it.confidence >= 0.50f } ?: standard
    }

    private fun grow(
        frame: ColorSamples, point: SubjectPoint, lumaTolerance: Int, chromaTolerance: Int
    ): Subject? {
        val w = frame.width
        val h = frame.height
        if (w < 16 || h < 16) return null
        val seedX = (point.x * w).toInt().coerceIn(0, w - 1)
        val seedY = (point.y * h).toInt().coerceIn(0, h - 1)
        val x0 = (seedX - w * 35 / 100).coerceAtLeast(0)
        val x1 = (seedX + w * 35 / 100 + 1).coerceAtMost(w)
        val y0 = (seedY - h * 36 / 100).coerceAtLeast(0)
        val y1 = (seedY + h * 36 / 100 + 1).coerceAtMost(h)
        val luma = medianNear(seedX, seedY, w, h, frame::luma)
        val blue = medianNear(seedX, seedY, w, h, frame::blueChroma)
        val red = medianNear(seedX, seedY, w, h, frame::redChroma)

        if (visited.size != w * h || rows.size != h) {
            visited = BooleanArray(w * h)
            queue = IntArray(w * h)
            rows = IntArray(h)
            columns = IntArray(w)
        } else {
            visited.fill(false)
            rows.fill(0)
            columns.fill(0)
        }

        var tail = 0
        var clipped = 0
        var distinctNeighbors = 0
        var testedNeighbors = 0
        fun visit(x: Int, y: Int) {
            if (x !in x0 until x1 || y !in y0 until y1) return
            val index = y * w + x
            if (visited[index]) return
            visited[index] = true
            val du = frame.blueChroma(x, y) - blue
            val dv = frame.redChroma(x, y) - red
            val dy = abs(frame.luma(x, y) - luma)
            val chroma2 = du * du + dv * dv
            if (dy > lumaTolerance || chroma2 > chromaTolerance * chromaTolerance) {
                testedNeighbors++
                if (dy > lumaTolerance + 10 || chroma2 > (chromaTolerance + 3) * (chromaTolerance + 3)) {
                    distinctNeighbors++
                }
                return
            }
            queue[tail++] = index
        }

        // A local median resists a single noisy pixel under the tap.
        for (y in seedY - 1..seedY + 1) {
            for (x in seedX - 1..seedX + 1) visit(x, y)
        }
        var head = 0
        while (head < tail) {
            val index = queue[head++]
            val x = index % w
            val y = index / w
            if (x == x0 || y == y0 || x == x1 - 1 || y == y1 - 1) clipped++
            columns[x]++
            rows[y]++
            visit(x - 1, y)
            visit(x + 1, y)
            visit(x, y - 1)
            visit(x, y + 1)
        }

        if (tail < w * h * 0.006f || tail > w * h * 0.48f || clipped > tail * 0.012f) return null
        if (testedNeighbors == 0 || distinctNeighbors < testedNeighbors * 0.32f) return null

        val trim = (tail * 0.012f).toInt()
        val left = (quantile(columns, trim, false) - 1).coerceAtLeast(0)
        val right = (quantile(columns, trim, true) + 2).coerceAtMost(w)
        val top = (quantile(rows, trim, false) - 1).coerceAtLeast(0)
        val bottom = (quantile(rows, trim, true) + 2).coerceAtMost(h)
        val density = tail.toFloat() / ((right - left) * (bottom - top))
        if (density < 0.53f || seedX !in left until right || seedY !in top until bottom) return null

        return Subject(
            left.toFloat() / w, top.toFloat() / h, right.toFloat() / w, bottom.toFloat() / h,
            label = "点选主体",
            confidence = (distinctNeighbors.toFloat() / testedNeighbors * density).coerceIn(0f, 1f)
        )
    }

    private fun medianNear(x: Int, y: Int, w: Int, h: Int, sample: (Int, Int) -> Int): Int =
        IntArray(25) { i ->
            sample((x + i % 5 - 2).coerceIn(0, w - 1), (y + i / 5 - 2).coerceIn(0, h - 1))
        }.apply { sort() }[12]

    private fun quantile(counts: IntArray, trim: Int, reverse: Boolean): Int {
        var count = 0
        val indexes = if (reverse) counts.lastIndex downTo 0 else counts.indices
        for (i in indexes) {
            count += counts[i]
            if (count > trim) return i
        }
        return 0
    }
}
