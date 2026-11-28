package com.bookkeeping.app.sync

import com.bookkeeping.app.data.local.entity.SubscriptionCadence
import com.bookkeeping.app.data.local.entity.SubscriptionEntity

internal object SubscriptionSyncValidation {
    private const val MIN_DATE_MS = 946_684_800_000L
    private const val MAX_DATE_MS = 4_102_444_800_000L
    private val dateRange = (MIN_DATE_MS + 1) until MAX_DATE_MS
    private val currencyCode = Regex("[A-Z]{3}")
    private val syncId = Regex("[a-zA-Z0-9_.:-]{8,128}")

    fun problem(row: SubscriptionEntity): String? = when {
        row.name.isBlank() -> "请输入订阅名称"
        row.name.codePointsLength() > 140 -> "订阅名称不能超过 140 个字符"
        row.note.codePointsLength() > 500 -> "订阅备注不能超过 500 个字符"
        row.paymentChannel.codePointsLength() > 90 -> "付款渠道不能超过 90 个字符"
        row.amountCents !in 0..100_000_000_000L -> "订阅金额超出同步范围"
        row.nextDueMs !in dateRange || (row.startMs?.let { it !in dateRange } == true) -> "订阅日期超出同步范围"
        !syncId.matches(row.syncUuid) || !currencyCode.matches(row.currency) ||
            row.cadence !in SubscriptionCadence.ALL || row.notifyDaysBefore !in 0..365 ||
            row.updatedAtMs <= 0L || (row.serverRevision ?: 0L) < 0L -> "订阅信息无法同步，请核对后重新保存"
        else -> null
    }

    /** Deletes need the identity and base revision. The server ignores the payment fields. */
    fun forUpload(row: SubscriptionEntity): SubscriptionEntity {
        if (row.deletedAtMs == null || problem(row) == null) return row
        return row.copy(
            name = "Deleted subscription", amountCents = 0L, currency = "CNY",
            cadence = SubscriptionCadence.MONTHLY, nextDueMs = MIN_DATE_MS + 1,
            startMs = null, note = "", paymentChannel = "", notifyDaysBefore = 0,
        )
    }

    private fun String.codePointsLength(): Int = codePointCount(0, length)
}
