package com.qingheng.app.ui.screen.capture

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.data.repository.ApprovedCandidateResult
import com.qingheng.app.data.repository.LedgerInsertResult
import org.junit.Assert.*
import org.junit.Test

class CaptureReviewApprovalTest {
    private fun missing() = CaptureCandidate(
        packageName = CaptureCandidate.WECHAT,
        pageIdentity = "review",
        amountCents = null,
        merchantCandidates = listOf("Test"),
        orderId = null,
        capturedAtMs = 1795064400000L,
        screenshotPath = null,
        confidence = 0.6f,
        reason = "manual review",
        direction = CaptureCandidate.DIRECTION_UNKNOWN,
    )

    @Test fun amountValidationUsesExactPositiveCents() {
        assertEquals(1234L, CaptureReviewMapping.parseManualAmount("12.34"))
        assertEquals(50L, CaptureReviewMapping.parseManualAmount(".5"))
        assertEquals(100L, CaptureReviewMapping.parseManualAmount("1"))
        for (invalid in listOf("", "0", "0.00", "-1", "+1", "1.001", "NaN", "1e3", "1,000", "1000000000.01", "999999999999999999999999")) {
            assertNull(invalid, CaptureReviewMapping.parseManualAmount(invalid))
        }
    }

    @Test fun bothInputsAreRequiredAndManualAmountReachesLedgerEntity() {
        val raw = missing()
        val expense = CaptureCandidate.DIRECTION_EXPENSE
        val income = CaptureCandidate.DIRECTION_INCOME
        assertEquals(CaptureReviewMapping.CHOOSE_DIRECTION,
            CaptureReviewMapping.approvalBlockReason(CaptureReviewMapping.resolveApproval(raw, null, "9.25")))
        assertEquals(CaptureReviewMapping.ENTER_AMOUNT,
            CaptureReviewMapping.approvalBlockReason(CaptureReviewMapping.resolveApproval(raw, expense, "0")))
        for (direction in listOf(expense, income)) {
            val resolved = CaptureReviewMapping.resolveApproval(raw, direction, "9.25")
            assertNull(CaptureReviewMapping.approvalBlockReason(resolved))
            assertTrue(resolved.directionExplicit)
            assertEquals(raw.candidateId, resolved.candidateId)
            val entity = CaptureReviewMapping.toTransactionEntity(
                resolved,
                "Test",
                TransactionCategory.OTHER.name,
            )
            assertEquals(925L, entity.amountCents)
            assertEquals(direction, entity.type)
        }
    }

    @Test fun validInputCannotOverridePreviewOrNonFinalState() {
        val raw = missing()
        val direction = CaptureCandidate.DIRECTION_EXPENSE
        val preview = CaptureReviewMapping.resolveApproval(raw.copy(ledgerWriteAllowed = false), direction, "2")
        assertEquals(CaptureReviewMapping.PREVIEW_ONLY, CaptureReviewMapping.approvalBlockReason(preview))
        for (state in listOf(CaptureCandidate.COMPLETION_PENDING, CaptureCandidate.COMPLETION_CREATED,
            CaptureCandidate.COMPLETION_CANCELLED, CaptureCandidate.COMPLETION_FAILED)) {
            val resolved = CaptureReviewMapping.resolveApproval(raw.copy(completionStatus = state), direction, "2")
            assertEquals(CaptureReviewMapping.NOT_SETTLED, CaptureReviewMapping.approvalBlockReason(resolved))
        }
    }

    @Test fun recognizedAmountAndDirectionAreNotOverwritten() {
        val known = missing().copy(amountCents = 150L, direction = CaptureCandidate.DIRECTION_INCOME)
        val result = CaptureReviewMapping.resolveApproval(known, CaptureCandidate.DIRECTION_EXPENSE, "999")
        assertEquals(known, result)
        assertNull(CaptureReviewMapping.approvalBlockReason(result))
    }

