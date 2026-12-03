package com.aiaa4435.camera.detect

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/** Receives gyroscope samples on the main looper, alongside the tracker and preview loop. */
class GyroTracker(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val history = GyroHistory()
    private var started = false
    private var lastSampleNanos = 0L

    val available: Boolean get() = sensor != null
    var lastAngularSpeed = 0f
        private set

    fun start() {
        if (!started && sensor != null) {
            started = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        manager.unregisterListener(this)
        started = false
        history.clear()
        lastAngularSpeed = 0f
        lastSampleNanos = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        lastSampleNanos = event.timestamp
        lastAngularSpeed = sqrt(x * x + y * y + z * z)
        if (lastAngularSpeed > 5f) {
            history.clear()
        } else {
            history.add(event.timestamp, x, y, z)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun hasSampleAt(nanos: Long): Boolean = history.positionAt(nanos) != null

    fun angularSpeedAt(nanos: Long): Float =
        if (lastSampleNanos > 0L && nanos - lastSampleNanos in 0..300_000_000L) lastAngularSpeed else 0f

    fun shift(
        fromNanos: Long,
        toNanos: Long,
        front: Boolean,
        cropFractionX: Float,
        cropFractionY: Float,
        zoom: Float
    ): Pair<Float, Float>? {
        val from = history.positionAt(fromNanos) ?: return null
        val to = history.positionAt(toNanos) ?: return null
        // Small-angle projection for portrait capture, in mirrored coordinates for the front camera.
        val direction = if (front) -1f else 1f
        val dx = direction * (to.y - from.y) * 0.785f * zoom / cropFractionX
        val dy = direction * (to.x - from.x) * 1.374f * zoom / cropFractionY
        if (!dx.isFinite() || !dy.isFinite() || kotlin.math.abs(dx) > 0.5f || kotlin.math.abs(dy) > 0.5f) return null
        return dx to dy
    }
}
