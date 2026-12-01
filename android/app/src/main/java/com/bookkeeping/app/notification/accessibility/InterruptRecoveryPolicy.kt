package com.bookkeeping.app.notification.accessibility

/**
 * 系统调用 [android.accessibilityservice.AccessibilityService.onInterrupt] 时要清哪些内部状态。
 *
 * 采集流水线用一个 `capturing` 标志做互斥：置 true 之后只有 `finishCapture()`
 * 会复位，而 `finishCapture()` 挂在系统的 `TakeScreenshotCallback` 和本服务的
 * 协程上——两者都没有超时，被系统打断时可以永远不来。此时 `capturing` 会永久
 * 停在 true，之后每个事件都只会被塞进 `deferredPageEvent` 然后 return，
 * 服务实际瘫痪到进程重启。
 *
 * 所以打断一律归位到「可工作的初始态」，而不是按当前状态分支：打断之后我们
 * 无法判断在途任务是否还会回来，保守复位没有副作用（下一次事件会重新检查页面，
 * 页面节流状态不在复位范围内）。
 *
 * 纯函数，便于 JVM 单测覆盖。
 */
data class InterruptRecoveryState(
    val wasCapturing: Boolean,
    val hadDeferredEvent: Boolean,
    val hadInspectedPage: Boolean,
) {
    data class Outcome(
        val clearCapturing: Boolean,
        val clearDeferredEvent: Boolean,
        val clearInspectedPage: Boolean,
        val clearPageVisit: Boolean,
        val detail: String,
    )
}

object InterruptRecoveryPolicy {
    fun decide(state: InterruptRecoveryState): InterruptRecoveryState.Outcome =
        InterruptRecoveryState.Outcome(
            clearCapturing = true,
            clearDeferredEvent = true,
            clearInspectedPage = true,
            clearPageVisit = true,
            detail = "capturing=${state.wasCapturing}, deferred=${state.hadDeferredEvent}, " +
                "inspected=${state.hadInspectedPage}",
        )
}
