package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GyroHistoryTest {
    @Test
    fun `interpolate rotation at the exposure timestamp`() {
        val history = GyroHistory()
        history.add(100_000_000L, 1f, 2f, 0f)
        history.add(120_000_000L, 1f, 2f, 0f)
        val at = history.positionAt(110_000_000L)!!
        assertEquals(0.01f, at.x, 0.0001f)
        assertEquals(0.02f, at.y, 0.0001f)
        assertNull(history.positionAt(1_000_000L))
        assertNull(history.positionAt(161_000_000L))
    }

    @Test
    fun `a gap drops old integration instead of bridging stale sensor data`() {
        val history = GyroHistory()
        history.add(100_000_000L, 1f, 2f, 0f)
        history.add(350_000_000L, 1f, 2f, 0f)
        assertNull(history.positionAt(100_000_000L))
        assertEquals(0f, history.positionAt(350_000_000L)!!.x, 0f)
    }
}
