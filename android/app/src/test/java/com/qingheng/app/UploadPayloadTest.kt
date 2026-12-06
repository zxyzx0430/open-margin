package com.qingheng.app

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.sync.EventTimeConfirmationPolicy
import com.qingheng.app.sync.UploadPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Contract test for extraction -> upload. Every field the server is allowed to
// receive must survive; raw note text and bank/account hints must not be mapped.
class UploadPayloadTest {

    private fun entity(
        id: Long = 42,
        amountCents: Long = 1230,
        type: String = TransactionType.EXPENSE.name,
        category: String = TransactionCategory.FOOD.name,
        merchant: String = "麦当劳",
        source: String = TransactionSource.WECHAT.name,
        timestamp: Long = 1_700_000_000_000L,
        currency: String = "CNY",
        reviewStatus: String = "confirmed",
        eventTimeNeedsConfirmation: Boolean = false,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = type,
        category = category,
        merchant = merchant,
        note = "raw notification or SMS text must stay local",
        source = source,
        account = "bank card 1234 must stay local",
        timestamp = timestamp,
        currency = currency,
        remoteReviewStatus = reviewStatus,
        eventTimeNeedsConfirmation = eventTimeNeedsConfirmation,
    )

    @Test fun v1MapsEveryAllowedField() {
        val fields = UploadPayload.v1Event(entity(), "installation-uuid")
        assertEquals("android:installation-uuid:42", fields.eventId)
        assertEquals(1_700_000_000_000L, fields.timestampMs)
        assertEquals(1230L, fields.amountCents)
        assertEquals("CNY", fields.currency)
        assertEquals("EXPENSE", fields.direction)
        assertEquals("WECHAT", fields.source)
        assertEquals("FOOD", fields.category)
        assertEquals("麦当劳", fields.merchant)
        assertEquals(ReviewStatus.CONFIRMED, fields.reviewStatus)
    }

    @Test fun v1OmitsOnlyTheUndecidedDefaultAndPreservesEveryExplicitStatus() {
        // v1 is a new row's first upload. Omitting "unverified" keeps the
        // server's possible-duplicate detection; every actual decision — and
        // any unknown token — must reach the server unchanged.
        assertNull(
            UploadPayload.v1Event(entity(reviewStatus = ReviewStatus.UNVERIFIED), "install").reviewStatus,
        )
        for (status in ReviewStatus.ALL.filter { it != ReviewStatus.UNVERIFIED }) {
            assertEquals(
                status,
                UploadPayload.v1Event(entity(reviewStatus = status), "install").reviewStatus,
            )
        }
        assertEquals(
            "future-status",
            UploadPayload.v1Event(entity(reviewStatus = "future-status"), "install").reviewStatus,
        )
    }

    @Test fun v1PreservesForeignCurrencyAndUppercasesSource() {
        val fields = UploadPayload.v1Event(
            entity(source = "alipay", currency = "USD", category = "SHOPPING"),
            "install",
        )
        assertEquals("USD", fields.currency)
        assertEquals("ALIPAY", fields.source)
        assertEquals("SHOPPING", fields.category)
    }

    @Test fun v1TruncatesMerchantAtServerLimitAndKeepsUnicode() {
        val merchant = "店".repeat(200)
        val fields = UploadPayload.v1Event(entity(merchant = merchant), "install")
        assertEquals(140, fields.merchant.length)
        assertEquals("店".repeat(140), fields.merchant)
    }

    @Test fun v2MapsReviewStatusAndOmitsEventIdentity() {
        val fields = UploadPayload.v2Record(entity(reviewStatus = "excluded"))
        assertEquals(1230L, fields.amountCents)
        assertEquals("EXPENSE", fields.direction)
        assertEquals("WECHAT", fields.source)
        assertEquals("excluded", fields.reviewStatus)
        // event_id is supplied by the sync operation, not the record payload.
        assertFalse(fields.toString().contains("installation"))
        assertFalse(fields.toString().contains("local note"))
        assertFalse(fields.toString().contains("bank card"))
        assertFalse(fields.javaClass.declaredFields.any {
            it.name.contains("diagnostic", ignoreCase = true) ||
                it.name.contains("rawInput", ignoreCase = true) ||
                it.name.contains("transactionSnapshot", ignoreCase = true)
        })
    }

    @Test fun v2PreservesUnknownReviewStatusForTheServerToReject() {
        // The phone must not hide or rewrite a value it does not know; sending
        // it verbatim turns the problem into a visible sync error.
        assertEquals("future-status", UploadPayload.v2Record(entity(reviewStatus = "future-status")).reviewStatus)
    }

    @Test fun v2UploadsRefundAndDuplicateWithoutRewritingThem() {
        val refund = entity(reviewStatus = "refund")
        assertEquals("refund", UploadPayload.v2Record(refund).reviewStatus)
        assertEquals(
            "refund",
            UploadPayload.v2Record(refund.copy(remoteEventId = "existing-refund")).reviewStatus,
        )
        val duplicate = entity(reviewStatus = "duplicate")
        assertEquals("duplicate", UploadPayload.v2Record(duplicate).reviewStatus)
        assertEquals(
            "duplicate",
            UploadPayload.v2Record(duplicate.copy(remoteEventId = "existing-duplicate")).reviewStatus,
        )
    }

    @Test fun pendingEventTimeFlagIsExplicitlyUploadedAndCanBeCleared() {
        val provisional = entity(eventTimeNeedsConfirmation = true)
        assertTrue(UploadPayload.v1Event(provisional, "install").eventTimeNeedsConfirmation)
        assertTrue(UploadPayload.v2Record(provisional).eventTimeNeedsConfirmation)
        assertFalse(UploadPayload.v2Record(entity()).eventTimeNeedsConfirmation)
    }

    @Test fun missingRemoteFlagPreservesTrueButExplicitFalseClears() {
        assertTrue(EventTimeConfirmationPolicy.mergeRemote(incoming = null, existing = true))
        assertFalse(EventTimeConfirmationPolicy.mergeRemote(incoming = false, existing = true))
        assertTrue(EventTimeConfirmationPolicy.afterUserEdit(existing = true, timestampChanged = false))
        assertFalse(EventTimeConfirmationPolicy.afterUserEdit(existing = true, timestampChanged = true))
    }

    @Test fun uploadableRejectsInvalidMoneyDirectionAndSource() {
        assertTrue(UploadPayload.isUploadable(entity()))
        assertFalse(UploadPayload.isUploadable(entity(amountCents = 0)))
        assertFalse(UploadPayload.isUploadable(entity(amountCents = -1)))
        assertFalse(UploadPayload.isUploadable(entity(type = "TRANSFER")))
        assertFalse(UploadPayload.isUploadable(entity(source = "CASH")))
    }
}
