package com.aiaa4435.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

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

    fun updateLevel(angle: Float, valid: Boolean) {
        horizonAngle = angle
        horizonValid = valid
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
     * 水平仪：在画面中央画一条代表"地平线"的线段，倾斜角度等于实际角度。
     *
     * 角度接近 0 时变成青绿色并显示中心短横——
     * 用户不用看数字就知道"端平了"。
     */
    private fun drawLevel(canvas: Canvas, w: Float, h: Float) {
        if (!horizonValid) return

        val aligned = kotlin.math.abs(horizonAngle) <= 1.0f
        levelPaint.color = if (aligned) Color.rgb(63, 214, 192) else Color.argb(200, 255, 214, 102)

        val cy = h / 2f
        val cx = w / 2f
        val half = w * 0.42f
        // 角度转斜率：正值 = 右高左低，屏幕坐标 y 向下，所以取负
        val slope = -kotlin.math.tan(Math.toRadians(horizonAngle.toDouble())).toFloat()

        canvas.drawLine(
            cx - half, cy - slope * half,
            cx + half, cy + slope * half,
            levelPaint
        )
    }
}
