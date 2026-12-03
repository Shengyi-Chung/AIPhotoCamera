package com.aiaa4435.camera.detect

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TappedSubjectDetectorTest {
    @Test
    fun `edge fallback requires a closed region around the tap`() {
        val w = 144
        val h = 144
        val y = ByteArray(w * h) { 90 }
        val u = ByteArray(w * h) { 126 }
        val v = ByteArray(w * h) { 128.toByte() }
        for (row in 57 until 88) y.fill(54, row * w + 56, row * w + 83)
        val tap = SubjectPoint(0.48f, 0.5f)
        val image = ColorSamples(y, w, h, u, v)
        val found = checkNotNull(TapEdgeBox.detect(image, tap))
        assertTrue(found.contains(tap.x, tap.y))
        assertTrue(found.left in 0.37f..0.41f && found.right in 0.55f..0.60f)
        y.fill(90)
        for (row in 0 until h) y.fill(54, row * w + 56, row * w + 83)
        assertNull(TapEdgeBox.detect(image, tap))
    }
    @Test
    fun `tighter growth separates a similar colored region from the backdrop`() {
        val w = 120
        val h = 100
        val y = ByteArray(w * h) { 120 }
        val u = ByteArray(w * h) { 122 }
        val v = ByteArray(w * h) { 127 }
        for (row in 32 until 72) y.fill(163.toByte(), row * w + 34, row * w + 80)
        val point = SubjectPoint(0.47f, 0.51f)
        val box = checkNotNull(TappedSubjectDetector().detect(ColorSamples(y, w, h, u, v), point))
        assertTrue(box.contains(point.x, point.y))
        assertTrue(box.left in 0.26f..0.30f && box.right in 0.65f..0.70f)
    }
    @Test
    fun `point selection uses color when foreground and background have the same luma`() {
        val w = 160
        val h = 140
        val y = ByteArray(w * h) { 177.toByte() }
        val u = ByteArray(w * h) { 110 }
        val v = ByteArray(w * h) { 140.toByte() }
        for (row in 43 until 98) {
            u.fill(131.toByte(), row * w + 44, row * w + 88)
            v.fill(122, row * w + 44, row * w + 88)
            y.fill(240.toByte(), row * w + 112, row * w + 143)
        }
        val point = SubjectPoint(0.41f, 0.5f)
        val found = checkNotNull(TappedSubjectDetector().detect(ColorSamples(y, w, h, u, v), point))
        assertTrue(found.contains(point.x, point.y))
        assertTrue(found.left in 0.25f..0.28f && found.right in 0.54f..0.57f)
        assertTrue(found.top in 0.28f..0.32f && found.bottom in 0.69f..0.73f)
    }

    @Test
    fun `half resolution chroma tracks the same preview coordinates`() {
        val y = ByteArray(80 * 80) { 180.toByte() }
        val u = ByteArray(40 * 40) { 110 }
        val v = ByteArray(40 * 40) { 140.toByte() }
        for (row in 13 until 27) {
            u.fill(130.toByte(), row * 40 + 10, row * 40 + 20)
            v.fill(122, row * 40 + 10, row * 40 + 20)
        }
        val point = SubjectPoint(0.38f, 0.5f)
        val box = checkNotNull(TappedSubjectDetector().detect(ColorSamples(y, 80, 80, u, v, 40, 40), point))
        assertTrue(box.contains(point.x, point.y))
        assertTrue(box.left in 0.22f..0.26f && box.right in 0.49f..0.52f)
    }

    @Test
    fun `uniform or edge-connected background does not qualify as a selected subject`() {
        val y = ByteArray(80 * 80) { 180.toByte() }
        val u = ByteArray(80 * 80) { 115 }
        val v = ByteArray(80 * 80) { 140.toByte() }
        val frame = ColorSamples(y, 80, 80, u, v)
        val detector = TappedSubjectDetector()
        assertNull(detector.detect(frame, SubjectPoint(0.5f, 0.5f)))
        for (row in 20 until 60) {
            y.fill(75, row * 80, row * 80 + 28)
        }
        assertNull(detector.detect(frame, SubjectPoint(0.12f, 0.5f)))
    }
}
