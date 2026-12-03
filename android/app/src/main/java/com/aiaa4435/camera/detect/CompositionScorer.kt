package com.aiaa4435.camera.detect

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 构图评分器。
 *
 * ## 为什么是"打分"而不是"指方向"
 *
 * CHI '19 的 SmartEye 论文（Ma et al.）明确指出：
 *
 * > Suggesting moving directions ... we found it **quite challenging in practice**:
 * > 1. one image may have multiple good suggestions, it may hurt user experience
 * >    when a composition the system suggested to move to is not the one the user intended
 * > 2. the system will have to track, smooth and record history
 * > 3. directional suggestions feel smooth is more time critical
 *
 * 这三条我们在开发中全部踩到了。所以改为**打分**：
 * 系统只说"现在这个构图值多少分"，用户自己移动手机探索。
 *
 * 这也回应了调研数据：82% 的用户想要"一句话提示"，
 * 而一个数字（85 分）就是最短的一句话。
 *
 * ## 评分维度
 *
 * 参照 SmartEye 的 32 维特征设计，我们取其中最能解释、最能实时计算的四项：
 *
 * | 维度 | 权重 | 依据 |
 * |---|---|---|
 * | **三分法** | 35% | 主体离三分交点越近越好 |
 * | **主体大小** | 25% | 太小不突出，太满没有留白 |
 * | **边界安全** | 25% | 主体不能被画面边缘切掉 |
 * | **水平度** | 15% | 地平线/建筑要正（我们独有的传感器优势） |
 *
 * 每项都是 0..1，加权后 × 100 得到总分。
 *
 * ## 权重是可变的
 *
 * 上表是**教材默认值**，所有人一开始都一样。
 * 但用户累计反馈后，[setPersonalWeights] 会换成
 * [PreferenceLearner] 学出来的**这个人自己的**权重。
 * 于是同一个画面在不同人手机上会得到不同分数——这才是"交互式 AI"。
 */
object CompositionScorer {

    /** 各维度的权重，加起来等于 1 */
    private const val W_THIRDS = 0.35f
    private const val W_SIZE = 0.25f
    private const val W_BOUNDARY = 0.25f
    private const val W_LEVEL = 0.15f

    /**
     * 当前生效的权重。
     *
     * 默认是教材权重；用户累计给出足够多反馈后，由 [setPersonalWeights]
     * 换成 [PreferenceLearner] 学出来的权重。
     *
     * 用 @Volatile 是因为它会被 UI 线程写、分析线程读。
     */
    @Volatile
    private var wThirds = W_THIRDS
    @Volatile
    private var wSize = W_SIZE
    @Volatile
    private var wBoundary = W_BOUNDARY
    @Volatile
    private var wLevel = W_LEVEL

    /** 当前权重是否已个性化（UI 用来显示"已个性化"角标） */
    @Volatile
    var personalized: Boolean = false
        private set

    /**
     * 换用个性化权重；传 null 回到教材默认。
     *
     * @param w 顺序为 [三分法, 大小, 边界, 水平]，必须 4 个且都 > 0
     */
    fun setPersonalWeights(w: FloatArray?) {
        if (w == null || w.size != 4 || w.any { it <= 0f || it.isNaN() }) {
            wThirds = W_THIRDS; wSize = W_SIZE
            wBoundary = W_BOUNDARY; wLevel = W_LEVEL
            personalized = false
            return
        }
        wThirds = w[0]; wSize = w[1]; wBoundary = w[2]; wLevel = w[3]
        personalized = true
    }

    /** 当前生效的四个权重（诊断/展示用） */
    fun currentWeights(): FloatArray = floatArrayOf(wThirds, wSize, wBoundary, wLevel)

    /**
     * 评分结果。
     *
     * @param total 总分 0..100
     * @param thirds 三分法得分 0..1
     * @param size 主体大小得分 0..1
     * @param boundary 边界安全得分 0..1
     * @param level 水平度得分 0..1
     * @param advice 一句话建议（只说哪里扣分，不指方向）
     */
    data class Score(
        val total: Int,
        val thirds: Float,
        val size: Float,
        val boundary: Float,
        val level: Float,
        val advice: String
    ) {
        fun features(): FloatArray = floatArrayOf(thirds, size, boundary, level)

        val grade: String
            get() = when {
                total >= 85 -> "很好"
                total >= 70 -> "不错"
                total >= 55 -> "一般"
                else -> "欠佳"
            }
    }

