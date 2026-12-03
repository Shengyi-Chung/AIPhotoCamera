package com.aiaa4435.camera.detect

/** Hysteresis for showing a crop. The subject lock has its own state and can run during motion. */
internal class FramingMotionGate {
    private var moving = false
    private var calmSince: Long? = null

    fun update(nowMs: Long, angularSpeed: Float, visualJump: Boolean = false): Boolean {
        if (visualJump || angularSpeed >= TurnSpeed) {
            moving = true
            calmSince = null
        } else if (moving) {
            if (angularSpeed > CalmSpeed) {
                calmSince = null
            } else {
                val calm = calmSince ?: nowMs.also { calmSince = it }
                if (nowMs - calm >= SettleMs) reset()
            }
        }
        return moving
    }

    fun reset() {
        moving = false
        calmSince = null
    }

    private companion object {
        const val TurnSpeed = 0.36f
        const val CalmSpeed = 0.23f
        const val SettleMs = 140L
    }
}
