package com.qingheng.app.billexport

import com.qingheng.app.data.tag.TagNames
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Pure Kotlin CSV formatting for exporting the local ledger. */
internal object BillExport {
    /** Frozen v1 contract: never add, remove or reorder these eight columns. */
    val headers = listOf("时间", "类型", "金额（元）", "分类", "商户", "账户", "来源", "备注")

    /**
     * Appended as columns 9-12 by the legacy v2 writer. The export sheet now
     * builds its columns from [BillExportField]; this path is kept for the
     * frozen v1/v2 contracts and their tests.
     */
    val optionalHeaders = listOf("标签", "父分类", "审核状态", "币种")

    val headersV2: List<String> = headers + optionalHeaders

    data class Record(
        val timestampMs: Long,
        val type: String,
        val amountCents: Long,
        val category: String,
        val merchant: String,
        val account: String?,
        val source: String,
        val note: String,
        val tags: List<String> = emptyList(),
        val parentCategory: String? = null,
        val reviewStatus: String? = null,
        val currency: String = "CNY",
        /** Local ledger row id; exported only when the 账单 ID field is selected. */
        val id: Long = 0,
    )

    private val typeLabels = mapOf("EXPENSE" to "支出", "INCOME" to "收入")
    private val categoryLabels = mapOf(
        "FOOD" to "餐饮",
        "TRANSPORT" to "交通",
        "SHOPPING" to "购物",
        "ENTERTAINMENT" to "娱乐",
        "HOUSING" to "住房",
        "UTILITIES" to "水电",
        "HEALTH" to "医疗",
        "EDUCATION" to "教育",
        "SALARY" to "工资",
        "BONUS" to "奖金",
        "INVESTMENT" to "理财",
        "INSURANCE" to "保险",
        "GIFT" to "红包",
        "TRANSFER" to "转账",
        "OTHER" to "其他",
    )
    private val sourceLabels = mapOf(
        "MANUAL" to "手动",
        "ALIPAY" to "支付宝",
        "WECHAT" to "微信",
        "BANK_SMS" to "银行短信",
        "OTHER" to "其他来源",
    )
    private val reviewStatusLabels = mapOf(
        "unverified" to "未审核",
        "confirmed" to "已确认",
        "excluded" to "已排除",
        "transfer" to "转账",
        "refund" to "退款",
        "possible_duplicate" to "疑似重复",
        "duplicate" to "重复",
    )

    fun rows(
        records: Iterable<Record>,
        timeZone: TimeZone = TimeZone.getDefault(),
        includeOptional: Boolean = true,
    ): List<List<String>> {
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply {
            this.timeZone = timeZone
        }
        return records.map { record ->
            val base = listOf(
                timeFormat.format(Date(record.timestampMs)),
                typeLabels[record.type] ?: record.type,
                formatAmount(record.amountCents),
                categoryLabels[record.category] ?: record.category,
                record.merchant,
                record.account.orEmpty(),
                sourceLabels[record.source] ?: record.source,
                record.note,
            )
            if (!includeOptional) {
                base
            } else {
                base + listOf(
                    encodeTags(record.tags),
                    record.parentCategory.orEmpty(),
                    reviewStatusLabels[record.reviewStatus] ?: record.reviewStatus.orEmpty(),
                    normalizeCurrency(record.currency),
                )
            }
        }
    }

    /** Returns a UTF-8 CSV string with BOM, Chinese headers, and RFC 4180 row endings. */
    fun csv(
        records: Iterable<Record>,
        timeZone: TimeZone = TimeZone.getDefault(),
        includeOptional: Boolean = true,
    ): String = buildString {
        append('\uFEFF')
        val activeHeaders = if (includeOptional) headersV2 else headers
        append(activeHeaders.joinToString(",", transform = ::escapeCsv))
        append("\r\n")
        rows(records, timeZone, includeOptional).forEach { row ->
            append(row.joinToString(",", transform = ::escapeCsv))
            append("\r\n")
        }
    }

    fun csvBytes(
        records: Iterable<Record>,
        timeZone: TimeZone = TimeZone.getDefault(),
        includeOptional: Boolean = true,
    ): ByteArray = csv(records, timeZone, includeOptional).toByteArray(Charsets.UTF_8)

    /**
     * `|`-joined tags with backslash escaping. Normalization mirrors
     * [TagNames.normalize] so an exported cell can always be imported back.
     */
    internal fun encodeTags(rawTags: List<String>): String =
        TagNames.normalize(rawTags, strict = false)
            .sortedWith(compareBy<String> { it.lowercase(Locale.ROOT) }.thenBy { it })
            .joinToString("|") { tag ->
                tag.replace("\\", "\\\\").replace("|", "\\|")
            }

    /** Blank currencies export as CNY; valid codes are upper-cased. */
    internal fun normalizeCurrency(raw: String): String {
        val code = raw.trim().uppercase(Locale.ROOT)
        return code.ifEmpty { "CNY" }
    }

    fun escapeCsv(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    /** Integer cents converted without floating point and without locale-specific grouping. */
    fun formatAmount(amountCents: Long): String = BigDecimal.valueOf(amountCents, 2).toPlainString()

    internal fun typeLabel(value: String): String = typeLabels[value] ?: value

    internal fun categoryLabel(value: String): String = categoryLabels[value] ?: value

    fun defaultFileName(date: Date = Date(), timeZone: TimeZone = TimeZone.getDefault()): String {
        val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply {
            this.timeZone = timeZone
        }
        return "清衡账单-${dateFormat.format(date)}.csv"
    }
}
