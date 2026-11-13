package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运动检测测试。
 *
 * 这是"分数不再乱跳"的核心机制。必须锁住三件事：
 *  1. 手抖被忽略，不打断静止计时
 *  2. 小幅微调也不打断（否则用户永远等不到"停稳"）
 *  3. 真正的移动才重置
 */
class MotionDetectorTest {

    /** 模拟时间流逝 */
    private var now = 0L
    private fun tick(ms: Long) { now += ms }

    @Test
    fun `首次输入直接进入停稳`() {
        val m = MotionDetector()
        m.update(0.5f, 0.5f, now)
        assertTrue("首帧应视为停稳", m.settled)
    }

    @Test
    fun `手抖不打断静止计时`() {
        val m = MotionDetector(jitterThreshold = 0.015f, settleMs = 500)
        m.update(0.5f, 0.5f, now)

        // 连续几帧 1% 以内的抖动（典型手抖）
        repeat(10) {
            tick(50)
            m.update(0.505f, 0.503f, now)   // 位移约 0.58%
        }
        assertEquals("应判为手抖", MotionDetector.MotionLevel.STILL, m.lastLevel)
        assertTrue("手抖不应打断停稳", m.settled)
    }

    @Test
    fun `小幅微调不重置静止计时`() {
        val m = MotionDetector(jitterThreshold = 0.015f, movingThreshold = 0.04f, settleMs = 500)
        m.update(0.50f, 0.50f, now)

        tick(100)
        // 2.5% 位移 = 微调区
        m.update(0.515f, 0.51f, now)
        assertEquals("应判为微调", MotionDetector.MotionLevel.ADJUSTING, m.lastLevel)
        assertTrue("微调不应重置停稳状态", m.settled)

        tick(400)
        m.update(0.515f, 0.51f, now)
        assertTrue("微调后仍应停稳", m.settled)
    }

    @Test
    fun `真实移动会重置停稳`() {
        val m = MotionDetector(movingThreshold = 0.04f, settleMs = 500)
        m.update(0.50f, 0.50f, now)
        assertTrue(m.settled)

        tick(50)
        // 10% 位移 = 真实移动
        m.update(0.60f, 0.60f, now)
        assertEquals("应判为移动", MotionDetector.MotionLevel.MOVING, m.lastLevel)
        assertFalse("移动后应取消停稳", m.settled)
    }

    @Test
    fun `移动后需要重新累计稳定时间`() {
        val m = MotionDetector(movingThreshold = 0.04f, settleMs = 500)
        m.update(0.50f, 0.50f, now)

        tick(50)
        m.update(0.60f, 0.60f, now)    // 移动
        assertFalse(m.settled)

        // 只过 300ms（不足 500）
        tick(300)
        m.update(0.60f, 0.60f, now)
        assertFalse("不足 500ms 不应停稳", m.settled)

        // 再过 250ms，累计 550ms
        tick(250)
        m.update(0.60f, 0.60f, now)
        assertTrue("超过 500ms 应停稳", m.settled)
    }

    @Test
    fun `停稳后才允许刷新分数`() {
        val m = MotionDetector(movingThreshold = 0.04f, settleMs = 500, refreshIntervalMs = 800)
        m.update(0.50f, 0.50f, now)

        // 停稳状态 + 首次 → 允许
        assertTrue("停稳首次应允许刷新", m.shouldRefresh(now))

        // 立刻再来 → 不允许（未到 800ms）
        tick(100)
        assertFalse("未到间隔不应刷新", m.shouldRefresh(now))

        // 到 800ms → 允许
        tick(800)
        assertTrue("到了间隔应刷新", m.shouldRefresh(now))
    }

    @Test
    fun `移动中不允许刷新`() {
        val m = MotionDetector(movingThreshold = 0.04f, settleMs = 500)
        m.update(0.50f, 0.50f, now)
        tick(50)
        m.update(0.70f, 0.70f, now)   // 移动
        assertFalse("移动中不应刷新", m.shouldRefresh(now))
    }

    @Test
    fun `没检测到主体时不算移动`() {
        val m = MotionDetector()
        m.update(0.5f, 0.5f, now)
        m.update(null, null, now)
        assertEquals(MotionDetector.MotionLevel.STILL, m.lastLevel)
        assertEquals(0f, m.lastDisplacement, 1e-6f)
    }

    @Test
    fun `reset 后重新开始`() {
        val m = MotionDetector()
        m.update(0.5f, 0.5f, now)
        m.update(0.9f, 0.9f, now)
        m.reset()
        assertFalse(m.settled)
        m.update(0.2f, 0.2f, now)
        assertTrue("reset 后首帧应停稳", m.settled)
    }

    @Test
    fun `位移量被记录用于调试`() {
        val m = MotionDetector()
        m.update(0.50f, 0.50f, now)
        tick(50)
        m.update(0.53f, 0.54f, now)   // 位移 5%
        assertTrue("应记录位移量，实际 ${m.lastDisplacement}", m.lastDisplacement > 0.04f)
    }
}
