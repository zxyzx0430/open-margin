package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity

/** The exact fields the server accepts for a legacy v1 upload. */
data class UploadEventFields(
    val eventId: String,
    val timestampMs: Long,
    val amountCents: Long,
    val currency: String,
    val direction: String,
    val source: String,
    val category: String,
    val merchant: String,
    /**
     * Omitted for the default value so an old server keeps its own
     * possible-duplicate detection; every explicit decision is sent verbatim.
     */
    val reviewStatus: String?,
    val eventTimeNeedsConfirmation: Boolean,
)

/**
 * The exact fields the server accepts for a v2 record.
 * `note` and `account` are intentionally absent: raw notification/SMS text
 * and bank/card hints must never leave the phone.
 */
data class SyncRecordFields(
    val timestampMs: Long,
    val amountCents: Long,
    val currency: String,
    val direction: String,
    val source: String,
    val category: String,
    val merchant: String,
    val reviewStatus: String,
    val eventTimeNeedsConfirmation: Boolean,
)

object UploadPayload {
    val SOURCES = setOf("WECHAT", "ALIPAY", "BANK_SMS", "MANUAL", "OTHER")
    val DIRECTIONS = setOf("EXPENSE", "INCOME")

    fun isUploadable(entity: TransactionEntity): Boolean =
        entity.amountCents > 0L &&
            entity.type in DIRECTIONS &&
            entity.source.uppercase() in SOURCES

    fun v1Event(entity: TransactionEntity, installationId: String): UploadEventFields =
        UploadEventFields(
            eventId = "android:$installationId:${entity.id}",
            timestampMs = entity.timestamp,
            amountCents = entity.amountCents,
            currency = entity.currency,
            direction = entity.type,
            source = entity.source.uppercase(),
            category = entity.category,
            merchant = entity.merchant.take(140),
            // Keep the server-side possible-duplicate detection for the default
            // value, but never drop an explicit refund/transfer/duplicate or an
            // unknown token on the floor.
            reviewStatus = entity.remoteReviewStatus
                .takeIf { it != ReviewStatus.UNVERIFIED },
            eventTimeNeedsConfirmation = entity.eventTimeNeedsConfirmation,
        )

    fun v2Record(entity: TransactionEntity): SyncRecordFields =
        SyncRecordFields(
            timestampMs = entity.timestamp,
            amountCents = entity.amountCents,
            currency = entity.currency,
            direction = entity.type,
            source = entity.source.uppercase(),
            category = entity.category,
            merchant = entity.merchant.take(140),
            // Never rewrite or drop the review decision here. Unknown values
            // are sent verbatim so the server rejects them with a visible sync
            // error instead of the phone silently turning them into another
            // state. ReviewStatus is the single vocabulary both sides share.
            reviewStatus = entity.remoteReviewStatus,
            eventTimeNeedsConfirmation = entity.eventTimeNeedsConfirmation,
        )
}

/** Missing fields from an older client preserve an existing true marker. */
object EventTimeConfirmationPolicy {
    fun mergeRemote(incoming: Boolean?, existing: Boolean): Boolean = incoming ?: existing

    fun afterUserEdit(existing: Boolean, timestampChanged: Boolean): Boolean =
        if (timestampChanged) false else existing
}
