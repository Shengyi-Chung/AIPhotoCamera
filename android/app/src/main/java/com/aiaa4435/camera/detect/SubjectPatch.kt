package com.aiaa4435.camera.detect

import kotlin.math.abs
import kotlin.math.sqrt

/** A small, immutable appearance template anchored to the object the user chose. */
internal class SubjectPatch private constructor(
    private val original: Subject,
    private val centerY: Float,
    private val centerU: Float,
    private val centerV: Float,
    private val texture: FloatArray,
    private val energy: Float
) {
    fun find(frame: ColorSamples, from: Subject, radius: Float, minimumScore: Float = 0.80f): Subject? {
        var best: Subject? = null
        var bestScore = -1f

        fun test(cx: Float, cy: Float, scale: Float) {
            val w = from.width * scale
            val h = from.height * scale
            val left = cx - w / 2f
            val top = cy - h / 2f
            val right = cx + w / 2f
            val bottom = cy + h / 2f
            if (left < 0f || top < 0f || right > 1f || bottom > 1f) return
            val scaleChange = (w / original.width)
            if (scaleChange !in 0.58f..1.7f) return
            val distancePenalty = 0.18f * (abs(cx - from.cx) + abs(cy - from.cy))
            val score = compare(frame, cx, cy, w, h) - distancePenalty - 0.04f * abs(1 - scale)
            if (score > bestScore) {
                bestScore = score
                best = original.copy(left = left, top = top, right = right, bottom = bottom, confidence = score)
            }
        }

        val spacing = radius / 3f
        test(from.cx, from.cy, 1f)
        if (bestScore >= 0.965f) {
            for (dy in -1..1) {
                for (dx in -1..1) test(from.cx + dx * spacing / 2f, from.cy + dy * spacing / 2f, 1f)
            }
            return best
        }
        for (scale in Scales) {
            for (dy in -3..3) {
                for (dx in -3..3) test(from.cx + dx * spacing, from.cy + dy * spacing, scale)
            }
        }
        // A small subject can fall between coarse samples, particularly during reacquisition.
        // Refine an approximate peak before applying the identity threshold.
        var step = spacing
        repeat(2) {
            val peak = best ?: return null
            step *= 0.5f
            val scale = peak.width / from.width
            for (dy in -1..1) {
                for (dx in -1..1) test(peak.cx + dx * step, peak.cy + dy * step, scale)
            }
        }
        return best.takeIf { bestScore > minimumScore }
    }

    private fun compare(frame: ColorSamples, cx: Float, cy: Float, w: Float, h: Float): Float {
        var sy = 0
        var su = 0
        var sv = 0
        var y2 = 0
        var u2 = 0
        var v2 = 0
        var cross = 0f
        var index = 0
        for (row in 0 until Side) {
            val y = sampleIndex(cy, h, row, frame.height)
            for (col in 0 until Side) {
                val x = sampleIndex(cx, w, col, frame.width)
                val luma = frame.luma(x, y)
                val cb = frame.blueChroma(x, y)
                val cr = frame.redChroma(x, y)
                sy += luma
                su += cb
                sv += cr
                y2 += luma * luma
                u2 += cb * cb
                v2 += cr * cr
                cross += texture[index++] * luma
                cross += texture[index++] * cb * ChromaWeight
                cross += texture[index++] * cr * ChromaWeight
            }
        }
        val my = sy / Points.toFloat()
        val mu = su / Points.toFloat()
        val mv = sv / Points.toFloat()
        if (abs(my - centerY) > 50f || abs(mu - centerU) + abs(mv - centerV) > 27f) return 0f
        val variance = y2 - sy * my + ChromaWeight * ChromaWeight * (u2 - su * mu + v2 - sv * mv)
        if (variance < energy * 0.17f) return 0f
        return (cross / sqrt(energy * variance)).coerceIn(0f, 1f)
    }

    companion object {
        private const val Side = 9
        private const val Points = Side * Side
        private const val ChromaWeight = 1.55f
        private val Scales = floatArrayOf(1f, 0.9f, 1.12f)

        fun capture(frame: ColorSamples, subject: Subject): SubjectPatch? {
            val values = FloatArray(Points * 3)
            var index = 0
            var sumY = 0f
            var sumU = 0f
            var sumV = 0f
            for (row in 0 until Side) {
                val y = sampleIndex(subject.cy, subject.height, row, frame.height)
                for (col in 0 until Side) {
                    val x = sampleIndex(subject.cx, subject.width, col, frame.width)
                    val luma = frame.luma(x, y).toFloat()
                    val u = frame.blueChroma(x, y).toFloat()
                    val v = frame.redChroma(x, y).toFloat()
                    sumY += luma
                    sumU += u
                    sumV += v
                    values[index++] = luma
                    values[index++] = u
                    values[index++] = v
                }
            }
            val y = sumY / Points
            val u = sumU / Points
            val v = sumV / Points
            var energy = 0f
            for (i in values.indices step 3) {
                values[i] -= y
                values[i + 1] = (values[i + 1] - u) * ChromaWeight
                values[i + 2] = (values[i + 2] - v) * ChromaWeight
                energy += values[i] * values[i] + values[i + 1] * values[i + 1] + values[i + 2] * values[i + 2]
            }
            // A featureless patch cannot establish the identity of an object.
            if (energy < 64 * Points) return null
            return SubjectPatch(subject, y, u, v, values, energy)
        }

        private fun sampleIndex(center: Float, extent: Float, at: Int, limit: Int): Int {
            // Include edges to track solid objects whose interiors have no texture.
            val offset = ((at + 0.5f) / Side - 0.5f) * extent * 1.22f
            return ((center + offset) * limit).toInt().coerceIn(0, limit - 1)
        }
    }
}
