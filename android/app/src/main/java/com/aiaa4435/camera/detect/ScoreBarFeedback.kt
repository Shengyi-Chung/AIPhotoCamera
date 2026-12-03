package com.aiaa4435.camera.detect

import kotlin.math.roundToInt

/** Keeps temporary UI interruptions separate from losing the score for the current subject. */
internal class ScoreBarFeedback {
    enum class State { SCORED, HOLDING, LEVEL_ONLY, WAITING }

    data class Display(
        val state: State,
        val bars: List<Int>,
        val message: String,
        val tier: TierIndicator.Tier? = null,
        val trend: String = "",
        val total: Int? = null
    )

    private val total = ScoreSmoother()
    private val tier = TierIndicator(hysteresisPoints = 3)
    private val dimensions = List(4) {
        ScoreSmoother(smallAlpha = 0.18f, largeAlpha = 0.40f, threshold = 10f, deadband = 1.5f)
    }
    private val level = ScoreSmoother(deadband = 2f)
    private var lastLevelAt: Long? = null
    private var previous: Display? = null
    private var gapSince: Long? = null
    private var moving = false

    val interrupted: Boolean get() = gapSince != null
    val lastDisplayedTotal: Int? get() = previous?.total

    fun reset() {
        clearSubjectScore()
        level.reset()
        lastLevelAt = null
        gapSince = null
        moving = false
    }

    fun interrupt(nowMs: Long, moving: Boolean = false) {
        if (gapSince == null) gapSince = nowMs
        this.moving = moving
    }

    fun needsSample(nowMs: Long): Boolean = previous == null || expired(nowMs)

    fun update(score: CompositionScorer.Score?, nowMs: Long) {
        if (previous != null && expired(nowMs)) clearSubjectScore()
        gapSince = null
        moving = false
        if (score == null) return

        level.reset()
        lastLevelAt = null
        total.push(score.total)
        tier.push(total.display, nowMs)
        val values = score.features().mapIndexed { index, value ->
            dimensions[index].push((value * 100).roundToInt())
            dimensions[index].display
        }
        previous = Display(State.SCORED, values, score.advice, tier.tier, total = total.display)
    }

    fun display(nowMs: Long, measuredLevel: Int?): Display {
        if (previous != null && expired(nowMs)) clearSubjectScore()
        val valid = previous
        if (valid != null) {
            val holding = gapSince?.let { moving || nowMs - it >= MarkHoldMs } == true
            return if (holding) {
                valid.copy(state = State.HOLDING, message = "暂保留上次评分")
            } else {
                valid.copy(trend = if (tier.isTrendVisible(nowMs)) tier.trendSymbol() else "")
            }
        }

        if (measuredLevel != null) {
            val previousLevelAt = lastLevelAt
            if (previousLevelAt == null || nowMs - previousLevelAt >= LevelRefreshMs) {
                level.push(measuredLevel)
                lastLevelAt = nowMs
            }
            val text = if (moving) "停稳后刷新构图" else "未确认主体"
            return Display(State.LEVEL_ONLY, listOf(0, 0, 0, level.display), text)
        }

        level.reset()
        lastLevelAt = null
        return Display(State.WAITING, emptyBars, if (moving) "停稳后刷新构图" else "请对准主体")
    }

    private fun expired(nowMs: Long): Boolean = gapSince?.let { nowMs - it >= HoldMs } == true

    private fun clearSubjectScore() {
        previous = null
        total.reset()
        tier.reset()
        dimensions.forEach { it.reset() }
    }

    private companion object {
        const val HoldMs = 700L
        const val MarkHoldMs = 180L
        const val LevelRefreshMs = 400L
        val emptyBars = listOf(0, 0, 0, 0)
    }
}
