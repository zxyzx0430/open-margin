package com.bookkeeping.app.ui.screen.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns one export's attempts into the two blocks a developer reads first:
 * 「结论速览」 (how many captures ended where, and which problems dominate) and
 * 「事件时间线」 (the several attempts that were really one payment, merged).
 *
 * Pure computation: no Android type, no database, no clock. The export passes
 * the rows it already holds plus the set of attempts that have a screenshot, so
 * the numbers can never disagree with the body of the file.
 *
 * Counting rules — the export prints these numbers, so they are pinned here and
 * deliberately do not reuse [DiagnosticHumanizer.semanticOutcome]: that pill is a
 * presentation label driven by exact detail strings, and stage 1 began appending
 * `| reject=…` to a page-capture detail, which would silently move every
 * zero-card page into 「待确认」. They are different questions, so they are
 * different functions.
 * - one *capture* is one attempt chain (`attemptId`), never one row;
 * - 自动入账 = the chain wrote a bill (`Transaction row inserted` / a txId / 待确认 0);
 * - 待确认   = the chain kept a candidate for the user (「待确认 N 笔」 with N > 0);
 * - 失败     = the chain's last row failed, or an earlier row failed and the
 *   chain still ended (PARTIAL). A recovered parse failure stays visible;
 * - 正确跳过 = the pipeline declined on purpose: not a payment page, no completed
 *   bill, no amount, a history page, or a duplicate it already had. Both the
 *   SKIPPED and the DEDUP cases land here — doing nothing was correct;
 * - 进行中   = the last row is still `started`;
 * - 未判定   = none of the above, reported as a remainder so the buckets always
 *   add up to the capture total.
 */
internal object DiagnosticIncidentTimeline {

    /** Two attempts are the same payment only inside this window. */
    const val SAME_EVENT_WINDOW_MS: Long = 5L * 60L * 1_000L

    /** Incidents printed in the head block; the full chain still follows in [4/4]. */
    const val MAX_HEAD_INCIDENTS = 12

    private const val UNKNOWN_PLATFORM = "未知平台"
    private const val MAX_MERCHANT_CHARS = 40

    /** Placeholder names that carry no merchant identity (same list as CaptureMergePolicy). */
    private val PLACEHOLDER_MERCHANTS = setOf(
        "微信支付", "支付宝", "微信", "云闪付", "未知商户", "未知商家", "其他", "账单", "页面",
    )

    private val GEOMETRY_PACKAGE = Regex("""\((com\.[A-Za-z0-9._]+)\)""")
    private val SUMMARY_AMOUNT = Regex("""(?:¥|￥)\s*(\d+(?:\.\d{1,2})?)""")
    private val RAW_AMOUNT_LINE = Regex(
        """^\s*(?:实付|合计|支付|付款|金额|订单金额|总计|共计)?\s*[:：]?\s*[¥￥]\s*(\d+(?:\.\d{1,2})?)\s*$""",
    )
    private val MERCHANT_AFTER_AMOUNT = Regex("""[¥￥]\s*\d+(?:\.\d{1,2})?\s*·\s*(.+)$""")
    private val LINES_CARDS = Regex("""lines=(\d+),\s*cards=(\d+)""")
    private val PENDING_COUNT = Regex("""待确认\s*(\d+)\s*笔""")
    private val BOOKED_ID = Regex("""已写入\s*#(\d+)""")

    private val PAYING_MARKERS = listOf("支付中", "待支付", "确认支付", "去支付", "立即支付")
    private val PAID_MARKERS = listOf("付款成功", "支付成功", "交易成功", "已支付")

    /** Which bucket an attempt ends in; the export prints these counts. */
    enum class Verdict { AUTO_BOOKED, HELD_FOR_REVIEW, FAILED, SKIPPED, RUNNING, OTHER }

    /** Which single problem one attempt contributed, in priority order. */
    enum class Problem(val label: String) {
        /** A zero-card page where the geometry split is the suspect. */
        GEOMETRY_SPLIT("几何分组切分"),

        /** The page could not be captured / decoded / stored at all. */
        SCREENSHOT_FAILED("截图不可用"),

        /** The chain itself failed (write error, engine crash, …). */
        CHAIN_FAILED("处理失败"),

