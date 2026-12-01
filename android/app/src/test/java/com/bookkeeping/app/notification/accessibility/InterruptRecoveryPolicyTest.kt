package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 断言必须落在 [InterruptRecoveryState.Outcome] 的四个字段上，而不是只断言非空：
 * 一个「onInterrupt 什么都不做」的实现（四个字段全 false）与「onInterrupt 复位」
 * 的实现必须在这里被区分开。
 */
class InterruptRecoveryPolicyTest {

    private fun decide(
        capturing: Boolean,
        deferred: Boolean,
        inspected: Boolean,
    ) = InterruptRecoveryPolicy.decide(
        InterruptRecoveryState(
            wasCapturing = capturing,
            hadDeferredEvent = deferred,
            hadInspectedPage = inspected,
        ),
    )

    @Test
    fun `interrupt while capturing resets every holder of the pipeline`() {
        val outcome = decide(capturing = true, deferred = true, inspected = true)
        assertTrue(outcome.clearCapturing)
        assertTrue(outcome.clearDeferredEvent)
        assertTrue(outcome.clearInspectedPage)
        assertTrue(outcome.clearPageVisit)
        assertTrue(outcome.detail.contains("capturing=true"))
        assertTrue(outcome.detail.contains("deferred=true"))
    }

    @Test
    fun `idle interrupt still normalizes to the working initial state`() {
        val outcome = decide(capturing = false, deferred = false, inspected = false)
        // 空闲时也统一归位：打断后无法判断在途任务是否还会回来，不做分支。
        assertTrue(outcome.clearCapturing)
        assertTrue(outcome.clearDeferredEvent)
        assertTrue(outcome.clearInspectedPage)
        assertTrue(outcome.clearPageVisit)
        assertTrue(outcome.detail.contains("capturing=false"))
    }

    @Test
    fun `deferred hint without an active capture is cleared too`() {
        val outcome = decide(capturing = false, deferred = true, inspected = true)
        assertTrue(outcome.clearCapturing)
        assertTrue(outcome.clearDeferredEvent)
        assertTrue(outcome.clearInspectedPage)
        assertTrue(outcome.clearPageVisit)
        assertTrue(outcome.detail.contains("capturing=false"))
        assertTrue(outcome.detail.contains("deferred=true"))
    }

    @Test
    fun `detail always reports the interrupting capture flag`() {
        assertFalse(decide(true, false, false).detail.contains("capturing=false"))
        assertFalse(decide(false, true, true).detail.contains("capturing=true"))
    }
}
