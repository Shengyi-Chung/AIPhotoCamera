package com.aiaa4435.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.aiaa4435.camera.detect.CandidateFrames
import com.aiaa4435.camera.detect.PreviewMapping
import com.aiaa4435.camera.detect.Subject

/**
 * 画面叠加层：显著区框 + 最佳构图建议框。
 *
 * ## 只画两个东西
 *
 * | 元素 | 样式 | 含义 |
 * |---|---|---|
 * | 显著区 | 白色虚线框 + 十字 | AI 认为的视觉焦点（不报名称） |
 * | 最佳构图 | 青色四角框 | 用户主动点击「最佳构图」时出现 |
 *
 * 不画分数、不画进度条——那些移到控制面板里了，画面区域全部留给取景。
 */
class SubjectOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val accent = Color.rgb(63, 214, 192)

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.argb(190, 255, 255, 255)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(9f * density, 7f * density), 0f)
    }

    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(190, 255, 255, 255)
    }

    private val bestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = accent
        strokeCap = Paint.Cap.ROUND
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        color = accent
    }

    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 10, 60, 55)
    }

    private val rect = RectF()
    private val cropShade = Paint().apply { color = Color.argb(105, 0, 0, 0) }

    var show = true
        set(value) { field = value; invalidate() }

    private var salient: Subject? = null
    private var bestFrame: CandidateFrames.Candidate? = null
    private var showBest = false
    private var framingCrop: PreviewMapping.Visible? = null

    fun update(s: Subject?) {
        salient = s
        invalidate()
    }

    fun showLockPrediction(predicting: Boolean) {
        val opacity = if (predicting) 95 else 190
        if (boxPaint.alpha == opacity) return
        boxPaint.alpha = opacity
        crossPaint.alpha = opacity
        invalidate()
    }

    fun showBestFrame(frame: CandidateFrames.Candidate?) {
        bestFrame = frame
        showBest = frame != null
        invalidate()
    }

    fun hideBestFrame() {
        showBest = false
        invalidate()
    }

    fun showFramingCrop(crop: PreviewMapping.Visible?) {
        if (framingCrop == crop) return
        framingCrop = crop
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!show || width <= 0 || height <= 0) return

        framingCrop?.let { drawFramingCrop(canvas, it) }
        drawSalient(canvas)
        drawBest(canvas)
    }

    // 检测器输出已按共享 ViewPort 的可见画幅归一化。
    private val visible = PreviewMapping.Visible(0f, 0f, 1f, 1f)

    private fun drawFramingCrop(canvas: Canvas, crop: PreviewMapping.Visible) {
        rect.set(crop.left * width, crop.top * height, crop.right * width, crop.bottom * height)
        canvas.drawRect(0f, 0f, width.toFloat(), rect.top, cropShade)
        canvas.drawRect(0f, rect.bottom, width.toFloat(), height.toFloat(), cropShade)
        canvas.drawRect(0f, rect.top, rect.left, rect.bottom, cropShade)
        canvas.drawRect(rect.right, rect.top, width.toFloat(), rect.bottom, cropShade)
        canvas.drawRect(rect, bestPaint)
    }

    private fun drawSalient(canvas: Canvas) {
        val s = salient ?: return
        val r = PreviewMapping.frameRectToView(s.left, s.top, s.right, s.bottom, visible)
            ?: return   // 主体完全在裁剪区外，不画假框
        rect.set(r.left * width, r.top * height, r.right * width, r.bottom * height)
        canvas.drawRect(rect, boxPaint)

        val c = PreviewMapping.frameToView(s.cx, s.cy, visible)
        val cx = c.first * width
        val cy = c.second * height
        val arm = 10f * density
        canvas.drawLine(cx - arm, cy, cx + arm, cy, crossPaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, crossPaint)
    }

    private fun drawBest(canvas: Canvas) {
        if (!showBest) return
        val f = bestFrame ?: return

        val cs = PreviewMapping.frameRectToView(f.left, f.top, f.right, f.bottom, visible)
            ?: return
        rect.set(cs.left * width, cs.top * height, cs.right * width, cs.bottom * height)

        val len = 24f * density
        canvas.drawLine(rect.left, rect.top, rect.left + len, rect.top, bestPaint)
        canvas.drawLine(rect.left, rect.top, rect.left, rect.top + len, bestPaint)
        canvas.drawLine(rect.right, rect.top, rect.right - len, rect.top, bestPaint)
        canvas.drawLine(rect.right, rect.top, rect.right, rect.top + len, bestPaint)
        canvas.drawLine(rect.left, rect.bottom, rect.left + len, rect.bottom, bestPaint)
        canvas.drawLine(rect.left, rect.bottom, rect.left, rect.bottom - len, bestPaint)
        canvas.drawLine(rect.right, rect.bottom, rect.right - len, rect.bottom, bestPaint)
        canvas.drawLine(rect.right, rect.bottom, rect.right, rect.bottom - len, bestPaint)

        val thin = Paint(bestPaint).apply { strokeWidth = 1f * density; alpha = 110 }
        canvas.drawRect(rect, thin)

        // 标签
        val label = "最佳构图 · ${f.score}分"
        val tw = labelPaint.measureText(label)
        labelBg.color = Color.argb(200, 10, 60, 55)
        canvas.drawRoundRect(
            rect.left, rect.top - 20f * density,
            rect.left + tw + 14f * density, rect.top - 2f * density,
            5f * density, 5f * density, labelBg
        )
        canvas.drawText(label, rect.left + 7f * density, rect.top - 7f * density, labelPaint)
    }
}