        /** A notification that is not a completed bill — usually harmless noise. */
        NOTIFICATION_UNPARSED("通知未解析"),

        /** OCR read the page but no transaction fields were found. */
        PAGE_NOT_RECOGNIZED("OCR 未识别交易字段"),

        /** Money was booked, but the merchant name is a placeholder. */
        MERCHANT_MISSING("商户未识别"),
    }

    /** One payment: every attempt inside the window, oldest first. */
    data class Incident(
        /** `E1`, `E2`, … — the handle 「重点看」 points at. */
        val index: Int,
        val platform: String,
        val amountText: String?,
        val merchant: String?,
        val merchantMissing: Boolean,
        val startMs: Long,
        val endMs: Long,
        val attempts: List<DiagnosticTimeline.Attempt>,
        val shotAttemptIds: List<String>,
        val finalLabel: String,
        val finalFlags: List<String>,
    )

    data class Report(
        val captures: Int,
        val autoBooked: Int,
        val heldForReview: Int,
        val failed: Int,
        val skipped: Int,
        val running: Int,
        val other: Int,
        /** Only real problems, most frequent first. */
        val problems: List<Pair<Problem, Int>>,
        val incidents: List<Incident>,
        /** Attempts that could not be attached to any payment without guessing. */
        val unclassified: List<DiagnosticTimeline.Attempt>,
        /** The attempts that have a stored screenshot, for 未归类事件 labels. */
        val shotAttemptIds: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean get() = captures == 0

        /** How many attempt screenshots this export will carry. */
        val shotCount: Int by lazy {
            (incidents.flatMap { it.shotAttemptIds } +
                unclassified.map { it.attemptId }.filter { it in shotAttemptIds }).size
        }
    }

    private fun shotFileNameFor(attemptId: String): String = "shot_$attemptId.jpg"

    fun build(
        attempts: List<DiagnosticTimeline.Attempt>,
        shotAttemptIds: Set<String> = emptySet(),
    ): Report {
        if (attempts.isEmpty()) {
            return Report(0, 0, 0, 0, 0, 0, 0, emptyList(), emptyList(), emptyList())
        }
        val facts = attempts.map { factsOf(it, shotAttemptIds) }
        val buckets = facts.groupingBy { it.verdict }.eachCount()
        val problems = facts.mapNotNull { it.problem }
            .groupingBy { it }
            .eachCount()
            .toList()
            .sortedWith(compareByDescending<Pair<Problem, Int>> { it.second }.thenBy { it.first.ordinal })
        val (incidents, unclassified) = groupIncidents(facts)
        return Report(
            captures = facts.size,
            autoBooked = buckets[Verdict.AUTO_BOOKED] ?: 0,
            heldForReview = buckets[Verdict.HELD_FOR_REVIEW] ?: 0,
            failed = buckets[Verdict.FAILED] ?: 0,
            skipped = buckets[Verdict.SKIPPED] ?: 0,
            running = buckets[Verdict.RUNNING] ?: 0,
            other = buckets[Verdict.OTHER] ?: 0,
            problems = problems,
            incidents = incidents,
            unclassified = unclassified.map { it.attempt },
            shotAttemptIds = shotAttemptIds,
        )
    }

