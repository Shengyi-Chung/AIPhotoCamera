package com.aiaa4435.camera.detect

import kotlin.math.hypot

internal data class SubjectSelection(
    val id: Int, val point: SubjectPoint, val afterNanos: Long? = null
)

internal enum class LockPhase { SEARCHING, FOUND, BRIDGING, LOST, NO_TARGET }

internal data class LockedFrame(
    val phase: LockPhase,
    val subject: Subject? = null,
    val patch: SubjectPatch? = null
)

internal data class LockSeed(val subject: Subject, val patch: SubjectPatch) {
    companion object {
        fun from(frame: ColorSamples, subject: Subject?): LockSeed? {
            val found = subject ?: return null
            return SubjectPatch.capture(frame, found)?.let { LockSeed(found, it) }
        }

        fun select(frame: ColorSamples, point: SubjectPoint, detector: TappedSubjectDetector): LockSeed? {
            val color = detector.detect(frame, point)?.takeIf { it.confidence >= 0.42f }
            return from(frame, color) ?: from(frame, TapEdgeBox.detect(frame, point))
        }
    }
}

/** Maintains one identity across preview frames. A lost selection can only match its original patch. */
internal class SubjectLock(
    private val select: (ColorSamples, SubjectPoint) -> LockSeed?
) {
    private var id: Int? = null
    private var reference: LockSeed? = null
    private var last: Subject? = null
    private var recovering: Subject? = null
    private var phase = LockPhase.NO_TARGET
    private var startedAt = 0L
    private var attemptAt: Long? = null
    private var attempts = 0
    private var missingSince: Long? = null

    fun update(frame: ColorSamples, selection: SubjectSelection, nowMs: Long): LockedFrame {
        if (selection.id != id) {
            id = selection.id
            reference = null
            last = null
            recovering = null
            missingSince = null
            startedAt = nowMs
            attemptAt = null
            attempts = 0
            phase = LockPhase.SEARCHING
        }
        if (phase == LockPhase.SEARCHING) {
            if (attempts >= SearchAttempts || nowMs - startedAt > SearchMs) {
                phase = LockPhase.NO_TARGET
                return LockedFrame(phase)
            }
            val priorAttempt = attemptAt
            if (priorAttempt != null && nowMs - priorAttempt < AttemptSpacingMs) return LockedFrame(phase)
            attemptAt = nowMs
            val tap = selection.point
            // Keep the retry close to the touch. It can cross a missed edge, but not pick a new scene.
            val seed = select(frame, nearby(tap, attempts++))?.takeIf {
                tap.x in (it.subject.left - TapTolerance)..(it.subject.right + TapTolerance) &&
                    tap.y in (it.subject.top - TapTolerance)..(it.subject.bottom + TapTolerance)
            } ?: return LockedFrame(phase)
            reference = seed
            last = seed.subject
            phase = LockPhase.FOUND
            return LockedFrame(phase, seed.subject, seed.patch)
        }

        val patch = reference?.patch ?: return LockedFrame(phase)
        val anchor = checkNotNull(last)
        val missedAt = missingSince
        if (phase == LockPhase.BRIDGING && missedAt != null && nowMs - missedAt >= BridgeMs) phase = LockPhase.LOST
        val match = if (phase == LockPhase.LOST) {
            patch.find(frame, anchor, 0.072f) ?: patch.find(frame, anchor, 0.16f, minimumScore = 0.83f)
        } else {
            patch.find(frame, anchor, 0.072f) ?: patch.find(frame, anchor, 0.13f, minimumScore = 0.85f)
        }
        if (match == null) {
            recovering = null
            if (phase == LockPhase.FOUND) missingSince = nowMs
            if (phase != LockPhase.LOST) phase = LockPhase.BRIDGING
            return LockedFrame(phase)
        }
        if (phase == LockPhase.LOST) {
            val prior = recovering
            recovering = match
            if (prior == null || hypot(prior.cx - match.cx, prior.cy - match.cy) > 0.035f) {
                return LockedFrame(phase)
            }
        }
        phase = LockPhase.FOUND
        last = match
        recovering = null
        missingSince = null
        return LockedFrame(phase, match, patch)
    }

    fun clear() {
        if (id == null) return
        id = null
        reference = null
        last = null
        recovering = null
        missingSince = null
        phase = LockPhase.NO_TARGET
    }

    private fun nearby(tap: SubjectPoint, attempt: Int): SubjectPoint {
        val dx = when (attempt) {
            2 -> -TapTolerance
            3 -> TapTolerance
            else -> 0f
        }
        val dy = when (attempt) {
            4 -> -TapTolerance
            5 -> TapTolerance
            else -> 0f
        }
        return SubjectPoint((tap.x + dx).coerceIn(0f, 1f), (tap.y + dy).coerceIn(0f, 1f))
    }

    companion object {
        const val BridgeMs = 160L
        private const val SearchMs = 620L
        private const val SearchAttempts = 6
        private const val AttemptSpacingMs = 55L
        private const val TapTolerance = 0.018f
    }
}
