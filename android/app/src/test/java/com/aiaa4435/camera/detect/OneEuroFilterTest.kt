package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * One Euro 滤波器单测。
 *
 * 核心要验证的是一个**固定 EMA 做不到的事情**：
 * 同一套参数下，「静止时要稳」和「快速移动时要跟手」同时成立。
 */
class OneEuroFilterTest {

    private val frameMs = 50L  // 20fps

    @Test
    fun `首次输入直接采纳，不从零爬上来`() {
        val f = OneEuroFilter()
        val out = f.filter(0.7f, 0L)
        assertEquals("首帧必须直接输出输入值", 0.7f, out, 1e-6f)
    }

    @Test
    fun `静止输入下输出几乎不变`() {
        val f = OneEuroFilter()
        var t = 0L
        var last = f.filter(0.5f, t)
        repeat(30) {
            t += frameMs
            // 6e-4 对应 0.06%/帧，典型的手持微抖
            last = f.filter(0.5f + 6e-4f, t)
        }
        assertEquals("静止时输出必须贴住输入", 0.5f + 6e-4f, last, 1e-3f)
    }

    @Test
    fun `对周期抖动有显著压制`() {
        val f = OneEuroFilter()
        var t = 0L
        f.filter(0.5f, t)
        var maxDev = 0f
        // 手抖：±1.5% 来回摆
        repeat(60) { i ->
            t += frameMs
            val noise = if (i % 2 == 0) 0.015f else -0.015f
            val out = f.filter(0.5f + noise, t)
            if (i > 4) maxDev = maxOf(maxDev, abs(out - 0.5f))
        }
        assertTrue(
            "±1.5% 的手抖应被压到 0.6% 以内，实际 ${maxDev * 100}%",
            maxDev < 0.006f
        )
    }

    @Test
    fun `快速移动时能跟上`() {
        val f = OneEuroFilter()
        var t = 0L
        f.filter(0.1f, t)
        // 每帧 8% 快速移动，走 8 帧到 0.74
        repeat(8) {
            t += frameMs
            f.filter(0.1f + 0.08f * (it + 1), t)
        }
        val out = f.filter(0.74f, t + frameMs)
        assertTrue(
            "快速移动到 0.74 后应基本跟上，实际 $out",
            abs(out - 0.74f) < 0.05f
        )
    }

    @Test
    fun `同一实例在静止和快速移动下都表现正确`() {
        // 这才是 One Euro 的价值：一套参数兼顾两种场景
        val f = OneEuroFilter()
        var t = 0L
        f.filter(0.5f, t)

        // 阶段 1：静止抖动
        var restMax = 0f
        repeat(30) { i ->
            t += frameMs
            val out = f.filter(0.5f + if (i % 2 == 0) 0.015f else -0.015f, t)
            if (i > 4) restMax = maxOf(restMax, abs(out - 0.5f))
        }

        // 阶段 2：突然快速移动
        repeat(10) {
            t += frameMs
            f.filter(0.5f + 0.05f * (it + 1), t)
        }
        val moved = f.filter(1.0f, t + frameMs)

        assertTrue("静止阶段要稳，抖动 ${restMax * 100}%", restMax < 0.008f)
        assertTrue("移动阶段要跟手，输出 $moved", abs(moved - 1.0f) < 0.05f)
    }

    @Test
    fun `快速移动时 alpha 明显大于静止时`() {
        val f = OneEuroFilter()
        var t = 0L
        f.filter(0.5f, t)
        // 先静止一段时间，让速度估计降下来
        repeat(20) { t += frameMs; f.filter(0.5f, t) }
        val restAlpha = f.lastAlpha

        // 然后快速移动
        repeat(6) { i -> t += frameMs; f.filter(0.5f + 0.06f * (i + 1), t) }
        val movingAlpha = f.lastAlpha

        assertTrue(
            "移动时 alpha($movingAlpha) 应明显大于静止时($restAlpha)",
            movingAlpha > restAlpha + 0.2f
        )
    }

    @Test
    fun `时间戳异常不会产生 NaN 或爆炸`() {
        val f = OneEuroFilter()
        f.filter(0.5f, 1000L)
        // dt 为负
        val a = f.filter(0.6f, 900L)
        // dt 极大
        val b = f.filter(0.7f, 900_000L)
        assertFalse(a.isNaN()); assertFalse(a.isInfinite())
        assertFalse(b.isNaN()); assertFalse(b.isInfinite())
        assertTrue("输出应在输入范围内", b in 0.4f..0.8f)
    }

    @Test
    fun `reset 后重新初始化`() {
        val f = OneEuroFilter()
        f.filter(0.2f, 0L)
        f.filter(0.9f, frameMs)
        f.reset()
        assertFalse(f.initialized)
        val out = f.filter(0.4f, 2 * frameMs)
        assertEquals("reset 后应直接采纳新值", 0.4f, out, 1e-6f)
    }

    @Test
    fun `NaN 输入被忽略`() {
        val f = OneEuroFilter()
        f.filter(0.5f, 0L)
        val out = f.filter(Float.NaN, frameMs)
        assertEquals("NaN 应被忽略，保持上次输出", 0.5f, out, 1e-6f)
    }

    // ---------------- 二维版本 ----------------

    @Test
    fun `二维滤波斜向移动不画弧`() {
        val f = OneEuroPointFilter()
        var t = 0L
        f.filter(0.2f, 0.2f, t)
        // 斜向匀速移动，x 和 y 同步
        repeat(10) {
            t += frameMs
            f.filter(0.2f + 0.05f * (it + 1), 0.2f + 0.05f * (it + 1), t)
        }
        val (x, y) = f.filter(0.7f, 0.7f, t + frameMs)
        assertEquals(
            "斜向移动时 x/y 应同步，否则框会走弧线",
            x, y, 1e-4f
        )
    }

    @Test
    fun `二维滤波静止时稳定`() {
        val f = OneEuroPointFilter()
        var t = 0L
        f.filter(0.5f, 0.5f, t)
        var maxDev = 0f
        repeat(40) { i ->
            t += frameMs
            val d = if (i % 2 == 0) 0.012f else -0.012f
            val (x, y) = f.filter(0.5f + d, 0.5f + d, t)
            if (i > 4) maxDev = maxOf(maxDev, abs(x - 0.5f), abs(y - 0.5f))
        }
        assertTrue("二维抖动压制不足: ${maxDev * 100}%", maxDev < 0.006f)
    }

    @Test
    fun `二维滤波首次输入直接采纳`() {
        val f = OneEuroPointFilter()
        val (x, y) = f.filter(0.3f, 0.8f, 0L)
        assertEquals(0.3f, x, 1e-6f)
        assertEquals(0.8f, y, 1e-6f)
    }
}
