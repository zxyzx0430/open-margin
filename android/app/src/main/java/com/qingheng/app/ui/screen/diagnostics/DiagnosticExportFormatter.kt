package com.qingheng.app.ui.screen.diagnostics

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.PowerManager
import com.qingheng.app.BuildConfig
import com.qingheng.app.capture.screenshot.ScreenshotWatchController
import com.qingheng.app.capture.screenshot.ScreenshotWatchSettings
import com.qingheng.app.data.diagnostics.DiagnosticSummary
import com.qingheng.app.data.diagnostics.ServiceHealthEntry
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import com.qingheng.app.data.local.entity.TransactionDiagnosticEventEntity
import com.qingheng.app.notification.CaptureHealth
import com.qingheng.app.notification.NotificationListenerHelper
import com.qingheng.app.notification.SmsPermissionHelper
import com.qingheng.app.notification.accessibility.AccessibilityCaptureHealth
import com.qingheng.app.rom.DeviceRomDetector
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.CaptureCandidateStore
import com.qingheng.app.sync.SyncCredentialState
import com.qingheng.app.sync.SyncCredentialStore
import com.qingheng.app.sync.TransactionSyncWorker
import com.qingheng.app.ui.components.AutomationStatus
import com.qingheng.app.ui.screen.settings.RawTextPolicy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class DiagnosticExportContext(
    val appVersion: String,
    val packageName: String,
    val deviceInfo: String,
    val healthItems: List<Pair<String, String>>,
    val crashReport: String? = null,
    val selectedTransactionId: Long? = null,
    val query: String = "",
    val romDisplay: String = "",
    val batteryOptimizationStatus: String = "未知",
    val albumWatcherSummary: String = "未采集",
    val syncSummary: String = "未开启",
    val channelFilter: DiagnosticChannelFilter = DiagnosticChannelFilter.ALL,
    val outcomeFilter: DiagnosticOutcomeFilter = DiagnosticOutcomeFilter.ALL,
    val exportAll: Boolean = false,
    val serviceHealthEntries: List<ServiceHealthEntry> = emptyList(),
    val pendingCandidates: List<CaptureCandidate> = emptyList(),
    val ledgerPossibleDuplicateCount: Int = 0,
    val romManufacturer: String = "",
    val romBrand: String = "",
    val romFamily: String = "",
    val romVersion: String = "",
    val captureStrategy: String = "",
    val notificationReconnect24h: Int = 0,
    val screenshotThrottled24h: Boolean = false,
    /** "1080x2400 px" from the context's display metrics; blank when unavailable. */
    val screenResolution: String = "",
    /** "440 dpi (density=2.75)"; blank when unavailable. */
    val screenDensity: String = "",
    /** Configured OCR engine plus the backend of the most recent page. */
    val ocrEngineSummary: String = "",
)

internal object DiagnosticExportFormatter {
    const val RAW_TEXT_EXPORT_LIMIT = 2_000
    private const val MAX_PENDING_SNAPSHOT_ROWS = 30
    /** Longest history of failed-geometry dumps one export prints. */
    private const val MAX_GEOMETRY_EVENTS = 20

