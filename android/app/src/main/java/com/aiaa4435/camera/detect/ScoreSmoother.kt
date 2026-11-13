package com.aiaa4435.camera.detect

/**
 * 分数平滑器。
 *
 * ## 问题
 *
 * 显著性每帧算一次（约 15~20fps），如果得分直接显示，用户会看到分数
 * **每 50ms 跳一次**，根本读不清数字。实拍反馈："分数的波动有点快"。
 *
 * ## 为什么不能简单低通
 *
 * 纯 EMA 会让"用户真的调整了构图"时的分数变化也变得迟钝，
 * 失去"移动手机 → 立刻看到分数变化"的即时感。而即时反馈正是这个功能的全部价值
 * （SmartEye 论文里用户说"It made me enjoy taking photos... adjust the camera lens in real-time"）。
 *
 * ## 这里用的：自适应 EMA
 *
 * | 情况 | 行为 |
 * |---|---|
 * | 分数变化小（<8 分） | 用较小的 alpha（0.12），压住抖动 |
 * | 分数变化大（>8 分） | 用较大的 alpha（0.55），立刻跟上 |
 *
 * 直觉：小幅波动是噪声，大幅变化是用户真的动了手机。
 */
class ScoreSmoother(
    private val smallAlpha: Float = 0.12f,
    private val largeAlpha: Float = 0.55f,
    private val threshold: Float = 8f,
    /** 显示值变化小于这个整数分时不刷新界面，避免数字闪烁 */
    private val deadband: Float = 0.8f
) {
    private var smoothed = Float.NaN
    /** 上一次实际显示出去的整数分 */
    private var shown = -1

    /** 平滑后的分数（浮点） */
    val value: Float get() = if (smoothed.isNaN()) 0f else smoothed

    /** 应该显示给用户的整数分 */
    var display: Int = 0
        private set

    /** 本次输入是否引起了显示值变化 */
    var changed = false
        private set

    fun reset() {
        smoothed = Float.NaN
        shown = -1
        display = 0
        changed = false
    }

    /**
     * 推入一个新分数，返回是否应该刷新界面。
     */
    fun push(raw: Int): Boolean {
        val r = raw.toFloat()

        if (smoothed.isNaN()) {
            smoothed = r
            shown = raw
            display = raw
            changed = true
            return true
        }

        val diff = kotlin.math.abs(r - smoothed)
        val alpha = if (diff > threshold) largeAlpha else smallAlpha
        smoothed += (r - smoothed) * alpha

        // 死区：变化不到 0.8 分就不改显示值，避免 79→80→79 闪烁
        val rounded = smoothed.toInt()
        changed = if (kotlin.math.abs(smoothed - shown) >= deadband) {
            if (rounded != shown) {
                shown = rounded
                display = rounded
                true
            } else false
        } else false

        return changed
    }
}
