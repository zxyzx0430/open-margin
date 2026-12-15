package com.qingheng.app.billimport

import com.qingheng.app.data.local.entity.ReviewStatus

/** Source inferred from the file name or the export headers. */
enum class BillSource { WECHAT, ALIPAY, QIANJI, YIMU, SHARK, UNKNOWN }

enum class BillFormat { CSV, TSV, TEXT, XLSX }

enum class BillDirection { EXPENSE, INCOME, NEUTRAL }

enum class BillStatus { SUCCESS, REFUND, FAILED, PENDING, UNKNOWN }

enum class BillPreviewKind { VALID, DUPLICATE, SKIPPED, ERROR }

/**
 * One parsed bill row. The preview never writes to the ledger; the caller must
 * explicitly confirm [BillImportPreview.validRows].
 */
data class BillImportRow(
    val source: BillSource,
    val rowNumber: Int,
    val occurredAtMs: Long,
    val merchant: String,
    val amountCents: Long,
    val direction: BillDirection,
    val currency: String = "CNY",
    val status: BillStatus,
    val orderId: String? = null,
    val paymentMethod: String? = null,
    /** Official source category column, e.g. Alipay "餐饮美食". */
    val sourceCategory: String? = null,
    /** Official product/description column, used only as classification context. */
    val description: String? = null,
    val rawFields: List<String> = emptyList(),
    /** True when this row came from an Open Margin (清衡) ledger CSV export. */
    val isOpenMarginExport: Boolean = false,
    /** Explicit ledger source column from an Open Margin export (e.g. "微信", "手动"). */
    val ledgerSource: String? = null,
    /** Explicit account column from an Open Margin export (e.g. "花呗", "微信"). */
    val account: String? = null,
    /** Explicit note column from an Open Margin export. */
    val note: String? = null,
    /** Tags from the optional v2 `标签` column, already normalized. */
    val tags: List<String> = emptyList(),
    /** Parent display name from the optional v2 `父分类` column. */
    val parentCategory: String? = null,
    /** Raw optional v2 `审核状态` value; null means the column was absent/empty. */
    val reviewStatusRaw: String? = null,
    /** Non-fatal parse warnings shown on the preview row. */
    val warnings: List<String> = emptyList(),
)

data class BillPreviewRow(
    val kind: BillPreviewKind,
    val rowNumber: Int,
    val rawFields: List<String>,
    val parsed: BillImportRow? = null,
    val message: String? = null,
    val duplicateOfRow: Int? = null,
    /** A duplicate that can fill missing fields on the existing ledger row. */
    val enrichable: Boolean = false,
    val matchedTransactionId: Long? = null,
    /** Resolved catalog category key for an Open Margin row; null = classifier. */
    val resolvedCategoryKey: String? = null,
    /** Non-fatal note when `父分类` / `分类` did not match exactly. */
    val categoryWarning: String? = null,
)

data class BillImportPreview(
    val source: BillSource,
    val format: BillFormat,
    val rows: List<BillPreviewRow>,
    /** Optional v2 columns actually present in this file, in contract order. */
    val optionalColumns: List<String> = emptyList(),
    /** Header cells this parser does not understand; they are ignored, not errors. */
    val ignoredColumns: List<String> = emptyList(),
    /** Spreadsheet report, not a bill source or a device backup. */
    val reportOnly: Boolean = false,
) {
    val validRows: List<BillImportRow>
        get() = rows.mapNotNull { if (it.kind == BillPreviewKind.VALID) it.parsed else null }

    val duplicateRows: List<BillPreviewRow>
        get() = rows.filter { it.kind == BillPreviewKind.DUPLICATE }

    val enrichableRows: List<BillPreviewRow>
        get() = duplicateRows.filter { it.enrichable }

    val skippedRows: List<BillPreviewRow>
        get() = rows.filter { it.kind == BillPreviewKind.SKIPPED }

    val errorRows: List<BillPreviewRow>
        get() = rows.filter { it.kind == BillPreviewKind.ERROR }

    /** Rows the confirm button will write: new inserts plus duplicate enrichment. */
    val importableRows: List<BillImportRow>
        get() = rows.mapNotNull { row ->
            when {
                row.kind == BillPreviewKind.VALID -> row.parsed
                row.kind == BillPreviewKind.DUPLICATE && row.enrichable -> row.parsed
                else -> null
            }
        }

    /** Import is always a user-confirmed action; there is no auto-write path. */
    val requiresConfirmation: Boolean get() = true
}

data class BillParserOptions(
    /**
     * Duplicate keys already present in the ledger, in the same format produced
     * by [BillImportParser.duplicateKey]. Used to flag rows that already exist
     * before import.
     */
    val existingDuplicateKeys: Set<String> = emptySet(),
    val timeZoneId: String = "Asia/Shanghai",
    val maxRows: Int = 50_000,
    val rejectHistoricalReports: Boolean = false,
)

/**
 * Optional v2 `审核状态` column mapped onto [ReviewStatus].
 * `重复` is lossy: CSV carries no `duplicateOfId`, so it imports as
 * `possible_duplicate` and the user reviews it.
 */
object CsvReviewStatus {
    fun toRemote(raw: String?): String? = when (raw?.trim()) {
        "未审核" -> ReviewStatus.UNVERIFIED
        "已确认" -> ReviewStatus.CONFIRMED
        "已排除" -> ReviewStatus.EXCLUDED
        "转账" -> ReviewStatus.TRANSFER
        "退款" -> ReviewStatus.REFUND
        "疑似重复", "重复" -> ReviewStatus.POSSIBLE_DUPLICATE
        else -> null
    }
}
