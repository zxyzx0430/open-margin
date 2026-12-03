package com.qingheng.app.notification.accessibility

/**
 * Why a page produced no payment card.
 *
 * This is a diagnostic record only: it is produced by the same code path that
 * decides the cards, so it can never disagree with the decision. Every field
 * copies a value the parser already computed; nothing here is re-derived with
 * a second copy of the rules.
 */
data class PaymentCardTrace(
    val packageSupported: Boolean,
    val visibleLines: Int,
    val billListPage: Boolean,
    val amountLines: Int,
    val usableGeometryLines: Int,
    val geometriesUsable: Boolean,
    val groupCount: Int,
    val groupOutcomes: List<GroupOutcome>,
    val cardsAfterConsolidation: Int,
    /** Screen height the grouping was given; 0 only when the caller had none. */
    val screenHeightPx: Int = 0,
    /** Package the page belonged to; shown in [geometryDump] so a dump is self-contained. */
    val packageName: String = "",
    /** The exact split threshold `groupCards` used: `(screenHeightPx / 12).coerceAtLeast(120)`. */
    val gapThresholdPx: Int = 0,
    /** Every visible line with its rectangle, in the order the caller supplied them. */
    val lineDumps: List<LineDump> = emptyList(),
    /**
     * For each group, the indexes into [lineDumps] it contains. Recorded while
     * grouping, so it can never disagree with the cards that were produced.
     */
    val groupLineIndexes: List<List<Int>> = emptyList(),
) {
    /**
     * [text] is the group's visible text (kept to 60 chars so one noisy OCR
     * block cannot dominate the log), [amounts] is the number of usable amounts
     * the group offered, and [outcome] is one of the [PaymentCardReject] codes.
     */
    data class GroupOutcome(
        val text: String,
        val amounts: Int,
        val outcome: String,
    )

    /** One OCR row and the rectangle the grouping actually saw. */
    data class LineDump(
        val text: String,
        val top: Int,
        val bottom: Int,
        val left: Int,
        val right: Int,
    )

    /** One compact line for the diagnostic log; never longer than [MAX_SUMMARY_LENGTH]. */
    fun summarize(): String {
        val head = when {
            !packageSupported -> "reject=${PaymentCardReject.UNSUPPORTED_PACKAGE}"
            visibleLines == 0 -> "reject=${PaymentCardReject.NO_VISIBLE_TEXT}"
            billListPage ->
                "reject=${PaymentCardReject.BILL_LIST_PAGE} lines=$visibleLines " +
                    "amountLines=$amountLines usableGeom=$usableGeometryLines"
            else ->
                "reject=per_group lines=$visibleLines amountLines=$amountLines usableGeom=$usableGeometryLines " +
                    "geometriesUsable=$geometriesUsable groups=$groupCount cards=$cardsAfterConsolidation"
        }
        val builder = StringBuilder(head)
        var appended = 0
        for (outcome in groupOutcomes.take(MAX_LISTED_OUTCOMES)) {
            val part = " " + render(outcome)
            // Stop before the bound rather than cutting a token in half, and keep
            // room for the "+N more" suffix; the counters still say what was omitted.
            if (builder.length + part.length + MORE_SUFFIX_RESERVE > MAX_SUMMARY_LENGTH) break
            builder.append(part)
            appended++
        }
        val omitted = groupOutcomes.size - appended
        if (omitted > 0) builder.append(" +").append(omitted).append(" more")
        val summary = builder.toString()
        return if (summary.length <= MAX_SUMMARY_LENGTH) summary else summary.take(MAX_SUMMARY_LENGTH)
    }

    private fun render(outcome: GroupOutcome): String {
        val amounts = if (outcome.amounts > 0) "(${outcome.amounts})" else ""
        val text = outcome.text.take(MAX_OUTCOME_TEXT_LENGTH)
        return "${outcome.outcome}$amounts「$text」"
    }

    /**
     * The long-form evidence chain for a page that produced no card: every OCR
     * row with the rectangle the grouping saw, which group each row landed in,
     * the vertical gaps that drove the split, and the rule each group died on.
     *
     * [summarize] stays a 500-char one-liner for the details column; this is a
     * separate, bounded payload the export prints verbatim. It only formats
     * values the decision already computed — it never re-runs a rule.
     */
    fun geometryDump(): String {
        if (lineDumps.isEmpty() && visibleLines == 0) return ""
        val out = StringBuilder()
        if (packageName.isNotBlank()) {
            val label = when (packageName) {
                WECHAT_PACKAGE -> "微信"
                ALIPAY_PACKAGE -> "支付宝"
                else -> null
            }
            if (label != null) {
                out.append(label).append('(').append(packageName).append(") | ")
            } else {
                out.append(packageName).append(" | ")
            }
        }
        out.append("屏幕高 ").append(screenHeightPx).append("px")
        if (geometriesUsable) {
            out.append(" | gapThreshold=").append(gapThresholdPx).append("px")
        } else {
            out.append(" | 几何不可用: 按文本顺序分组(未使用间距阈值)")
        }
        out.append(" | lines=").append(visibleLines)
            .append(" groups=").append(groupCount)
            .append(" cards=").append(cardsAfterConsolidation)
        out.append('\n')

        out.append("行:\n")
        if (lineDumps.isEmpty()) {
            out.append("  (未记录：该页在分组前即被拒绝)\n")
        }
        lineDumps.forEachIndexed { index, line ->
            out.append("  #").append(index).append(" \"")
                .append(dumpText(line.text)).append("\" (")
                .append(line.left).append(',').append(line.top).append(")-(")
                .append(line.right).append(',').append(line.bottom).append(")\n")
        }

        out.append("分组:\n")
        if (groupLineIndexes.isEmpty()) {
            out.append("  (无分组)\n")
        }
        groupLineIndexes.forEachIndexed { groupIndex, indexes ->
            out.append("  G").append(groupIndex).append(" = [")
                .append(indexes.joinToString(" ") { "#$it" }).append(']')
            // Gaps are only meaningful when the rows carried usable rectangles;
            // a text-order group is reported without them rather than with a
            // number derived from invalid bounds.
            if (geometriesUsable) {
                internalMaxGap(indexes)?.let { gap ->
                    out.append(" 内部最大间隔 ").append(gap).append("px")
                }
                gapToPreviousGroup(indexes, groupIndex)?.let { gap ->
                    out.append(" 与上一组间隔 ").append(gap).append("px")
                }
            }
            out.append('\n')
        }

        out.append("判定:\n")
        groupLineIndexes.indices.forEach { groupIndex ->
            val outcome = groupOutcomes.getOrNull(groupIndex)
            out.append("  G").append(groupIndex).append(": ")
            if (outcome == null) {
                out.append("未记录")
            } else {
                out.append("amounts=").append(outcome.amounts).append(" → ").append(outcome.outcome)
                if (outcome.amounts == 0) out.append(" (组内无金额)")
            }
            out.append('\n')
        }

        val dump = out.toString().trimEnd('\n')
        return if (dump.length <= MAX_GEOMETRY_DUMP_LENGTH) {
            dump
        } else {
            dump.take(MAX_GEOMETRY_DUMP_LENGTH - GEOMETRY_TRUNCATED_MARK.length) + GEOMETRY_TRUNCATED_MARK
        }
    }

    /**
     * [geometryDump] only when it can explain a zero-card page. A card that was
     * produced already tells its own story in the timeline, and storing the
     * long dump for every successful capture would bloat the 7-day log.
     */
    fun geometryDumpOrNull(): String? {
        if (cardsAfterConsolidation > 0) return null
        if (visibleLines == 0) return null
        // A bill list page is skipped by design, not a geometry failure; dumping
        // every row of a history page would only bloat the 7-day log.
        if (billListPage) return null
        if (groupLineIndexes.isEmpty() && lineDumps.isEmpty()) return null
        return geometryDump().takeIf { it.isNotEmpty() }
    }

    /** Lines of one group in the order the geometry grouping sorted them. */
    private fun orderedLines(indexes: List<Int>): List<LineDump> =
        indexes.mapNotNull { lineDumps.getOrNull(it) }
            .sortedWith(compareBy<LineDump> { it.top }.thenBy { it.left })

    /** Widest vertical gap between two rows of the same group, or null for one row. */
    private fun internalMaxGap(indexes: List<Int>): Int? {
        val ordered = orderedLines(indexes)
        if (ordered.size < 2) return null
        return ordered.zipWithNext().maxOf { (upper, lower) -> lower.top - upper.bottom }
    }

    /** Gap between this group's first row and the previous group's last row. */
    private fun gapToPreviousGroup(indexes: List<Int>, groupIndex: Int): Int? {
        if (groupIndex == 0) return null
        val first = orderedLines(indexes).firstOrNull() ?: return null
        val previousLast = orderedLines(groupLineIndexes[groupIndex - 1]).lastOrNull() ?: return null
        return first.top - previousLast.bottom
    }

    /**
     * One OCR row, flattened to a single line and clipped. Quotes become `'`
     * because the exporter walks these `"..."` markers when it strips row
     * text; a quote inside the text would otherwise break that boundary.
     */
    private fun dumpText(text: String): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ').replace('"', '\'').trim()
        return if (flat.length <= MAX_DUMP_TEXT_LENGTH) {
            flat
        } else {
            flat.take(MAX_DUMP_TEXT_LENGTH - 1) + "…"
        }
    }

    companion object {
        /** Hard bound for [summarize]; the diagnostic raw text budget is 4000 chars. */
        const val MAX_SUMMARY_LENGTH = 500
        const val MAX_LISTED_OUTCOMES = 6
        const val MAX_OUTCOME_TEXT_LENGTH = 24
        /** [GroupOutcome.text] bound, kept wider than the summary rendering. */
        const val MAX_GROUP_TEXT_LENGTH = 60
        /** Same budget as [com.qingheng.app.data.diagnostics.DiagnosticRawText]. */
        const val MAX_GEOMETRY_DUMP_LENGTH = 4_000
        const val MAX_DUMP_TEXT_LENGTH = 120
        /** Package names of the two supported sources; kept here so this file has no dependency. */
        private const val WECHAT_PACKAGE = "com.tencent.mm"
        private const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"
        private const val GEOMETRY_TRUNCATED_MARK = "…（已截断）"
        /** Room kept for " +N more" so the omission counter is never cut off. */
        private const val MORE_SUFFIX_RESERVE = 16
    }
}