    /**
     * The bucket one chain belongs to.
     *
     * Order matters: a write is the strongest evidence, then a kept candidate,
     * then a failure (so a chain that failed after writing is still a failure,
     * never a quiet success), then an intentional skip, then still-running.
     */
    internal fun verdictOf(attempt: DiagnosticTimeline.Attempt): Verdict {
        val steps = attempt.steps
        val details = steps.joinToString("\n") { it.details }
        val summaries = steps.mapNotNull { it.outputSummary }
        val pendingCount = summaries.firstNotNullOfOrNull { summary ->
            PENDING_COUNT.find(summary)?.groupValues?.get(1)?.toIntOrNull()
        } ?: 0
        val wroteBill = steps.any { it.transactionId != null } ||
            details.contains("Transaction row inserted") ||
            details.contains("Imported transaction row inserted") ||
            details.contains("Transaction row updated") ||
            details.contains("Transaction tombstone saved") ||
            steps.any { step -> BOOKED_ID.containsMatchIn(step.outputSummary.orEmpty()) }

        if (attempt.outcome == DiagnosticTimeline.Outcome.FAILURE ||
            attempt.outcome == DiagnosticTimeline.Outcome.PARTIAL
        ) {
            return Verdict.FAILED
        }
        if (attempt.outcome == DiagnosticTimeline.Outcome.RUNNING) return Verdict.RUNNING
        if (wroteBill && pendingCount == 0) return Verdict.AUTO_BOOKED
        if (pendingCount > 0) return Verdict.HELD_FOR_REVIEW
        if (wroteBill) return Verdict.AUTO_BOOKED
        if (attempt.outcome == DiagnosticTimeline.Outcome.SUCCESS) {
            // A success with no write and no candidate is a merge, a sync or an
            // intentional no-op; it is not a capture that produced a bill.
            return if (details.contains("suppressed") || details.contains("Duplicate") ||
                details.contains("Stale server change ignored") ||
                details.contains("no new bill", ignoreCase = true)
            ) {
                Verdict.SKIPPED
            } else {
                Verdict.OTHER
            }
        }
        if (attempt.outcome == DiagnosticTimeline.Outcome.WARNING) {
            // Warning = the pipeline declined on purpose. This is the 正确跳过
            // bucket: a paying page, a history list, a duplicate, an empty OCR.
            return Verdict.SKIPPED
        }
        return Verdict.OTHER
    }

    /**
     * The head block, as lines, without any trailing blank line.
     *
     * [scopeLine] is printed verbatim so the caller owns the filter wording; the
     * counts always describe the rows in this file.
     */
    fun renderHead(report: Report, scopeLine: String): List<String> {
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        val lines = mutableListOf<String>()
        lines += "---------- 结论速览 ----------"
        if (report.isEmpty) {
            lines += "捕获 0 次（当前筛选条件下没有诊断事件）"
            lines += "主要问题: 无"
            lines += "重点看: 环境快照与待确认快照"
            lines += scopeLine
            return lines
        }
        val tail = buildList {
            add("自动入账 ${report.autoBooked}")
            add("待确认 ${report.heldForReview}")
            add("失败 ${report.failed}")
            add("正确跳过 ${report.skipped}")
            if (report.running > 0) add("进行中 ${report.running}")
            if (report.other > 0) add("未判定 ${report.other}")
        }.joinToString(" / ")
        lines += "捕获 ${report.captures} 次 → $tail"
        lines += "主要问题: " + if (report.problems.isEmpty()) {
            "无"
        } else {
            report.problems.take(4).joinToString(" | ") { (problem, count) ->
                "${problem.label} ×$count"
            }
        }
        lines += focusLine(report)
        lines += scopeLine

        lines += ""
        lines += "---------- 事件时间线 ----------"
        if (report.incidents.isEmpty()) {
            lines += "(本文件中没有可聚合的支付事件)"
        } else {
            val facts = report.incidents.flatMap { it.attempts }
                .associate { it.attemptId to factsOf(it, emptySet()) }
            report.incidents.take(MAX_HEAD_INCIDENTS).forEach { incident ->
                lines += incidentHeader(incident, timeFmt)
                incident.attempts.forEach { attempt ->
                    lines += attemptLine(
                        facts = facts.getValue(attempt.attemptId),
                        shot = attempt.attemptId in incident.shotAttemptIds,
                        timeFmt = timeFmt,
                    )
                }
                lines += "   最终: " + (listOf(incident.finalLabel) + incident.finalFlags).joinToString(" | ")
            }
            if (report.incidents.size > MAX_HEAD_INCIDENTS) {
                lines += "(仅显示最近 $MAX_HEAD_INCIDENTS 个事件，其余 " +
                    "${report.incidents.size - MAX_HEAD_INCIDENTS} 个见 [4/4] 完整诊断链路)"
            }
        }
        if (report.unclassified.isNotEmpty()) {
            lines += "未归类事件 (${report.unclassified.size} 条，无法确认属于哪一笔，单独列出):"
            report.unclassified.forEach { attempt ->
                lines += attemptLine(
                    facts = factsOf(attempt, emptySet()),
                    shot = attempt.attemptId in report.shotAttemptIds,
                    timeFmt = timeFmt,
                )
            }
        }
        return lines
    }

