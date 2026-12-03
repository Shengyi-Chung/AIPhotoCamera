package com.aiaa4435.camera.detect

import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameAnalyzerTest {
    @Test
    fun `disabled analysis still closes the image`() {
        var closes = 0
        val frame = fakeFrame { closes++ }
        val analyzer = FrameAnalyzer(clock = { 1_000L }) { error("disabled analyzer returned a result") }
        analyzer.enabled = false
        analyzer.analyze(frame)
        assertEquals(1, closes)
    }

    @Test
    fun `analyzer reports failure and closes the image exactly once`() {
        var closes = 0
        var errors = 0
        val frame = fakeFrame { closes++ }
        val analyzer = FrameAnalyzer(clock = { 1_000L }, onError = { errors++ }) {
            error("invalid frame returned a result")
        }
        analyzer.analyze(frame)
        assertEquals(1, errors)
        assertEquals(1, closes)
    }

    private fun fakeFrame(close: () -> Unit): ImageProxy {
        val type = ImageProxy::class.java
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            if (method.name == "close") close() else error("Invalid test frame")
        } as ImageProxy
    }
}
