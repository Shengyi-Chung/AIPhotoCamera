package com.aiaa4435.camera.detect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceLearnerTest {

    private fun f(t: Float, s: Float, b: Float, l: Float) = floatArrayOf(t, s, b, l)

    @Test
    fun `未达门槛时不生效，回退到教材默认权重`() {
        val p = PreferenceLearner()
        repeat(PreferenceLearner.MIN_SAMPLES - 1) { i ->
            p.feedback(f(0.9f, 0.9f, 0.9f, 0.9f), i % 2 == 0)
        }
        assertFalse(p.ready)
        assertNull("样本不足时必须返回 null，让调用方用默认值", p.weights)
    }

    @Test
    fun `达到门槛后权重和为 1`() {
        val p = PreferenceLearner()
        repeat(20) { p.feedback(f(0.8f, 0.3f, 0.4f, 0.9f), true) }
        val w = p.weights
        assertNotNull(w)
        val sum = w!!.sum()
        assertEquals("权重必须归一化，否则总分不可比", 1f, sum, 1e-3f)
    }

    @Test
    fun `每个维度都不被压死`() {
        val p = PreferenceLearner()
        // 疯狂否定三分法、只肯定水平度
        repeat(60) { p.feedback(f(0.99f, 0.99f, 0.99f, 0.99f), false) }
        repeat(60) { p.feedback(f(0.0f, 0.5f, 0.5f, 1.0f), true) }
        val w = p.weights!!
        for (i in w.indices) {
            assertTrue(
                "第 $i 维权重 ${w[i]} 低于下限，会让该维度永久失效",
                w[i] >= PreferenceLearner.MIN_WEIGHT - 1e-3f
            )
            assertFalse("权重出现 NaN", w[i].isNaN())
        }
    }

    @Test
    fun `用户反复肯定某维度时该维度权重上升`() {
        val p = PreferenceLearner()
        // 场景：主体居中、大小合适，但地平线永远歪（level 低），用户每次都说"好"
        // → 系统应学到"这个人不在乎水平度"，即水平度权重下降
        repeat(40) {
            p.feedback(f(1.0f, 1.0f, 1.0f, 0.0f), liked = true)
        }
        val w = p.weights!!
        val levelIdx = PreferenceLearner.Dim.LEVEL.ordinal
        assertTrue(
            "用户明确表示不在乎水平度，该维度权重应低于默认 ${PreferenceLearner.DEFAULT_WEIGHTS[levelIdx]}，" +
                "实际 ${w[levelIdx]}",
            w[levelIdx] < PreferenceLearner.DEFAULT_WEIGHTS[levelIdx]
        )
    }

    @Test
    fun `用户反复否定某维度时该维度权重上升`() {
        val p = PreferenceLearner()
        // 场景：其他三项都完美，只有三分法差，用户每次都说"不行"
        // → 系统应学到"这个人很在意三分法"
        repeat(40) {
            p.feedback(f(0.0f, 1.0f, 1.0f, 1.0f), liked = false)
        }
        val w = p.weights!!
        val thirdsIdx = PreferenceLearner.Dim.THIRDS.ordinal
        assertTrue(
            "三分法被反复否定，其权重应上升，实际 ${w[thirdsIdx]}",
            w[thirdsIdx] > PreferenceLearner.DEFAULT_WEIGHTS[thirdsIdx]
        )
    }

    @Test
    fun `一致点赞时模型对自己的判断越来越自信`() {
        val p = PreferenceLearner()
        val good = f(1f, 1f, 1f, 1f)
        repeat(30) { p.feedback(good, true) }
        // 同样的"好"样本，在模型已经学到"这是好"之后，梯度应趋于 0
        // 用序列化里的 bias 做代理：bias 应为正（整体倾向喜欢）
        val data = p.serialize()
        assertTrue("一致点赞后 bias 应为正，实际 ${data[4]}", data[4] > 0f)
    }

    @Test
    fun `序列化与恢复一致`() {
        val a = PreferenceLearner()
        repeat(15) { i -> a.feedback(f(0.6f, 0.7f, 0.8f, 0.9f), i % 3 != 0) }
        val snapshotA = a.weights!!.copyOf()
        val samplesA = a.samples
        val likesA = a.likes

        val b = PreferenceLearner()
        b.restore(a.serialize())

        assertEquals("样本数应恢复", samplesA, b.samples)
        assertEquals("点赞数应恢复", likesA, b.likes)
        assertArrayEquals("权重应完全恢复", snapshotA, b.weights!!, 1e-6f)
    }

    @Test
    fun `写坏的状态被丢弃而不是给出乱分`() {
        val p = PreferenceLearner()
        repeat(15) { p.feedback(f(0.5f, 0.5f, 0.5f, 0.5f), true) }
        assertTrue(p.ready)

        // 磁盘数据损坏：出现 NaN
        p.restore(floatArrayOf(Float.NaN, 0.25f, 0.25f, 0.15f, 0f, 20f, 10f))
        assertEquals("坏数据应触发重置", 0, p.samples)
        assertFalse(p.ready)

        // 全 0 权重也是坏数据
        repeat(15) { p.feedback(f(0.5f, 0.5f, 0.5f, 0.5f), true) }
        p.restore(floatArrayOf(0f, 0f, 0f, 0f, 0f, 20f, 10f))
        assertEquals("全 0 权重应触发重置", 0, p.samples)
    }

    @Test
    fun `restore 传入 null 或短数组时保持原有状态`() {
        val p = PreferenceLearner()
        repeat(15) { p.feedback(f(0.5f, 0.5f, 0.5f, 0.5f), true) }
        val before = p.weights!!.copyOf()

        p.restore(null)
        assertArrayEquals(before, p.weights!!, 1e-6f)

        p.restore(floatArrayOf(1f, 2f))
        assertArrayEquals(before, p.weights!!, 1e-6f)
    }

    @Test
    fun `reset 回到教材默认`() {
        val p = PreferenceLearner()
        repeat(20) { p.feedback(f(0.1f, 0.9f, 0.9f, 0.9f), false) }
        assertTrue(p.ready)

        p.reset()
        assertFalse(p.ready)
        assertEquals(0, p.samples)
        assertEquals(0, p.likes)
        assertNull(p.weights)
    }

    @Test
    fun `特征数量不对时抛异常`() {
        val p = PreferenceLearner()
        try {
            p.feedback(floatArrayOf(0.5f, 0.5f, 0.5f), true)
            throw AssertionError("应当抛出 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // 预期
        }
    }

    @Test
    fun `极端输入不会产生 NaN`() {
        val p = PreferenceLearner()
        repeat(50) {
            p.feedback(f(0f, 0f, 0f, 0f), false)
            p.feedback(f(1f, 1f, 1f, 1f), true)
        }
        val w = p.weights!!
        for (v in w) assertFalse("出现 NaN 或 Infinity", v.isNaN() || v.isInfinite())
        assertEquals(1f, w.sum(), 1e-3f)
    }

    @Test
    fun `个性化权重接入评分器后总分仍在 0 到 100`() {
        val p = PreferenceLearner()
        repeat(30) { p.feedback(f(0.2f, 0.9f, 0.9f, 0.1f), true) }
        CompositionScorer.setPersonalWeights(p.weights)
        try {
            val subject = subj(0.35f, 0.35f, 0.40f, 0.45f)
            var angle = -30f
            while (angle <= 30f) {
                val sc = CompositionScorer.score(subject, angle, true)
                assertTrue("总分越界: ${sc.total}", sc.total in 0..100)
                angle += 5f
            }
            assertTrue("应标记为已个性化", CompositionScorer.personalized)
        } finally {
            CompositionScorer.setPersonalWeights(null)
        }
        assertFalse("重置后应回到默认", CompositionScorer.personalized)
    }

    @Test
    fun `个性化权重会真正改变得分`() {
        // 主体在三分点、大小合适，但地平线歪 10 度 → 水平度低
        val subject = subj(1f / 3f, 1f / 3f, 0.40f, 0.45f)

        CompositionScorer.setPersonalWeights(null)
        val base = CompositionScorer.score(subject, 10f, true).total

        // 把权重压到"水平度"上：这项本来就差，总分应下降
        CompositionScorer.setPersonalWeights(floatArrayOf(0.05f, 0.05f, 0.05f, 0.85f))
        val skewed = CompositionScorer.score(subject, 10f, true).total

        CompositionScorer.setPersonalWeights(null)
        assertTrue(
            "权重偏向差项时总分必须下降（默认 $base，偏水平度 $skewed）",
            skewed < base
        )
    }

    private fun subj(cx: Float, cy: Float, w: Float, h: Float) =
        Subject(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
}