    fun defaultFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMs))
        return "清衡诊断日志-$stamp.txt"
    }

    fun format(
        meta: DiagnosticExportContext,
        eventsNewestFirst: List<TransactionDiagnosticEventEntity>,
        includeRawText: Boolean,
        exportedAtMs: Long = System.currentTimeMillis(),
        /** Attempt ids whose failure screenshot is included in this export. */
        shotAttemptIds: Set<String> = emptySet(),
    ): String = formatWithReport(
        meta = meta,
        eventsNewestFirst = eventsNewestFirst,
        includeRawText = includeRawText,
        exportedAtMs = exportedAtMs,
        shotAttemptIds = shotAttemptIds,
    ).text

    /**
     * The same text plus the head-block report, so a caller that needs the counts
     * (the export dialog's summary line) never parses them back out of the text.
     */
    fun formatWithReport(
        meta: DiagnosticExportContext,
        eventsNewestFirst: List<TransactionDiagnosticEventEntity>,
        includeRawText: Boolean,
        exportedAtMs: Long = System.currentTimeMillis(),
        shotAttemptIds: Set<String> = emptySet(),
    ): DiagnosticExportResult {
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val stepFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val attempts = DiagnosticTimeline.build(eventsNewestFirst.asReversed())
        val incidentReport = DiagnosticIncidentTimeline.build(
            attempts = attempts,
            shotAttemptIds = shotAttemptIds,
        )
        val text = buildString {
            appendLine("========== 清衡诊断排障包 ==========")
            appendLine("导出时间: ${timeFmt.format(Date(exportedAtMs))}")
            // Head block: readers decide from these lines whether the file
            // holds page text at all. The off state must say "not written",
            // never "redacted" — redaction implies the text is still there.
            appendLine(
                if (includeRawText) {
                    "原始文本（未脱敏）: 包含（单条上限 $RAW_TEXT_EXPORT_LIMIT 字）"
                } else {
                    "原始文本: 未包含（不写入文件）"
                },
            )
            appendLine(
                if (includeRawText) {
                    "包含内容: ${RawTextPolicy.SWITCH_SUBTITLE}；完整内容见本文件各节。"
                } else {
                    "包含内容: 处理步骤与结论摘要（不含原始文本；金额与商户仍保留）；完整内容见本文件各节。"
                },
            )
            appendLine(formatFilterLine(meta))
            appendLine()

            // 一页结论 + 事件时间线: appended above the pinned four sections so a
            // developer reads the answer before the evidence. Both numbers come
            // from the attempts this same call just built.
            val scopeLine = "统计口径: 按采集链路(attempt)计，时间窗 " +
                "${DiagnosticIncidentTimeline.SAME_EVENT_WINDOW_MS / 60_000} 分钟聚合同一笔支付"
            DiagnosticIncidentTimeline.renderHead(incidentReport, scopeLine).forEach { line ->
                appendLine(line)
            }
            appendLine()

            // Section 1: 环境与配置快照
            appendLine("---------- [1/4] 环境与配置快照 ----------")
            appendLine("应用版本: ${meta.appVersion} (${meta.packageName})")
            appendLine("设备系统: ${meta.deviceInfo}")
            if (meta.screenResolution.isNotBlank()) {
                appendLine("屏幕分辨率: ${meta.screenResolution}")
            }
            if (meta.screenDensity.isNotBlank()) {
                appendLine("显示密度: ${meta.screenDensity}")
            }
            if (meta.ocrEngineSummary.isNotBlank()) {
                appendLine("OCR 引擎: ${meta.ocrEngineSummary}")
            }
            if (meta.romDisplay.isNotBlank()) {
                appendLine("ROM 构建标识 (Build.DISPLAY): ${meta.romDisplay}")
            }
            if (meta.romFamily.isNotBlank()) {
                appendLine("Build.MANUFACTURER: " + meta.romManufacturer)
                appendLine("Build.BRAND: " + meta.romBrand)
                appendLine("ROM 家族: " + meta.romFamily)
                appendLine("ROM 版本: " + meta.romVersion)
                appendLine("当前采集策略: " + meta.captureStrategy)
                appendLine("通知监听最近24h重连请求次数: " + meta.notificationReconnect24h)
                appendLine("最近24h是否触发过限频: " + if (meta.screenshotThrottled24h) "是" else "否")
            }
            appendLine("电池优化白名单: ${meta.batteryOptimizationStatus}")
            appendLine("相册截图监听: ${meta.albumWatcherSummary}")
            appendLine("双向同步状态: ${meta.syncSummary}")
            meta.healthItems.forEach { (key, value) ->
                appendLine("$key: $value")
            }
            appendLine()

            // Section 2: 服务运行轨迹（折叠连续空扫）
            val healthEntries = meta.serviceHealthEntries.take(ServiceHealthLog.MAX_ENTRIES)
            appendLine("---------- [2/4] 服务运行轨迹 (${healthEntries.size} 条) ----------")
            if (healthEntries.isEmpty()) {
                appendLine("(暂无服务运行轨迹)")
            } else {
                var idx = 0
                while (idx < healthEntries.size) {
                    val entry = healthEntries[idx]
                    val isIdleAlbumScan = entry.channel == ServiceHealthLog.CHANNEL_SCREENSHOT &&
                        entry.detail.isNullOrBlank() &&
                        entry.summary.contains("scanned=0, skipped=0, retry=0")
                    if (isIdleAlbumScan) {
                        var end = idx + 1
                        while (end < healthEntries.size &&
                            healthEntries[end].channel == ServiceHealthLog.CHANNEL_SCREENSHOT &&
                            healthEntries[end].detail.isNullOrBlank() &&
                            healthEntries[end].summary.contains("scanned=0, skipped=0, retry=0")
                        ) {
                            end++
                        }
                        val count = end - idx
                        if (count >= 2) {
                            val newest = timeFmt.format(Date(entry.occurredAtMs))
                            val oldest = timeFmt.format(Date(healthEntries[end - 1].occurredAtMs))
                            appendLine("$oldest ~ $newest [screenshot/scan_missed] 相册空扫折叠 ×$count (${entry.summary})")
                            idx = end
                            continue
                        }
                    }
                    append("${timeFmt.format(Date(entry.occurredAtMs))} [${entry.channel}/${entry.event}] ${entry.summary}")
                    if (!entry.detail.isNullOrBlank()) {
                        append(" | detail=${entry.detail}")
                    }
                    appendLine()
                    idx++
                }
            }
            appendLine()

            // Section 3: 待确认与重复现场快照
            appendLine("---------- [3/4] 待确认与重复现场快照 ----------")
            val pending = meta.pendingCandidates
            appendLine("待确认队列总数: ${pending.size}")
            appendLine("账本疑似重复 (possible_duplicate) 笔数: ${meta.ledgerPossibleDuplicateCount}")
            val duplicateGroups = groupDuplicatePending(pending)
            if (duplicateGroups.isNotEmpty()) {
                appendLine("重复分组统计 (count >= 2):")
                duplicateGroups.forEach { group ->
                    appendLine("  [疑似重复堆积 ×${group.count}] ${group.label}")
                }
            } else {
                appendLine("重复分组统计 (count >= 2): 无")
            }
            val latestPending = pending
                .sortedByDescending { it.capturedAtMs }
                .take(MAX_PENDING_SNAPSHOT_ROWS)
            if (latestPending.isEmpty()) {
                appendLine("待确认明细: (空)")
            } else {
                appendLine("最近待确认明细 (最多 $MAX_PENDING_SNAPSHOT_ROWS 条):")
                // Which candidates sit in a group of two or more identical
                // (package|kind|amount) rows; the developer needs to know which
                // line is part of a pile-up, not just that a group exists.
                val duplicateMembers = duplicateGroups
                    .flatMap { group ->
                        pending.filter {
                            "${it.packageName ?: "unknown"}|${it.kind}|" +
                                "${it.amountCents?.toString() ?: "null"}" == group.key
                        }
                    }
                    .mapTo(HashSet()) { it.candidateId }
                latestPending.forEach { candidate ->
                    val amountText = candidate.amountCents?.let { cents ->
                        DiagnosticSummary.amount(candidate.direction, cents, candidate.transactionCurrency)
                    } ?: "未知金额"
                    val sourceLabel = "${candidate.intakeMethod}/${candidate.packageName ?: candidate.paymentPlatform}"
                    // Appended only: merchant and the duplicate flag are the two
                    // facts the old line was missing. A candidate without a real
                    // merchant prints 商户未知 rather than an empty field.
                    val merchantText = pendingMerchantOf(candidate) ?: "未知"
                    val duplicateFlag = if (candidate.candidateId in duplicateMembers) {
                        "是（同组重复堆积）"
                    } else {
                        "否"
                    }
                    appendLine(
                        "  ${timeFmt.format(Date(candidate.capturedAtMs))} | $sourceLabel | " +
                            "${candidate.kind} | ${candidate.direction} | $amountText | " +
                            "${candidate.reason} | ${candidate.pageIdentity} | " +
                            "商户=$merchantText | 疑似重复组=$duplicateFlag",
                    )
                }
            }
            if (!meta.crashReport.isNullOrBlank()) {
                appendLine()
                appendLine("---------- 最近崩溃堆栈 ----------")
                appendLine(meta.crashReport.trimEnd())
            }
            appendLine()

            // 异常与待排查速览（置顶，方便开发者前 30 行直接定位问题）
            val highlights = attempts.filter { attempt ->
                val hasFailure = attempt.outcome == DiagnosticTimeline.Outcome.FAILURE
                val hasConflict = attempt.steps.any { it.details.contains("conflict", ignoreCase = true) }
                val hasFingerprintWarn = attempt.steps.any { it.details.contains("fingerprint", ignoreCase = true) }
                val skippedWithDigit = attempt.outcome == DiagnosticTimeline.Outcome.WARNING &&
                    attempt.steps.any { s -> s.rawText?.any { it.isDigit() } == true }
                hasFailure || hasConflict || hasFingerprintWarn || skippedWithDigit
            }.take(25)
            if (highlights.isNotEmpty()) {
                appendLine("---------- 异常与待排查速览 (${highlights.size} 条) ----------")
                highlights.forEach { a ->
                    val lastStep = a.steps.lastOrNull()
                    val detail = listOfNotNull(
                        lastStep?.details?.takeIf { it.isNotBlank() }
                            ?.let { renderDetailsForExport(it, includeRawText) },
                        lastStep?.outputSummary?.takeIf { it.isNotBlank() },
                    ).joinToString(" | ")
                    appendLine(
                        "  [${timeFmt.format(Date(a.startedAtMs))}] ${a.entry.name}/${a.outcome.name} txId=${a.transactionId ?: "-"} | $detail",
                    )
                }
                appendLine()
            }

            // Section 4: 完整诊断链路（折叠连续 Stale 同步并去重同 attempt 重复原始文本）
            appendLine("---------- [4/4] 完整诊断链路 (${attempts.size} 条 / ${eventsNewestFirst.size} 步) ----------")
            if (attempts.isEmpty()) {
                appendLine("(当前筛选条件下暂无诊断事件)")
            } else {
                var idx = 0
                while (idx < attempts.size) {
                    val attempt = attempts[idx]
                    val isPureStaleSync = attempt.steps.size == 1 &&
                        attempt.steps.first().details == "Stale server change ignored"
                    if (isPureStaleSync) {
                        var end = idx + 1
                        while (end < attempts.size &&
                            attempts[end].steps.size == 1 &&
                            attempts[end].steps.first().details == "Stale server change ignored"
                        ) {
                            end++
                        }
                        val count = end - idx
                        if (count >= 2) {
                            val txIds = attempts.subList(idx, end).mapNotNull { it.transactionId }
                            val rangeText = if (txIds.isNotEmpty()) "txId=${txIds.min()}..${txIds.max()}" else "txId=-"
                            appendLine(
                                "[${timeFmt.format(Date(attempt.startedAtMs))}] [同步历史折叠] 跳过 $count 条本地已是最新版本的服务端变更 ($rangeText)",
                            )
                            idx = end
                            continue
                        }
                    }
                    val semantic = DiagnosticHumanizer.semanticOutcome(attempt)
                    val explanation = DiagnosticHumanizer.explainAttemptKey(attempt)
                    appendLine(
                        "[${timeFmt.format(Date(attempt.startedAtMs))}] attempt=${attempt.attemptId} " +
                            "entry=${attempt.entry.name} outcome=${attempt.outcome.name} " +
                            "semantic=${if (attempt.outcome == DiagnosticTimeline.Outcome.SUCCESS && attempt.entry.name in setOf("SYNC", "DELETE", "EDIT")) {
                                when (attempt.entry.name) {
                                    "SYNC" -> "同步成功"
                                    "DELETE" -> "删除成功"
                                    else -> "编辑成功"
                                }
                            } else DiagnosticHumanizer.outcomePillKey(semantic)} " +
                            "duration=${DiagnosticTimeline.formatDuration(attempt.durationMs)} " +
                            "txId=${attempt.transactionId ?: "-"}",
                    )
                    appendLine("  摘要说明: $explanation")
                    var lastPrintedRaw: String? = null
                    attempt.steps.forEach { step ->
                        append("  - ${stepFmt.format(Date(step.occurredAtMs))} [${step.stage}/${step.result}]")
                        if (!step.callSite.isNullOrBlank()) append(" (${step.callSite})")
                        if (step.details.isNotBlank()) {
                            append(" " + renderDetailsForExport(step.details, includeRawText))
                        }
                        appendLine()
                        if (!step.inputSummary.isNullOrBlank()) {
                            appendLine("    输入: ${step.inputSummary}")
                        }
                        if (!step.outputSummary.isNullOrBlank()) {
                            appendLine("    结果: ${step.outputSummary}")
                        }
                        val raw = step.rawText?.takeIf { it.isNotBlank() }
                        if (raw != null && raw != lastPrintedRaw) {
                            lastPrintedRaw = raw
                            if (includeRawText) {
                                appendLine("    原始文本（未脱敏）: ${truncateRawTextForExport(raw)}")
                            } else {
                                // Keep the length: it proves the row exists
                                // and was dropped, rather than never recorded.
                                appendLine("    原始文本: 已移除（原文共 ${raw.length} 字）")
                            }
                        }
                    }
                    idx++
                }
            }

            // Section 5: 失败几何证据链（仅失败事件带 dump 时出现）
            // The four headers above are pinned by existing exports/tests, so this
            // appended section carries its own ordinal instead of renumbering them.
            val geometryEvents = eventsNewestFirst.filter { !it.geometryDump.isNullOrBlank() }
            if (geometryEvents.isNotEmpty()) {
                appendLine()
                appendLine("---------- [5] 失败几何证据链 (${geometryEvents.size} 条) ----------")
                if (!includeRawText) {
                    appendLine("(原始文本已移除：行文本不进文件，坐标/分组/判定保留)")
                }
                geometryEvents.take(MAX_GEOMETRY_EVENTS).forEach { event ->
                    appendLine(
                        "[${timeFmt.format(Date(event.occurredAtMs))}] attempt=${event.attemptId} " +
                            "stage=${event.stage}/${event.result}",
                    )
                    val dump = event.geometryDump.orEmpty()
                    val rendered = if (includeRawText) dump else stripGeometryDump(dump)
                    rendered.lineSequence().forEach { line ->
                        appendLine(if (line.isBlank()) "" else "  $line")
                    }
                }
                if (geometryEvents.size > MAX_GEOMETRY_EVENTS) {
                    appendLine(
                        "(仅显示最近 $MAX_GEOMETRY_EVENTS 条，其余 " +
                            "${geometryEvents.size - MAX_GEOMETRY_EVENTS} 条省略)",
                    )
                }
            }

            // Screenshot manifest: one line per attempt that actually shipped a
            // picture, so a developer can open the same-named file in the zip.
            // Nothing is printed when no screenshot was included.
            if (shotAttemptIds.isNotEmpty()) {
                appendLine()
                appendLine("---------- [6] 失败页面截图 (${shotAttemptIds.size} 张) ----------")
                appendLine("截图目录: screenshots/（文件名 = shot_<attemptId>.jpg，与上面每条 attempt 对应）")
                shotAttemptIds.sorted().forEach { attemptId ->
                    appendLine("  ${DiagnosticIncidentTimeline.shotFileName(attemptId)}")
                }
            }
        }
        return DiagnosticExportResult(text = text, report = incidentReport)
    }

    /** The finished text plus the head-block numbers it was built from. */
    internal data class DiagnosticExportResult(
        val text: String,
        val report: DiagnosticIncidentTimeline.Report,
    )

    internal data class DuplicateGroupSummary(
        val key: String,
        val label: String,
        val count: Int,
    )

    internal fun groupDuplicatePending(candidates: List<CaptureCandidate>): List<DuplicateGroupSummary> {
        if (candidates.isEmpty()) return emptyList()
        return candidates
            .groupBy { "${it.packageName ?: "unknown"}|${it.kind}|${it.amountCents?.toString() ?: "null"}" }
            .mapNotNull { (key, group) ->
                if (group.size < 2) return@mapNotNull null
                val sample = group.first()
                val pkg = sample.packageName ?: sample.paymentPlatform
                val amountText = sample.amountCents?.let { DiagnosticSummary.amount(sample.direction, it) } ?: "未知金额"
                DuplicateGroupSummary(
                    key = key,
                    label = "$pkg / ${sample.kind} / $amountText",
                    count = group.size,
                )
            }
            .sortedByDescending { it.count }
    }

    internal fun truncateRawTextForExport(raw: String, maxChars: Int = RAW_TEXT_EXPORT_LIMIT): String {
        if (raw.length <= maxChars) return raw
        val suffix = "…（已截断，原文共 ${raw.length} 字）"
        val headLength = (maxChars - suffix.length).coerceAtLeast(0)
        return raw.take(headLength) + suffix
    }

    /**
     * The first merchant name a pending candidate actually carries.
     *
     * `merchantCandidates` is an OCR-derived list; a placeholder (`微信支付`,
     * `未知商户`, …) means the page had no name, so it is dropped instead of
     * being reported as a merchant. Mirrors CaptureMergePolicy's list.
     */
    internal fun pendingMerchantOf(candidate: CaptureCandidate): String? =
        candidate.merchantCandidates
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it !in PLACEHOLDER_PENDING_MERCHANTS }
            ?.let { if (it.length <= 40) it else it.take(39) + "…" }

    private val PLACEHOLDER_PENDING_MERCHANTS = setOf(
        "微信支付", "支付宝", "微信", "云闪付", "未知商户", "未知商家", "其他", "账单", "页面",
    )

    /**
     * Strip OCR row text while keeping rectangles, groups and verdicts.
     *
     * The dump's row shape is `#0 "text" (l,t)-(r,b)`, and PaymentCardTrace
     * replaces a quote inside the text with `'`, so each quoted span is exactly
     * one OCR row. The structure is what a geometry diagnosis needs; the text
     * obeys the same raw-text switch as rawText.
     *
     * The placeholder says 已移除, not 已脱敏: the characters never reach the
     * file, so a reader must not expect a masked copy to exist somewhere.
     */
    internal fun stripGeometryDump(dump: String): String =
        Regex("\"([^\"]*)\"").replace(dump) { match ->
            "\"[已移除 ${match.groupValues[1].length} 字]\""
        }

    /**
     * The single place a step's `details` becomes export text.
     *
     * `details` reaches the file with the switch either way, and there are two
     * print points (the head 「异常与待排查速览」 and section [4]); routing both
     * through here keeps a future edit from fixing one and missing the other.
     */
    internal fun renderDetailsForExport(details: String, includeRawText: Boolean): String =
        if (includeRawText) details else stripDetailsText(details)

    /**
     * Strip OCR group text from a step's `details` while keeping the reject
     * codes and counts a diagnosis reads.
     *
     * `PaymentCardTrace.summarize()` used to render each group as
     * `bill_without_merchant(1)「页面文字」`, and that string was stored in
     * `details`. Rows written before the writer stopped including it still hold
     * the text, so the export must strip them too — fixing only the writer would
     * leave the last seven days of stored events leaking.
     *
     * Brackets are matched by depth, not by a regex. A lazy `「[^」]*」` stops at
     * the first inner `」`, so `「请「张三」转账」` would leave `转账」` in the
     * file; a greedy `「.*」` would swallow every verdict between the first and
     * last bracket. Neither failure shows up in the output.
     *
     * Text is what sits inside a bracket pair; verdicts and counters sit outside
     * one and are kept.
     */
    internal fun stripDetailsText(details: String): String {
        val out = StringBuilder(details.length)
        var index = 0
        while (index < details.length) {
            if (details[index] != '「') {
                out.append(details[index])
                index++
                continue
            }
            var depth = 0
            var end = index
            while (end < details.length) {
                when (details[end]) {
                    '「' -> depth++
                    '」' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                end++
            }
            if (end >= details.length) {
                // Unbalanced: the rest of the line is text; drop all of it.
                out.append("「[已移除 ").append(details.length - index - 1).append(" 字]」")
                return out.toString()
            }
            out.append("「[已移除 ").append(end - index - 1).append(" 字]」")
            index = end + 1
        }
        return out.toString()
    }

    private fun formatFilterLine(meta: DiagnosticExportContext): String {
        if (meta.exportAll) {
            return "导出范围: 全部 7 天"
        }
        return "导出范围: 当前筛选范围 (channel=${meta.channelFilter.name}, " +
            "outcome=${meta.outcomeFilter.name}, " +
            "transactionId=${meta.selectedTransactionId ?: "全部"}, " +
            "query=${meta.query.ifBlank { "无" }})"
    }

    fun collectMeta(
        context: Context,
        selectedTransactionId: Long? = null,
        query: String = "",
        channelFilter: DiagnosticChannelFilter = DiagnosticChannelFilter.ALL,
        outcomeFilter: DiagnosticOutcomeFilter = DiagnosticOutcomeFilter.ALL,
        exportAll: Boolean = false,
        ledgerPossibleDuplicateCount: Int = 0,
    ): DiagnosticExportContext {
        val appContext = context.applicationContext
        val captureHealth = CaptureHealth.snapshot(appContext, serviceStartedAtMs = 0L)
        val accHealth = AccessibilityCaptureHealth.snapshot(appContext)
        val serviceHealthEntries = ServiceHealthLog.entries(appContext)
        val nowMs = System.currentTimeMillis()
        val recent = serviceHealthEntries.filter {
            it.occurredAtMs in (nowMs - ServiceHealthLog.DAY_MS)..nowMs
        }
        val disconnectSummary = ServiceHealthLog.disconnectSummaryLast24h(appContext, nowMs)
        // Derived from the same records, never stored separately: only a read
        // that proved the component was gone explains the disconnect. "still
        // listed" and "could not be read" both leave the cause unexplained.
        val unexplainedDisconnects = ServiceSettingLabel.unexplainedCount(
            recent.filter { it.event == ServiceHealthLog.EVENT_DISCONNECTED }
                .map { it.detail.orEmpty() },
        )
        val disconnectText = if (disconnectSummary.windowComplete) {
            "${disconnectSummary.count}次（通知 ${disconnectSummary.notificationCount} · " +
                "页面识别 ${disconnectSummary.accessibilityCount}；原因不明 $unexplainedDisconnects）"
        } else {
            // The retained log cannot prove the window is intact; say what is
            // unknown instead of presenting the guess as a fact.
            "24 小时窗口可能不完整（可能原因：缓冲区可能已淘汰过更早记录，或记录曾被清空）"
        }
        val healthItems = listOf(
            "系统通知权限" to if (AutomationStatus.areNotificationsGranted(appContext)) "已允许" else "未允许",
            "通知使用权" to if (NotificationListenerHelper.isEnabled(appContext)) "已授权" else "未授权",
            "页面识别服务" to AutomationStatus.pageRecognitionStatusText(
                AutomationStatus.pageRecognitionState(appContext),
            ) { it },
            "无障碍兜底(可选)" to accHealth.state.name,
            "短信权限(可选)" to if (SmsPermissionHelper.isGranted(appContext)) "已授权" else "未开启",
            "通知采集状态" to "${captureHealth.state.name} (reason=${captureHealth.disconnectedReason.ifBlank { "none" }}, 近24h断开=$disconnectText)",
        )
        val batteryStatus = runCatching {
            val pm = appContext.getSystemService(PowerManager::class.java)
            if (pm != null) {
                if (pm.isIgnoringBatteryOptimizations(appContext.packageName)) {
                    "已加入白名单（忽略电池优化）"
                } else {
                    "未加入白名单（系统后台策略可能限制运行）"
                }
            } else {
                "未知"
            }
        }.getOrDefault("未知")

        val albumState = ScreenshotWatchController.state(appContext)
        val albumEnabled = ScreenshotWatchSettings.isEnabled(appContext)
        val lastScannedId = ScreenshotWatchSettings.lastScannedId(appContext)
        val albumWatcherSummary =
            "state=${albumState.name}, enabled=$albumEnabled, lastScannedId=${lastScannedId ?: "未初始化"}"

        val syncSummary = runCatching {
            syncSummaryLine(
                appContext.getSharedPreferences(TransactionSyncWorker.PREFS, Context.MODE_PRIVATE),
                SyncCredentialStore(appContext),
            )
        }.getOrDefault("读取失败")

        val romProfile = DeviceRomDetector.current()
        val reconnect24h = recent.count {
            it.channel == ServiceHealthLog.CHANNEL_NOTIFICATION &&
                it.event == ServiceHealthLog.EVENT_REBIND_REQUESTED
        }
        val throttled24h = recent.any {
            it.channel == ServiceHealthLog.CHANNEL_ACCESSIBILITY &&
                it.event == ServiceHealthLog.EVENT_THROTTLED
        }
        val pendingCandidates = runCatching { CaptureCandidateStore(appContext).pending() }.getOrDefault(emptyList())
        val crashReport = runCatching {
            File(appContext.filesDir, "crash-last.txt").takeIf { it.isFile }?.readText()
        }.getOrNull()

        // Screen size and OCR backend are what turn "the geometry was wrong"
        // into a reproducible report; both are read, never invented.
        val displayMetrics = appContext.resources.displayMetrics
        val screenResolution = if (displayMetrics.widthPixels > 0 && displayMetrics.heightPixels > 0) {
            "${displayMetrics.widthPixels}x${displayMetrics.heightPixels} px"
        } else {
            ""
        }
        val screenDensity = if (displayMetrics.densityDpi > 0) {
            "${displayMetrics.densityDpi} dpi (density=${displayMetrics.density})"
        } else {
            ""
        }
        // Entries are stored newest-first, so the first ocr_timing is the latest.
        val lastOcrBackend = serviceHealthEntries
            .firstOrNull {
                it.channel == ServiceHealthLog.CHANNEL_ACCESSIBILITY && it.event == "ocr_timing"
            }
            ?.detail
            ?.let { detail -> Regex("""backend=([^,\s]+)""").find(detail)?.groupValues?.get(1) }
        val ocrEngineSummary = buildString {
            append("PaddleOCR V6 Tiny (models/v6, arm64) → ML Kit 兜底")
            if (!lastOcrBackend.isNullOrBlank()) append("；最近一次识别 backend=$lastOcrBackend")
        }

        return DiagnosticExportContext(
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            packageName = appContext.packageName,
            deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            healthItems = healthItems,
            crashReport = crashReport,
            selectedTransactionId = selectedTransactionId,
            query = query,
            romDisplay = Build.DISPLAY.orEmpty(),
            batteryOptimizationStatus = batteryStatus,
            albumWatcherSummary = albumWatcherSummary,
            syncSummary = syncSummary,
            channelFilter = channelFilter,
            outcomeFilter = outcomeFilter,
            exportAll = exportAll,
            serviceHealthEntries = serviceHealthEntries,
            pendingCandidates = pendingCandidates,
            ledgerPossibleDuplicateCount = ledgerPossibleDuplicateCount,
            romManufacturer = Build.MANUFACTURER.orEmpty(),
            romBrand = Build.BRAND.orEmpty(),
            romFamily = romProfile.family.name,
            romVersion = romProfile.version,
            captureStrategy = romProfile.captureStrategy,
            notificationReconnect24h = reconnect24h,
            screenshotThrottled24h = throttled24h,
            screenResolution = screenResolution,
            screenDensity = screenDensity,
            ocrEngineSummary = ocrEngineSummary,
        )
    }
}

