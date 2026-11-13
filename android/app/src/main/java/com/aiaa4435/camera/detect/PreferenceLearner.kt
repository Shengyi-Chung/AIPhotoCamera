package com.aiaa4435.camera.detect

import kotlin.math.exp

/**
 * 个性化偏好学习（P-Module）。
 *
 * ## 这是整个项目里唯一"会随用户改变"的部分
 *
 * 前三版系统的所有判断都写死在代码里：三分法 35%、主体大小 25%……
 * 这些数字来自摄影教材，对**所有人一样**。
 *
 * 但 CHI '19 的 SmartEye（Ma et al., DOI 10.1145/3290605.3300701）指出：
 * 同一个画面，不同人的偏好差别很大——有人喜欢主体压角，有人喜欢居中。
 * 他们的核心贡献之一 **P-Module** 就是：把一部分特征权重交给**逐用户的逻辑回归**
 * 从用户反馈里学出来。
 *
 * 所以这个类做的事情是：
 * **用户每点一次"这个构图好/不好"，就把四个维度的权重往他的偏好方向微调。**
 *
 * ## 模型
 *
 * 逻辑回归，四个特征就是 [CompositionScorer] 的四个维度：
 *
 * ```
 * logit = b + wT·thirds + wS·size + wB·boundary + wL·level
 * P(用户喜欢) = sigmoid(logit)
 * ```
 *
 * 用**带 L2 正则的在线梯度下降**更新，每次一条样本、一步更新。
 * 不用攒 batch：用户在取景时点一下就该立刻生效，等不起。
 *
 * ## 为什么用 L2 而不是 L1
 *
 * L1 会把权重压到 0，导致某个维度**永久失效**。
 * 但用户的偏好是可能变的（今天拍人，明天拍风景），
 * 衰减到 0 的维度就再也学不回来了。L2 只让权重**回落到默认值**，
 * 保留了将来重新学习的可能。
 *
 * ## 冷启动
 *
 * 反馈少于 [MIN_SAMPLES] 条时，[weights] 返回 null，
 * 调用方继续用"教材权重"。这样可以避免用户点了 1 次手机就以为
 * 系统已经懂他了——一次点击的信息量不足以支撑 4 个权重。
 */
