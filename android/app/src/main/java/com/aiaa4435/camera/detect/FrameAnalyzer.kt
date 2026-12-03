package com.aiaa4435.camera.detect

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

data class FrameMetrics(
    val horizonAngle: Float,
    val horizonConfidence: Float,
    val horizonYRatio: Float,
    val verticalAngle: Float,
    val verticalConfidence: Float,
    val meanLuma: Float,
    val analyzeMs: Long
)

/** A detection and its capture metadata. Subject coordinates are normalized to the visible preview. */
internal data class AnalyzedFrame(
    val subject: Subject?,
    val captureNanos: Long,
    val cropFractionX: Float,
    val cropFractionY: Float,
    val detectMs: Long,
    val metrics: FrameMetrics?,
    val selectionId: Int? = null,
    val lock: LockedFrame? = null
)

/** Owns the ImageProxy and shares its oriented luma samples across both detectors. */
internal class FrameAnalyzer(
    private val mirror: Boolean = false,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val subjectLock: SubjectLock? = null,
    private val onError: (Exception) -> Unit = {},
    private val onFrame: (AnalyzedFrame) -> Unit
) : ImageAnalysis.Analyzer {
    @Volatile var enabled = true
    @Volatile var selection: SubjectSelection? = null
    @Volatile var requireSelection = false

    private val gray = ByteArray(320 * 240)
    private val chromaU = ByteArray(gray.size)
    private val chromaV = ByteArray(gray.size)
    private val horizonSmoother = RobustSmoother(alpha = 0.25f, outlierScaleDeg = 2.0f)
    private val verticalSmoother = RobustSmoother(alpha = 0.25f, outlierScaleDeg = 2.0f)
    private var lastMetricsAt = -250L

    override fun analyze(image: ImageProxy) {
        try {
            if (!enabled) return
            val start = clock()
            val crop = image.cropRect
            val cropWidth = crop.width()
            val cropHeight = crop.height()
            val rotation = image.imageInfo.rotationDegrees
            val turned = rotation == 90 || rotation == 270
            val fractionX = if (turned) cropHeight.toFloat() / image.height else cropWidth.toFloat() / image.width
            val fractionY = if (turned) cropWidth.toFloat() / image.width else cropHeight.toFloat() / image.height
            val captureNanos = image.imageInfo.timestamp
            val planes = image.planes
            val plane = planes[0]
            val size = PreviewMapping.samplePlane(
                plane.buffer, plane.rowStride, plane.pixelStride,
                crop.left, crop.top, cropWidth, cropHeight, rotation, mirror, gray
            )

            val target = selection
            val lock = if (target == null) {
                subjectLock?.clear()
                null
            } else if (target.afterNanos != null && captureNanos < target.afterNanos) {
                LockedFrame(LockPhase.SEARCHING)
            } else {
                val left = crop.left / 2
                val top = crop.top / 2
                val width = (crop.right + 1) / 2 - left
                val height = (crop.bottom + 1) / 2 - top
                val u = planes[1]
                val v = planes[2]
                val chromaSize = PreviewMapping.samplePlane(
                    u.buffer, u.rowStride, u.pixelStride,
                    left, top, width, height, rotation, mirror, chromaU
                )
                PreviewMapping.samplePlane(
                    v.buffer, v.rowStride, v.pixelStride,
                    left, top, width, height, rotation, mirror, chromaV
                )
                val colors = ColorSamples(
                    gray, size.width, size.height, chromaU, chromaV, chromaSize.width, chromaSize.height
                )
                subjectLock?.update(colors, target, start)
            }
            val subject = if (target == null && !requireSelection) {
                SaliencyDetector.detect(gray, size.width, size.height).subject
            } else {
                lock?.subject
            }
            val detectMs = clock() - start
            val metrics = if (start - lastMetricsAt >= 250) {
                lastMetricsAt = start
                measure(size.width, size.height)
            } else {
                null
            }
            onFrame(AnalyzedFrame(subject, captureNanos, fractionX, fractionY, detectMs, metrics, target?.id, lock))
        } catch (e: Exception) {
            onError(e)
        } finally {
            image.close()
        }
    }

    private fun measure(width: Int, height: Int): FrameMetrics {
        val start = clock()
        val horizon = Geometry.estimateHorizon(gray, width, height)
        val vertical = Geometry.detectVerticals(gray, width, height)
        val brightness = Geometry.measureBrightness(gray, width * height)
        if (horizon.confidence > 0.2f) {
            horizonSmoother.push(horizon.angleDeg, horizon.confidence)
        } else {
            horizonSmoother.reset()
        }
        if (vertical.confidence > 0.2f) {
            verticalSmoother.push(vertical.angleDeg, vertical.confidence)
        } else {
            verticalSmoother.reset()
        }
        return FrameMetrics(
            horizonAngle = horizonSmoother.value,
            horizonConfidence = horizon.confidence,
            horizonYRatio = horizon.lineYRatio,
            verticalAngle = verticalSmoother.value,
            verticalConfidence = vertical.confidence,
            meanLuma = brightness.meanLuma,
            analyzeMs = clock() - start
        )
    }

    /** Called on the analysis executor, like analyze(). */
    fun resetSmoothing() {
        horizonSmoother.reset()
        verticalSmoother.reset()
        lastMetricsAt = -250L
    }
}