/**
 * 诊断导出里的同步概况：只写开关、地址是否存在、凭据状态和结果码。
 * 设备密钥的明文与密文都不得进入这里——凭据状态只是一个枚举名。
 */
internal fun syncSummaryLine(
    prefs: SharedPreferences,
    credentials: SyncCredentialStore,
): String {
    val enabled = prefs.getBoolean("enabled", false)
    val urlConfigured = !prefs.getString("url", "").isNullOrBlank()
    val lastCode = prefs.getString(TransactionSyncWorker.LAST_RESULT_CODE, null)
        .orEmpty().ifBlank { "none" }
    val lastResult = prefs.getString("last_result", "").orEmpty().ifBlank { "none" }
    val lastSuccessMs = prefs.getLong("last_success_ms", 0L)
    val lastSuccessText = if (lastSuccessMs > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(lastSuccessMs))
    } else {
        "尚无"
    }
    val pendingUploads = prefs.getInt(TransactionSyncWorker.PENDING_UPLOADS, 0)
    val pendingConflicts = prefs.getInt(TransactionSyncWorker.PENDING_CONFLICTS, 0)
    val credential = when (credentials.read()) {
        SyncCredentialState.Missing -> "missing"
        is SyncCredentialState.Available -> "available"
        is SyncCredentialState.NeedsReauth -> "needs_reauth"
    }
    return "enabled=$enabled, urlConfigured=$urlConfigured, credential=$credential, " +
        "lastCode=$lastCode, lastSuccess=$lastSuccessText, pendingUploads=$pendingUploads, " +
        "pendingConflicts=$pendingConflicts, lastResult=$lastResult"
}
