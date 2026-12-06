package com.qingheng.app.backup

import com.qingheng.app.billimport.LedgerRowMatcher
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import org.json.JSONArray
import org.json.JSONObject

internal object BackupTransactionRecords {
    fun encode(records: List<TransactionEntity>, hasEvidence: (String) -> Boolean): ByteArray {
        val array = JSONArray()
        for (record in records) {
            val evidence = FullBackupManager.sanitizeEvidenceFileName(record.evidenceImageName)
                ?.takeIf(hasEvidence)
            array.put(JSONObject().apply {
                put("id", record.id)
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
                // Backups written before tags existed have no id; 0 means
                // "insert with a fresh id". A tag link can only reference a
                // non-zero id, so old archives keep restoring exactly as before.
                id = record.optLong("id", 0L),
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

    /**
     * Match each existing row at most once so two identical payments can both be
     * retained. Uses the same duplicate rule as bill import ([LedgerRowMatcher])
     * — a second, stricter rule here is what made a restored archive duplicate
     * rows that the CSV import path already recognised as present.
     */
    fun match(records: List<TransactionEntity>, existing: List<TransactionEntity>): List<Match> {
        val pool = LedgerRowMatcher.Pool(existing)
        return records.map { row ->
            Match(row, pool.take(LedgerRowMatcher.candidate(row)))
        }
    }

    private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)

    private val currencyCode = Regex("[A-Z]{3}")
    private val REVIEW_STATUSES = setOf("unverified", "confirmed", "excluded", "transfer", "refund", "possible_duplicate", "duplicate")
}
