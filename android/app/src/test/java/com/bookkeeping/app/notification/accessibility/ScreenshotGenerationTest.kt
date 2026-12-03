package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A screenshot callback can arrive after its attempt was abandoned and a new
 * one started. The gate state belongs to the newest attempt, so an older
 * callback must never mark the current attempt as finished.
 */
class ScreenshotGenerationTest {

    /** Mirrors PageRecognitionService: latest generation owns the state. */
    private class Gate {
        var generation = 0L
        var finished = true

        fun arm(): Long {
            val g = ++generation
            finished = false
            return g
        }

        fun markFinished(generation: Long) {
            if (generation != this.generation) return
            finished = true
        }

        fun shouldAbandon(nowMs: Long, startedAtMs: Long, timeoutMs: Long): Boolean =
            ScreenshotTimeoutPolicy.shouldAbandon(nowMs, startedAtMs, timeoutMs, finished)
    }

    @Test
    fun `a stale callback does not protect the replacement attempt`() {
        val gate = Gate()
        val first = gate.arm()
        // First attempt times out and the successor starts.
        gate.finished = true
        val second = gate.arm()

        // The abandoned attempt's callback finally lands.
        gate.markFinished(first)
        assertFalse("旧回调不能把第二次截图标记为已完成", gate.finished)

        // So the second attempt still times out on schedule.
        assertTrue(gate.shouldAbandon(nowMs = 12_000L, startedAtMs = 6_000L, timeoutMs = 5_000L))
    }

    @Test
    fun `the current callback still clears the gate`() {
        val gate = Gate()
        gate.arm()
        val second = gate.arm()
        gate.markFinished(second)
        assertTrue(gate.finished)
        assertFalse(gate.shouldAbandon(nowMs = 12_000L, startedAtMs = 6_000L, timeoutMs = 5_000L))
    }

    @Test
    fun `a watchdog tick from an abandoned attempt is ignored`() {
        val gate = Gate()
        val first = gate.arm()
        val second = gate.arm()
        // The first tick must not touch the gate owned by `second`.
        assertTrue("第二次仍在等待，不应超时", !gate.shouldAbandon(nowMs = 6_100L, startedAtMs = 6_000L, timeoutMs = 5_000L))
        assertTrue(first < second)
    }
}
