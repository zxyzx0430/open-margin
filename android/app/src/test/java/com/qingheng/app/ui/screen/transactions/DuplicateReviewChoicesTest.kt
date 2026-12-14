package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.ledger.ledgerTotals
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.data.repository.DuplicateReviewPolicy
import com.qingheng.app.i18n.EnglishUiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateReviewChoicesTest {
    private val original = TransactionEntity(
        id = 41L, amountCents = 1_800L, type = "EXPENSE", category = "FOOD",
        merchant = "街角咖啡", source = "WECHAT", timestamp = 1_796_600_280_000L,
    )
    private val incoming = original.copy(
        id = 42L, timestamp = original.timestamp + 45_000L, duplicateOfId = original.id,
        remoteReviewStatus = ReviewStatus.POSSIBLE_DUPLICATE, captureKind = "payment",
        evidenceImageName = "fixture-only.png", sourceTransactionId = "ORDER12345678",
    )

    @Test fun twoGenuinePaymentsMatchThePreviewAndDoNotLoseEvidence() {
        assertEquals(1_800L, listOf(original, incoming).ledgerTotals().expenseCents)
        assertEquals("¥36.00", keptPairAmount(original, incoming))
        assertFalse(CaptureMergePolicy.isSamePayment(original, incoming))
        val separate = DuplicateReviewPolicy.confirmedSeparate(incoming)
        assertNull(separate.duplicateOfId)
        assertEquals(ReviewStatus.CONFIRMED, separate.remoteReviewStatus)
        assertEquals(incoming.evidenceImageName, separate.evidenceImageName)
        assertEquals(3_600L, listOf(original, separate).ledgerTotals().expenseCents)
        assertFalse(DuplicateReviewPolicy.canMergeReviewedPair(original, separate))
    }

    @Test fun onePaymentKeepsTheOriginalTimeAndUsesTheIncomingReceipt() {
        val same = original.copy(sourceTransactionId = incoming.sourceTransactionId)
        assertEquals(true, DuplicateReviewPolicy.matchingOrder(same, incoming))
        assertTrue(DuplicateReviewPolicy.canMergeReviewedPair(same, incoming))
        val resolved = CaptureMergePolicy.mergePendingDuplicate(same, incoming)
        assertEquals(same.id, resolved.keep.id)
        assertEquals(same.timestamp, resolved.keep.timestamp)
        assertEquals(incoming.evidenceImageName, resolved.keep.evidenceImageName)
        assertTrue(resolved.absorbed.syncDeleted)
        assertEquals(1_800L, listOf(resolved.keep, resolved.absorbed).ledgerTotals().expenseCents)
    }

    @Test fun matchingSuffixIsNotProofAndShortIdentifiersAreNeverDisclosed() {
        val other = original.copy(sourceTransactionId = "DIFFERENT5678")
        assertEquals("5678", reviewOrderSuffix(incoming.sourceTransactionId))
        assertEquals("5678", reviewOrderSuffix(other.sourceTransactionId))
        assertNull(reviewOrderSuffix("5678"))
        assertNull(reviewOrderSuffix(null))
        assertNull(DuplicateReviewPolicy.matchingOrder(original, incoming))
        assertEquals(false, DuplicateReviewPolicy.matchingOrder(other, incoming))
        assertFalse(DuplicateReviewPolicy.canMergeReviewedPair(other, incoming))
        assertEquals("¥36.00", keptPairAmount(other, incoming))
    }

    @Test fun transferRefundMissingAnchorAndCurrencyMismatchDoNotAdvertiseFalseTotals() {
        assertNull(keptPairAmount(original.copy(category = "TRANSFER"), incoming))
        assertNull(keptPairAmount(original.copy(remoteReviewStatus = ReviewStatus.REFUND), incoming))
        listOf(
            incoming.copy(currency = "USD"),
            incoming.copy(type = "INCOME"),
            incoming.copy(syncDeleted = true),
            incoming.copy(duplicateOfId = null),
            incoming.copy(duplicateOfId = 9L),
            incoming.copy(id = original.id),
        ).forEach {
            assertNull(keptPairAmount(original, it))
            assertFalse(DuplicateReviewPolicy.canMergeReviewedPair(original, it))
        }
        assertFalse(DuplicateReviewPolicy.canMergeReviewedPair(original.copy(syncDeleted = true), incoming))
        assertFalse(DuplicateReviewPolicy.canMergeReviewedPair(original, incoming.copy(amountCents = 1_801L)))
    }

    @Test fun changedDecisionsAndDestructiveActionsAreLocalized() {
        assertEquals("Two transactions, total", EnglishUiText.translate("确实是两笔，共"))
        assertEquals("Keep just one transaction?", EnglishUiText.translate("确认只记一笔？"))
        assertEquals("Delete permanently", EnglishUiText.translate("永久删除"))
    }
}
