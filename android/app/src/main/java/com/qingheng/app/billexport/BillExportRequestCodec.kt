package com.qingheng.app.billexport

/**
 * Stable string form of an in-flight [BillExportRequest], used by
 * `rememberSaveable` so the request survives activity recreation while the
 * system document picker is in front.
 *
 * Only the scope is stored, never the rows: `SettingsViewModel.exportBills`
 * re-reads the ledger when the picker returns, so the saved state stays small
 * no matter how many bills are exported.
 *
 * Layout (all strings are length-prefixed, so values may contain `;` or `:`):
 * `v2;FORMAT;start;end;min;max;` followed by six sets (the five filter sets
 * and the selected export fields), each written as `count;` plus `count`
 * items of `length:value`. Absent bounds use [NO_VALUE]; decoding anything
 * malformed returns null instead of throwing. v1 (the optional-columns flag)
 * is intentionally rejected so a pending export from an older build cannot
 * silently drop the field selection.
 */
internal object BillExportRequestCodec {

    private const val VERSION = "v2"
    private const val NO_VALUE = Long.MIN_VALUE
    private const val MAX_ITEMS = 10_000

    fun encode(request: BillExportRequest): String = buildString {
        append(VERSION).append(';')
        append(request.format.name).append(';')
        append(request.filter.startMs ?: NO_VALUE).append(';')
        append(request.filter.endMs ?: NO_VALUE).append(';')
        append(request.filter.minAmountCents ?: NO_VALUE).append(';')
        append(request.filter.maxAmountCents ?: NO_VALUE).append(';')
        appendSet(request.filter.merchants)
        appendSet(request.filter.categoryKeys)
        appendSet(request.filter.tagNames)
        appendSet(request.filter.accounts)
        appendSet(request.filter.reviewStatuses)
        appendSet(request.fields.map { it.name }.toSet())
    }

    fun decode(encoded: String): BillExportRequest? {
        val reader = Reader(encoded)
        if (reader.readUntil(';') != VERSION) return null
        val formatName = reader.readUntil(';') ?: return null
        val format = BillExportFormat.entries
            .firstOrNull { it.name == formatName } ?: return null
        val startMs = reader.readLong() ?: return null
        val endMs = reader.readLong() ?: return null
        val minAmountCents = reader.readLong() ?: return null
        val maxAmountCents = reader.readLong() ?: return null
        val merchants = reader.readSet() ?: return null
        val categoryKeys = reader.readSet() ?: return null
        val tagNames = reader.readSet() ?: return null
        val accounts = reader.readSet() ?: return null
        val reviewStatuses = reader.readSet() ?: return null
        val fieldNames = reader.readSet() ?: return null
        if (!reader.atEnd()) return null
        val fields = fieldNames.mapNotNullTo(mutableSetOf<BillExportField>()) { name ->
            BillExportField.entries.firstOrNull { it.name == name }
        }
        return BillExportRequest(
            filter = BillExportFilter(
                startMs = startMs.takeUnless { it == NO_VALUE },
                endMs = endMs.takeUnless { it == NO_VALUE },
                merchants = merchants,
                categoryKeys = categoryKeys,
                tagNames = tagNames,
                accounts = accounts,
                reviewStatuses = reviewStatuses,
                minAmountCents = minAmountCents.takeUnless { it == NO_VALUE },
                maxAmountCents = maxAmountCents.takeUnless { it == NO_VALUE },
            ),
            format = format,
            fields = BillExportField.sanitize(fields),
        )
    }

    private fun StringBuilder.appendSet(values: Set<String>) {
        append(values.size).append(';')
        for (value in values) {
            append(value.length).append(':').append(value)
        }
    }

    private class Reader(private val text: String) {
        private var index = 0

        fun readUntil(delimiter: Char): String? {
            val end = text.indexOf(delimiter, index)
            if (end < 0) return null
            return text.substring(index, end).also { index = end + 1 }
        }

        fun readLong(): Long? = readUntil(';')?.toLongOrNull()

        fun readSet(): Set<String>? {
            val count = readUntil(';')?.toIntOrNull() ?: return null
            if (count !in 0..MAX_ITEMS) return null
            val values = LinkedHashSet<String>(count)
            repeat(count) { values += readString() ?: return null }
            return values
        }

        private fun readString(): String? {
            val colon = text.indexOf(':', index)
            if (colon < 0) return null
            val length = text.substring(index, colon).toIntOrNull() ?: return null
            if (length < 0 || colon + 1 + length > text.length) return null
            val value = text.substring(colon + 1, colon + 1 + length)
            index = colon + 1 + length
            return value
        }

        fun atEnd(): Boolean = index == text.length
    }
}
