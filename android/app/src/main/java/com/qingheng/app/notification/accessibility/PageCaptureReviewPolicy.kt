package com.qingheng.app.notification.accessibility

import com.qingheng.app.data.repository.DuplicateReason
import com.qingheng.app.data.repository.LedgerInsertResult
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.CaptureCandidateStore

/** Persists the recoverable page candidate for a weak cross-channel resemblance. */
object PageCaptureReviewPolicy {
    fun holdPossibleDuplicate(
        result: LedgerInsertResult,
        candidate: CaptureCandidate,
        store: CaptureCandidateStore,
    ): CaptureCandidate? {
        val duplicate = result as? LedgerInsertResult.Duplicate ?: return null
        if (duplicate.reason != DuplicateReason.CROSS_SOURCE_WEAK) return null
        val reviewCandidate = candidate.copy(
            reason = CaptureCandidate.REASON_LIKELY_DUPLICATE,
            matchedTransactionId = duplicate.existingTransactionId,
        )
        return reviewCandidate.takeIf {
            store.mark(it, CaptureCandidate.STATUS_PENDING)
        }
    }
}