    /**
     * 「重点看」 names the one place to open first. A zero-card page with a
     * geometry dump wins: the dump is the only artefact that explains *why* a
     * page produced nothing, and a screenshot of it is the next best thing.
     */
    private fun focusLine(report: Report): String {
        val geometry = report.incidents.firstOrNull { incident ->
            incident.attempts.any { attempt -> attempt.steps.any { !it.geometryDump.isNullOrBlank() } }
        }
        if (geometry != null) return "重点看: 事件 E${geometry.index} 的几何证据链"
        report.incidents.firstOrNull { it.finalLabel == "处理失败" }
            ?.let { return "重点看: 事件 E${it.index} 的失败链路" }
        report.incidents.firstOrNull { it.finalLabel == "待确认" }
            ?.let { return "重点看: 事件 E${it.index} 的待确认现场" }
        report.incidents.firstOrNull { it.shotAttemptIds.isNotEmpty() }
            ?.let { return "重点看: 事件 E${it.index} 的失败截图" }
        report.incidents.firstOrNull()?.let { return "重点看: 事件 E${it.index} 的完整链路" }
        return "重点看: 环境快照与待确认快照"
    }

    private fun incidentHeader(incident: Incident, fmt: SimpleDateFormat): String {
        val parts = mutableListOf(
            "E${incident.index}",
            "${fmt.format(Date(incident.startMs))}~${fmt.format(Date(incident.endMs))}",
            incident.platform,
            incident.amountText ?: "金额未知",
            incident.merchant ?: "商户未知",
        )
        return parts.joinToString(" | ")
    }

    private fun attemptLine(facts: Fact, shot: Boolean, timeFmt: SimpleDateFormat): String {
        val notes = buildList {
            add(
                when (facts.verdict) {
                    Verdict.AUTO_BOOKED -> "已自动记账"
                    Verdict.HELD_FOR_REVIEW -> "转入待确认"
                    Verdict.FAILED -> "处理失败"
                    Verdict.SKIPPED -> "已跳过"
                    Verdict.RUNNING -> "进行中"
                    Verdict.OTHER -> "未判定"
                },
            )
            if (facts.payingPage) {
                add(if (facts.verdict == Verdict.SKIPPED) "支付中页面，正确跳过" else "页面仍在支付中")
            }
            if (facts.problem == Problem.GEOMETRY_SPLIT) add("几何切分(失败) → 见几何证据链")
            if (facts.problem == Problem.SCREENSHOT_FAILED) add("截图不可用")
            if (facts.merchantMissing && facts.verdict == Verdict.AUTO_BOOKED) add("商户=未知")
            if (shot) add("截图 " + shotFileNameFor(facts.attempt.attemptId))
        }
        val time = timeFmt.format(Date(facts.attempt.startedAtMs))
        return "   $time ${facts.channel} ${headline(facts.attempt)} (" + notes.joinToString("，") + ")"
    }

    /** What the chain actually produced, read from its own summaries. */
    private fun headline(attempt: DiagnosticTimeline.Attempt): String {
        val summaries = attempt.steps.mapNotNull { it.outputSummary?.trim() }
        summaries.firstNotNullOfOrNull { summary ->
            LINES_CARDS.find(summary)?.let { "${it.groupValues[1]}行→${it.groupValues[2]}卡" }
        }?.let { return it }
        summaries.firstNotNullOfOrNull { summary ->
            PENDING_COUNT.find(summary)?.let { "→待确认 ${it.groupValues[1]} 卡" }
        }?.let { return it }
        summaries.firstNotNullOfOrNull { summary ->
            BOOKED_ID.find(summary)?.let { "→自动记账 #${it.groupValues[1]}" }
        }?.let { return it }
        attempt.transactionId?.let { return "→自动记账 #$it" }
        val last = attempt.steps.lastOrNull()?.details?.trim().orEmpty()
        if (last.isNotEmpty()) return "[" + last.take(36) + "]"
        return "(无摘要)"
    }

    // ------------------------------------------------------------------ facts

    /** Everything derived from one chain that the head block needs. */
    private data class Fact(
        val attempt: DiagnosticTimeline.Attempt,
        val channel: String,
        val platform: String?,
        val amountCents: Long?,
        val merchant: String?,
        val merchantMissing: Boolean,
        val problem: Problem?,
        val verdict: Verdict,
        val hasGeometryDump: Boolean,
        val hasScreenshot: Boolean,
        val payingPage: Boolean,
    )

