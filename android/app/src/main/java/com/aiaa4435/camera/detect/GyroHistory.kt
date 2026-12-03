package com.aiaa4435.camera.detect

/** Short, elapsed-realtime history for associating exposure times with gyro measurements. */
internal class GyroHistory {
    data class Position(val nanos: Long, val x: Float, val y: Float)

    private val samples = ArrayDeque<Position>()

    fun add(nanos: Long, wx: Float, wy: Float, wz: Float) {
        if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) return
        var last = samples.lastOrNull()
        if (last != null && nanos <= last.nanos) return
        if (last != null && nanos - last.nanos > 200_000_000L) {
            clear()
            last = null
        }
        val dt = if (last == null) 0f else (nanos - last.nanos) / 1_000_000_000f
        samples.addLast(Position(nanos, (last?.x ?: 0f) + wx * dt, (last?.y ?: 0f) + wy * dt))
        while (samples.size > 2 && nanos - samples[1].nanos > 1_000_000_000L) {
            samples.removeFirst()
        }
    }

    fun positionAt(nanos: Long): Position? {
        val last = samples.lastOrNull() ?: return null
        if (nanos > last.nanos + 40_000_000L || nanos < samples.first().nanos) return null
        if (nanos >= last.nanos) return last

        for (i in samples.lastIndex downTo 1) {
            val previous = samples[i - 1]
            if (nanos < previous.nanos) continue
            val next = samples[i]
            val t = (nanos - previous.nanos).toFloat() / (next.nanos - previous.nanos)
            return Position(
                nanos,
                previous.x + (next.x - previous.x) * t,
                previous.y + (next.y - previous.y) * t
            )
        }
        return null
    }

    fun clear() = samples.clear()
}
