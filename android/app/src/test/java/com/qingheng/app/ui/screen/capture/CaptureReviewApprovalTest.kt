package com.qingheng.app.ui.screen.capture

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.notification.capture.CaptureCandidate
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
}
