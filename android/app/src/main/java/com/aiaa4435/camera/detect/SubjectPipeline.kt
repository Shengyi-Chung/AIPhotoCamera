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

    /** 平滑用的历史（抑制显著区框抖动） */
    private var lastCx = Float.NaN
    private var lastCy = Float.NaN
    private var lastW = Float.NaN
    private var lastH = Float.NaN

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
     * 平滑显著区：位置慢跟随，尺寸快跟随。
     *
     * 位置慢跟随是因为显著性区域的位置本来就该稳（人眼不会跳来跳去）；
     * 尺寸稍快是因为物体变大变小时应该及时反应。
     * 这样帧间抖动被压制，但真实移动能跟上。
     */
    private fun smooth(s: Subject?): Subject? {
        if (s == null) {
            // 检测不到：保留短暂记忆，避免框闪烁
            if (lastCx.isNaN()) return null
            return Subject(
                lastCx - lastW / 2, lastCy - lastH / 2,
                lastCx + lastW / 2, lastCy + lastH / 2
            )
        }

        if (lastCx.isNaN()) {
            lastCx = s.cx; lastCy = s.cy; lastW = s.width; lastH = s.height
            return s
        }

        val posAlpha = 0.30f
        val sizeAlpha = 0.45f

        // 位置跳变太大（>25%）时直接采纳，说明场景变了
        val jump = kotlin.math.hypot(s.cx - lastCx, s.cy - lastCy)
        if (jump > 0.25f) {
            lastCx = s.cx; lastCy = s.cy; lastW = s.width; lastH = s.height
            return s
        }

        lastCx += (s.cx - lastCx) * posAlpha
        lastCy += (s.cy - lastCy) * posAlpha
        lastW += (s.width - lastW) * sizeAlpha
        lastH += (s.height - lastH) * sizeAlpha

        return Subject(
            left = (lastCx - lastW / 2).coerceIn(0f, 1f),
            top = (lastCy - lastH / 2).coerceIn(0f, 1f),
            right = (lastCx + lastW / 2).coerceIn(0f, 1f),
            bottom = (lastCy + lastH / 2).coerceIn(0f, 1f),
            confidence = s.confidence
        )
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
