package com.qingheng.app.notification

import com.qingheng.app.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * C5: a foreground-service start refused by the system used to be visible only
 * in logcat. The refusal must be returned (not thrown), persisted in
 * CaptureHealth, and cleared by the next successful start.
 */
class KeepAliveStartStatusTest {

    @Test
    fun systemRefusalsAreReturnedInsteadOfThrown() {
        val notAllowed = IllegalStateException("ForegroundServiceStartNotAllowedException")
        assertSame(notAllowed, startForegroundServiceSafely { throw notAllowed })

        val denied = SecurityException("denied")
        assertSame(denied, startForegroundServiceSafely { throw denied })

        assertNull(startForegroundServiceSafely { })
    }

    @Test
    fun startFailureIsPersistedAndClearedOnSuccess() {
        val prefs = InMemorySharedPreferences()

        CaptureHealth.recordKeepAliveStartFailure(
            prefs = prefs,
            failure = IllegalStateException("blocked"),
            nowMs = 1_234L,
        )

        val (failedAt, failedKind) = CaptureHealth.keepAliveStartFailure(prefs)
        assertEquals(1_234L, failedAt)
        assertEquals("IllegalStateException", failedKind)

        CaptureHealth.clearKeepAliveStartFailure(prefs)

        val (clearedAt, clearedKind) = CaptureHealth.keepAliveStartFailure(prefs)
        assertEquals(0L, clearedAt)
        assertEquals("", clearedKind)
    }
}
