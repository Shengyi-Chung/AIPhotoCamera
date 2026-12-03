package com.aiaa4435.camera.detect

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PreviewMapping 单测。
 *
 * 这些测试编码的是**真实设备的失败模式**：
 * 手机屏幕是 20:9，相机分析帧是 4:3，两者纵横比差很多，
 * FILL_CENTER 会裁掉左右两侧。如果直接把归一化坐标乘视图宽高，
 * 框会横向拉伸 / 偏移 —— 这是实拍里肉眼可见的 bug。
 */
class PreviewMappingTest {

    @Test
    fun `samples noncentral crop, row padding and rotated mirrored display`() {
        // Two cropped columns at x=1,2: [2,3], [6,7], [10,11].
        val plane = ByteBuffer.wrap(byteArrayOf(99, 1, 2, 3, 4, 0, 5, 6, 7, 8, 0, 9, 10, 11, 12, 0))
        plane.position(1)
        val gray = ByteArray(6)
        val cases = listOf(
            Triple(0, false, byteArrayOf(2, 3, 6, 7, 10, 11)),
            Triple(90, false, byteArrayOf(10, 6, 2, 11, 7, 3)),
            Triple(90, true, byteArrayOf(2, 6, 10, 3, 7, 11)),
            Triple(180, false, byteArrayOf(11, 10, 7, 6, 3, 2)),
            Triple(270, false, byteArrayOf(3, 7, 11, 2, 6, 10))
        )
        for ((rotation, mirror, expected) in cases) {
            val size = PreviewMapping.samplePlane(plane, 5, 1, 1, 0, 2, 3, rotation, mirror, gray)
            assertArrayEquals(expected, gray)
            assertEquals(if (rotation % 180 == 0) 2 else 3, size.width)
            assertEquals(if (rotation % 180 == 0) 3 else 2, size.height)
            assertEquals(1, plane.position())
        }
    }

    @Test
    fun `视图比帧更宽时裁掉上下`() {
        // View 20:9 (2.222)，帧 4:3 (1.333) → View 更宽 → 裁上下
        val v = PreviewMapping.computeVisible(2000, 900, 4f / 3f)
        assertEquals("左右不该裁", 0f, v.left, 1e-4f)
        assertEquals("左右不该裁", 1f, v.right, 1e-4f)
        assertTrue("上下应被裁掉", v.top > 0f)
        assertTrue("上下应被裁掉", v.bottom < 1f)
        assertEquals("竖直方向应居中裁剪", 0.5f, (v.top + v.bottom) / 2f, 1e-4f)
    }

    @Test
    fun `视图比帧更窄时裁掉左右`() {
        // View 1:1，帧 16:9 (1.778) → View 更窄 → 裁左右
        val v = PreviewMapping.computeVisible(1000, 1000, 16f / 9f)
        assertEquals("上下不该裁", 0f, v.top, 1e-4f)
        assertEquals("上下不该裁", 1f, v.bottom, 1e-4f)
        assertTrue("左右应被裁掉", v.left > 0f)
        assertTrue("左右应被裁掉", v.right < 1f)
        assertEquals("水平方向应居中裁剪", 0.5f, (v.left + v.right) / 2f, 1e-4f)
    }

    @Test
    fun `纵横比相同时不裁剪`() {
        val v = PreviewMapping.computeVisible(1600, 1200, 4f / 3f)
        assertEquals(0f, v.left, 1e-4f)
        assertEquals(0f, v.top, 1e-4f)
        assertEquals(1f, v.right, 1e-4f)
        assertEquals(1f, v.bottom, 1e-4f)
    }

    @Test
    fun `非法参数退回整帧`() {
        val v = PreviewMapping.computeVisible(0, 0, 4f / 3f)
        assertEquals(0f, v.left, 1e-4f)
        assertEquals(1f, v.right, 1e-4f)
    }

    @Test
    fun `帧中心永远映射到视图中心`() {
        val v = PreviewMapping.computeVisible(2000, 900, 4f / 3f)
        val (x, y) = PreviewMapping.frameToView(0.5f, 0.5f, v)
        assertEquals(0.5f, x, 1e-4f)
        assertEquals(0.5f, y, 1e-4f)
    }

    @Test
    fun `被裁掉的区域映射到视图边界而不是画到屏幕外`() {
        // 20:9 视图 + 4:3 帧 → 上下被裁
        val v = PreviewMapping.computeVisible(2000, 900, 4f / 3f)
        // 帧顶部（ny=0）在被裁掉的区域里
        val (_, yTop) = PreviewMapping.frameToView(0.5f, 0f, v)
        assertEquals("被裁掉的顶部应贴到视图上边缘", 0f, yTop, 1e-4f)
    }

    @Test
    fun `矩形完全在可见区外时返回 null`() {
        val v = PreviewMapping.computeVisible(2000, 900, 4f / 3f)
        // 完全在可见顶部之上
        val r = PreviewMapping.frameRectToView(0.1f, 0f, 0.2f, v.top * 0.5f, v)
        assertNull("整体不可见的框不该画出来", r)
    }

    @Test
    fun `矩形部分可见时被钳制到视图内`() {
        val v = PreviewMapping.computeVisible(2000, 900, 4f / 3f)
        // 跨过可见区上边界
        val r = PreviewMapping.frameRectToView(0.2f, 0f, 0.8f, 0.9f, v)
        assertNotNull(r)
        assertTrue("左边界应在视图内", r!!.left >= 0f)
        assertTrue("右边界应在视图内", r.right <= 1f)
        assertTrue("上边界被钳到 0", r.top <= 0.001f)
        assertTrue("下边界应正常", r.bottom > 0.5f)
    }

    @Test
    fun `完整可见的矩形映射后保持几何关系`() {
        val v = PreviewMapping.computeVisible(1000, 1000, 16f / 9f)
        // 一个居中、可见的矩形
        val cx = 0.5f
        val halfW = v.width * 0.2f
        val r = PreviewMapping.frameRectToView(
            cx - halfW, 0.3f, cx + halfW, 0.7f, v
        )
        assertNotNull(r)
        assertEquals("映射后应居中", 0.5f, (r!!.left + r.right) / 2f, 1e-3f)
        assertEquals("宽度应按可见区缩放", 0.4f, r.width, 1e-3f)
        assertEquals("高度不变", 0.4f, r.height, 1e-3f)
    }
}