    /**
     * 计算构图得分。
     *
     * @param salient 显著区域（主体），null = 没检测到明确主体
     * @param horizonAngleDeg 画面水平线角度（度），正=右高左低
     * @param horizonValid 水平线检测是否可信
     */
    fun score(
        salient: Subject?,
        horizonAngleDeg: Float = 0f,
        horizonValid: Boolean = false
    ): Score {
        // 没有主体：构图无从谈起。
        //
        // 这里**必须给低分**，不能给 50 分的中性值。理由：
        // 用户看到 75 分会以为"拍得不错"，但实际上画面里根本没有明确主体——
        // 这是误导性的正反馈，比不给反馈更糟。
        // 给 0-30 分，配合"没找到明确主体"的说明，用户能正确理解"现在不适合拍"。
        if (salient == null) {
            return Score(
                total = 20,
                thirds = 0f, size = 0f, boundary = 1f,
                level = levelScore(horizonAngleDeg, horizonValid),
                advice = "没找到明确主体"
            )
        }

        val t = thirdsScore(salient)
        val s = sizeScore(salient)
        val b = boundaryScore(salient)
        val l = levelScore(horizonAngleDeg, horizonValid)

        val total = ((t * wThirds + s * wSize + b * wBoundary + l * wLevel) * 100f)
            .toInt().coerceIn(0, 100)

        // 找出最弱的一项，作为建议（不说"往哪挪"，只说"哪里不够好"）
        // 注意用当前权重：个性化后"最弱"的含义也跟着变
        val weakest = listOf(
            (1f - t) * wThirds to "主体偏离中心或三分点",
            (1f - s) * wSize to sizeAdvice(salient),
            (1f - b) * wBoundary to "主体太贴近边缘",
            (if (horizonValid) (1f - l) * wLevel else 0f) to "画面不够水平"
        ).maxBy { it.first }

        return Score(
            total = total,
            thirds = t, size = s, boundary = b, level = l,
            advice = if (total >= 85 || weakest.first <= 0f) "构图不错" else weakest.second
        )
    }

    // ---------------- 各项评分 ----------------

    /**
     * 三分法：主体中心离最近的"黄金位置"有多近。
     *
     * 黄金位置包括四个三分交点，以及中心点（居中构图也是常见好构图）。
     * 这在 SmartEye 里对应 composition-rule based 特征。
     */
    private fun thirdsScore(s: Subject): Float {
        val cx = s.cx
        val cy = s.cy

        // 四个三分交点
        val thirds = arrayOf(
            1f / 3f to 1f / 3f, 2f / 3f to 1f / 3f,
            1f / 3f to 2f / 3f, 2f / 3f to 2f / 3f,
            0.5f to 0.5f   // 中心也是合法构图
        )

        var best = Float.MAX_VALUE
        for ((tx, ty) in thirds) {
            val d = sqrt((cx - tx) * (cx - tx) + (cy - ty) * (cy - ty))
            if (d < best) best = d
        }

        // 距离 0 → 1.0；距离 0.25 → 0
        return (1f - best / 0.25f).coerceIn(0f, 1f)
    }

    /**
     * 主体大小：占画面的比例。
     *
     * 太小（<8%）主体不突出；太大（>65%）没有留白，画面压抑。
     * 最佳区间约 20%~50%。
     */
    private fun sizeScore(s: Subject): Float {
        val a = s.area
        return when {
            a < 0.08f -> (a / 0.08f) * 0.6f          // 太小，最多 0.6 分
            a < 0.20f -> 0.6f + (a - 0.08f) / 0.12f * 0.4f   // 逐步到满分
            a <= 0.50f -> 1f                          // 最佳区间
            a <= 0.75f -> 1f - (a - 0.50f) / 0.25f * 0.5f    // 开始扣分
            else -> max(0f, 0.5f - (a - 0.75f) / 0.25f * 0.5f) // 太满
        }
    }

    /**
     * 边界安全：主体是否被画面边缘切掉。
     *
     * 对应 SmartEye 论文里用户说的：
     * "There can't be an incomplete object in a photo, and if a person is cut into half,
     *  I will not choose this composition"
     */
    private fun boundaryScore(s: Subject): Float {
        // 到四条边的最小距离，归一化
        val dl = s.left
        val dr = 1f - s.right
        val dt = s.top
        val db = 1f - s.bottom

        // 越贴近边缘越扣分；完全贴边（距离 0）= 0 分
        val minMargin = minOf(dl, dr, dt, db)
        val score = (minMargin / 0.04f).coerceIn(0f, 1f)

        // 额外：如果主体本身跨出了画面（left<0 等已被 clamp，这里检测是否贴边）
        val touching = (s.left <= 0.005f || s.right >= 0.995f ||
            s.top <= 0.005f || s.bottom >= 0.995f)
        return if (touching) score * 0.5f else score
    }

    /**
     * 水平度：地平线是否端正。
     *
     * 这是我们的**独有优势**——普通构图 App 靠视觉检测地平线，
     * 我们有重力传感器，可以直接给出"到底歪了多少度"。
     */
    internal fun levelScore(angleDeg: Float, valid: Boolean): Float {
        if (!valid) return 0.7f   // 检测不到水平线时给中性分，不惩罚
        val a = abs(angleDeg)
        return when {
            a <= 1f -> 1f
            a <= 3f -> 1f - (a - 1f) / 2f * 0.3f
            a <= 8f -> 0.7f - (a - 3f) / 5f * 0.5f
            else -> 0f
        }
    }

    private fun sizeAdvice(s: Subject): String = when {
        s.area < 0.20f -> "主体偏小，可以靠近一点"
        s.area > 0.50f -> "主体太满，留点空间"
        else -> "主体大小可以"
    }
}
