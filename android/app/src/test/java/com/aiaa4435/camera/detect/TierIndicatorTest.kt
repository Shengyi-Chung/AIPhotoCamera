package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 档位指示器测试。
 *
 * 用档位替代精确分数，是为了避免用户"追数字"。
 * 但档位边界必须准确，否则用户会觉得"明明差不多，怎么降了一档"。
 */
class TierIndicatorTest {

    private var now = 0L

    @Test
    fun `档位边界正确`() {
        val t = TierIndicator()
        t.push(85, now)
        assertEquals(TierIndicator.Tier.EXCELLENT, t.tier)

        t.push(84, now)
        assertEquals(TierIndicator.Tier.GOOD, t.tier)

        t.push(70, now)
        assertEquals(TierIndicator.Tier.GOOD, t.tier)

        t.push(69, now)
        assertEquals(TierIndicator.Tier.FAIR, t.tier)

        t.push(0, now)
        assertEquals(TierIndicator.Tier.FAIR, t.tier)

        t.push(100, now)
        assertEquals(TierIndicator.Tier.EXCELLENT, t.tier)
    }

    @Test
    fun `首次不产生趋势`() {
        val t = TierIndicator()
        t.push(80, now)
        assertEquals(TierIndicator.Trend.NONE, t.trend)
    }

    @Test
    fun `分数提升显示向上`() {
        val t = TierIndicator()
        t.push(72, now)
        now += 1000
        t.push(80, now)
        assertEquals(TierIndicator.Trend.UP, t.trend)
        assertEquals("↑", t.trendSymbol())
    }

    @Test
    fun `分数下降显示向下`() {
        val t = TierIndicator()
        t.push(80, now)
        now += 1000
        t.push(72, now)
        assertEquals(TierIndicator.Trend.DOWN, t.trend)
        assertEquals("↓", t.trendSymbol())
    }

    @Test
    fun `小幅变化不显示趋势`() {
        val t = TierIndicator()
        t.push(80, now)
        now += 1000
        t.push(82, now)   // 只差 2 分
        assertEquals(TierIndicator.Trend.NONE, t.trend)
    }

    @Test
    fun `趋势符号会超时消失`() {
        val t = TierIndicator()
        t.trendDurationMs = 3000
        t.push(70, 0)
        t.push(85, 1000)
        assertEquals(TierIndicator.Trend.UP, t.trend)

        assertTrue("3 秒内应可见", t.isTrendVisible(2000))
        assertFalse("超过 3 秒应隐藏", t.isTrendVisible(4500))
    }

    @Test
    fun `档位变化能被检测到`() {
        val t = TierIndicator()
        assertTrue("首次设置档位应算变化", t.push(80, now))
        assertFalse("同档位不算变化", t.push(82, now))
        assertTrue("跨档应算变化", t.push(60, now))
    }

    @Test
    fun `reset 后清空`() {
        val t = TierIndicator()
        t.push(90, now)
        t.reset()
        assertEquals(null, t.tier)
        assertEquals(TierIndicator.Trend.NONE, t.trend)
    }
}
