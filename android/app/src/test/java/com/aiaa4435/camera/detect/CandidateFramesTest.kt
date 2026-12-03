package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 候选构图测试。
 *
 * "最佳构图"按钮的核心：给用户一个推荐取景框，
 * 用户移动手机让画面与之重合。
 */
class CandidateFramesTest {

    @Test
    fun `different crop bounds stay distinct and preserve viewport aspect ratio`() {
        val candidates = CandidateFrames.generate(Subject(0.4f, 0.4f, 0.6f, 0.6f))
        assertEquals(3, candidates.size)
        assertTrue(candidates.any { it.name == "居中" })
        candidates.forEach {
            assertEquals(it.right - it.left, it.bottom - it.top, 0.0001f)
        }
    }

    @Test
    fun `apply the same horizon change to every candidate`() {
        val subject = Subject(0.4f, 0.4f, 0.6f, 0.6f)
        val level = CandidateFrames.generate(subject, 0f, true)
        val tilted = CandidateFrames.generate(subject, 12f, true)
        assertEquals(level.map { it.name }, tilted.map { it.name })
        level.zip(tilted).forEach { (a, b) ->
            assertTrue(a.score - b.score in 14..16)
        }
    }

    private fun subject(cx: Float, cy: Float, w: Float = 0.20f, h: Float = 0.35f) =
        Subject(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)

    @Test
    fun `没有主体时不生成候选`() {
        assertTrue(CandidateFrames.generate(null).isEmpty())
    }

    @Test
    fun `有主体时生成候选且按分数降序`() {
        val s = subject(0.75f, 0.70f)   // 主体在右下角（不好的构图）
        val list = CandidateFrames.generate(s)

        assertTrue("应有候选", list.isNotEmpty())
        for (i in 1 until list.size) {
            assertTrue(
                "应按分数降序：${list[i - 1].score} < ${list[i].score}",
                list[i - 1].score >= list[i].score
            )
        }
    }

    @Test
    fun `候选框都在画面范围内`() {
        val cases = listOf(
            subject(0.1f, 0.1f),
            subject(0.9f, 0.9f),
            subject(0.5f, 0.5f),
            subject(0.95f, 0.05f)
        )
        for (s in cases) {
            for (c in CandidateFrames.generate(s)) {
                assertTrue("left 越界: ${c.left}", c.left in 0f..1f)
                assertTrue("top 越界: ${c.top}", c.top in 0f..1f)
                assertTrue("right 越界: ${c.right}", c.right in 0f..1f)
                assertTrue("bottom 越界: ${c.bottom}", c.bottom in 0f..1f)
                assertTrue("框宽应为正", c.right > c.left)
                assertTrue("框高应为正", c.bottom > c.top)
            }
        }
    }

    @Test
    fun `主体在恶劣位置时推荐构图分数应更高`() {
        // 主体贴右下角：当前构图很差
        val s = subject(0.88f, 0.85f)
        val current = CompositionScorer.score(s)

        val best = CandidateFrames.generate(s).firstOrNull()
        assertNotNull(best)

        assertTrue(
            "推荐构图(${best!!.score}) 应优于当前(${current.total})",
            best.score > current.total
        )
    }

    @Test
    fun `主体已经居中时推荐不会大幅倒退`() {
        val s = subject(0.5f, 0.5f, w = 0.35f, h = 0.40f)
        val current = CompositionScorer.score(s)
        val best = CandidateFrames.generate(s).firstOrNull()

        // 已经不错时，推荐分数不该比当前低太多（避免"越建议越差"）
        assertTrue(
            "推荐(${best?.score}) 不应远低于当前(${current.total})",
            best == null || best.score >= current.total - 15
        )
    }

    @Test
    fun `候选数量有上限`() {
        val s = subject(0.4f, 0.4f)
        assertTrue("最多 3 个候选", CandidateFrames.generate(s).size <= 3)
    }

    @Test
    fun `分数在 0 到 100 之间`() {
        val s = subject(0.3f, 0.3f)
        for (c in CandidateFrames.generate(s)) {
            assertTrue("分数越界: ${c.score}", c.score in 0..100)
        }
    }
}
