package com.bookkeeping.app.billimport

import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionSource
import com.bookkeeping.app.data.local.entity.TransactionType
import java.util.Locale
import kotlin.math.abs

/**
 * The single duplicate rule for "is this bill row the same payment as that
 * ledger row". Bill import (CSV/XLSX) and full-backup (ZIP) restore both call
 * this object; keeping a second implementation is what made the same ledger row
 * look "already there" to one path and "new" to the other.
 *
 * Order ID wins. Without a usable order ID the rows must agree on amount,
 * currency (and whatever else the caller knows: source, type), fall inside a
 * tight time window and have a compatible merchant. Official exports only carry
 * second precision while a captured row keeps real milliseconds, so an exact
 * timestamp comparison can never be the rule.
 */
object LedgerRowMatcher {
    /** Same merchant (or a weak placeholder): capture time may lag the bill. */
    const val IMPORT_MATCH_WINDOW_MS = 120_000L

    /** Different merchants: only a very tight window still counts as one payment. */
    const val ORDERLESS_MATCH_WINDOW_MS = 30_000L

    /** Payment channels, not merchants. They say nothing about who was paid. */
    val GENERIC_PAYMENT_MERCHANTS = setOf("微信支付", "支付宝", "微信", "云闪付")

    /**
     * One side of a comparison. [source] and [type] are null when the caller
     * cannot tell (a bookkeeping-app export carries no ledger source; a
     * "不计收支" row carries no direction); a null field is not compared.
     */
    data class Candidate(
        val source: String?,
        val type: String?,
        val amountCents: Long,
        val currency: String,
        val timestampMs: Long,
        val merchant: String,
        val orderId: String?,
    )

    /** A parsed bill row, seen through the shared rule. */
    fun candidate(row: BillImportRow): Candidate = Candidate(
        source = when (row.source) {
            BillSource.WECHAT -> TransactionSource.WECHAT.name
            BillSource.ALIPAY -> TransactionSource.ALIPAY.name
            BillSource.QIANJI, BillSource.YIMU, BillSource.SHARK, BillSource.UNKNOWN -> null
        },
        type = when (row.direction) {
            BillDirection.EXPENSE -> TransactionType.EXPENSE.name
            BillDirection.INCOME -> TransactionType.INCOME.name
            BillDirection.NEUTRAL -> null
        },
        amountCents = row.amountCents,
        currency = row.currency,
        timestampMs = row.occurredAtMs,
        merchant = row.merchant,
        orderId = row.orderId?.trim()?.takeIf { it.isNotEmpty() },
    )

    /** A ledger row from an archive, seen through the shared rule. */
    fun candidate(transaction: TransactionEntity): Candidate = Candidate(
        source = transaction.source,
        type = transaction.type,
        amountCents = transaction.amountCents,
        currency = transaction.currency,
        timestampMs = transaction.timestamp,
        merchant = transaction.merchant,
        orderId = transaction.sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() },
    )

    /**
     * First ledger row for this candidate: an exact order-ID hit anywhere in the
     * ledger first, then the first fuzzy hit in list order.
     */
    fun findMatch(candidate: Candidate, transactions: List<TransactionEntity>): TransactionEntity? {
        transactions.firstOrNull { sameOrder(candidate, it) }?.let { return it }
        return transactions.firstOrNull { fitsWithoutOrder(candidate, it) }
    }

    fun normalizeMerchant(value: String): String =
        value
            .replace(Regex("\\s+"), "")
            .replace(Regex("[（(][^）)]*[）)]"), "")
            .lowercase(Locale.ROOT)

    fun isWeakMerchant(value: String): Boolean {
        val normalized = normalizeMerchant(value)
        return normalized.isBlank() ||
            normalized in GENERIC_PAYMENT_MERCHANTS ||
            value.contains("[扫描]") ||
            normalized == "未知商户" ||
            normalized == "其他" ||
            normalized == "账单" ||
            normalized == "页面"
    }

    /**
     * Ledger rows available for a merge-style restore, with consumption: every
     * existing row is handed out at most once, so two genuinely identical
     * payments in the archive are restored as two rows instead of being
     * collapsed into one existing row.
     */
    class Pool(transactions: List<TransactionEntity>) {
        private val rows = transactions
        private val claimed = BooleanArray(transactions.size)
        private val byOrder = HashMap<String, MutableList<Int>>()
        private val byAmount = HashMap<Long, MutableList<Int>>()

        init {
            transactions.forEachIndexed { index, transaction ->
                if (transaction.syncDeleted) return@forEachIndexed
                orderKeyOf(transaction)?.let { key -> byOrder.getOrPut(key) { mutableListOf() }.add(index) }
                byAmount.getOrPut(transaction.amountCents) { mutableListOf() }.add(index)
            }
        }

        fun take(candidate: Candidate): TransactionEntity? {
            claimByOrder(candidate)?.let { return it }
            val bucket = byAmount[candidate.amountCents] ?: return null
            var index = 0
            while (index < bucket.size) {
                val position = bucket[index]
                if (claimed[position]) {
                    bucket.removeAt(index)
                    continue
                }
                val transaction = rows[position]
                if (fitsWithoutOrder(candidate, transaction)) {
                    claimed[position] = true
                    bucket.removeAt(index)
                    return transaction
                }
                index++
            }
            return null
        }

        private fun claimByOrder(candidate: Candidate): TransactionEntity? {
            val orderId = candidate.orderId ?: return null
            val source = candidate.source ?: return null
            val bucket = byOrder[orderKey(source, orderId)] ?: return null
            while (bucket.isNotEmpty()) {
                val position = bucket.removeAt(0)
                if (!claimed[position]) {
                    claimed[position] = true
                    return rows[position]
                }
            }
            return null
        }
    }
}

