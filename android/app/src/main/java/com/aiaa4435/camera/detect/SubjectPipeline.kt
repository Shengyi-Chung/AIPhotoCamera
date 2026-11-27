package com.aiaa4435.camera.detect

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.camera.core.ImageProxy

/**
 * 主体检测管线：只用显著性。
 *
 * ## 为什么不用物体检测
 *
 * 前面几版依次试过 ML Kit 物体检测、MediaPipe EfficientDet（COCO 80 类），
 * 实拍结果：
 *
 * | 拍的物体 | 模型说 | 问题 |
 * |---|---|---|
 * | 笔记本电脑 | "书" / "电视" | COCO 里没有"笔记本"类 |
 * | 桌面任意物品 | 框位置离谱 | 坐标换算错误 + 类别不匹配 |
 *
 * **根本问题：用户在拍的东西大部分不在 COCO 80 类里。**
 * 让模型去"理解内容"，它只能硬选一个最像的类，然后说错。
 *
 * ## 显著性为什么更合适
 *
 * CHI '19 的 SmartEye 论文明确用了显著性（saliency-based 特征占 32 维中的 10 维），
 * 因为构图需要的不是"这是什么"，而是"**人眼会看向哪里**"。
 *
 * 显著性不会"说错名称"，因为它压根不报名称。
 * 它只回答一个它确实能回答的问题：画面的视觉焦点在哪。
 *
 * 这也符合 HCI 原则：**AI 只提供它可靠的信息**。说错话比不说更伤信任。
 */
class SubjectPipeline {

    /** 检测结果回调（显著区域，可能为 null） */
    var onSalient: ((Subject?, Long) -> Unit)? = null

    var onError: ((String) -> Unit)? = null

    @Volatile
    var enabled: Boolean = true

    /** 显著性检测的输入分辨率（显著性在降采样网格上算，不需要大图） */
    var targetW = 320
    var targetH = 240

    /**
     * 位置滤波：陀螺仪不可用时的兜底（One Euro 自适应）。
     *
     * 装了 [SubjectStabilizer] 之后，正常情况下轮不到它上场。
     */
    private val centerFilter = OneEuroPointFilter(
        minCutoff = 0.80f,
        beta = 1.60f
    )

    /** 尺寸滤波：主体大小变化本来就慢，用一个更硬的一维滤波即可 */
    private val widthFilter = OneEuroFilter(minCutoff = 0.50f, beta = 1.20f)
    private val heightFilter = OneEuroFilter(minCutoff = 0.50f, beta = 1.20f)

    /**
     * 陀螺仪跟踪器。由外部注入（MainActivity 创建并 start）。
     * 为 null 时退回纯视觉滤波。
     */
    var gyro: GyroTracker? = null

    /**
     * 陀螺仪 + 视觉融合器。
     *
     * 这是「框不抖」的核心：帧间完全信陀螺仪（零抖动），
     * 新检测到来时只做小幅纠正（消除漂移）。
     */
    val stabilizer = SubjectStabilizer()

    /** 丢失主体后还能「记住」多久（毫秒）。超过就真的清空，避免框停在空气里 */
    var holdMs: Long = 400L

    private var lastSeenMs = -1L

    /** 最近一次滤波的 alpha，调试用 */
    var lastFilterAlpha: Float = 1f
        private set

    /** 最近一次融合模式，调试用（HUD 显示） */
    val lastMode: SubjectStabilizer.Mode get() = stabilizer.lastMode

    /** 当前稳定后的框（每帧更新，供 UI 主动拉取） */
    @Volatile
    var current: Subject? = null
        private set

    /** 最近一次的陀螺仪补偿量（归一化），调试用 */
    @Volatile
    var lastGyroShift: Pair<Float, Float>? = null
        private set

    /** 复用缓冲 */
    private var reuseBitmap: Bitmap? = null
    private var reuseCanvas: Canvas? = null
    private var grayBuf = ByteArray(0)
    private var bufW = 0
    private var bufH = 0

    fun close() {
        reuseBitmap = null
        reuseCanvas = null
    }

    /**
     * 分析一帧。
     *
     * @param onFrameDone 处理完毕回调（用于 close ImageProxy）
     */
    fun submit(image: ImageProxy, onFrameDone: () -> Unit) {
        if (!enabled) { onFrameDone(); return }

        val t0 = android.os.SystemClock.elapsedRealtime()
        try {
            val g = extractGray(image)
            val result = SaliencyDetector.detect(g.gray, g.w, g.h)
            val smoothed = smooth(result.subject)

            val ms = android.os.SystemClock.elapsedRealtime() - t0
            onSalient?.invoke(smoothed, ms)
        } catch (t: Throwable) {
            onError?.invoke("${t.javaClass.simpleName}: ${t.message}")
        } finally {
            onFrameDone()
        }
    }

    /**
     * 帧间的「纯陀螺仪推进」—— 让框在两次检测之间也按物理规律移动。
     *
     * ## 这是「框不抖」的真正来源
     *
     * 旧架构只在检测帧更新框，两帧检测之间框是**冻结**的，
     * 然后突然跳一下 —— 表现就是抖。
     *
     * 现在每帧都调用这个方法：读陀螺仪积分，把框刚性平移过去。
     * 手机转多少，框就反向补多少，**框在真实物体上钉住不动**。
     *
     * 由 UI 的帧循环（或分析帧回调）以更高频率调用。
     *
     * @return 当前框；null = 还没开始跟踪
     */
    fun tick(): Subject? {
        if (!stabilizer.tracking) return null

        val shift = gyro?.predictedShift()
        lastGyroShift = shift
        val moved = stabilizer.advance(shift)
        if (moved != null) current = moved
        return moved
    }

