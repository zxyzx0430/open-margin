package com.bookkeeping.app.ui.screen.capture

import com.bookkeeping.app.data.repository.ApprovedCandidateResult
import com.bookkeeping.app.data.repository.DuplicateReason
import com.bookkeeping.app.data.repository.LedgerInsertResult
import com.bookkeeping.app.i18n.EnglishUiText
import com.bookkeeping.app.notification.capture.CaptureCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureReviewJourneyTest {
    private fun card(id: String, time: Long) = CaptureCandidate(
        packageName = CaptureCandidate.WECHAT,
        pageIdentity = "screenshot:wechat:PAYMENT:$id",
        amountCents = 3800L,
        merchantCandidates = listOf("Lunch"),
        orderId = null,
        capturedAtMs = time,
        screenshotPath = null,
        confidence = 0.8f,
        reason = "test",
        candidateId = id,
    )

    @Test fun approvalStaysAtItsKeyAndOnlyThisCardIsBusyUntilPersistence() {
        val first = card("a", 1L)
        val next = card("b", 2L)
        val queue = CaptureReviewQueue(listOf(first, next))
        assertTrue(queue.beginApproval(first))
        assertFalse(queue.beginApproval(first))
        assertEquals(listOf(first, next), queue.pending())
        assertEquals(setOf("a"), queue.approvingIds())

        // An interleaved onResume refresh can already see the new disk status.
        queue.replacePending(listOf(next))
        assertEquals(listOf(first, next), queue.pending())
        queue.rollback(first)
        assertEquals(listOf(first, next), queue.pending())
        assertTrue(queue.approvingIds().isEmpty())

        assertTrue(queue.beginApproval(first))
        queue.finishApproval(first.candidateId)
        assertEquals(listOf(next), queue.pending())
        queue.replacePending(listOf(first, next)) // Stale refresh mustn't resurrect a completed card.
        assertEquals(listOf(next), queue.pending())
        assertEquals(listOf(first, next), captureReviewRows(queue.pending(), listOf(CaptureDeparture(first, listOf("a", "b")))))
        queue.allowRestored(first.candidateId)
        queue.replacePending(listOf(first, next))
        assertEquals(listOf(first, next), captureReviewRows(queue.pending(), listOf(CaptureDeparture(first, listOf("a", "b")))))
    }

    @Test fun successiveExitsKeepSiblingOrderEvenAtTheSameCaptureTime() {
        val a = card("a", 1)
        val b = card("b", 1)
        val c = card("c", 1)
        val order = listOf("a", "b", "c")
        assertEquals(listOf(a, b, c), captureReviewRows(listOf(b, c), listOf(CaptureDeparture(a, order))))
        assertEquals(listOf(a, b, c), captureReviewRows(listOf(c), listOf(CaptureDeparture(b, order), CaptureDeparture(a, order))))
    }

    @Test fun handoffDistinguishesActualNewEntryMergeExistingRowAndFailure() {
        fun map(result: LedgerInsertResult) = captureBooking(ApprovedCandidateResult.Processed(result))
        assertEquals(CaptureBooking(CaptureBookingKind.INSERTED, 91L, CaptureCandidate.STATUS_APPROVED),
            map(LedgerInsertResult.Inserted(91L)))
        assertEquals(CaptureBooking(CaptureBookingKind.MERGED, 25L, CaptureCandidate.STATUS_APPROVED),
            map(LedgerInsertResult.Merged(25L)))
        assertEquals(CaptureBooking(CaptureBookingKind.EXISTING, 25L, CaptureCandidate.STATUS_IGNORED),
            map(LedgerInsertResult.Duplicate(25L, DuplicateReason.SOURCE_ORDER_ID)))
        assertEquals(CaptureBooking(CaptureBookingKind.EXISTING, 25L, CaptureCandidate.STATUS_APPROVED),
            captureBooking(ApprovedCandidateResult.Replayed(25L)))
        assertNull(captureBooking(ApprovedCandidateResult.Replayed(25L, canLocate = false))?.transactionId)
        assertNull(map(LedgerInsertResult.Failed(IllegalStateException("offline"))))
    }

    @Test fun mergeFeedbackDoesNotClaimAnotherEntry() {
        assertEquals("Merged into the original transaction. No new entry was added.",
            EnglishUiText.translate("已并入原账单，未增加新账单"))
    }
}
