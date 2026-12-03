package com.aiaa4435.camera.detect

import kotlin.math.hypot
import kotlin.math.sqrt

/** A proposed crop in the upright, visible photo coordinates shared with the viewfinder. */
internal data class FramingProposal(
    val crop: PreviewMapping.Visible,
    val subject: Subject
) {
    val subjectShare: Float get() = subject.area / (crop.width * crop.height)

    fun matchesCapturedSubject(observed: Subject?): Boolean {
        if (observed == null || observed.confidence < 0.09f || overlap(subject, observed) < 0.45f) {
            return false
        }
        val maxShift = (minOf(subject.width, subject.height) * 0.35f).coerceIn(0.035f, 0.08f)
        val margin = crop.width * 0.02f
        return hypot(observed.cx - subject.cx, observed.cy - subject.cy) <= maxShift &&
            observed.left >= crop.left + margin && observed.top >= crop.top + margin &&
            observed.right <= crop.right - margin && observed.bottom <= crop.bottom - margin
    }
}

/** Only offers a useful, fully contained crop after getting consistent visual evidence. */
internal class FramingAdvisor {
    private var reference: FramingProposal? = null
    private var firstMs = 0L
    private var latestMs = 0L
    private var observations = 0

    fun observe(subject: Subject?, captureMs: Long, moving: Boolean) {
        val proposal = if (!moving && subject != null) propose(subject) else null
        if (proposal == null) {
            reset()
            return
        }

        val prior = reference
        if (prior != null && captureMs <= latestMs) return
        if (prior == null || captureMs - latestMs > MaxAgeMs ||
            overlap(prior.subject, proposal.subject) < 0.75f
        ) {
            reference = proposal
            firstMs = captureMs
            observations = 0
        }
        latestMs = captureMs
        observations++
    }

    fun ready(nowMs: Long): FramingProposal? {
        if (observations < 3 || latestMs - firstMs < 180L || nowMs - latestMs !in 0..MaxAgeMs) return null
        return reference
    }

    fun reset() {
        reference = null
        observations = 0
    }

    companion object {
        private const val MaxAgeMs = 300L

        fun propose(subject: Subject): FramingProposal? {
            if (subject.confidence < 0.10f || subject.area < 0.006f ||
                subject.left < 0.01f || subject.top < 0.01f ||
                subject.right > 0.99f || subject.bottom > 0.99f
            ) {
                return null
            }
            // Equal normalized width and height preserve the actual photo's aspect ratio.
            val span = maxOf(0.50f, sqrt(subject.area / 0.26f), maxOf(subject.width, subject.height) / 0.77f)
            if (span > 0.91f) return null
            val left = (subject.cx - span / 2f).coerceIn(0f, 1f - span)
            val top = (subject.cy - span / 2f).coerceIn(0f, 1f - span)
            val crop = PreviewMapping.Visible(left, top, left + span, top + span)
            val proposal = FramingProposal(crop, subject)
            return proposal.takeIf { it.matchesCapturedSubject(subject) }
        }
    }
}

private fun overlap(a: Subject, b: Subject): Float {
    val intersection = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f) *
        (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
    val union = a.area + b.area - intersection
    return if (union > 0f) intersection / union else 0f
}
