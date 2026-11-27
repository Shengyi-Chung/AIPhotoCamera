package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SubjectStabilizer 单测。
 *
 * 核心要验证的命题：
 * **只要陀螺仪给出的补偿是准的，框就应该完全不动 —— 哪怕检测结果在抖。**
 */
class SubjectStabilizerTest {

    private var fakeNow = 0L
    private fun newStabilizer() = SubjectStabilizer { fakeNow }
    private fun tick(ms: Long = 16L) { fakeNow += ms }

    private fun sub(cx: Float, cy: Float, w: Float = 0.3f, h: Float = 0.3f) =
        Subject(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)

    @Test
    fun `首次检测直接采纳`() {
        val s = newStabilizer()
        val out = s.correct(sub(0.4f, 0.6f), gyroAvailable = true, sameScene = true)
        assertEquals(0.4f, out!!.cx, 1e-4f)
        assertEquals(0.6f, out.cy, 1e-4f)
        assertTrue(s.tracking)
    }

    @Test
    fun `陀螺仪补偿完全准确时框纹丝不动`() {
        val s = newStabilizer()
        s.correct(sub(0.5f, 0.5f), true, true)

        var maxDev = 0f
        repeat(30) {
            tick()
            val moved = s.advance(0f to 0f)!!
            maxDev = maxOf(maxDev, kotlin.math.abs(moved.cx - 0.5f))
        }
        assertTrue("陀螺仪准确时框不该动，偏差 ${maxDev * 100}%", maxDev < 1e-5f)
    }

    @Test
    fun `只有检测 没有陀螺仪推进时 框靠纠正慢慢移动`() {
        val s = newStabilizer()
        s.correct(sub(0.3f, 0.3f), true, true)

        repeat(20) {
            tick()
            s.correct(sub(0.7f, 0.7f), true, false)   // 强制走纠正路径
        }
        val out = s.correct(sub(0.7f, 0.7f), true, false)!!
        assertTrue(
            "20 次纠正后应基本追到 0.7，实际 ${out.cx}",
            kotlin.math.abs(out.cx - 0.7f) < 0.05f
        )
    }

    @Test
    fun `纠正速率小 单次检测的抖动被大幅压制`() {
        val s = newStabilizer()
        s.correct(sub(0.5f, 0.5f), true, true)

        var maxDev = 0f
        repeat(20) { i ->
            tick()
            val noisy = 0.5f + if (i % 2 == 0) 0.05f else -0.05f
            val out = s.correct(sub(noisy, noisy), true, true)!!
            maxDev = maxOf(maxDev, kotlin.math.abs(out.cx - 0.5f))
        }
        assertTrue(
            "±5% 的检测抖动应被压到 1.5% 以内，实际 ${maxDev * 100}%",
            maxDev < 0.015f
        )
    }

    @Test
    fun `场景跳变时直接采纳不留拖影`() {
        val s = newStabilizer()
        s.correct(sub(0.2f, 0.2f), true, true)
        // 检测突然出现在 0.8（换了主体）
        val out = s.correct(sub(0.8f, 0.8f), true, sameScene = true)!!
        assertEquals("跳变应直接采纳，不慢慢追", 0.8f, out.cx, 1e-3f)
    }

    @Test
    fun `同一场景标志为 false 时直接采纳`() {
        val s = newStabilizer()
        s.correct(sub(0.3f, 0.3f), true, true)
        val out = s.correct(sub(0.45f, 0.45f), true, sameScene = false)!!
        assertEquals(0.45f, out.cx, 1e-3f)
    }

    @Test
    fun `这帧没检出时保持预测不闪烁`() {
        val s = newStabilizer()
        s.correct(sub(0.5f, 0.5f), true, true)

        // 陀螺仪推了一帧
        s.advance(0.02f to 0f)
        val before = s.correct(null, true, true)!!.cx

        // 再没有检测的几帧里，框应该还在（不能变 null）
        repeat(3) {
            val out = s.correct(null, true, true)
            assertTrue("没检出时框不该消失", out != null)
            assertEquals("没检出时框不该乱动", before, out!!.cx, 1e-5f)
        }
    }

    @Test
    fun `陀螺仪补偿会真实移动框`() {
        val s = newStabilizer()
        s.correct(sub(0.5f, 0.5f), true, true)

        val out = s.advance(0.05f to -0.03f)!!
        assertEquals("x 应移动 5%", 0.55f, out.cx, 1e-4f)
        assertEquals("y 应移动 -3%", 0.47f, out.cy, 1e-4f)
    }

    @Test
    fun `补偿被钳制在画面内`() {
        val s = newStabilizer()
        s.correct(sub(0.95f, 0.5f), true, true)
        val out = s.advance(0.2f to 0f)!!
        assertTrue("框不该跑出画面", out.right <= 1.0f + 1e-5f)
    }

    @Test
    fun `没有陀螺仪时退回平滑模式`() {
        val s = newStabilizer()
        s.correct(sub(0.3f, 0.3f), false, true)
        assertEquals(SubjectStabilizer.Mode.FALLBACK, s.lastMode)

        val out = s.correct(sub(0.35f, 0.35f), false, true)!!
        // 应该移动了，但没到 0.35
        assertTrue("应部分跟随", out.cx > 0.3f && out.cx < 0.35f)
    }

    @Test
    fun `未跟踪时 advance 返回 null`() {
        val s = newStabilizer()
        assertFalse(s.tracking)
        assertNull(s.advance(0.01f to 0.01f))
    }

    @Test
    fun `reset 后回到未跟踪`() {
        val s = newStabilizer()
        s.correct(sub(0.5f, 0.5f), true, true)
        assertTrue(s.tracking)
        s.reset()
        assertFalse(s.tracking)
        assertEquals(SubjectStabilizer.Mode.NONE, s.lastMode)
    }

    @Test
    fun `尺寸也跟着收敛`() {
        val s = newStabilizer()
        s.correct(Subject(0.4f, 0.4f, 0.6f, 0.6f), true, true)   // 0.2 x 0.2
        repeat(40) {
            s.correct(Subject(0.3f, 0.3f, 0.7f, 0.7f), true, true)   // 0.4 x 0.4
        }
        val out = s.correct(Subject(0.3f, 0.3f, 0.7f, 0.7f), true, true)!!
        assertTrue("宽度应收敛到 0.4，实际 ${out.width}", kotlin.math.abs(out.width - 0.4f) < 0.02f)
    }
}
