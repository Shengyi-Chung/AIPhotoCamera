package com.aiaa4435.camera.detect

/**
 * 档位显示 + 趋势指示。
 *
 * ## 为什么用档位而不是精确分数
 *
 * 用户反馈："分数波动太快"、"盯着数字追分"。
 *
 * 精确分数的问题在于：它暗示了一种**不存在的精确度**。
 * 构图评分本身是主观的（问卷里 57% 的人说"拍不出氛围"），
 * 一个 87 和一个 84 对用户没有实际区别，但用户会去追那个 87。
 *
 * 用三档（优秀/良好/一般）就足够让用户知道"现在这样行不行"，
 * 而且不会诱发"刷分"行为。
 *
 * ## 趋势指示
 *
 * 在档位旁边显示 ↑ ↓，告诉用户"刚才的调整是在变好还是变差"。
 *
 * 只在**停稳时**更新，并且 3 秒后自动消失——
 * 持续显示会变成需要一直处理的信号，而我们想要的是"按需查看"。
 */
class TierIndicator(private val hysteresisPoints: Int = 0) {

    enum class Tier(val label: String, val min: Int) {
        EXCELLENT("优秀", 85),
        GOOD("良好", 70),
        FAIR("一般", 0)
    }

    enum class Trend { UP, DOWN, NONE }

    /** 当前档位 */
    var tier: Tier? = null
        private set

    /** 当前趋势 */
    var trend: Trend = Trend.NONE
        private set

    private var lastScore: Int? = null
    private var trendShownAt = 0L

    /** 趋势符号显示时长 */
    var trendDurationMs = 3000L

    fun reset() {
        tier = null
        trend = Trend.NONE
        lastScore = null
        trendShownAt = 0L
    }

    /**
     * 推入一次新的停稳分数。
     *
     * @return 档位是否发生变化（UI 需要刷新高亮）
     */
    fun push(score: Int, nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        val newTier = when {
            score >= threshold(Tier.EXCELLENT) -> Tier.EXCELLENT
            score >= threshold(Tier.GOOD) -> Tier.GOOD
            else -> Tier.FAIR
        }

        // 趋势：对比上一次停稳的分数
        val prev = lastScore
        trend = when {
            prev == null -> Trend.NONE
            score - prev >= 3 -> Trend.UP
            prev - score >= 3 -> Trend.DOWN
            else -> Trend.NONE
        }
        if (trend != Trend.NONE) trendShownAt = nowMs

        val changed = newTier != tier
        tier = newTier
        lastScore = score
        return changed
    }

    private fun threshold(target: Tier): Int {
        val shown = tier ?: return target.min
        return target.min + if (shown.min >= target.min) -hysteresisPoints else hysteresisPoints
    }

    /** 趋势符号是否还该显示（超过 3 秒自动消失） */
    fun isTrendVisible(nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        if (trend == Trend.NONE) return false
        return nowMs - trendShownAt < trendDurationMs
    }

    /** 趋势符号字符 */
    fun trendSymbol(): String = when (trend) {
        Trend.UP -> "↑"
        Trend.DOWN -> "↓"
        Trend.NONE -> ""
    }
}
