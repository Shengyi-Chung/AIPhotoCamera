package com.aiaa4435.camera.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectLockTest {
    private val box = Subject(0.28f, 0.32f, 0.55f, 0.65f, confidence = 0.9f)
    private val tap = SubjectPoint(box.cx, box.cy)

    @Test
    fun `moves with a subject but clears on occlusion and reacquires after two agreeing frames`() {
        val tracker = SubjectLock { frame, _ -> LockSeed.from(frame, box) }
        val selection = SubjectSelection(7, tap)
        assertEquals(LockPhase.FOUND, tracker.update(scene(box), selection, 100).phase)
        val shifted = box.copy(left = box.left + 0.06f, right = box.right + 0.06f)
        val found = tracker.update(scene(shifted), selection, 160)
        assertEquals(LockPhase.FOUND, found.phase)
        assertEquals(shifted.cx, checkNotNull(found.subject).cx, 0.025f)
        assertEquals(LockPhase.BRIDGING, tracker.update(scene(null), selection, 220).phase)
        val hidden = tracker.update(scene(null), selection, 385)
        assertEquals(LockPhase.LOST, hidden.phase)
        assertNull(hidden.subject)
        assertEquals(LockPhase.LOST, tracker.update(scene(shifted), selection, 420).phase)
        assertEquals(LockPhase.FOUND, tracker.update(scene(shifted), selection, 460).phase)
    }

    @Test
    fun `another tap starts a new selection after the old one is lost`() {
        var calls = 0
        val tracker = SubjectLock { frame, _ ->
            calls++
            LockSeed.from(frame, box)
        }
        val target = SubjectSelection(7, tap)
        tracker.update(scene(box), target, 100)
        tracker.update(scene(null), target, 180)
        assertEquals(1, calls)
        assertEquals(LockPhase.FOUND, tracker.update(scene(box), target.copy(id = 8), 400).phase)
        assertEquals(2, calls)
    }

    @Test
    fun `refuses the same location when the intended object is replaced`() {
        val reference = scene(box)
        val patch = checkNotNull(SubjectPatch.capture(reference, box))
        assertNotNull(patch.find(scene(box, brighten = 25), box, radius = 0.055f))
        assertNull(patch.find(scene(box, replacement = true), box, radius = 0.055f))
        assertTrue(checkNotNull(patch.find(reference, box, radius = 0.055f)).confidence > 0.93f)
    }

    @Test
    fun `timed out tap does not select the next automatically visible shape`() {
        val tracker = SubjectLock { frame, point ->
            LockSeed.from(frame, TappedSubjectDetector().detect(frame, point))
        }
        val selection = SubjectSelection(7, tap)
        assertEquals(LockPhase.SEARCHING, tracker.update(scene(null), selection, 100).phase)
        assertEquals(LockPhase.NO_TARGET, tracker.update(scene(box), selection, 750).phase)
        assertEquals(LockPhase.FOUND, tracker.update(scene(box), selection.copy(id = 8), 800).phase)
    }

    @Test
    fun `loss does not move the anchor to a distant similar object`() {
        val tracker = SubjectLock { frame, _ -> LockSeed.from(frame, box) }
        val selection = SubjectSelection(7, tap)
        tracker.update(scene(box), selection, 100)
        tracker.update(scene(null), selection, 160)
        val other = Subject(0.71f, 0.32f, 0.98f, 0.65f, confidence = 0.9f)
        repeat(3) {
            val result = tracker.update(scene(other), selection, 330L + it * 55)
            assertEquals(LockPhase.LOST, result.phase)
            assertNull(result.subject)
        }
    }

    private fun scene(box: Subject?, brighten: Int = 0, replacement: Boolean = false): ColorSamples {
        val w = 176
        val h = 144
        val y = ByteArray(w * h) { (65 + brighten).toByte() }
        val u = ByteArray(w * h) { 110 }
        val v = ByteArray(w * h) { 151.toByte() }
        if (box != null) {
            for (j in (box.top * h).toInt() until (box.bottom * h).toInt()) {
                for (i in (box.left * w).toInt() until (box.right * w).toInt()) {
                    val pixel = j * w + i
                    val shade = if (j / 9 % 2 == 0) 161 else 207
                    y[pixel] = (if (replacement) 113 else shade + brighten).toByte()
                    u[pixel] = (if (replacement) 77 else 128).toByte()
                    v[pixel] = (if (replacement) 177 else 123).toByte()
                }
            }
        }
        return ColorSamples(y, w, h, u, v)
    }

    @Test
    fun `a missed first frame can lock on the next fresh frame without a second tap`() {
        var attempts = 0
        val tracker = SubjectLock { frame, _ ->
            if (++attempts == 1) null else LockSeed.from(frame, box)
        }
        val selection = SubjectSelection(5, tap)
        assertEquals(LockPhase.SEARCHING, tracker.update(scene(box), selection, 100).phase)
        assertEquals(LockPhase.SEARCHING, tracker.update(scene(box), selection, 120).phase)
        assertEquals(1, attempts)
        assertEquals(LockPhase.FOUND, tracker.update(scene(box), selection, 170).phase)
    }

    @Test
    fun `brief miss keeps the selected identity but exposes no patch for a crop`() {
        val tracker = SubjectLock { frame, _ -> LockSeed.from(frame, box) }
        val selection = SubjectSelection(9, tap)
        val first = tracker.update(scene(box), selection, 100)
        val miss = tracker.update(scene(null), selection, 150)
        assertEquals(LockPhase.BRIDGING, miss.phase)
        assertNull(miss.patch)
        assertNull(miss.subject)
        val recovered = tracker.update(scene(box), selection, 210)
        assertEquals(LockPhase.FOUND, recovered.phase)
        assertTrue(first.patch === recovered.patch)
    }

    @Test
    fun `a small returned subject is confirmed between coarse search samples`() {
        val small = Subject(0.34f, 0.39f, 0.435f, 0.52f, confidence = 0.9f)
        val moved = small.copy(left = small.left + 0.026f, right = small.right + 0.026f)
        val patch = checkNotNull(SubjectPatch.capture(scene(small), small))
        val found = checkNotNull(patch.find(scene(moved), small, 0.16f, minimumScore = 0.83f))
        assertEquals(moved.cx, found.cx, 0.014f)
    }
}