    @Test fun midnightUsesActualTimeForAutomaticAndReviewedRowsAndPreservesEvidenceTime() {
        val paid = 1796054280000L // 2026-11-30 23:58 +08:00
        val captured = paid + 300_000L // 2026-12-01 00:03
        val raw = missing().copy(
            amountCents = 1800L, direction = CaptureCandidate.DIRECTION_EXPENSE,
            capturedAtMs = captured, eventTimeMs = paid,
        )
        for (reviewed in listOf(false, true)) {
            val row = CaptureReviewMapping.toTransactionEntity(raw, "Test", "FOOD", reviewed = reviewed)
            assertEquals(paid, row.timestamp)
            assertEquals(captured, row.captureObservedAtMs)
        }
        for (missingTime in listOf(null, 0L, -1L)) {
            assertEquals(captured, CaptureReviewMapping.transactionTime(raw.copy(eventTimeMs = missingTime)))
        }
    }

    @Test fun correctionsApplyToLedgerCopyNotOriginalAndDoNotChangeAutomaticCategory() {
        val raw = missing().copy(
            amountCents = 1800L, direction = CaptureCandidate.DIRECTION_EXPENSE,
            transactionCategory = TransactionCategory.OTHER.name,
            eventTimeSource = CaptureCandidate.TIME_SOURCE_CAPTURE, eventTimeNeedsConfirmation = true,
        )
        val time = raw.capturedAtMs - 300_000L
        val edited = CaptureReviewMapping.resolveApproval(raw, null, "21.53", editingAmount = true, correctedTimeMs = time)
        assertNull(CaptureReviewMapping.approvalBlockReason(edited))
        val row = CaptureReviewMapping.toTransactionEntity(edited, "Test", "FOOD", reviewed = true)
        assertEquals(2153L, row.amountCents)
        assertEquals(time, row.timestamp)
        assertEquals("FOOD", row.category)
        assertFalse(row.eventTimeNeedsConfirmation)
        assertEquals(CaptureCandidate.TIME_SOURCE_USER_CORRECTED, edited.eventTimeSource)
        assertEquals(raw.candidateId, edited.candidateId)
        assertEquals(1800L, raw.amountCents)
        assertTrue(raw.eventTimeNeedsConfirmation)
        assertEquals("OTHER", CaptureReviewMapping.toTransactionEntity(raw, "Test", "FOOD").category)
    }

    @Test fun correctionsCannotUnlockUnfinishedOrPreviewAndInvalidEditsDoNotFallBack() {
        val raw = missing().copy(amountCents = 1800L, direction = CaptureCandidate.DIRECTION_EXPENSE)
        fun edit(c: CaptureCandidate, text: String = "2.55") =
            CaptureReviewMapping.resolveApproval(c, null, text, true, raw.capturedAtMs - 60_000L)
        assertEquals(CaptureReviewMapping.ENTER_AMOUNT, CaptureReviewMapping.approvalBlockReason(edit(raw, "")))
        assertEquals(CaptureReviewMapping.PREVIEW_ONLY,
            CaptureReviewMapping.approvalBlockReason(edit(raw.copy(ledgerWriteAllowed = false))))
        for (state in com.qingheng.app.notification.capture.ScreenshotCapturePolicy.NON_FINAL_STATUSES) {
            assertEquals(CaptureReviewMapping.NOT_SETTLED,
                CaptureReviewMapping.approvalBlockReason(edit(raw.copy(completionStatus = state))))
        }
        for ((kind, category) in listOf(CaptureCandidate.KIND_TRANSFER to "TRANSFER", CaptureCandidate.KIND_REFUND to "OTHER")) {
            val row = CaptureReviewMapping.toTransactionEntity(edit(raw.copy(kind = kind)), "Test", "FOOD", reviewed = true)
            assertEquals(category, row.category)
        }
    }

    @Test fun weakDuplicateHasDistinctReceiptAndCanStillBeLocated() {
        val result = ApprovedCandidateResult.Processed(LedgerInsertResult.Inserted(123L, heldForDuplicateReview = true))
        val booking = requireNotNull(captureBooking(result))
        assertEquals(CaptureBookingKind.HELD, booking.kind)
        assertEquals(123L, booking.transactionId)
        assertEquals(CaptureCandidate.STATUS_APPROVED, booking.candidateStatus)
    }
}