/**
 * Same platform + exact order ID. Amount is deliberately not compared: the same
 * order can be re-exported with a different amount (refund, split, failed
 * retry) and must not be inserted a second time.
 */
private fun sameOrder(candidate: LedgerRowMatcher.Candidate, existing: TransactionEntity): Boolean {
    if (existing.syncDeleted) return false
    val orderId = candidate.orderId ?: return false
    val source = candidate.source ?: return false
    return existing.source == source && existing.sourceTransactionId?.trim() == orderId
}

/** The tolerance rule: everything except the order-ID shortcut. */
private fun fitsWithoutOrder(
    candidate: LedgerRowMatcher.Candidate,
    existing: TransactionEntity,
): Boolean {
    if (existing.syncDeleted) return false
    if (existing.amountCents != candidate.amountCents) return false
    if (existing.currency != candidate.currency) return false
    if (candidate.source != null && existing.source != candidate.source) return false
    if (candidate.type != null && existing.type != candidate.type) return false
    val existingOrder = existing.sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() }
    // Both sides carry an order ID: the ID alone decides, exactly as the CSV
    // import path has always done (a re-export may shift the timestamp).
    if (candidate.orderId != null && existingOrder != null) return candidate.orderId == existingOrder
    val elapsed = abs(existing.timestamp - candidate.timestampMs)
    if (elapsed > LedgerRowMatcher.IMPORT_MATCH_WINDOW_MS) return false
    if (candidate.orderId != null || existingOrder != null) {
        // One side has an order ID and the other does not: the same payment
        // captured at different moments. Use the full window when the merchant
        // agrees (or is a placeholder); a different merchant on a captured row
        // is weak evidence, so it only gets the tight window.
        val sameMerchant = LedgerRowMatcher.normalizeMerchant(candidate.merchant) ==
            LedgerRowMatcher.normalizeMerchant(existing.merchant) ||
            LedgerRowMatcher.isWeakMerchant(candidate.merchant) ||
            LedgerRowMatcher.isWeakMerchant(existing.merchant)
        val window = if (sameMerchant) {
            LedgerRowMatcher.IMPORT_MATCH_WINDOW_MS
        } else {
            LedgerRowMatcher.ORDERLESS_MATCH_WINDOW_MS
        }
        return elapsed <= window
    }
    // No order ID on either side: same amount, same platform/direction, within
    // the import window, and a normalized merchant match.
    val candidateMerchant = LedgerRowMatcher.normalizeMerchant(candidate.merchant)
    val existingMerchant = LedgerRowMatcher.normalizeMerchant(existing.merchant)
    return candidateMerchant.isBlank() || existingMerchant.isBlank() ||
        candidateMerchant == existingMerchant
}

private fun orderKeyOf(transaction: TransactionEntity): String? {
    val orderId = transaction.sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return orderKey(transaction.source, orderId)
}

private fun orderKey(source: String, orderId: String): String = "$source|$orderId"
