package com.aiaa4435.camera.detect

/**
 * 运动检测 + 静止判定。
 *
 * ## 要解决什么问题
 *
 * 实时打分最大的体验问题是"分数一直在跳"。最直接的想法是降频，
 * 但**只按时间降频是不够的**——用户移动手机时分数变化是真实的，
 * 强行压住只会让数字落后于画面。
 *
 * 真正该做的是：**只在用户"停稳"的那一刻给结果**。
 *
 * ## 难点：手抖和真实移动怎么区分
 *
 * 人手持手机时画面永远不会完全静止，微小的位移是不可避免的手抖。
 * 如果只要"画面在动"就不更新，那永远等不到更新。
 *
 * 所以用**三档位移量级**：
 *
 * | 位移 | 判定 | 行为 |
 * |---|---|---|
 * | < 1.5% | [MotionLevel.STILL] 手抖 | 忽略，**继续累计静止时间** |
 * | 1.5% ~ 4% | [MotionLevel.ADJUSTING] 微调 | 不刷新分数，**但不重置静止计时** |
 * | > 4% | [MotionLevel.MOVING] 真实移动 | 重置计时 |
 *
 * 关键设计：**中间那一档不重置计时**。
 * 因为用户小幅微调时画面确实在动，但每次都重置会导致他永远等不到"停稳"。
 * 只有真正的移动（>4%）才算打断。
 *
 * ## 状态机
 *
 * ```
 *           位移 > 4%
 *   [MOVING] ←──────────┐
 *      │                │
 *      │ 连续稳定 500ms  │
 *      ↓                │
 *   [SETTLED] ──────────┘
 * ```
 */
class MotionDetector(
    /** 手抖阈值：小于这个位移视为噪声（归一化单位） */
    var jitterThreshold: Float = 0.015f,
    /** 真实移动阈值：大于这个位移视为用户在移动 */
    var movingThreshold: Float = 0.040f,
    /** 连续稳定多少毫秒才认为"停稳了" */
    var settleMs: Long = 500L,
    /** 停稳后，分数刷新最小间隔 */
    var refreshIntervalMs: Long = 800L
) {

    enum class MotionLevel { STILL, ADJUSTING, MOVING }

    /** 当前状态 */
    var settled: Boolean = false
        private set

    /** 最近一次的位移量（归一化），调试用 */
    var lastDisplacement: Float = 0f
        private set

    /** 最近一次的判定级别 */
    var lastLevel: MotionLevel = MotionLevel.STILL
        private set

    private var lastCx = Float.NaN
    private var lastCy = Float.NaN
    private var stableSince = 0L
    private var lastRefreshAt = -1L

    fun reset() {
        lastCx = Float.NaN
        lastCy = Float.NaN
        stableSince = 0L
        lastRefreshAt = -1L
        settled = false
        lastDisplacement = 0f
        lastLevel = MotionLevel.STILL
    }

    /**
     * 输入当前帧的主体中心位置，更新运动状态。
     *
     * @param cx 主体中心 x（归一化 0..1），null 表示这一帧没检测到
     * @return 当前运动级别
     */
    fun update(cx: Float?, cy: Float?, nowMs: Long = android.os.SystemClock.elapsedRealtime()): MotionLevel {
        if (cx == null || cy == null) {
            // 检测不到主体：不算移动，也不累计静止
            lastLevel = MotionLevel.STILL
            lastDisplacement = 0f
            return lastLevel
        }

        if (lastCx.isNaN()) {
            lastCx = cx
            lastCy = cy
            stableSince = nowMs
            settled = true
            lastLevel = MotionLevel.STILL
            lastDisplacement = 0f
            return lastLevel
        }

        val d = kotlin.math.hypot(cx - lastCx, cy - lastCy)
        lastDisplacement = d
        lastCx = cx
        lastCy = cy

        lastLevel = when {
            d < jitterThreshold -> MotionLevel.STILL
            d < movingThreshold -> MotionLevel.ADJUSTING
            else -> MotionLevel.MOVING
        }

        // 只有"真实移动"才重置计时；微调不重置
        if (lastLevel == MotionLevel.MOVING) {
            stableSince = nowMs
            settled = false
        } else {
            // 手抖或微调：如果之前被打断过，重新开始累计
            if (stableSince == 0L) stableSince = nowMs
            if (nowMs - stableSince >= settleMs) {
                settled = true
            }
        }

        return lastLevel
    }

    /**
     * 现在是否应该刷新分数。
     *
     * 条件：已停稳 **且** 距上次刷新超过 [refreshIntervalMs]。
     * 这样即使停稳后画面仍有极小的抖动，分数也不会高频变化。
     */
    fun shouldRefresh(nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        if (!settled) return false

        // 首次（或刚被 forceNextRefresh 重置）：立即放行，并记下时间戳。
        // 注意必须在这里写入 lastRefreshAt，否则下一次调用仍会走"首次"分支，
        // 导致限频完全失效（单测抓到过）。
        if (lastRefreshAt < 0L) {
            lastRefreshAt = nowMs
            return true
        }

        if (nowMs - lastRefreshAt >= refreshIntervalMs) {
            lastRefreshAt = nowMs
            return true
        }
        return false
    }

    /** 强制下一次允许刷新（比如用户切换条件时） */
    fun forceNextRefresh() {
        lastRefreshAt = -1L
    }

    /** A sensor-confirmed camera turn also requires a new settling period. */
    fun markTurning(nowMs: Long) {
        stableSince = nowMs
        settled = false
        lastLevel = MotionLevel.MOVING
    }

    /** 停稳了多久（毫秒），用于调试显示 */
    fun stableDuration(nowMs: Long = android.os.SystemClock.elapsedRealtime()): Long =
        if (stableSince == 0L) 0L else nowMs - stableSince
}
