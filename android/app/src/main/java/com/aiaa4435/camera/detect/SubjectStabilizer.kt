package com.aiaa4435.camera.detect


/**
 * 把「陀螺仪预测」和「显著性检测」融合成一个稳定的框。
 *
 * ## 核心思路
 *
 * 两路信号各有强项：
 *
 * | 信号 | 精度 | 延迟 | 抖动 |
 * |---|---|---|---|
 * | 陀螺仪预测 | 短时很准，久了会漂 | **零**（每帧都能算） | 无 |
 * | 显著性检测 | 绝对位置准 | 一帧（~50ms） | 有 |
 *
 * 所以按互补滤波的思路融合：
 * - **帧间**（没有新检测时）：完全信陀螺仪，框随画面刚性移动，**绝对不抖**
 * - **新检测到来时**：用检测结果**纠正**陀螺仪的漂移，但纠正要平滑
 *
 * ```
 * 每帧：  框 = 框_检测帧基准 + 从检测帧累计的陀螺仪补偿
 * 新检测：框 = lerp(框_预测, 框_检测, correctionRate)
 * ```
 *
 * ## 为什么这比"更强的平滑"好
 *
 * 平滑是**把抖动的结果压下来**，代价是跟手变慢。
 * 这里是**用一个物理上正确的位置去覆盖抖动的结果**，不需要牺牲跟手性。
 *
 * ## 关键细节：纠正速率
 *
 * `correctionRate` 太小 → 检测纠正不了漂移，框会慢慢走偏
 * `correctionRate` 太大 → 抖动的检测结果又被采信，回到原点
 *
 * 默认 0.12：检测结果每帧只把偏差纠正 12%，大约 8 帧（400ms）能收敛完。
 * 而这个过程中陀螺仪一直在保证画面内的一致性。
 */
class SubjectStabilizer(
    /**
     * 时钟。默认用 Android 的单调时钟；单测里注入可控时钟。
     *
     * 为什么不在代码里直接调 SystemClock：那样所有逻辑都无法做纯 JVM 单测，
     * 而"框稳不稳"恰恰是最需要测的部分。
     */
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {

    /** 检测结果对预测的纠正速率（0..1）。越大越信检测，越小越信陀螺仪 */
    var correctionRate: Float = 0.12f

    /** 陀螺仪不可用时，退回时间常数式平滑（每秒收敛比例） */
    var fallbackRate: Float = 0.55f

    /** 融合后的框（归一化） */
    private var cx = Float.NaN
    private var cy = Float.NaN
    private var w = Float.NaN
    private var h = Float.NaN
    private var reference: Subject? = null

    private var lastMs = -1L

    /** 是否正在跟随（有历史） */
    val tracking: Boolean get() = !cx.isNaN()

    /** 最近一次用了哪条路径，调试用 */
    var lastMode: Mode = Mode.NONE
        private set

    /** 最近一次的纠正量（归一化），体现"检测和预测差了多少" */
    var lastCorrection: Float = 0f
        private set

    enum class Mode {
        /** 没有任何跟踪 */
        NONE,
        /** 只用陀螺仪：零抖动 */
        GYRO_ONLY,
        /** 陀螺仪 + 检测融合 */
        FUSED,
        /** 陀螺仪不可用，退回普通平滑 */
        FALLBACK
    }

    fun reset() {
        cx = Float.NaN; cy = Float.NaN; w = Float.NaN; h = Float.NaN
        reference = null
        lastMs = -1L
        lastMode = Mode.NONE
        lastCorrection = 0f
    }

    /**
     * 每帧调用一次：让框跟着陀螺仪刚性移动。
     *
     * 这是"不抖"的关键 —— 即使这一帧没有新检测，框也会按物理规律移动。
     *
     * @param shift 相对于最近一次检测帧的累计归一化位移
     * @return 当前框；null = 还没开始跟踪
     */
    fun advance(shift: Pair<Float, Float>?): Subject? {
        if (!tracking) return null
        if (shift == null) return box()
        lastMode = Mode.GYRO_ONLY
        return box(cx + shift.first, cy + shift.second)
    }

    /**
     * 有新的检测结果时调用：用它纠正预测。
     *
     * @param detected 这一帧检测到的框，null = 这帧没检出
     * @param gyroAvailable 陀螺仪是否可用
     * @param sameScene 检测框是否和预测框属于同一物体（跳变检测）
     */
    fun correct(
        detected: Subject?,
        gyroAvailable: Boolean,
        sameScene: Boolean,
        shiftToCapture: Pair<Float, Float>? = null
    ): Subject? {
        val now = clock()

        if (detected == null) {
            // 这帧没检出：保持预测，不做任何纠正
            return if (tracking) box() else null
        }

        if (!tracking) {
            // 第一次检测：直接采纳
            cx = detected.cx
            cy = detected.cy
            w = detected.width
            h = detected.height
            reference = detected
            lastMs = now
            lastMode = if (gyroAvailable) Mode.FUSED else Mode.FALLBACK
            lastCorrection = 0f
            return box()
        }

        // Compare the previous prediction and the new detection at the same capture time.
        val predictedX = cx + (shiftToCapture?.first ?: 0f)
        val predictedY = cy + (shiftToCapture?.second ?: 0f)
        val jump = kotlin.math.hypot(detected.cx - predictedX, detected.cy - predictedY)
        reference = detected
        if (!sameScene || jump > JUMP_RESET) {
            cx = detected.cx
            cy = detected.cy
            w = detected.width
            h = detected.height
            lastMs = now
            lastMode = if (gyroAvailable) Mode.FUSED else Mode.FALLBACK
            lastCorrection = 0f
            return box()
        }

        // 融合：按 correctionRate 把预测往检测拉
        val rate = if (gyroAvailable) {
            lastMode = Mode.FUSED
            correctionRate
        } else {
            // 没有陀螺仪：退回较快的普通平滑
            lastMode = Mode.FALLBACK
            val dt = if (lastMs > 0 && now > lastMs) (now - lastMs) / 1000f else 0.05f
            (1f - kotlin.math.exp(-fallbackRate * dt)).coerceIn(0.05f, 0.95f)
        }

        val ddx = detected.cx - predictedX
        val ddy = detected.cy - predictedY
        lastCorrection = kotlin.math.hypot(ddx, ddy)

        cx = predictedX + ddx * rate
        cy = predictedY + ddy * rate
        // 尺寸变化本来就慢，用同样速率
        w += (detected.width - w) * rate
        h += (detected.height - h) * rate

        lastMs = now
        return box()
    }

    private fun box(x: Float = cx, y: Float = cy): Subject = reference!!.copy(
        left = (x - w / 2f).coerceIn(0f, 1f),
        top = (y - h / 2f).coerceIn(0f, 1f),
        right = (x + w / 2f).coerceIn(0f, 1f),
        bottom = (y + h / 2f).coerceIn(0f, 1f)
    )

    private companion object {
        /** 检测框离预测框超过这个距离，认为是换了主体 */
        const val JUMP_RESET = 0.30f
    }
}
