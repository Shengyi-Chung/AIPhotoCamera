package com.aiaa4435.camera.detect

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 构图评分测试。
 *
 * 评分是这个 App 的**唯一输出**，一旦算错，用户看到的所有反馈都是错的。
 * 所以每个维度的边界行为都必须锁住。
 */
class CompositionScorerTest {

    private fun subject(cx: Float, cy: Float, w: Float = 0.25f, h: Float = 0.30f) =
        Subject(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)

    @Test
    fun `主体在三分点且大小合适时得高分`() {
        // 中心在 (1/3, 1/3)，面积 0.25*0.30 = 0.075... 偏小，换成大一点
        val s = subject(1f / 3f, 1f / 3f, w = 0.40f, h = 0.45f)
        val sc = CompositionScorer.score(s, horizonAngleDeg = 0f, horizonValid = true)

        assertTrue("三分法应接近满分，实际 ${sc.thirds}", sc.thirds > 0.9f)
        assertTrue("水平应为满分，实际 ${sc.level}", sc.level > 0.9f)
        assertTrue("总分应 >= 70，实际 ${sc.total}", sc.total >= 70)
    }

    @Test
    fun `主体在正中时三分法仍有中等分`() {
        val s = subject(0.5f, 0.5f, w = 0.40f, h = 0.45f)
        val sc = CompositionScorer.score(s, 0f, true)
        // 中心也是合法构图，但不如三分点
        assertTrue("居中应有中等以上分数，实际 ${sc.thirds}", sc.thirds > 0.6f)
    }

    @Test
    fun `主体在角落时三分法得分低`() {
        val s = subject(0.10f, 0.10f, w = 0.20f, h = 0.20f)
        val sc = CompositionScorer.score(s, 0f, true)
        assertTrue("角落构图三分法应低分，实际 ${sc.thirds}", sc.thirds < 0.5f)
    }

    @Test
    fun `主体太小扣分`() {
        val s = subject(0.5f, 0.5f, w = 0.10f, h = 0.10f)   // 面积 0.01
        val sc = CompositionScorer.score(s, 0f, true)
        assertTrue("太小应扣分，实际 ${sc.size}", sc.size < 0.5f)
    }

    @Test
    fun `主体太大扣分`() {
        val s = subject(0.5f, 0.5f, w = 0.95f, h = 0.95f)   // 面积 0.90
        val sc = CompositionScorer.score(s, 0f, true)
        assertTrue("太满应扣分，实际 ${sc.size}", sc.size < 0.6f)
    }

    @Test
    fun `主体贴边时边界分低`() {
        // 左边贴着画面边缘
        val s = Subject(0.0f, 0.35f, 0.30f, 0.65f)
        val sc = CompositionScorer.score(s, 0f, true)
        assertTrue("贴边应扣分，实际 ${sc.boundary}", sc.boundary < 0.4f)
    }

    @Test
    fun `主体在中间时有满边界分`() {
        val s = subject(0.5f, 0.5f, w = 0.30f, h = 0.35f)
        val sc = CompositionScorer.score(s, 0f, true)
        assertTrue("居中应有满分边界，实际 ${sc.boundary}", sc.boundary > 0.9f)
    }

    @Test
    fun `水平时满分 倾斜时扣分`() {
        val s = subject(1f / 3f, 1f / 3f, w = 0.40f, h = 0.45f)

        val level0 = CompositionScorer.score(s, 0f, true)
        val level2 = CompositionScorer.score(s, 2f, true)
        val level7 = CompositionScorer.score(s, 7f, true)
        val level15 = CompositionScorer.score(s, 15f, true)

        assertTrue("0° 应满分", level0.level > 0.95f)
        assertTrue("2° 应仍较高，实际 ${level2.level}", level2.level > 0.8f)
        assertTrue("7° 应明显扣分，实际 ${level7.level}", level7.level < 0.8f)
        assertTrue("15° 应几乎 0 分，实际 ${level15.level}", level15.level < 0.2f)

        // 总分也应单调下降
        assertTrue(level0.total > level15.total)
    }

    @Test
    fun `没有主体时给低分 不能误导用户`() {
        val sc = CompositionScorer.score(null, 0f, true)
        // 关键：必须低分。给 70 分会让用户以为"拍得不错"，但其实什么都没拍到
        assertTrue("无主体时必须是低分（不能给中性分），实际 ${sc.total}", sc.total <= 30)
        assertTrue("应说明没找到主体，实际 ${sc.advice}", sc.advice.contains("主体"))
        assertTrue("三分和大小都应为 0", sc.thirds == 0f && sc.size == 0f)
    }

    @Test
    fun `总分始终在 0 到 100 之间`() {
        val cases = listOf(
            subject(0.5f, 0.5f, 0.01f, 0.01f),
            subject(0.01f, 0.01f, 0.98f, 0.98f),
            subject(0.5f, 0.5f, 0.5f, 0.5f)
        )
        for (s in cases) {
            for (angle in listOf(0f, 5f, 30f, 90f)) {
                val sc = CompositionScorer.score(s, angle, true)
                assertTrue("总分越界: ${sc.total}", sc.total in 0..100)
            }
        }
    }

    @Test
    fun `等级文字与分数对应`() {
        assertTrue(CompositionScorer.score(subject(0.5f, 0.5f, 0.5f, 0.5f), 0f, true).grade.isNotEmpty())
        val low = CompositionScorer.score(subject(0.05f, 0.05f, 0.08f, 0.08f), 30f, true)
        assertTrue("低分应对应欠佳的等级，实际 ${low.total}/${low.grade}", low.total < 70)
    }

    @Test
    fun `水平线不可信时不惩罚`() {
        val s = subject(1f / 3f, 1f / 3f, w = 0.40f, h = 0.45f)
        val sc = CompositionScorer.score(s, 20f, horizonValid = false)
        assertTrue("水平线无效时不应因角度扣分，实际 ${sc.level}", sc.level > 0.6f)
    }
}
