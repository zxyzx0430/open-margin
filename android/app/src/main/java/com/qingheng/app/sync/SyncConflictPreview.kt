package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import org.json.JSONObject

internal data class ConflictEntry(
    val eventId: String,
    val row: TransactionEntity?,
    val phone: SyncConflictSide?,
    val server: SyncConflictSide?,
    val serverDeleted: Boolean,
    val missingOnServer: Boolean,
    val revision: Long,
) {
    val waitingForTags: Boolean
        get() = row != null && server?.tags != null && phone?.tags == null

    val canResolve: Boolean
        get() = !row?.syncMutationId.isNullOrBlank() && revision >= 0L && !missingOnServer &&
            !waitingForTags && (serverDeleted || server?.invalid == false)
}

/** Projection only: no account, note, credentials, raw messages or evidence are read for display. */
internal fun conflictPreview(
    eventId: String,
    row: TransactionEntity?,
    preview: JSONObject?,
    missingOnServer: Boolean,
): ConflictEntry {
    val action = preview?.optString("action")
    val record = preview?.optJSONObject("record")
    val matches = preview?.optString("event_id").orEmpty().let { it.isBlank() || it == eventId }
    return ConflictEntry(
        eventId = eventId,
        row = row,
        phone = row?.let {
            SyncConflictSide(
                recordId = it.id.takeIf { id -> id > 0L }?.toString().orEmpty(),
                timestampMs = it.timestamp,
                merchant = it.merchant,
                amountCents = it.amountCents,
                currency = it.currency,
                category = it.category,
                direction = it.type,
                reviewStatus = it.remoteReviewStatus,
                source = it.source.uppercase(),
                needsTimeCheck = it.eventTimeNeedsConfirmation,
            )
        },
        server = if (matches && !missingOnServer && action == "upsert") {
            record?.toConflictSide(eventId)
        } else null,
        serverDeleted = matches && !missingOnServer && action == "delete",
        missingOnServer = missingOnServer,
        revision = preview?.optLong("revision", -1L) ?: -1L,
    )
}

/** Follow BidirectionalSyncClient.serverValue defaults and optional metadata order. */
private fun JSONObject.toConflictSide(eventId: String): SyncConflictSide {
    val direction = optString("direction").takeIf { it in UploadPayload.DIRECTIONS }
    val source = optString("source").takeIf { it in UploadPayload.SOURCES }
    val review = optString("review_status", ReviewStatus.UNVERIFIED)
    val amount = opt("amount_cents")?.toString()?.toLongOrNull()
    val time = opt("timestamp_ms")?.toString()?.toLongOrNull()
    val refs = SyncPayloadPolicy.parseTagRefs(this)
    val tags = refs?.map { it.name } ?: SyncPayloadPolicy.parseTags(this)
    val tagField = if (refs != null) "tag_refs" else "tags"
    val array = optJSONArray(tagField)
    val badTags = tags != null && (array == null || (0 until array.length()).any { i ->
        val name = if (refs != null) array.optJSONObject(i)?.opt("name") else array.opt(i)
        name !is String || name.isBlank()
    })
    return SyncConflictSide(
        recordId = optString("id").ifBlank { eventId },
        timestampMs = time,
        merchant = optString("merchant", ""),
        amountCents = amount,
        currency = optString("currency", "CNY"),
        category = optString("category", "OTHER"),
        direction = direction ?: "EXPENSE",
        source = source ?: "OTHER",
        reviewStatus = review,
        // Absence preserves the local flag; it must not look like a change to false.
        needsTimeCheck = if (isNull("event_time_needs_confirmation")) null
            else optBoolean("event_time_needs_confirmation"),
        tags = tags.takeUnless { badTags },
        usesDefaults = direction == null || source == null ||
            listOf("review_status", "currency", "category", "merchant").any { isNull(it) },
        partialCatalog = has("category_parent_id") || has("category_name") ||
            refs?.any { it.icon.isNotEmpty() } == true,
        invalid = amount == null || time == null || !ReviewStatus.isKnown(review) || badTags ||
            listOf("merchant", "currency", "category").any { has(it) && opt(it) !is String },
    )
}
