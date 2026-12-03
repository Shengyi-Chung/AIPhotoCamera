package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SubjectPipelineTest {
    private val subject = Subject(0.4f, 0.4f, 0.6f, 0.6f)

    @Test
    fun `do not add the same elapsed gyro shift twice`() {
        val pipeline = SubjectPipeline()
        pipeline.accept(subject, 100L, 100L, 100_000_000L, true, null)
        for (n in 1L..5L) {
            val moved = pipeline.tick(100L + n * 16L, 0.02f to 0f)!!
            assertEquals(0.52f, moved.cx, 0.0001f)
        }
    }

    @Test
    fun `correct between capture time poses after drawing a newer prediction`() {
        val pipeline = SubjectPipeline()
        pipeline.accept(subject, 100L, 100L, 100_000_000L, true, null)
        assertEquals(0.60f, pipeline.tick(220L, 0.10f to 0f)!!.cx, 0.0001f)

        val next = Subject(0.45f, 0.4f, 0.65f, 0.6f)
        pipeline.accept(next, 220L, 170L, 170_000_000L, true, 0.05f to 0f)
        assertEquals(170_000_000L, pipeline.anchorNanos)
        assertEquals(0.60f, pipeline.tick(220L, 0.05f to 0f)!!.cx, 0.0001f)
    }

    @Test
    fun `missing detections never refresh the hold deadline`() {
        for (gyro in listOf(true, false)) {
            val pipeline = SubjectPipeline()
            pipeline.accept(subject, 120L, 100L, 100_000_000L, gyro, null)
            pipeline.accept(null, 480L, 470L, 470_000_000L, gyro, null)
            assertNotNull(pipeline.tick(499L, 0.01f to 0f))
            assertNull(pipeline.tick(500L, 0.03f to 0f))
            assertNull(pipeline.anchorNanos)
        }
    }

    @Test
    fun `camera reset drops old box and delayed result cannot revive it`() {
        val pipeline = SubjectPipeline()
        pipeline.accept(subject, 100L, 100L, 100_000_000L, true, null)
        pipeline.reset()
        assertNull(pipeline.tick(150L, 0.07f to 0f))
        pipeline.accept(subject, 800L, 300L, 300_000_000L, false, null)
        assertNull(pipeline.tick(810L, null))
    }
}
