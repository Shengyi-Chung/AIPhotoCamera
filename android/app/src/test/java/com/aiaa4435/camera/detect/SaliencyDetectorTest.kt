package com.aiaa4435.camera.detect

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 显著性检测测试（v14：多尺度 + RGB + 边界背景建模）。
 *
 * 前半部分验证基础场景，后半部分专门验证真实照片里会遇到的困难情况：
 * 渐变天空、亮度相近但颜色不同的主体、极小主体、极大主体。
 */
class SaliencyDetectorTest {

    @Test
    fun `small high contrast rectangles resolve below grid pitch across the frame`() {
        val width = 320
        val height = 240
        val patchWidth = 35
        val patchHeight = 27
        val errors = mutableListOf<Float>()
        for (top in listOf(15, 45, 88, 132, 181, 200)) {
            for (left in listOf(15, 45, 91, 133, 179, 224, 269)) {
                val frame = ByteArray(width * height) { 40 }
                for (y in top until top + patchHeight) {
                    frame.fill(220.toByte(), y * width + left, y * width + left + patchWidth)
                }
                val subject = checkNotNull(SaliencyDetector.detect(frame, width, height).subject)
                val expectedX = (left + patchWidth / 2f) / width
                val expectedY = (top + patchHeight / 2f) / height
                errors += kotlin.math.hypot(subject.cx - expectedX, subject.cy - expectedY)
                assertTrue(subject.confidence in 0f..<1f)
            }
        }
        errors.sort()
        val p95 = errors[kotlin.math.ceil(errors.size * 0.95).toInt() - 1]
        assertTrue("P95 center error = $p95", p95 < 0.015f)
    }

    private val w = 320
    private val h = 240

    /** 均匀背景 + 一个矩形主体（灰度） */
    private fun makeGray(bg: Int, fg: Int, l: Float, t: Float, r: Float, b: Float): ByteArray {
        val g = ByteArray(w * h) { bg.toByte() }
        val x0 = (l * w).toInt(); val x1 = (r * w).toInt()
        val y0 = (t * h).toInt(); val y1 = (b * h).toInt()
        for (y in y0 until y1.coerceAtMost(h))
            for (x in x0 until x1.coerceAtMost(w))
                g[y * w + x] = fg.toByte()
        return g
    }

    /** 条纹主体（制造边缘密度） */
    private fun makeStriped(l: Float, t: Float, r: Float, b: Float, bg: Int = 200): ByteArray {
        val g = ByteArray(w * h) { bg.toByte() }
        val x0 = (l * w).toInt(); val x1 = (r * w).toInt()
        val y0 = (t * h).toInt(); val y1 = (b * h).toInt()
        for (y in y0 until y1.coerceAtMost(h))
            for (x in x0 until x1.coerceAtMost(w))
                g[y * w + x] = if ((x / 4) % 2 == 0) 40.toByte() else 220.toByte()
        return g
    }

    private fun argb(r: Int, g: Int, b: Int) =
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** 渐变天空背景 + 一个彩色主体（真实风景照的典型结构） */
    private fun makeSkyScene(
        subjL: Float, subjT: Float, subjR: Float, subjB: Float,
        subjColor: Int
    ): IntArray {
        val px = IntArray(w * h)
        for (y in 0 until h) {
            val f = y.toFloat() / h
            val r = (120 + 120 * f).toInt().coerceIn(0, 255)
            val g = (170 + 70 * f).toInt().coerceIn(0, 255)
            val b = 240
            for (x in 0 until w) px[y * w + x] = argb(r, g, b)
        }
        val x0 = (subjL * w).toInt(); val x1 = (subjR * w).toInt()
        val y0 = (subjT * h).toInt(); val y1 = (subjB * h).toInt()
        for (y in y0 until y1.coerceAtMost(h))
            for (x in x0 until x1.coerceAtMost(w))
                px[y * w + x] = subjColor
        return px
    }

    // ---------------- 基础场景 ----------------

    @Test
    fun `静物特写 能定位中央的亮物体`() {
        val r = SaliencyDetector.detect(makeGray(35, 210, 0.35f, 0.30f, 0.65f, 0.72f), w, h)
        assertNotNull(r.subject)
        assertTrue("cx=${r.subject!!.cx}", abs(r.subject!!.cx - 0.5f) < 0.15f)
    }

    @Test
    fun `有纹理的主体被识别`() {
        val r = SaliencyDetector.detect(makeStriped(0.30f, 0.20f, 0.62f, 0.85f), w, h)
        assertNotNull(r.subject)
        assertTrue("cy=${r.subject!!.cy}", r.subject!!.cy > 0.40f)
    }

    @Test
    fun `偏一侧的物体能被找到`() {
        val r = SaliencyDetector.detect(makeGray(60, 190, 0.55f, 0.15f, 0.90f, 0.80f), w, h)
        assertNotNull(r.subject)
        assertTrue("cx=${r.subject!!.cx}", r.subject!!.cx > 0.55f)
    }

    @Test
    fun `纯色场景 不应给出虚假主体`() {
        val flat = ByteArray(w * h) { 128.toByte() }
        assertNull(SaliencyDetector.detect(flat, w, h).subject)
    }

