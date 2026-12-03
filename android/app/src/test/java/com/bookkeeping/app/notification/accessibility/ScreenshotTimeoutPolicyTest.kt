package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A screenshot callback that never returns must not leave the capture gate
 * closed forever. These tests pin the pure decision table only; the service
 * wiring is exercised on device.
 */
class ScreenshotTimeoutPolicyTest {

    @Test
    fun `no watchdog needed before the deadline`() {
        assertFalse(
            ScreenshotTimeoutPolicy.shouldAbandon(
                nowMs = 10_000L,
                startedAtMs = 8_000L,
                timeoutMs = 5_000L,
                finished = false,
            ),
        )
    }

    @Test
    fun `watchdog fires once the deadline passes`() {
        assertTrue(
            ScreenshotTimeoutPolicy.shouldAbandon(
                nowMs = 14_000L,
                startedAtMs = 8_000L,
                timeoutMs = 5_000L,
                finished = false,
            ),
        )
    }

    @Test
    fun `a callback that already finished is never abandoned`() {
        assertFalse(
            ScreenshotTimeoutPolicy.shouldAbandon(
                nowMs = 60_000L,
                startedAtMs = 8_000L,
                timeoutMs = 5_000L,
                finished = true,
            ),
        )
    }

    @Test
    fun `a zero timeout still waits for the first tick`() {
        assertFalse(
            ScreenshotTimeoutPolicy.shouldAbandon(
                nowMs = 8_000L,
                startedAtMs = 8_000L,
                timeoutMs = 0L,
                finished = false,
            ),
        )
    }
}
