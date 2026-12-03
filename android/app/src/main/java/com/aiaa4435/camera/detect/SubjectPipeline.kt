package com.aiaa4435.camera.detect

/** Owns tracking state on the UI thread. A prediction never extends a detection's lifetime. */
class SubjectPipeline(private val holdMs: Long = 400L) {
    private val centerFilter = OneEuroPointFilter(minCutoff = 0.80f, beta = 1.60f)
    private val widthFilter = OneEuroFilter(minCutoff = 0.50f, beta = 1.20f)
    private val heightFilter = OneEuroFilter(minCutoff = 0.50f, beta = 1.20f)
    private var correctionTimeMs = 0L
    private val stabilizer = SubjectStabilizer { correctionTimeMs }
    private var lastSeenMs = -1L
    private var current: Subject? = null

    var anchorNanos: Long? = null
        private set
    var lastGyroShift: Pair<Float, Float>? = null
        private set
    val lastCorrection: Float get() = stabilizer.lastCorrection
    val lastMode: SubjectStabilizer.Mode
        get() = if (current != null && anchorNanos == null) {
            SubjectStabilizer.Mode.FALLBACK
        } else {
            stabilizer.lastMode
        }

    fun accept(
        detected: Subject?,
        nowMs: Long,
        captureMs: Long,
        captureNanos: Long,
        gyroAligned: Boolean,
        shiftToCapture: Pair<Float, Float>?
    ) {
        expire(nowMs)
        if (detected == null || nowMs - captureMs >= holdMs) return
        lastSeenMs = captureMs

        if (gyroAligned) {
            correctionTimeMs = captureMs
            if (anchorNanos == null || shiftToCapture == null) stabilizer.reset()
            current = stabilizer.correct(detected, true, true, shiftToCapture)
            anchorNanos = captureNanos
        } else {
            if (anchorNanos != null) {
                stabilizer.reset()
                anchorNanos = null
                lastGyroShift = null
            }
            val (cx, cy) = centerFilter.filter(detected.cx, detected.cy, captureMs)
            val halfW = widthFilter.filter(detected.width, captureMs) / 2f
            val halfH = heightFilter.filter(detected.height, captureMs) / 2f
            current = detected.copy(
                left = (cx - halfW).coerceIn(0f, 1f),
                top = (cy - halfH).coerceIn(0f, 1f),
                right = (cx + halfW).coerceIn(0f, 1f),
                bottom = (cy + halfH).coerceIn(0f, 1f)
            )
        }
    }

    fun tick(nowMs: Long, shift: Pair<Float, Float>?): Subject? {
        expire(nowMs)
        if (anchorNanos != null && shift != null) {
            lastGyroShift = shift
            current = stabilizer.advance(shift)
        }
        return current?.takeIf { it.width > 0f && it.height > 0f }
    }

    fun reset() {
        centerFilter.reset()
        widthFilter.reset()
        heightFilter.reset()
        stabilizer.reset()
        lastSeenMs = -1L
        anchorNanos = null
        lastGyroShift = null
        current = null
    }

    private fun expire(nowMs: Long) {
        if (lastSeenMs >= 0 && nowMs - lastSeenMs >= holdMs) reset()
    }
}
