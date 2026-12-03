package com.bookkeeping.app.notification.accessibility

/**
 * Decide whether a screenshot attempt has waited too long.
 *
 * `AccessibilityService.takeScreenshot*` has no timeout of its own: on several
 * OEM ROMs neither `onSuccess` nor `onFailure` is ever delivered, so the capture
 * gate (`capturing`) stays closed and every later page event is deferred and
 * dropped. The service arms a watchdog when it requests a screenshot and uses
 * this rule to decide when to give the gate back.
 */
object ScreenshotTimeoutPolicy {

    /** Generous enough for a slow first Paddle inference, short enough to recover. */
    const val DEFAULT_TIMEOUT_MS = 5_000L

    /**
     * @param nowMs current elapsed-realtime
     * @param startedAtMs when the screenshot was requested
     * @param timeoutMs budget; a non-positive budget still waits for one tick
     * @param finished true once the callback delivered a result (success or failure)
     */
    fun shouldAbandon(
        nowMs: Long,
        startedAtMs: Long,
        timeoutMs: Long,
        finished: Boolean,
    ): Boolean {
        if (finished) return false
        if (timeoutMs <= 0L) return false
        return nowMs - startedAtMs >= timeoutMs
    }
}
