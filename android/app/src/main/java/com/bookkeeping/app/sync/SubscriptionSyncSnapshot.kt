package com.bookkeeping.app.sync

import com.bookkeeping.app.data.local.entity.SubscriptionEntity
import com.bookkeeping.app.data.subscription.SubscriptionFxRatesCalculator
import org.json.JSONObject

internal fun subscriptionFromServer(
    item: JSONObject,
    previous: SubscriptionEntity?,
    fxRates: Map<String, Double>,
): SubscriptionEntity? {
    val uuid = item.optString("sync_uuid")
    if (uuid.isBlank()) return null
    val wallosId = item.optLong("wallos_id").takeIf { it > 0 }
    val revision = item.optLong("revision").takeIf { it > 0 }
    val deleted = item.optLong("deleted_at_ms").takeIf { it > 0 }
    if (deleted != null) {
        return previous?.copy(
            syncUuid = uuid, wallosId = wallosId, serverRevision = revision,
            updatedAtMs = item.optLong("updated_at_ms", deleted), deletedAtMs = deleted,
            dirty = false, syncConflict = null, restoreOnSync = false,
        )
    }
    val due = item.optLong("next_due_ms")
    if (due <= 0) return null
    val amount = item.optLong("amount_cents")
    val currency = item.optString("currency", "CNY")
    return SubscriptionEntity(
        id = previous?.id ?: 0L,
        syncUuid = uuid,
        wallosId = wallosId,
        name = item.optString("name"),
        amountCents = amount,
        currency = currency,
        cnyEstimateCents = SubscriptionFxRatesCalculator.estimateCnyCents(amount, currency, fxRates),
        cadence = item.optString("cadence", "monthly"),
        nextDueMs = due,
        startMs = item.optLong("start_ms").takeIf { it > 0 },
        paymentChannel = item.optString("payment_channel"),
        autoRenew = item.optBoolean("auto_renew", true),
        pendingCancel = item.optBoolean("pending_cancel"),
        notifyEnabled = item.optBoolean("notify_enabled", true),
        notifyDaysBefore = item.optInt("notify_days_before", 3),
        active = item.optBoolean("active", true),
        note = item.optString("note"),
        updatedAtMs = item.optLong("updated_at_ms"),
        dirty = false,
        serverRevision = revision,
    )
}