    /**
     * 实拍 bug 回归：纯色画面分数很高。
     *
     * 根因是归一化把噪声拉伸到满值，`peak` 永远是 1.0，
     * 导致"有没有主体"的判断完全失效。
     * 现在用归一化**之前**的原始强度判断。
     */
    @Test
    fun `纯色画面的原始峰值应很低`() {
        for (level in listOf(30, 128, 220)) {
            val flat = ByteArray(w * h) { level.toByte() }
            val r = SaliencyDetector.detect(flat, w, h)
            assertTrue(
                "纯色 $level 的原始峰值应很小，实际 ${r.peak}",
                r.peak < SaliencyDetector.MIN_RAW_PEAK
            )
            assertNull("纯色 $level 不应有主体", r.subject)
        }
    }

    /** 轻微噪声的纯色画面也不应误判 */
    @Test
    fun `带噪声的纯色画面不应有主体`() {
        val g = ByteArray(w * h) { i ->
            // ±2 的微小噪声（真实相机传感器的暗部噪声量级）
            (128 + ((i * 7) % 5) - 2).toByte()
        }
        val r = SaliencyDetector.detect(g, w, h)
        assertNull("轻微噪声不应产生主体，peak=${r.peak}", r.subject)
    }

    @Test
    fun `真实主体仍能通过双重检验`() {
        // 强对比场景：深色背景上的亮物体
        val scene = makeGray(bg = 30, fg = 220, l = 0.35f, t = 0.30f, r = 0.65f, b = 0.70f)
        val r = SaliencyDetector.detect(scene, w, h)

        assertNotNull("强对比主体应被检出", r.subject)
        assertTrue("原始峰值应足够高，实际 ${r.peak}", r.peak > SaliencyDetector.MIN_RAW_PEAK)
    }

    @Test
    fun `主体框不会扩张到整屏`() {
        val r = SaliencyDetector.detect(makeGray(40, 200, 0.35f, 0.30f, 0.65f, 0.70f), w, h)
        val s = r.subject
        assertNotNull(s)
        assertTrue("width=${s!!.width}", s.width < 0.80f)
        assertTrue("height=${s.height}", s.height < 0.90f)
    }

    // ---------------- 真实照片的困难情况 ----------------

    @Test
    fun `渐变天空背景下 彩色主体能被找到`() {
        val px = makeSkyScene(0.38f, 0.45f, 0.62f, 0.80f, argb(200, 60, 40))
        val r = SaliencyDetector.detect(px, w, h)

        assertNotNull("渐变背景上应能找到主体", r.subject)
        val s = r.subject!!
        assertTrue("cx=${s.cx} 应在中下方", abs(s.cx - 0.5f) < 0.22f)
        assertTrue("cy=${s.cy} 应偏下", s.cy > 0.40f)
    }

    @Test
    fun `亮度相近但颜色不同的主体能被找到`() {
        val px = IntArray(w * h) { argb(128, 128, 128) }
        val x0 = (0.35f * w).toInt(); val x1 = (0.65f * w).toInt()
        val y0 = (0.35f * h).toInt(); val y1 = (0.70f * h).toInt()
        for (y in y0 until y1) for (x in x0 until x1) px[y * w + x] = argb(230, 120, 30)

        val r = SaliencyDetector.detect(px, w, h)
        assertNotNull("颜色差异应能被检测到", r.subject)
        assertTrue("cx=${r.subject!!.cx}", abs(r.subject!!.cx - 0.5f) < 0.18f)
    }

    @Test
    fun `很小的主体也能被找到`() {
        val r = SaliencyDetector.detect(makeGray(45, 225, 0.44f, 0.42f, 0.56f, 0.58f), w, h)
        assertNotNull("小主体应被检出，peak=${r.peak}", r.subject)
        val s = r.subject!!
        assertTrue("框应该小，实际 width=${s.width}", s.width < 0.45f)
    }

    @Test
    fun `很大的主体也能被找到`() {
        val r = SaliencyDetector.detect(makeGray(30, 200, 0.15f, 0.12f, 0.85f, 0.88f), w, h)
        assertNotNull("大主体应被检出", r.subject)
        val s = r.subject!!
        assertTrue("cx=${s.cx}", abs(s.cx - 0.5f) < 0.20f)
    }

    @Test
    fun `显著性图尺寸合理且值域正确`() {
        val r = SaliencyDetector.detect(makeGray(50, 200, 0.3f, 0.3f, 0.7f, 0.7f), w, h)
        assertTrue("mapW=${r.mapW}", r.mapW in 8..48)
        assertTrue(r.map.size == r.mapW * r.mapH)
        val maxV = r.map.maxOrNull() ?: 0f
        assertTrue("峰值应归一化到 1，实际 $maxV", abs(maxV - 1f) < 0.01f)
    }

    @Test
    fun `极小图像不会崩溃`() {
        val tiny = ByteArray(4 * 4) { 100.toByte() }
        assertNull(SaliencyDetector.detect(tiny, 4, 4).subject)
    }

    @Test
    fun `两个分离的显著物体 框不该横跨整个画面`() {
        val g = ByteArray(w * h) { 30.toByte() }
        for (y in (0.3f * h).toInt() until (0.7f * h).toInt()) {
            for (x in (0.05f * w).toInt() until (0.20f * w).toInt()) g[y * w + x] = 220.toByte()
            for (x in (0.80f * w).toInt() until (0.95f * w).toInt()) g[y * w + x] = 220.toByte()
        }
        val r = SaliencyDetector.detect(g, w, h)
        r.subject?.let {
            assertTrue("框宽 ${it.width} 不该接近整屏", it.width < 0.85f)
        }
    }
}