    /**
     * The amount must be one the chain itself settled on. Several different
     * amounts in one chain (a multi-card page) yield null rather than a pick,
     * because a wrong amount would merge two unrelated payments.
     */
    private fun factsOf(attempt: DiagnosticTimeline.Attempt, shotAttemptIds: Set<String>): Fact {
        val summaries = attempt.steps.flatMap { step -> listOfNotNull(step.inputSummary, step.outputSummary) }
        val summaryAmounts = summaries.mapNotNull(::summaryAmountCents).distinct()
        val rawAmounts = attempt.steps.mapNotNull { it.rawText }
            .flatMap { raw -> raw.lineSequence().mapNotNull(::rawLineAmountCents).toList() }
            .distinct()
        val amount = when {
            summaryAmounts.size == 1 -> summaryAmounts.single()
            summaryAmounts.isNotEmpty() -> null
            rawAmounts.size == 1 -> rawAmounts.single()
            else -> null
        }
        val merchant = summaries.firstNotNullOfOrNull(::merchantName)
        val merchantMissing = summaries.any(::mentionsUnknownMerchant)
        val details = attempt.steps.joinToString("\n") { it.details }
        val rawText = attempt.steps.mapNotNull { it.rawText }.joinToString("\n")
        val hasGeometryDump = attempt.steps.any { !it.geometryDump.isNullOrBlank() }
        val payingPage = PAYING_MARKERS.any { rawText.contains(it) } &&
            PAID_MARKERS.none { rawText.contains(it) }
        return Fact(
            attempt = attempt,
            channel = channelLabel(attempt),
            platform = platformOf(attempt),
            amountCents = amount,
            merchant = merchant,
            merchantMissing = merchantMissing,
            problem = problemOf(attempt, details, hasGeometryDump, merchantMissing, payingPage),
            verdict = verdictOf(attempt),
            hasGeometryDump = hasGeometryDump,
            hasScreenshot = attempt.attemptId in shotAttemptIds,
            payingPage = payingPage,
        )
    }

    /**
     * Channel from the chain's own opening row. OCR and node-based page captures
     * both arrive as [DiagnosticTimeline.Entry.ACCESSIBILITY]; the opening detail
     * is the only field that tells them apart.
     */
    private fun channelLabel(attempt: DiagnosticTimeline.Attempt): String {
        val details = attempt.steps.joinToString("\n") { it.details }
        return when {
            details.contains("OCR payment-page capture started") -> "OCR"
            details.contains("Payment-page candidate capture started") -> "无障碍"
            details.contains("Payment page capture started") -> "无障碍"
            attempt.entry == DiagnosticTimeline.Entry.SCREENSHOT -> "截图导入"
            attempt.entry == DiagnosticTimeline.Entry.NOTIFICATION -> "通知"
            attempt.entry == DiagnosticTimeline.Entry.SMS -> "短信"
            attempt.entry == DiagnosticTimeline.Entry.IMPORT -> "导入"
            attempt.entry == DiagnosticTimeline.Entry.SYNC -> "同步"
            attempt.entry == DiagnosticTimeline.Entry.MANUAL -> "录入"
            attempt.entry == DiagnosticTimeline.Entry.VOICE -> "语音"
            attempt.entry == DiagnosticTimeline.Entry.EDIT -> "编辑"
            attempt.entry == DiagnosticTimeline.Entry.DELETE -> "删除"
            else -> "采集"
        }
    }

    /** Platform from the geometry dump header or the notification's app label. */
    private fun platformOf(attempt: DiagnosticTimeline.Attempt): String? {
        attempt.steps.forEach { step ->
            val pkg = step.geometryDump?.let { GEOMETRY_PACKAGE.find(it)?.groupValues?.get(1) }
            when (pkg) {
                null -> Unit
                "com.eg.android.AlipayGphone" -> return "支付宝"
                "com.tencent.mm" -> return "微信"
                else -> return pkg
            }
        }
        attempt.steps.forEach { step ->
            val summary = step.inputSummary.orEmpty()
            if (!summary.contains("通知")) return@forEach
            if (summary.startsWith("支付宝")) return "支付宝"
            if (summary.startsWith("微信")) return "微信"
        }
        return null
    }

