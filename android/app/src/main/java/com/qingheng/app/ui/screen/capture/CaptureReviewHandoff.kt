package com.qingheng.app.ui.screen.capture

import com.qingheng.app.data.repository.ApprovedCandidateResult
import com.qingheng.app.data.repository.LedgerInsertResult
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.ui.theme.QingMotionTokens

internal const val CAPTURE_EXIT_MILLIS = QingMotionTokens.durationStandard

enum class CaptureBookingKind { INSERTED, HELD, MERGED, EXISTING }

data class CaptureBooking(val kind: CaptureBookingKind, val transactionId: Long?, val candidateStatus: String)

data class CaptureLedgerFeedback(val sequence: Long, val booking: CaptureBooking)

data class CaptureDeparture(val candidate: CaptureCandidate, val orderBefore: List<String>)

internal fun captureBooking(result: ApprovedCandidateResult?): CaptureBooking? = when (result) {
    null -> null
    is ApprovedCandidateResult.Replayed -> CaptureBooking(
        CaptureBookingKind.EXISTING,
        result.transactionId.takeIf { it > 0L && result.canLocate },
        CaptureCandidate.STATUS_APPROVED,
    )
    is ApprovedCandidateResult.Processed -> when (val write = result.ledgerResult) {
        is LedgerInsertResult.Inserted -> write.transactionId.takeIf { it > 0L }?.let {
            CaptureBooking(
                if (write.heldForDuplicateReview) CaptureBookingKind.HELD else CaptureBookingKind.INSERTED,
                it, CaptureCandidate.STATUS_APPROVED,
            )
        }
        is LedgerInsertResult.Merged -> write.transactionId.takeIf { it > 0L }?.let {
            CaptureBooking(CaptureBookingKind.MERGED, it, CaptureCandidate.STATUS_APPROVED)
        }
        is LedgerInsertResult.Duplicate -> CaptureBooking(
            CaptureBookingKind.EXISTING,
            write.existingTransactionId.takeIf { it > 0L },
            CaptureCandidate.STATUS_IGNORED,
        )
        is LedgerInsertResult.Failed -> null
    }
}

/** Exiting cards keep their position, including candidates from one screenshot with identical timestamps. */
internal fun captureReviewRows(
    live: List<CaptureCandidate>,
    departures: List<CaptureDeparture>,
): List<CaptureCandidate> {
    if (departures.isEmpty()) return live
    val visible = live.toMutableList()
    for ((card, orderBefore) in departures.asReversed()) {
        if (visible.any { it.candidateId == card.candidateId }) continue
        val oldIndex = orderBefore.indexOf(card.candidateId).coerceAtLeast(0)
        val nextIndex = orderBefore.drop(oldIndex + 1).firstNotNullOfOrNull { key ->
            visible.indexOfFirst { it.candidateId == key }.takeIf { it >= 0 }
        }
        val previousIndex = if (nextIndex == null) orderBefore.take(oldIndex).asReversed().firstNotNullOfOrNull { key ->
            visible.indexOfFirst { it.candidateId == key }.takeIf { it >= 0 }
        } else null
        visible.add(nextIndex ?: previousIndex?.plus(1) ?: oldIndex.coerceAtMost(visible.size), card)
    }
    return visible
}
