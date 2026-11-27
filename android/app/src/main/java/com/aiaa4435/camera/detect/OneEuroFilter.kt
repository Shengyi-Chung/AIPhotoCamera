package com.aiaa4435.camera.detect

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * One Euro 滤波器 —— 专治「静止时抖，移动时滞后」。
 *
 * ## 为什么固定 EMA 一定失败
 *
 * 现有 [SubjectPipeline.smooth] 用固定 alpha = 0.30 的指数平滑。它只有一种硬度：
 *
 * | 场景 | 每帧位移 | EMA 残留 | 问题 |
 * |---|---|---|---|
 * | 手持微抖 | ~1.5% | 0.45%/帧，肉眼可见在动 | **太软** |
 * | 快速移动 | ~8% | 滞后约 3 帧 ≈ 150ms | **太硬** |
 *
 * 同一个 alpha 不可能同时满足这两行。调小则滞后更严重，调大则抖得更凶。
 * 这就是「镜头一移动，框就晃」的真正来源。
 *
 * ## One Euro 的思路
 *
 * Casiez / Roussel / Vogel, CHI '12。核心洞察：
 * **信号变化快的时候平滑要弱，信号稳定的时候平滑要强。**
 *
 * ```
 * dx     = 每帧变化率
 * edx    = 速度再做一次低通（避免速度自身抖动）
 * cutoff = minCutoff + beta·|edx|     ← 速度快 → 截止高 → 滤波弱
 * alpha  = 1/(1 + 1/(2π·cutoff·dt))
 * 输出   += alpha·(输入 - 输出)
 * ```
 *
 * | 状态 | |edx| | 等效 alpha | 表现 |
 * |---|---|---|---|
 * | 手持静止 | ~0.5%/帧 | ≈0.15 | 框几乎不动 |
 * | 缓慢调整 | ~3%/帧 | ≈0.45 | 平滑跟随 |
 * | 快速移动 | ~10%/帧 | ≈0.85 | 跟手，只滞后 1 帧 |
 *
 * ## 参数含义
 *
 * - `minCutoff` 越小 → 静止时越稳，但极慢移动会变成「蠕变」。0.6~1.2 可用。
 * - `beta` 越大 → 越早切换到跟手模式，代价是轻微手抖也被放大。1.0~3.0 可用。
 * - `dCutoff` 是速度自身的低通，通常固定 1.0。
 *
 * 默认值针对**归一化坐标 + 约 20fps** 调过：一帧跨 5% 画面就算明显动作。
 */
class OneEuroFilter(
    private var minCutoff: Float = 0.80f,
    private var beta: Float = 1.60f,
    private val dCutoff: Float = 1.0f
) {

    private var xPrev = Float.NaN
    private var edxPrev = 0f
    private var lastMs = -1L

    /** 是否已有状态（首次输入直接采纳，避免从 0 爬上来） */
    val initialized: Boolean get() = !xPrev.isNaN()

    /** 最近一次的等效 alpha：1 = 完全不过滤，越小越硬 */
    var lastAlpha: Float = 1f
        private set

    /** 最近一次的估计速度（归一化单位/秒） */
    var lastVelocity: Float = 0f
        private set

    fun reset() {
        xPrev = Float.NaN
        edxPrev = 0f
        lastMs = -1L
        lastAlpha = 1f
        lastVelocity = 0f
    }

    fun configure(minCutoff: Float? = null, beta: Float? = null) {
        minCutoff?.let { this.minCutoff = it }
        beta?.let { this.beta = it }
    }

    fun filter(x: Float, tMs: Long): Float {
        if (x.isNaN()) return if (xPrev.isNaN()) 0f else xPrev

        // 首次：直接采纳
        if (xPrev.isNaN() || lastMs < 0L) {
            xPrev = x
            edxPrev = 0f
            lastMs = tMs
            lastAlpha = 1f
            lastVelocity = 0f
            return x
        }

        val dt = sanitizeDt((tMs - lastMs) / 1000f)
        lastMs = tMs

        // 1. 原始速度（每秒变化量），再做低通
        val dx = (x - xPrev) / dt
        val aD = alphaFor(dt, dCutoff)
        edxPrev += aD * (dx - edxPrev)
        lastVelocity = edxPrev

        // 2. 动态截止：速度越快，滤波越弱
        val cutoff = minCutoff + beta * abs(edxPrev)
        val a = alphaFor(dt, cutoff)
        lastAlpha = a

        xPrev += a * (x - xPrev)
        return xPrev
    }

    internal fun alphaFor(dt: Float, cutoff: Float): Float {
        if (cutoff <= 0f) return 1f
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return (dt / (dt + tau)).coerceIn(0f, 1f)
    }

    internal fun sanitizeDt(dt: Float): Float =
        if (dt <= 0f || dt > 1f) 1f / 20f else dt
}

/**
 * 二维点滤波。
 *
 * ## 为什么不能直接滤两个标量
 *
 * 分开滤 x / y 时，两个轴各自估计速度。横向快速移动时 x 已经跟手，
 * 但 y 因为几乎没动所以还很硬 —— 结果是**斜向移动时框走出一条弧线**。
 *
 * 所以速度必须用**二维欧氏距离**统一估计，两个轴共用同一个 alpha。
 */
class OneEuroPointFilter(
    private val minCutoff: Float = 0.80f,
    private val beta: Float = 1.60f,
    private val dCutoff: Float = 1.0f
) {
    private var xPrev = Float.NaN
    private var yPrev = Float.NaN
    private var edxPrev = 0f
    private var lastMs = -1L

    val initialized: Boolean get() = !xPrev.isNaN()

    var lastAlpha: Float = 1f
        private set
    var lastVelocity: Float = 0f
        private set

    fun reset() {
        xPrev = Float.NaN
        yPrev = Float.NaN
        edxPrev = 0f
        lastMs = -1L
        lastAlpha = 1f
        lastVelocity = 0f
    }

    fun filter(x: Float, y: Float, tMs: Long): Pair<Float, Float> {
        if (x.isNaN() || y.isNaN()) {
            return (if (xPrev.isNaN()) 0f else xPrev) to (if (yPrev.isNaN()) 0f else yPrev)
        }
        if (xPrev.isNaN() || lastMs < 0L) {
            xPrev = x; yPrev = y; lastMs = tMs
            edxPrev = 0f; lastAlpha = 1f; lastVelocity = 0f
            return x to y
        }

        val dt = if ((tMs - lastMs) / 1000f <= 0f || (tMs - lastMs) / 1000f > 1f)
            1f / 20f else (tMs - lastMs) / 1000f
        lastMs = tMs

        // 用二维欧氏距离估速度
        val speed = hypot(x - xPrev, y - yPrev) / dt
        val tauD = 1f / (2f * PI.toFloat() * dCutoff)
        val aD = (dt / (dt + tauD)).coerceIn(0f, 1f)
        edxPrev += aD * (speed - edxPrev)
        lastVelocity = edxPrev

        val cutoff = minCutoff + beta * abs(edxPrev)
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        val a = (dt / (dt + tau)).coerceIn(0f, 1f)
        lastAlpha = a

        xPrev += a * (x - xPrev)
        yPrev += a * (y - yPrev)
        return xPrev to yPrev
    }
}