    private fun summaryAmountCents(summary: String): Long? =
        SUMMARY_AMOUNT.find(summary)?.groupValues?.get(1)?.let(::centsOf)

    /** Only a line that is *just* an amount; a list page has many and must not guess. */
    private fun rawLineAmountCents(line: String): Long? =
        RAW_AMOUNT_LINE.find(line)?.groupValues?.get(1)?.let(::centsOf)

    private fun centsOf(text: String): Long? {
        val value = text.toDoubleOrNull() ?: return null
        val cents = Math.round(value * 100.0)
        return if (cents in 0..100_000_000_000L) cents else null
    }

    private fun merchantName(summary: String): String? {
        val name = MERCHANT_AFTER_AMOUNT.find(summary)?.groupValues?.get(1)
            ?.substringBefore(" · ")?.trim().orEmpty()
        if (name.isEmpty() || name in PLACEHOLDER_MERCHANTS) return null
        return if (name.length <= MAX_MERCHANT_CHARS) name else name.take(MAX_MERCHANT_CHARS - 1) + "…"
    }

    private fun mentionsUnknownMerchant(summary: String): Boolean =
        summary.contains("未知商户") || summary.contains("未知商家")

    /**
     * One problem per attempt, first rule wins, so 主要问题 counts add up to the
     * number of attempts that went wrong rather than to the number of bad rows.
     */
    private fun problemOf(
        attempt: DiagnosticTimeline.Attempt,
        details: String,
        hasGeometryDump: Boolean,
        merchantMissing: Boolean,
        payingPage: Boolean,
    ): Problem? {
        val verdict = verdictOf(attempt)
        // A screen that is still showing the pay button was skipped because the
        // user had not paid yet — not because the geometry split was wrong. Its
        // dump is still printed under [5], but it must not inflate 主要问题.
        if (hasGeometryDump && !payingPage) return Problem.GEOMETRY_SPLIT
        if (!hasGeometryDump && details.contains("reject=per_group") && !payingPage) {
            return Problem.GEOMETRY_SPLIT
        }
        if (details.contains("Screenshot capture failed") ||
            details.contains("Screenshot could not be decoded") ||
            details.contains("Screenshot unavailable; parsed text will be used") ||
            details.contains("screenshot evidence unavailable", ignoreCase = true)
        ) {
            return Problem.SCREENSHOT_FAILED
        }
        if (verdict == Verdict.FAILED) return Problem.CHAIN_FAILED
        if (details.contains("Notification did not parse as a completed bill")) {
            return Problem.NOTIFICATION_UNPARSED
        }
        if (listOf(
                "OCR did not identify transaction fields",
                "OCR did not identify one completed bill",
                "OCR returned no text",
                "OCR engine failed",
            ).any { details.contains(it) }
        ) {
            return Problem.PAGE_NOT_RECOGNIZED
        }
        if (merchantMissing && verdict == Verdict.AUTO_BOOKED) return Problem.MERCHANT_MISSING
        return null
    }

    // -------------------------------------------------------------- incidents