class PreferenceLearner(
    /** 学习率。太小：点 20 次都看不出变化；太大：一次误点就把系统带偏 */
    private val learningRate: Float = 0.12f,
    /** L2 正则系数，控制权重回落到默认值的速度 */
    private val l2: Float = 0.004f,
    /** 每次更新后，允许权重偏离默认值的最大幅度（防止极端偏好把某维度顶满） */
    private val maxDeviation: Float = 0.18f
) {

    /** 维度顺序，跟 [weights] 返回的数组一致 */
    enum class Dim(val label: String) {
        THIRDS("三分法"),
        SIZE("主体大小"),
        BOUNDARY("边界安全"),
        LEVEL("水平度")
    }

    companion object {
        /** 教材默认权重（所有人初始相同） */
        val DEFAULT_WEIGHTS = floatArrayOf(0.35f, 0.25f, 0.25f, 0.15f)

        /** 少于这么多条反馈时不启用个性化 */
        const val MIN_SAMPLES = 8

        /** 每个维度的权重下限，保证任何维度都不会被完全忽略 */
        const val MIN_WEIGHT = 0.05f
    }

    /** 当前权重（未归一化，可能不求和为 1） */
    private var rawW = DEFAULT_WEIGHTS.copyOf()

    /** 偏置项。正值 = 用户整体容易满意 */
    private var bias = 0f

    /** 累计反馈条数 */
    var samples: Int = 0
        private set

    /** 累计点赞条目数（用于展示与诊断） */
    var likes: Int = 0
        private set

    /** 当前权重是否已经足够可信 */
    val ready: Boolean
        get() = samples >= MIN_SAMPLES

    /**
     * 归一化后的权重，和为 1；未达到 [MIN_SAMPLES] 时返回 null。
     *
     * 空值 = "还不了解这个人"。调用方应当回退到 [DEFAULT_WEIGHTS]。
     */
    val weights: FloatArray?
        get() = if (ready) normalized() else null

    /**
     * 对某个维度的偏好倾向：正 = 用户更在意这一项，负 = 不太在意。
     * 只在 [ready] 后有意义。
     */
    fun affinity(dim: Dim): Float = normalized()[dim.ordinal] - DEFAULT_WEIGHTS[dim.ordinal]

    /**
     * 反馈一条样本并更新权重。
     *
     * @param features 四个维度的得分，各 0..1，顺序同 [Dim]
     * @param liked true = 用户喜欢这个构图
     */
    fun feedback(features: FloatArray, liked: Boolean) {
        require(features.size == DEFAULT_WEIGHTS.size) {
            "需要 4 个特征，实际 ${features.size}"
        }

        // 1. 前向：当前模型认为"用户会喜欢"的概率
        var logit = bias
        for (i in features.indices) logit += rawW[i] * features[i]
        val p = sigmoid(logit)

        // 2. 逻辑回归的梯度就是 (预测 - 真实)
        val g = p - if (liked) 1f else 0f

        // 3. 在线梯度下降 + L2 正则（把权重往默认值拉，而不是往 0 拉）
        for (i in features.indices) {
            val pull = rawW[i] - DEFAULT_WEIGHTS[i]
            rawW[i] -= learningRate * (g * features[i] + l2 * pull)
            // 限制偏离幅度
            val dev = (rawW[i] - DEFAULT_WEIGHTS[i])
                .coerceIn(-maxDeviation, maxDeviation)
            rawW[i] = DEFAULT_WEIGHTS[i] + dev
            // 任何维度都不能被压死
            if (rawW[i] < MIN_WEIGHT) rawW[i] = MIN_WEIGHT
        }

        bias -= learningRate * g * 0.5f
        bias = bias.coerceIn(-1f, 1f)

        samples++
        if (liked) likes++
    }

    /** 把学到的状态打包成可持久化的数组：[w0..w3, bias, samples, likes] */
    fun serialize(): FloatArray = floatArrayOf(
        rawW[0], rawW[1], rawW[2], rawW[3],
        bias, samples.toFloat(), likes.toFloat()
    )

    /** 从 [serialize] 的结果恢复 */
    fun restore(data: FloatArray?) {
        if (data == null || data.size < 7) return
        // 权重若被写坏（NaN / 全 0），整份丢弃重来——宁可忘掉，不要给出乱分
        for (i in 0 until 4) {
            if (data[i].isNaN() || data[i].isInfinite() || data[i] <= 0f) {
                reset()
                return
            }
        }
        for (i in 0 until 4) rawW[i] = data[i]
        bias = data[4].let { if (it.isNaN() || it.isInfinite()) 0f else it }
        samples = data[5].toInt().coerceAtLeast(0)
        likes = data[6].toInt().coerceIn(0, samples)
    }

    /** 忘掉这个人，回到教材默认 */
    fun reset() {
        rawW = DEFAULT_WEIGHTS.copyOf()
        bias = 0f
        samples = 0
        likes = 0
    }

    /**
     * 归一化：把权重映射到和为 1。
     *
     * 求和前先扣掉各维度的下限，保证每个维度至少保留 [MIN_WEIGHT]，
     * 剩下的按比例分配——这样即使某维度被学到极低，也仍然参与打分。
     */
    private fun normalized(): FloatArray {
        val n = rawW.size
        val floorTotal = MIN_WEIGHT * n
        val rawSum = rawW.sum()
        val out = FloatArray(n)

        if (rawSum <= floorTotal) {
            // 全部被压到下限：直接均分
            for (i in 0 until n) out[i] = 1f / n
            return out
        }

        val scale = (1f - floorTotal) / (rawSum - floorTotal)
        for (i in 0 until n) {
            out[i] = MIN_WEIGHT + (rawW[i] - MIN_WEIGHT) * scale
        }
        return out
    }

    private fun sigmoid(x: Float): Float {
        // 数值稳定的 sigmoid：x 很负时 exp 会溢出
        return if (x >= 0f) {
            1f / (1f + exp(-x))
        } else {
            val e = exp(x)
            e / (1f + e)
        }
    }
}
