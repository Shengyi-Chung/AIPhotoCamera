package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegOrientationTest {
    @Test
    fun `map an asymmetric viewport crop to encoded coordinates in all eight orientations`() {
        val upright = PreviewMapping.Visible(0.1f, 0.2f, 0.5f, 0.7f)
        val expected = listOf(
            floatArrayOf(0.1f, 0.2f, 0.5f, 0.7f),
            floatArrayOf(0.5f, 0.2f, 0.9f, 0.7f),
            floatArrayOf(0.5f, 0.3f, 0.9f, 0.8f),
            floatArrayOf(0.1f, 0.3f, 0.5f, 0.8f),
            floatArrayOf(0.2f, 0.1f, 0.7f, 0.5f),
            floatArrayOf(0.2f, 0.5f, 0.7f, 0.9f),
            floatArrayOf(0.3f, 0.5f, 0.8f, 0.9f),
            floatArrayOf(0.3f, 0.1f, 0.8f, 0.5f)
        )
        for ((index, edges) in expected.withIndex()) {
            val orientation = JpegOrientation.fromExif(index + 1)
            val mapped = orientation.encodedCrop(upright)
            assertEquals(edges[0], mapped.left, 0.0001f)
            assertEquals(edges[1], mapped.top, 0.0001f)
            assertEquals(edges[2], mapped.right, 0.0001f)
            assertEquals(edges[3], mapped.bottom, 0.0001f)
            assertTrue(mapped.width > 0f && mapped.height > 0f)
        }
    }
}
