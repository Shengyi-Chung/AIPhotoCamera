package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 分数平滑测试。
 *
 * 用户反馈："分数的波动有点快"。
 * 这里锁住两条必须同时成立的性质：
 *  1. **小幅抖动被压住**（数字不能每帧乱跳）
 *  2. **大幅变化立刻跟上**（用户真调整了构图要马上看到）
 */
class ScoreSmootherTest {

    @Test
    fun `首次输入直接采纳`() {
        val s = ScoreSmoother()
        assertTrue(s.push(80))
        assertEquals(80, s.display)
    }

    @Test
    fun `在 80 附近小幅抖动时显示值稳定`() {
        val s = ScoreSmoother()
        s.push(80)
        val jitter = intArrayOf(81, 79, 82, 78, 80, 81, 79, 80)
        var changes = 0
        repeat(30) { i ->
            if (s.push(jitter[i % jitter.size])) changes++
        }
        // 30 帧 ±2 分的抖动，显示值变化不应超过 3 次
        assertTrue("抖动应被压制，实际变化 $changes 次", changes <= 3)
    }

    @Test
    fun `大幅提升时快速跟上`() {
        val s = ScoreSmoother()
        s.push(50)
        // 用户调整构图，分数突然到 90
        var frames = 0
        while (s.display < 85 && frames < 20) {
            s.push(90)
            frames++
        }
        assertTrue("应在大幅变化时快速跟上，实际用了 $frames 帧", frames <= 8)
    }

    @Test
    fun `大幅下降时也能跟上`() {
        val s = ScoreSmoother()
        s.push(90)
        var frames = 0
        while (s.display > 55 && frames < 20) {
            s.push(50)
            frames++
        }
        assertTrue("下降也应快速跟上，实际用了 $frames 帧", frames <= 8)
    }

    @Test
    fun `死区阻止相邻整数来回跳`() {
        val s = ScoreSmoother()
        s.push(80)
        // 79.9 和 80.1 之间来回，不应触发 79/80 的闪烁
        val values = mutableListOf<Int>()
        repeat(40) { i ->
            s.push(if (i % 2 == 0) 80 else 81)
            values.add(s.display)
        }
        val distinct = values.distinct()
        assertTrue("不应在多个整数间来回跳，实际出现过 $distinct", distinct.size <= 2)
    }

    @Test
    fun `reset 后重新开始`() {
        val s = ScoreSmoother()
        s.push(80)
        s.reset()
        s.push(30)
        assertEquals(30, s.display)
    }

    @Test
    fun `显示值始终在合理范围`() {
        val s = ScoreSmoother()
        for (v in listOf(0, 50, 100, 0, 100, 20)) {
            repeat(5) { s.push(v) }
            assertTrue("显示值越界: ${s.display}", s.display in 0..100)
        }
    }

    @Test
    fun `稳定输入时显示值收敛到真实值`() {
        val s = ScoreSmoother()
        s.push(50)
        repeat(60) { s.push(75) }
        assertTrue("应收敛到 75，实际 ${s.display}", abs(s.display - 75) <= 1)
    }
}
