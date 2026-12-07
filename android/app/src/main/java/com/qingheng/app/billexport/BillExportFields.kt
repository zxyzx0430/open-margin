package com.qingheng.app.billexport

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The twelve columns a user can include in a bill export, in the fixed
 * on-screen order. The user's choice is a set; the file order is always
 * [FIXED_ORDER], never the tap order.
 */
internal enum class BillExportField(
    val zh: String,
    val en: String,
    val locked: Boolean = false,
    val numeric: Boolean = false,
) {
    DATE("日期", "Date", locked = true),
    AMOUNT("金额", "Amount", locked = true, numeric = true),
    TYPE("收支类型", "Type"),
    CATEGORY("分类", "Category"),
    PARENT_CATEGORY("父分类", "Parent category"),
    TAGS("标签", "Tags"),
    ACCOUNT("账户", "Account"),
    MERCHANT("商户", "Merchant"),
    NOTE("备注", "Note"),
    SOURCE("来源", "Source"),
    CURRENCY("币种", "Currency"),
    BILL_ID("账单 ID", "Bill ID"),
    ;

    companion object {
        val FIXED_ORDER: List<BillExportField> = BillExportField.entries.toList()

        /** 默认组合：除「账单 ID」外的 11 个字段。 */
        val DEFAULT_SELECTION: Set<BillExportField> =
            BillExportField.entries.filter { it != BILL_ID }.toSet()

        /** 「全选」：12 个字段。 */
        val ALL_SELECTION: Set<BillExportField> = BillExportField.entries.toSet()

        /**
         * 旧版 CSV 的 8 列（时间/类型/金额/分类/商户/账户/来源/备注在 12 字段
         * 里的对应项）。只有恰好选中这 8 个字段时，CSV 才复用冻结的 v1 写入器，
         * 从而与历史文件逐字节一致；其它组合不保证。
         */
        val LEGACY_SELECTION: Set<BillExportField> = setOf(
            DATE,
            AMOUNT,
            TYPE,
            CATEGORY,
            MERCHANT,
            ACCOUNT,
            SOURCE,
            NOTE,
        )

        /** 日期与金额是账单行必需字段，任何选择都必须包含它们。 */
        fun sanitize(selection: Set<BillExportField>): Set<BillExportField> =
            selection + BillExportField.entries.filter { it.locked }

        /**
         * Restores a persisted selection. A missing value means "never
         * chosen" and returns [DEFAULT_SELECTION]; unknown enum names (for
         * example after a downgrade) are ignored, and the locked fields are
         * always added back.
         */
        fun parseStored(raw: String?): Set<BillExportField> {
            if (raw.isNullOrBlank()) return DEFAULT_SELECTION
            val parsed = raw.split(',')
                .mapNotNull { name -> BillExportField.entries.firstOrNull { it.name == name } }
                .toSet()
            return if (parsed.isEmpty()) DEFAULT_SELECTION else sanitize(parsed)
        }

        fun encodeStored(selection: Set<BillExportField>): String =
            FIXED_ORDER.filter { it in sanitize(selection) }.joinToString(",") { it.name }
    }
}

/**
 * Cell values for the new field-selected layout. The legacy CSV writer keeps
 * its own historical labels; [sourceLabel] is the product rule for the new
 * 来源 column and deliberately has no generic "自动采集" value.
 */
internal class BillExportFieldFormatter(timeZone: TimeZone) {

    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
        this.timeZone = timeZone
    }

    fun text(field: BillExportField, record: BillExport.Record): String = when (field) {
        BillExportField.DATE -> dayFormat.format(Date(record.timestampMs))
        BillExportField.AMOUNT -> BillExport.formatAmount(record.amountCents)
        BillExportField.TYPE -> BillExport.typeLabel(record.type)
        BillExportField.CATEGORY -> BillExport.categoryLabel(record.category)
        BillExportField.PARENT_CATEGORY -> record.parentCategory.orEmpty()
        BillExportField.TAGS -> BillExport.encodeTags(record.tags)
        BillExportField.ACCOUNT -> record.account.orEmpty()
        BillExportField.MERCHANT -> record.merchant
        BillExportField.NOTE -> record.note
        BillExportField.SOURCE -> sourceLabel(record.source)
        BillExportField.CURRENCY -> BillExport.normalizeCurrency(record.currency)
        BillExportField.BILL_ID -> record.id.toString()
    }

    companion object {
        private val sourceLabels = mapOf(
            "MANUAL" to "手动录入",
            "WECHAT" to "自动采集·微信",
            "ALIPAY" to "自动采集·支付宝",
            "BANK_SMS" to "自动采集·银行短信",
            "OTHER" to "其他",
        )

        /** 现有 5 个来源值；未知值按「其他」处理，不编造采集渠道。 */
        fun sourceLabel(source: String): String = sourceLabels[source] ?: "其他"
    }
}

internal object BillExportFields {

    fun ordered(selection: Set<BillExportField>): List<BillExportField> =
        BillExportField.FIXED_ORDER.filter { it in selection }

    fun headers(selection: Set<BillExportField>): List<String> =
        ordered(selection).map { it.zh }

    /**
     * The field-selected CSV. When the selection is exactly
     * [BillExportField.LEGACY_SELECTION] this delegates to the frozen v1
     * writer (`includeOptional = false`), which is the only combination
     * guaranteed byte-identical to historical files: old header names and old
     * column order. Any other selection uses [BillExportField.FIXED_ORDER]
     * and makes no byte-compatibility promise.
     */
    fun csv(
        records: Iterable<BillExport.Record>,
        selection: Set<BillExportField>,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val fields = ordered(selection)
        if (fields.toSet() == BillExportField.LEGACY_SELECTION) {
            return BillExport.csv(records, timeZone, includeOptional = false)
        }
        val formatter = BillExportFieldFormatter(timeZone)
        return buildString {
            append('﻿')
            append(fields.joinToString(",") { BillExport.escapeCsv(it.zh) })
            append("\r\n")
            records.forEach { record ->
                append(
                    fields.joinToString(",") { field ->
                        BillExport.escapeCsv(formatter.text(field, record))
                    },
                )
                append("\r\n")
            }
        }
    }

    fun csvBytes(
        records: Iterable<BillExport.Record>,
        selection: Set<BillExportField>,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): ByteArray = csv(records, selection, timeZone).toByteArray(Charsets.UTF_8)
}
