package com.aiaa4435.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.aiaa4435.camera.detect.PreviewMapping

/**
 * 构图参考线网格。
 *
 * 两横两竖 = 三分线，位置在 1/3 和 2/3 处。可开关。
 *
 * 注：这个和"水平仪"是两回事——
 *  - 网格线是**固定**在屏幕上的构图参考
 *  - 水平仪显示的是**地平线实际角度**，会随手机转动变化
 */
class GridOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(105, 255, 255, 255)
        strokeWidth = 1.4f * density
        style = Paint.Style.STROKE
    }

    /** 电平指示：地平线角度。null = 不显示 */
    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    var showGrid: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    /** 是否显示水平仪（地平线角度指示） */
    var showLevel: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** 当前地平线角度（度），正值 = 右高左低 */
    private var horizonAngle = 0f
    private var horizonValid = false

    /** 地平线在画面中心处的高度（视图归一化 0..1），让线跟着真实线段走 */
    private var horizonYRatio = 0.5f
    private var hasHorizonY = false

    /** 分析帧宽高比，用于和 FILL_CENTER 的预览对齐 */
    var frameAspect: Float = 4f / 3f
        set(value) { if (value > 0f) field = value }

    /**
     * 更新水平线。
     *
     * @param angle 角度（已扣掉校准偏差）
     * @param valid 这一帧是否检测到可信的水平线
     * @param yRatio 水平线在画面中的高度（帧归一化）；null = 不知道，画在中间
     */
    fun updateLevel(angle: Float, valid: Boolean, yRatio: Float? = null) {
        horizonAngle = angle
        horizonValid = valid
        if (yRatio != null && yRatio.isFinite()) {
            horizonYRatio = yRatio.coerceIn(0f, 1f)
            hasHorizonY = true
        }
        if (showLevel) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (showGrid) {
            // 两竖
            canvas.drawLine(w / 3f, 0f, w / 3f, h, linePaint)
            canvas.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h, linePaint)
            // 两横
            canvas.drawLine(0f, h / 3f, w, h / 3f, linePaint)
            canvas.drawLine(0f, h * 2f / 3f, w, h * 2f / 3f, linePaint)
        }

        if (showLevel) drawLevel(canvas, w, h)
    }

    /**
     * 水平仪：画一条代表地平线的线段，倾斜角度等于实际角度。
     *
     * ## 两个关键修正
     *
     * **① 位置跟随真实检测到的线**
     *
     * 旧版永远画在 `h/2`（画面正中）。但实际地平线可能在画面下 1/3 处，
     * 画在中间就会和画面里的真实线**对不上**，用户看见"两条线"。
     *
     * 现在用 [horizonYRatio]（帧归一化高度）经 FILL_CENTER 映射后定位。
     *
     * **② 角度接近 0 时变成青色短横**
     *
     * 配色对齐主流相机（潜影/系统相机）：歪了是黄白色，端平了变青绿。
     */
    private fun drawLevel(canvas: Canvas, w: Float, h: Float) {
        val aligned = kotlin.math.abs(horizonAngle) <= 1.0f
        levelPaint.color = if (aligned) Color.rgb(63, 214, 192) else Color.argb(200, 255, 214, 102)

        // 把帧归一化高度映射到视图高度
        val visible = PreviewMapping.computeVisible(width, height, frameAspect)
        val vyRatio = if (hasHorizonY) {
            val mapped = (horizonYRatio - visible.top) / visible.height
            mapped.coerceIn(0f, 1f)
        } else {
            0.5f
        }
        val cy = vyRatio * h

        if (!horizonValid) {
            // 检测不到水平线：只在中心画一条短的「角度指示」，
            // 明确告诉用户"这条线是传感器/角度的示意，不是画面里的线"
            if (!aligned) return
            val half = w * 0.12f
            canvas.drawLine(w / 2f - half, cy, w / 2f + half, cy, levelPaint)
            return
        }

        // 端平时画短横（不会误盖住画面），歪了才画长线
        val half = if (aligned) w * 0.14f else w * 0.42f
        val cx = w / 2f
        // 角度转斜率：正值 = 右高左低，屏幕坐标 y 向下，所以取负
        val slope = -kotlin.math.tan(Math.toRadians(horizonAngle.toDouble())).toFloat()

        canvas.drawLine(
            cx - half, cy - slope * half,
            cx + half, cy + slope * half,
            levelPaint
        )
    }
}