    /**
     * 平滑显著区：用 One Euro 滤波，自适应。
     *
     * ## 和旧实现的区别
     *
     * 旧版：固定 `posAlpha = 0.30`，跳变 > 25% 时直接采纳。
     *
     * | 场景 | 旧版表现 | 新版表现 |
     * |---|---|---|
     * | 手持静止（1.5%/帧） | 每帧还动 0.45%，肉眼可见飘 | alpha≈0.15，几乎不动 |
     * | 缓慢调整（3%/帧） | 每帧动 0.9%，略滞后 | alpha≈0.45，平滑跟随 |
     * | 快速移动（8%/帧） | 每帧动 2.4%，滞後约 3 帧 | alpha≈0.85，只滞后 1 帧 |
     *
     * 「跳变 > 25% 直接采纳」这条逻辑也保留了：场景换了（比如用户把镜头甩到另一边），
     * 滤波不该慢慢追过去，直接跳到新位置是对的。
     */
    /**
     * 平滑显著区。
     *
     * ## 两条路径
     *
     * **有陀螺仪**（正常情况）：交给 [stabilizer]。
     * 帧间由 [tick] 用陀螺仪刚性推进（零抖动），
     * 这里只负责「把新检测结果小幅纠正进预测」。
     *
     * **没有陀螺仪**（低端机兜底）：退回 One Euro 滤波。
     */
    private fun smooth(s: Subject?): Subject? {
        val now = android.os.SystemClock.elapsedRealtime()
        val gyroOk = gyro?.available == true

        // 无陀螺仪：走纯视觉滤波兜底
        if (!gyroOk) return smoothWithoutGyro(s, now)

        if (s == null) {
            // 这帧没检出：如果正在跟踪，保持预测（由 tick() 继续推进），不闪
            if (stabilizer.tracking) {
                return stabilizer.correct(null, true, sameScene = true)
            }
            if (lastSeenMs > 0 && now - lastSeenMs > holdMs) reset()
            return null
        }

        // 首帧建立跟踪
        if (!stabilizer.tracking) {
            val out = stabilizer.correct(s, true, sameScene = true)
            gyro?.markBase()          // 以这一帧为积分零点
            lastSeenMs = now
            current = out
            return out
        }

        // 判断是不是同一主体：离预测位置太远就是换了目标
        val prev = current
        val jump = if (prev != null) {
            kotlin.math.hypot(s.cx - prev.cx, s.cy - prev.cy)
        } else 0f
        val sameScene = jump <= JUMP_RESET

        val out = stabilizer.correct(s, true, sameScene)
        // 每次接受新检测后重置陀螺仪基准 —— 这一步同时消除了积分漂移
        gyro?.markBase()
        lastSeenMs = now
        current = out
        return out
    }

    /** 没有陀螺仪时的兜底：One Euro 自适应滤波 */
    private fun smoothWithoutGyro(s: Subject?, now: Long): Subject? {
        if (s == null) {
            if (lastSeenMs > 0 && now - lastSeenMs > holdMs) reset()
            return null
        }
        val (fcx, fcy) = centerFilter.filter(s.cx, s.cy, now)
        val fw = widthFilter.filter(s.width, now)
        val fh = heightFilter.filter(s.height, now)
        lastFilterAlpha = centerFilter.lastAlpha
        lastSeenMs = now

        val out = Subject(
            left = (fcx - fw / 2f).coerceIn(0f, 1f),
            top = (fcy - fh / 2f).coerceIn(0f, 1f),
            right = (fcx + fw / 2f).coerceIn(0f, 1f),
            bottom = (fcy + fh / 2f).coerceIn(0f, 1f),
            trackingId = s.trackingId,
            label = s.label,
            confidence = s.confidence
        )
        current = out
        return out
    }

    /** 清空滤波历史（切镜头 / 校准时调用） */
    fun reset() {
        centerFilter.reset()
        widthFilter.reset()
        stabilizer.reset()
        gyro?.reset()
        lastSeenMs = -1L
        current = null
        lastGyroShift = null
        lastFilterAlpha = 1f
    }

    private companion object {
        /** 跳变超过这个值就认为场景换了，直接采纳新位置 */
        const val JUMP_RESET = 0.25f
    }

    private class Gray(val gray: ByteArray, val w: Int, val h: Int)

    /**
     * 从 Y 平面取灰度并降采样。
     * 显著性在 24×24 网格上算，输入 320×240 足够。
     */
    private fun extractGray(image: ImageProxy): Gray {
        val srcW = image.width
        val srcH = image.height
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val step = kotlin.math.max(1, kotlin.math.min(srcW / targetW, srcH / targetH))
        val w = (srcW / step).coerceAtLeast(8)
        val h = (srcH / step).coerceAtLeast(8)

        if (bufW != w || bufH != h || grayBuf.size != w * h) {
            grayBuf = ByteArray(w * h)
            bufW = w
            bufH = h
        }

        buf.rewind()
        val src = ByteArray(buf.remaining())
        buf.get(src)

        var oi = 0
        var sy = 0
        while (sy < srcH && oi < w * h) {
            val rowBase = sy * rowStride
            var sx = 0
            while (sx < srcW && oi < w * h) {
                val idx = rowBase + sx * pixelStride
                grayBuf[oi++] = if (idx < src.size) src[idx] else 0
                sx += step
            }
            sy += step
        }

        return Gray(grayBuf, w, h)
    }
}