    /**
     * Same payment = same platform + same amount + inside [SAME_EVENT_WINDOW_MS].
     *
     * An attempt whose page carried no amount (a pending-card chain, say) joins a
     * window only when exactly one candidate payment is in range. With two
     * payments in flight it stays in 未归类事件 instead of being guessed into the
     * wrong one — a wrong merge would be worse than an extra line.
     */
    private fun groupIncidents(facts: List<Fact>): Pair<List<Incident>, List<Fact>> {
        val ordered = facts.sortedWith(
            compareBy<Fact> { it.attempt.startedAtMs }.thenBy { it.attempt.attemptId },
        )
        // An amount alone is enough to anchor an event: a node-based page
        // capture carries no package name at all, so requiring a platform would
        // leave most real payments unclassified.
        val anchors = ordered.filter { it.amountCents != null }
        val groups = mutableListOf<MutableList<Fact>>()
        anchors.forEach { fact ->
            // An unknown platform is a wildcard, not a different payment: the
            // accessibility path reports no package, while the OCR path on the
            // same screen names it. Requiring both to be known and equal would
            // split one payment into two incidents.
            val target = groups.lastOrNull { group ->
                val head = group.first()
                head.amountCents == fact.amountCents &&
                    platformsCompatible(head.platform, fact.platform) &&
                    fact.attempt.startedAtMs - group.maxOf { it.attempt.endedAtMs } <= SAME_EVENT_WINDOW_MS
            }
            if (target != null) target += fact else groups += mutableListOf(fact)
        }
        val unclassified = mutableListOf<Fact>()
        ordered.filterNot { anchor -> anchors.any { it.attempt.attemptId == anchor.attempt.attemptId } }
            .forEach { fact ->
                val candidates = groups.filter { group ->
                    val start = group.minOf { it.attempt.startedAtMs }
                    val end = group.maxOf { it.attempt.endedAtMs }
                    val near = fact.attempt.startedAtMs in
                        (start - SAME_EVENT_WINDOW_MS)..(end + SAME_EVENT_WINDOW_MS)
                    val platformOk = group.any { platformsCompatible(it.platform, fact.platform) }
                    near && platformOk
                }
                if (candidates.size == 1) candidates.single() += fact else unclassified += fact
            }
        val incidents = groups
            .sortedByDescending { group -> group.maxOf { it.attempt.endedAtMs } }
            .mapIndexed { index, group ->
                toIncident(index + 1, group.sortedBy { it.attempt.startedAtMs })
            }
        return incidents to unclassified.sortedByDescending { it.attempt.startedAtMs }
    }

    private fun toIncident(index: Int, group: List<Fact>): Incident {
        val first = group.first()
        val last = group.last()
        val verdicts = group.map { it.verdict }
        // The final state is the strongest outcome any attempt in the window
        // reached: money booked beats pending beats skipped, because a later
        // attempt can recover an earlier failed one.
        val finalLabel = when {
            Verdict.AUTO_BOOKED in verdicts -> "已入账"
            Verdict.HELD_FOR_REVIEW in verdicts -> "待确认"
            verdicts.all { it == Verdict.SKIPPED } -> "已跳过"
            Verdict.RUNNING in verdicts -> "进行中"
            else -> "处理失败"
        }
        val flags = buildList {
            if (group.any { it.merchantMissing }) add("商户丢失")
            else if (group.all { it.merchant == null }) add("商户未知")
            if (group.any { it.problem == Problem.GEOMETRY_SPLIT }) add("含几何切分失败页")
            if (group.any { it.hasScreenshot }) add("含失败截图")
        }
        return Incident(
            index = index,
            // The head attempt is the oldest, and it may predate the page that
            // named the app; take the first attempt in the window that did.
            platform = group.firstNotNullOfOrNull { it.platform } ?: UNKNOWN_PLATFORM,
            amountText = first.amountCents?.let(::renderCents),
            merchant = group.firstNotNullOfOrNull { it.merchant },
            merchantMissing = group.any { it.merchantMissing },
            startMs = first.attempt.startedAtMs,
            endMs = last.attempt.endedAtMs,
            attempts = group.map { it.attempt },
            shotAttemptIds = group.filter { it.hasScreenshot }.map { it.attempt.attemptId },
            finalLabel = finalLabel,
            finalFlags = flags,
        )
    }

    private fun renderCents(cents: Long): String =
        "¥${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

    /**
     * Two attempts are one payment when their platforms do not contradict each
     * other. An unknown platform is a wildcard: the accessibility capture path
     * records no package name, while the OCR path on the same screen does, and a
     * payment must not split just because one of its attempts could not name the
     * app.
     */
    private fun platformsCompatible(a: String?, b: String?): Boolean =
        a == null || b == null || a == b

    /**
     * The exported and on-disk name of one attempt's failure screenshot. Tiny and
     * public inside the module so the writer and the txt can never disagree.
     */
    fun shotFileName(attemptId: String): String = shotFileNameFor(attemptId)

    /** First non-blank geometry dump of a chain, for the [5] section and 重点看. */
    fun geometryDumpOf(attempt: DiagnosticTimeline.Attempt): String? =
        attempt.steps.firstNotNullOfOrNull { it.geometryDump?.takeIf(String::isNotBlank) }
}
