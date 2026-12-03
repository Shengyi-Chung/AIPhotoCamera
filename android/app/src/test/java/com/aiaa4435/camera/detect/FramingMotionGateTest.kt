package com.aiaa4435.camera.detect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingMotionGateTest {
    @Test
    fun `mild hand motion leaves guidance available`() {
        val gate = FramingMotionGate()
        assertFalse(gate.update(100, 0.24f))
        assertFalse(gate.update(150, 0.30f))
        assertFalse(gate.update(200, 0.20f))
    }

    @Test
    fun `turn suspends crop immediately and requires a continuous calm interval`() {
        val gate = FramingMotionGate()
        assertTrue(gate.update(100, 0.45f))
        assertTrue(gate.update(150, 0.15f))
        assertTrue(gate.update(230, 0.27f))
        assertTrue(gate.update(260, 0.12f))
        assertTrue(gate.update(390, 0.18f))
        assertFalse(gate.update(400, 0.18f))
    }

    @Test
    fun `large image movement suspends crop even without a gyro sample`() {
        val gate = FramingMotionGate()
        assertTrue(gate.update(100, 0f, visualJump = true))
        assertTrue(gate.update(120, 0f))
        assertFalse(gate.update(260, 0f))
    }
}
