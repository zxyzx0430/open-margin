package com.bookkeeping.app.backup

import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionSource
import com.bookkeeping.app.data.local.entity.TransactionType
import org.json.JSONArray
import org.json.JSONObject

internal object BackupTransactionRecords {
    fun encode(records: List<TransactionEntity>, hasEvidence: (String) -> Boolean): ByteArray {
        val array = JSONArray()
        for (record in records) {
            val evidence = FullBackupManager.sanitizeEvidenceFileName(record.evidenceImageName)
                ?.takeIf(hasEvidence)
            array.put(JSONObject().apply {
                put("timestampMs", record.timestamp)
                put("amountCents", record.amountCents)
                put("currency", record.currency)
                put("type", record.type)
                put("category", record.category)
                put("merchant", record.merchant)
                put("note", record.note)
                put("source", record.source)
                put("account", record.account)
                put("reviewStatus", record.remoteReviewStatus)
                put("sourceTransactionId", record.sourceTransactionId)
                put("merchantIconKey", record.merchantIconKey)
                put("eventTimeNeedsConfirmation", record.eventTimeNeedsConfirmation)
                put("evidenceImageName", evidence)
            })
        }
        return array.toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray, count: Int): List<TransactionEntity> {
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        require(array.length() == count) { "备份交易数量不匹配" }
        return List(array.length()) { index ->
            val record = array.getJSONObject(index)
            val type = TransactionType.valueOf(record.getString("type"))
            val source = TransactionSource.valueOf(record.getString("source"))
            val currency = record.getString("currency")
            require(currency.matches(currencyCode)) { "备份交易的币种无效" }
            val reviewStatus = record.getString("reviewStatus")
            require(reviewStatus in REVIEW_STATUSES) { "备份交易的核对状态无效" }
            TransactionEntity(
                timestamp = record.getLong("timestampMs"),
                amountCents = record.getLong("amountCents"),
                currency = currency,
                type = type.name,
                category = record.getString("category"),
                merchant = record.getString("merchant"),
                note = record.getString("note"),
                source = source.name,
                account = record.optionalString("account"),
                remoteReviewStatus = reviewStatus,
                syncDirty = reviewStatus != "unverified",
                sourceTransactionId = record.optionalString("sourceTransactionId"),
                merchantIconKey = record.optionalString("merchantIconKey"),
                eventTimeNeedsConfirmation = record.getBoolean("eventTimeNeedsConfirmation"),
                evidenceImageName = FullBackupManager.sanitizeEvidenceFileName(record.optionalString("evidenceImageName")),
            )
        }
    }

    data class Match(val restored: TransactionEntity, val existing: TransactionEntity?)

    /** Match each existing row at most once so two identical payments can both be retained. */
    fun match(records: List<TransactionEntity>, existing: List<TransactionEntity>): List<Match> {
        val indexed = existing.filterNot { it.syncDeleted }.groupBy(::identity)
            .mapValues { (_, rows) -> ArrayDeque(rows) }
        return records.map { row -> Match(row, indexed[identity(row)]?.removeFirstOrNull()) }
    }

    private data class Payment(val timestamp: Long, val amount: Long, val currency: String, val type: String, val merchant: String)
    private data class Identity(val source: String, val orderId: String?, val payment: Payment?)

    private fun identity(row: TransactionEntity): Identity {
        val orderId = row.sourceTransactionId?.takeIf(String::isNotBlank)
        val payment = if (orderId == null) Payment(row.timestamp, row.amountCents, row.currency, row.type, row.merchant) else null
        return Identity(row.source, orderId, payment)
    }

    private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)

    private val currencyCode = Regex("[A-Z]{3}")
    private val REVIEW_STATUSES = setOf("unverified", "confirmed", "excluded", "transfer", "refund", "possible_duplicate", "duplicate")
}
