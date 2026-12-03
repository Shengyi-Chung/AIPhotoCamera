package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreBarFeedbackTest {
    private val score = CompositionScorer.Score(72, 0.62f, 0.38f, 1f, 0.90f, "主体偏小")

    @Test
    fun `a missed frame leaves the grade and all four bars in place`() {
        val feedback = ScoreBarFeedback()
        feedback.update(score, nowMs = 1_000)
        val before = feedback.display(1_010, measuredLevel = null)
        feedback.interrupt(1_100)
        assertEquals(before, feedback.display(1_160, measuredLevel = 93))
        feedback.update(null, nowMs = 1_190)
        assertEquals(before, feedback.display(1_240, measuredLevel = null))
        assertFalse(feedback.needsSample(1_240))
    }

    @Test
    fun `movement holds the previous values briefly then shows only measured level`() {
        val feedback = ScoreBarFeedback()
        feedback.update(score, nowMs = 1_000)
        feedback.interrupt(1_100, moving = true)
        val held = feedback.display(1_799, measuredLevel = 84)
        assertEquals(ScoreBarFeedback.State.HOLDING, held.state)
        assertEquals(listOf(62, 38, 100, 90), held.bars)
        val partial = feedback.display(1_800, measuredLevel = 84)
        assertEquals(ScoreBarFeedback.State.LEVEL_ONLY, partial.state)
        assertEquals(listOf(0, 0, 0, 84), partial.bars)
        assertNull(partial.tier)
        assertNull(partial.total)
        assertTrue(feedback.needsSample(1_800))
        assertEquals(ScoreBarFeedback.State.WAITING, feedback.display(1_820, measuredLevel = null).state)
    }

    @Test
    fun `raw bar noise is smoothed without blending with a score that has expired`() {
        val feedback = ScoreBarFeedback()
        feedback.update(score, nowMs = 1_000)
        feedback.update(score.copy(total = 74, thirds = 0.65f), nowMs = 1_800)
        assertEquals(62, feedback.display(1_800, measuredLevel = null).bars[0])
        feedback.interrupt(1_900)
        feedback.update(score.copy(total = 44, thirds = 0.26f), nowMs = 2_650)
        val current = feedback.display(2_651, measuredLevel = null)
        assertEquals(26, current.bars[0])
        assertEquals(44, current.total)
        assertEquals(TierIndicator.Tier.FAIR, current.tier)
    }

    @Test
    fun `grade changes use different entry and exit thresholds`() {
        val indicator = TierIndicator(hysteresisPoints = 3)
        indicator.push(71, 100)
        assertEquals(TierIndicator.Tier.GOOD, indicator.tier)
        indicator.push(69, 200)
        assertEquals(TierIndicator.Tier.GOOD, indicator.tier)
        indicator.push(66, 300)
        assertEquals(TierIndicator.Tier.FAIR, indicator.tier)
        indicator.push(72, 400)
        assertEquals(TierIndicator.Tier.FAIR, indicator.tier)
        indicator.push(73, 500)
        assertEquals(TierIndicator.Tier.GOOD, indicator.tier)
    }

    @Test
    fun `small stabilized shifts stay settled while a confirmed turn requires a pause`() {
        val motion = MotionDetector(movingThreshold = 0.055f, settleMs = 350)
        motion.update(0.42f, 0.40f, 1_000)
        motion.update(0.45f, 0.40f, 1_080)
        assertTrue(motion.settled)
        motion.markTurning(1_100)
        motion.update(0.45f, 0.40f, 1_449)
        assertFalse(motion.settled)
        motion.update(0.45f, 0.40f, 1_450)
        assertTrue(motion.settled)
    }
}
