package com.aiaa4435.camera.detect

import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 把「分析帧的归一化坐标」映射到「PreviewView 的屏幕坐标」。
 *
 * ## 为什么必须有这个类
 *
 * CameraX 的 `PreviewView` 默认用 FILL_CENTER：它把相机画面**等比放大到填满整个 View**，
 * 超出部分被裁掉。而 `ImageAnalysis` 拿到的是**完整的分析帧**。
 *
 * 两者纵横比不同时（例如 4:3 相机 vs 20:9 屏幕），
 * 如果直接把归一化坐标乘上 View 宽高去画，框就会被拉伸——
 * 实拍表现是「框和画面里的物体对不上，越靠边错得越多」。
 *
 * ## 映射关系
 *
 * ```
 * 显示区域（View）           相机帧（分析图）
 * ┌──────────────┐          ┌──────────┐
 * │              │          │          │
 * │  裁剪后可见   │   ←──    │  完整帧   │
 * │              │          │          │
 * └──────────────┘          └──────────┘
 * ```
 *
 * FILL_CENTER：帧的**较长边**被裁掉。
 *  - 若 View 比帧「更窄更高」→ 帧左右被裁 → x 需缩放
 *  - 若 View 比帧「更宽更矮」→ 帧上下被裁 → y 需缩放
 *
 * ## 单位
 *
 * 输入输出都是**归一化 0..1**（相对各自坐标系），因此：
 * - 输入：分析帧上的 (nx, ny)
 * - 输出：View 上的 (vx, vy)，可直接乘 View 宽高
 *
 * 这个类故意做成**纯函数 + 纯 Kotlin**，方便写单测——
 * 真机上很难肉眼验证「偏了 3% 还是 5%」，但单测可以精确断言。
 */
object PreviewMapping {

    data class GraySize(val width: Int, val height: Int)

    /** Samples the shared CameraX crop in display orientation, including front-preview mirroring. */
    internal fun samplePlane(
        plane: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        left: Int,
        top: Int,
        cropWidth: Int,
        cropHeight: Int,
        rotation: Int,
        mirror: Boolean,
        gray: ByteArray
    ): GraySize {
        require(rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)
        require(cropWidth > 0 && cropHeight > 0)
        val turned = rotation == 90 || rotation == 270
        val width = if (turned) cropHeight else cropWidth
        val height = if (turned) cropWidth else cropHeight
        val scale = min(1.0, min(320.0 / maxOf(width, height), 240.0 / minOf(width, height)))
        val outW = (width * scale).roundToInt().coerceAtLeast(1)
        val outH = (height * scale).roundToInt().coerceAtLeast(1)
        require(gray.size >= outW * outH)
        val start = plane.position() + top * rowStride + left * pixelStride
        val first = when (rotation) {
            90 -> start + (cropHeight - 1) * rowStride
            180 -> start + (cropHeight - 1) * rowStride + (cropWidth - 1) * pixelStride
            270 -> start + (cropWidth - 1) * pixelStride
            else -> start
        }
        val xStep = when (rotation) {
            90 -> -rowStride
            180 -> -pixelStride
            270 -> rowStride
            else -> pixelStride
        }
        val yStep = when (rotation) {
            90 -> pixelStride
            180 -> -rowStride
            270 -> -pixelStride
            else -> rowStride
        }

        var out = 0
        for (y in 0 until outH) {
            val row = first + ((2 * y + 1) * height / (2 * outH)) * yStep
            for (x in 0 until outW) {
                val u = ((2 * x + 1) * width / (2 * outW))
                val sourceX = if (mirror) width - 1 - u else u
                gray[out++] = plane.get(row + sourceX * xStep)
            }
        }
        return GraySize(outW, outH)
    }

    /**
     * 一个可见区域：在分析帧归一化坐标里的范围。
     *
     * @param left/top/right/bottom 可见部分在**帧坐标系**下的归一化边界
     */
    data class Visible(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /**
     * 计算 FILL_CENTER 下，分析帧中**实际可见**的那部分。
     *
     * @param viewW View 宽度（像素）
     * @param viewH View 高度（像素）
     * @param frameAspect 分析帧宽高比（宽/高）
     * @return 可见区域（帧归一化坐标）；参数非法时返回整个帧
     */
    fun computeVisible(viewW: Int, viewH: Int, frameAspect: Float): Visible {
        if (viewW <= 0 || viewH <= 0 || frameAspect <= 0f || frameAspect.isNaN()) {
            return Visible(0f, 0f, 1f, 1f)
        }

        val viewAspect = viewW.toFloat() / viewH.toFloat()

        return if (viewAspect > frameAspect) {
            // View 比帧「更宽」：帧被等比放大到宽度匹配，上下超出 → 裁掉上下
            // 可见高度 = frameAspect / viewAspect
            val visibleH = frameAspect / viewAspect
            val half = visibleH / 2f
            Visible(0f, 0.5f - half, 1f, 0.5f + half)
        } else {
            // View 比帧「更高/更窄」：帧按高度匹配，左右超出 → 裁掉左右
            val visibleW = viewAspect / frameAspect
            val half = visibleW / 2f
            Visible(0.5f - half, 0f, 0.5f + half, 1f)
        }
    }

    /**
     * 帧归一化坐标 → View 归一化坐标。
     *
     * 帧中位于 [visible] 边界的点映射到 View 的 0/1 边界；
     * 落在可见区之外的点会被压到边界（钳制），避免画出屏幕外。
     */
    fun frameToView(nx: Float, ny: Float, visible: Visible): Pair<Float, Float> {
        if (visible.width <= 1e-6f || visible.height <= 1e-6f) {
            return nx to ny
        }
        val vx = (nx - visible.left) / visible.width
        val vy = (ny - visible.top) / visible.height
        return vx.coerceIn(0f, 1f) to vy.coerceIn(0f, 1f)
    }

    /**
     * 帧归一化矩形 → View 归一化矩形。
     *
     * 若矩形整体在可见区之外，返回 null（调用方应该隐藏框，而不是画一个贴边的假框）。
     */
    fun frameRectToView(
        left: Float, top: Float, right: Float, bottom: Float,
        visible: Visible
    ): Visible? {
        // 完全不在可见区
        if (right <= visible.left || left >= visible.right ||
            bottom <= visible.top || top >= visible.bottom
        ) {
            return null
        }
        if (visible.width <= 1e-6f || visible.height <= 1e-6f) {
            return Visible(left, top, right, bottom)
        }
        val l = ((left - visible.left) / visible.width).coerceIn(0f, 1f)
        val t = ((top - visible.top) / visible.height).coerceIn(0f, 1f)
        val r = ((right - visible.left) / visible.width).coerceIn(0f, 1f)
        val b = ((bottom - visible.top) / visible.height).coerceIn(0f, 1f)
        if (r <= l || b <= t) return null
        return Visible(l, t, r, b)
    }
}