/**
 * The terminal outcome of one rejection check. Each value answers "which rule
 * stopped this page" without opening the source.
 *
 * `classify_null` carries a sub-reason after ':' because [PaymentCardDetector]
 * drops a group at four different points inside classification and "classify
 * returned null" alone would not tell them apart.
 */
object PaymentCardReject {
    const val OK = "ok"
    const val UNSUPPORTED_PACKAGE = "unsupported_package"
    const val NO_VISIBLE_TEXT = "no_visible_text"
    const val BILL_LIST_PAGE = "bill_list_page"
    const val AMBIGUOUS_MULTI_AMOUNT = "ambiguous_multi_amount"
    const val SENSITIVE_MARKER = "sensitive_marker"
    const val NEGATIVE_PAYMENT = "negative_payment"
    const val GROUP_COLLECTION = "group_collection"
    const val SUMMARY_GROUP = "summary_group"
    const val CLASSIFY_NULL = "classify_null"
    const val AMOUNT_NULL = "amount_null"
    const val AMOUNT_NOT_POSITIVE = "amount_not_positive"
    const val BILL_WITHOUT_MERCHANT = "bill_without_merchant"
    const val DROPPED_BY_CONSOLIDATION = "dropped_by_consolidation"
    /** Recovered via page-level payment context after geometry split the status line away. */
    const val PAGE_CONTEXT_PAYMENT = "page_context_payment"

    /** A failed payment marker on the row; [PaymentCardDetector.classify] returns null. */
    const val CLASSIFY_NULL_FAILURE_MARKER = "$CLASSIFY_NULL:failure_marker"
    /** Weak "已支付" without a merchant/order/payment-method field. */
    const val CLASSIFY_NULL_PAYMENT_WITHOUT_CONTEXT = "$CLASSIFY_NULL:payment_without_context"
    /** No "账单/交易记录/..." marker anywhere on the page. */
    const val CLASSIFY_NULL_BILL_PAGE_MARKER_MISSING = "$CLASSIFY_NULL:bill_page_marker_missing"
    /** Bill page marker present, but no order id, merchant, payment method or time. */
    const val CLASSIFY_NULL_NO_EVIDENCE = "$CLASSIFY_NULL:no_evidence"
}
