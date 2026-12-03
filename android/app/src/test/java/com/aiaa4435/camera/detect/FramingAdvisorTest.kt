package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingAdvisorTest {
    private val subject = Subject(0.18f, 0.29f, 0.43f, 0.54f, confidence = 0.4f)

    @Test
    fun `focus crop increases subject share, leaves margins and keeps the original aspect`() {
        val plan = checkNotNull(FramingAdvisor.propose(subject))
        assertTrue(plan.subjectShare > 2 * subject.area)
        assertEquals(plan.crop.width, plan.crop.height, 0.0001f)
        assertTrue(plan.crop.left >= 0f && plan.crop.top >= 0f)
        assertTrue(plan.crop.right <= 1f && plan.crop.bottom <= 1f)
        assertTrue(plan.matchesCapturedSubject(subject))
    }

    @Test
    fun `uncertain edges and a nearly full subject do not get a crop`() {
        assertNull(FramingAdvisor.propose(subject.copy(confidence = 0.04f)))
        assertNull(FramingAdvisor.propose(subject.copy(left = 0f)))
        assertNull(FramingAdvisor.propose(Subject(0.08f, 0.09f, 0.91f, 0.9f, confidence = 0.4f)))
    }

    @Test
    fun `plan needs fresh consistent frames and expires when motion or a new target arrives`() {
        val advisor = FramingAdvisor()
        advisor.observe(subject, 1_000, moving = false)
        advisor.observe(subject, 1_100, moving = false)
        assertNull(advisor.ready(1_180))
        advisor.observe(subject, 1_200, moving = false)
        assertNotNull(advisor.ready(1_200))
        assertNull(advisor.ready(1_501))
        advisor.observe(subject, 1_230, moving = true)
        assertNull(advisor.ready(1_230))

        advisor.observe(subject, 1_400, moving = false)
        advisor.observe(subject, 1_500, moving = false)
        advisor.observe(subject.copy(left = 0.41f, right = 0.66f), 1_600, moving = false)
        assertNull(advisor.ready(1_600))
    }

    @Test
    fun `capture confirmation rejects a missing or displaced subject`() {
        val plan = checkNotNull(FramingAdvisor.propose(subject))
        assertFalse(plan.matchesCapturedSubject(null))
        assertFalse(plan.matchesCapturedSubject(subject.copy(left = 0.29f, right = 0.54f)))
        assertTrue(plan.matchesCapturedSubject(subject.copy(left = 0.19f, right = 0.44f)))
    }

    @Test
    fun `confirmation accepts a fresh crop with room around the same subject`() {
        val proposal = checkNotNull(FramingAdvisor.propose(subject))
        assertTrue(proposal.matchesCapturedSubject(subject))
        assertFalse(proposal.matchesCapturedSubject(subject.copy(left = proposal.crop.left)))
    }
}
