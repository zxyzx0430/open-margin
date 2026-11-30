package com.bookkeeping.app.golden

import com.bookkeeping.app.billimport.BillImportParser
import com.bookkeeping.app.billimport.BillPreviewKind
import com.bookkeeping.app.capture.screenshot.ScreenshotPageInterpreter
import com.bookkeeping.app.capture.screenshot.TextBlock
import com.bookkeeping.app.notification.NotificationParser
import com.bookkeeping.app.notification.SmsParser
import com.bookkeeping.app.notification.accessibility.ScreenSnapshot
import com.bookkeeping.app.notification.accessibility.SnapshotNode
import com.bookkeeping.app.notification.accessibility.SnapshotRect
import com.bookkeeping.app.notification.accessibility.WechatTransferPageRule
import com.bookkeeping.app.notification.capture.CaptureCandidate
import com.bookkeeping.app.notification.capture.ScreenshotCapturePolicy
import com.bookkeeping.app.voice.VoiceTransactionParser
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * Golden suite runner — replays fixtures stored in `src/test/resources/golden/`.
 *
 * A regression gate, not a discovery tool: every fixture states what the app must
 * do, and a failure names the fixture plus the exact mismatch.
 *
 * Three kinds of expectation, deliberately kept apart:
 *  - parsing (`drafts`, `amountCents`, `direction`, `completionStatus`, `pageType`):
 *    what the interpreter read off the page.
 *  - booking (`action`, `neverAutoBook`): whether [ScreenshotCapturePolicy] lets
 *    this page reach the ledger. This is the layer that answers "may money that has
 *    not moved be booked?" — the parser is *supposed* to emit drafts for unfinished
 *    pages, so asserting `drafts == 0` there measures the wrong thing.
 *  - `knownDefect`: a confirmed defect that is not fixed yet. It is expected to
 *    fail. The runner collects those separately and fails the build if one starts
 *    passing, so a marker cannot rot into a permanent excuse.
 *
 * NOT covered here (needs a device): real Paddle OCR accuracy, real notification
 * delivery, real microphone capture, ROM keep-alive. See the
 * `open-margin-golden-suite` skill.
 */
class GoldenSuiteTest {

    private val root: File = File("src/test/resources/golden")

    // ── loading helpers ────────────────────────────────────────────────

    /** Formats a resolved instant in the fixture's zone, for readable diffs. */
    private fun formatMsIn(ms: Long?, f: JSONObject): String {
        if (ms == null) return "null"
        val zone = java.time.ZoneId.of(f.optString("timezone", "Asia/Shanghai"))
        return java.time.Instant.ofEpochMilli(ms).atZone(zone)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss EEE"))
    }

    private fun fixtures(chain: String): List<JSONObject> =
        File(root, chain).listFiles { f -> f.extension == "json" }
            .orEmpty().sortedBy { it.name }
            .map { JSONObject(it.readText()) }

    /** Reads `key` from the `expect` object first, falling back to the top level. */
    private fun JSONObject.exp(): JSONObject = optJSONObject("expect") ?: JSONObject()

    private fun JSONObject.expInt(key: String): Int? =
        if (exp().has(key)) exp().getInt(key) else if (has(key)) getInt(key) else null

    private fun JSONObject.expLong(key: String): Long? =
        if (exp().has(key)) exp().getLong(key) else if (has(key)) getLong(key) else null

    private fun JSONObject.expString(key: String): String? =
        if (exp().has(key)) exp().optString(key).takeIf { it.isNotEmpty() }
        else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.expBool(key: String): Boolean? =
        if (exp().has(key)) exp().getBoolean(key) else if (has(key)) getBoolean(key) else null

    /**
     * One fixture's outcome.
     *
     * Problems on a known-defect fixture are collected into [Report.knownDefects]
     * instead of [Report.failures], so a genuine regression can never hide behind
     * a tracked defect.
     */
    private class Case(
        private val id: String,
        private val knownDefect: String?,
    ) {
        private val problems = mutableListOf<String>()

        fun check(ok: Boolean, message: () -> String) {
            if (!ok) problems += "[$id] ${message()}"
        }

        fun finish(report: Report) {
            when {
                problems.isEmpty() && knownDefect != null ->
                    report.failures += "[$id] KNOWN DEFECT now passes — delete the " +
                        "knownDefect marker so the suite stops excusing it. Was: $knownDefect"
                problems.isEmpty() -> report.passed++
                knownDefect != null -> report.knownDefects += problems.joinToString("\n")
                else -> report.failures += problems
            }
        }
    }

    private class Report {
        val failures = mutableListOf<String>()
        val knownDefects = mutableListOf<String>()
        var passed = 0

        fun assertAll(total: Int, chain: String) {
            if (failures.isNotEmpty()) {
                val note = if (knownDefects.isEmpty()) "" else
                    "\n(${knownDefects.size} more fixture(s) are tracked known defects " +
                        "and are NOT counted above)"
                fail(
                    "$chain: ${failures.size} of $total fixtures failed\n" +
                        failures.joinToString("\n") + note,
                )
            }
            if (knownDefects.isNotEmpty()) {
                println(
                    "[golden] $chain: ${knownDefects.size} tracked known defect(s):\n" +
                        knownDefects.joinToString("\n"),
                )
            }
            println(
                "[golden] $chain: $passed/$total passing, " +
                    "${knownDefects.size} known defect(s)",
            )
        }
    }

    private fun loadBlocks(f: JSONObject): List<TextBlock> {
        val arr = f.getJSONArray("blocks")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            TextBlock(
                text = o.getString("text"),
                left = o.optInt("left", 0),
                top = o.optInt("top", 0),
                right = o.optInt("right", 0),
                bottom = o.optInt("bottom", 0),
            )
        }
    }

    private fun loadNode(o: JSONObject): SnapshotNode {
        val kids = o.optJSONArray("children")
        val bounds = o.optJSONObject("bounds")?.let {
            SnapshotRect(
                left = it.optInt("left", 0),
                top = it.optInt("top", 0),
                right = it.optInt("right", 0),
                bottom = it.optInt("bottom", 0),
            )
        }
        return SnapshotNode(
            text = o.optString("text", ""),
            contentDesc = o.optString("contentDesc", ""),
            viewId = o.optString("viewId").takeIf { it.isNotEmpty() },
            className = o.optString("className").takeIf { it.isNotEmpty() },
            children = (0 until (kids?.length() ?: 0)).map { loadNode(kids!!.getJSONObject(it)) },
            bounds = bounds,
            windowId = o.optInt("windowId", 0),
            editable = o.optBoolean("editable", false),
            password = o.optBoolean("password", false),
        )
    }

    // ── screenshot ─────────────────────────────────────────────────────

    @Test
    fun screenshotFixtures() {
        val all = fixtures("screenshot")
        check(all.size >= 30) { "screenshot fixtures dropped to ${all.size} (was 38)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val evidence = ScreenshotPageInterpreter.interpret(
                    blocks = loadBlocks(f),
                    capturedAtMs = f.getLong("capturedAtMs"),
                    timeZone = TimeZone.getTimeZone(f.optString("timezone", "Asia/Shanghai")),
                )

                f.expInt("drafts")?.let { want ->
                    c.check(evidence.drafts.size == want) {
                        "drafts expected $want, got ${evidence.drafts.size} " +
                            "amounts=${evidence.drafts.map { it.amountCents }}"
                    }
                }
                f.expBool("transactionLike")?.let { want ->
                    c.check(evidence.transactionLike == want) {
                        "transactionLike expected $want, got ${evidence.transactionLike} " +
                            "(pageType=${evidence.pageType})"
                    }
                }
                f.expString("pageType")?.let { want ->
                    c.check(evidence.pageType == want) {
                        "pageType expected $want, got ${evidence.pageType} (reason=${evidence.reason})"
                    }
                }
                f.expLong("amountCents")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.amountCents
                    c.check(got == want) { "amountCents expected $want, got $got" }
                }
                f.expString("direction")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.direction
                    c.check(got == want) { "direction expected $want, got $got" }
                }
                f.expString("completionStatus")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.completionStatus
                    c.check(got == want) { "completionStatus expected $want, got $got" }
                }
                f.exp().optJSONArray("amounts")?.let { want ->
                    val got = evidence.drafts.map { it.amountCents }
                    val wantList = (0 until want.length()).map { want.getLong(it) }
                    c.check(got == wantList) { "amounts expected $wantList, got $got" }
                }
                f.exp().optJSONArray("directions")?.let { want ->
                    val got = evidence.drafts.map { it.direction }
                    val wantList = (0 until want.length()).map { want.getString(it) }
                    c.check(got == wantList) { "directions expected $wantList, got $got" }
                }

                // A page showing only a weekday must not be handed a fabricated date.
                if (f.exp().optBoolean("timeSourceNotFabricated", false)) {
                    val draft = evidence.drafts.firstOrNull()
                    if (draft == null) {
                        c.check(false) { "no draft to check time provenance" }
                    } else {
                        val captureMs = f.getLong("capturedAtMs")
                        c.check(draft.eventTimeMs == null || draft.eventTimeMs == captureMs) {
                            "fabricated eventTime ${draft.eventTimeMs}; capture time is $captureMs"
                        }
                    }
                }

                // Weekday-only pages: the intended behaviour is "the most recent
                // occurrence of that weekday on or before the capture date", so
                // Tuesday seeing 周一 means yesterday. Assert the resolved instant
                // rather than accepting anything non-null.
                f.exp().opt("eventTimeMs")?.let { raw ->
                    val want = if (raw == JSONObject.NULL) null else f.exp().getLong("eventTimeMs")
                    val got = evidence.drafts.firstOrNull()?.eventTimeMs
                    c.check(got == want) {
                        "eventTimeMs expected $want (${formatMsIn(want, f)}), " +
                            "got $got (${formatMsIn(got, f)})"
                    }
                }

                // Booking decision: does this page reach the ledger at all?
                val wantsAction = f.expString("action")
                val neverAutoBook = f.exp().optBoolean("neverAutoBook", false)
                if (wantsAction != null || neverAutoBook) {
                    val draft = evidence.drafts.firstOrNull()
                    val platformKnown = if (f.exp().has("paymentPlatformKnown")) {
                        f.exp().getBoolean("paymentPlatformKnown")
                    } else {
                        evidence.platform != CaptureCandidate.PLATFORM_UNKNOWN
                    }
                    val assessment = ScreenshotCapturePolicy.assess(
                        evidence = ScreenshotCapturePolicy.Evidence(
                            supportedPaymentPage = if (f.exp().has("supportedPaymentPage")) {
                                f.exp().getBoolean("supportedPaymentPage")
                            } else {
                                platformKnown
                            },
                            paymentPlatformKnown = platformKnown,
                            transactionLike = evidence.transactionLike,
                            amountCents = draft?.amountCents,
                            amountUnambiguous = draft?.amountUnambiguous ?: false,
                            direction = draft?.direction ?: CaptureCandidate.DIRECTION_UNKNOWN,
                            directionExplicit = draft?.directionExplicit ?: false,
                            completionStatus = draft?.completionStatus
                                ?: CaptureCandidate.COMPLETION_UNKNOWN,
                            completionExplicit = draft?.completionExplicit ?: false,
                            completionInferredFromList =
                                draft?.completionInferredFromList ?: false,
                            kind = draft?.kind ?: CaptureCandidate.KIND_PAYMENT,
                            conflictingFields = evidence.conflictingFields,
                        ),
                        allowAuto = f.exp().optBoolean("allowAuto", true),
                        previewOnly = f.exp().optBoolean("previewOnly", false),
                    )
                    val got = assessment.action.name

                    if (neverAutoBook) {
                        c.check(got != "AUTO_BOOK") {
                            "AUTO_BOOK on a page whose money has not moved " +
                                "(completion=${draft?.completionStatus}, tier=${assessment.tier})"
                        }
                    }
                    if (wantsAction != null) {
                        c.check(got == wantsAction) {
                            "action expected $wantsAction, got $got (tier=${assessment.tier}, " +
                                "drafts=${evidence.drafts.size}, " +
                                "completion=${draft?.completionStatus}, " +
                                "direction=${draft?.direction})"
                        }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "screenshot")
    }

    // ── notification ───────────────────────────────────────────────────

    @Test
    fun notificationFixtures() {
        val all = fixtures("notification")
        check(all.size >= 12) { "notification fixtures dropped to ${all.size} (was 16)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val entity = NotificationParser.parse(
                    packageName = f.getString("packageName"),
                    title = f.optString("notificationTitle").takeIf { it.isNotEmpty() },
                    text = f.optString("text").takeIf { it.isNotEmpty() },
                    timestampMs = f.getLong("timestampMs"),
                )
                if (f.expBool("isNull") == true) {
                    c.check(entity == null) {
                        "expected no transaction, got amount=${entity?.amountCents}"
                    }
                } else if (entity == null) {
                    c.check(false) { "expected a transaction, got null" }
                } else {
                    f.expLong("amountCents")?.let { want ->
                        c.check(entity.amountCents == want) {
                            "amountCents expected $want, got ${entity.amountCents}"
                        }
                    }
                    f.expString("direction")?.let { want ->
                        c.check(entity.type == want) {
                            "type expected $want, got ${entity.type}"
                        }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "notification")
    }

    // ── sms ────────────────────────────────────────────────────────────

    @Test
    fun smsFixtures() {
        val all = fixtures("sms")
        check(all.size >= 12) { "sms fixtures dropped to ${all.size} (was 14)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val entity = SmsParser.parse(
                    sender = f.optString("sender").takeIf { it.isNotEmpty() },
                    body = f.getString("body"),
                    timestampMs = f.getLong("timestampMs"),
                )
                if (f.expBool("isNull") == true) {
                    c.check(entity == null) {
                        "expected no transaction, got amount=${entity?.amountCents}"
                    }
                } else if (entity == null) {
                    c.check(false) { "expected a transaction, got null" }
                } else {
                    f.expLong("amountCents")?.let { want ->
                        c.check(entity.amountCents == want) {
                            "amountCents expected $want, got ${entity.amountCents}"
                        }
                    }
                    f.expString("direction")?.let { want ->
                        c.check(entity.type == want) {
                            "type expected $want, got ${entity.type}"
                        }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "sms")
    }

    // ── voice ──────────────────────────────────────────────────────────

    @Test
    fun voiceFixtures() {
        val all = fixtures("voice")
        check(all.size >= 12) { "voice fixtures dropped to ${all.size} (was 16)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val draft = VoiceTransactionParser.parse(
                    raw = f.getString("text"),
                    nowMs = f.getLong("nowMs"),
                    zone = TimeZone.getTimeZone(f.optString("timezone", "Asia/Shanghai")),
                )
                // amountCents may legitimately be null; only assert when stated.
                if (f.exp().has("amountCents")) {
                    val want = if (f.exp().isNull("amountCents")) null
                    else f.exp().getLong("amountCents")
                    c.check(draft.amountCents == want) {
                        "amountCents expected $want, got ${draft.amountCents}"
                    }
                }
                f.expString("type")?.let { want ->
                    c.check(draft.type.name == want) {
                        "type expected $want, got ${draft.type.name}"
                    }
                }
                f.expBool("preciseTime")?.let { want ->
                    c.check(draft.preciseTime == want) {
                        "preciseTime expected $want, got ${draft.preciseTime}"
                    }
                }
                f.exp().optJSONArray("warningsContain")?.let { want ->
                    val got = draft.warnings.map { it.name }
                    (0 until want.length()).forEach { i ->
                        val needed = want.getString(i)
                        c.check(needed in got) { "warning $needed missing, got $got" }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "voice")
    }

    // ── accessibility ──────────────────────────────────────────────────

    @Test
    fun accessibilityFixtures() {
        val all = fixtures("accessibility")
        check(all.size >= 6) { "accessibility fixtures dropped to ${all.size} (was 8)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val rootNode = loadNode(f.getJSONObject("root"))
                val snapshot = ScreenSnapshot(
                    packageName = f.getString("packageName"),
                    capturedAtMs = f.getLong("capturedAtMs"),
                    root = rootNode,
                    nodeCount = rootNode.walk().size,
                    truncated = false,
                )
                val text = snapshot.flattenText()

                f.expBool("isNotEmpty")?.let { want ->
                    c.check(!want || text.isNotBlank()) { "expected visible text, got blank" }
                }
                // Pages that must not yield a transaction: the rule layer has to
                // return no candidates even though the page has visible text.
                f.expBool("isEmpty")?.let { want ->
                    if (want) {
                        val candidates = WechatTransferPageRule.classifyAll(snapshot)
                        c.check(candidates.isEmpty()) {
                            "expected no candidates, got ${candidates.size}"
                        }
                    }
                }
                f.expBool("mustNotCrash")?.let { want ->
                    if (want) {
                        c.check(snapshot.nodeCount > 0) { "node count not computed" }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "accessibility")
    }

    // ── import ─────────────────────────────────────────────────────────

    @Test
    fun importFixtures() {
        val all = fixtures("import")
        check(all.size >= 6) { "import fixtures dropped to ${all.size} (was 8)" }
        val report = Report()

        all.forEach { f ->
            val c = Case(f.getString("id"), f.expString("knownDefect"))
            try {
                val preview = BillImportParser.parseText(
                    text = f.getString("content"),
                    fileName = f.optString("fileName").takeIf { it.isNotEmpty() },
                )
                if (f.expBool("mustNotCrash") == true) {
                    c.check(preview.rows.size >= 0) { "preview not produced" }
                } else {
                    f.expInt("totalRows")?.let { want ->
                        c.check(preview.rows.size == want) {
                            "totalRows expected $want, got ${preview.rows.size}"
                        }
                    }
                    f.expInt("valid")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.VALID }
                        c.check(got == want) { "valid expected $want, got $got" }
                    }
                    f.expInt("duplicate")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.DUPLICATE }
                        c.check(got == want) { "duplicate expected $want, got $got" }
                    }
                    f.expInt("error")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.ERROR }
                        c.check(got == want) { "error expected $want, got $got" }
                    }
                }
            } catch (t: Throwable) {
                c.check(false) { "threw ${t.javaClass.simpleName}: ${t.message}" }
            }
            c.finish(report)
        }
        report.assertAll(all.size, "import")
    }

    // ── inventory ──────────────────────────────────────────────────────

    @Test
    fun fixtureInventory() {
        val chains = listOf(
            "screenshot", "notification", "sms", "voice", "accessibility", "import",
        )
        val counts = chains.associateWith { fixtures(it).size }
        val total = counts.values.sum()

        check(total >= 100) {
            "Golden suite shrank to $total fixtures (baseline 100). " +
                "Removing fixtures silently lowers coverage — justify it in the commit."
        }
        counts.forEach { (chain, n) ->
            check(n > 0) { "$chain has no fixtures" }
        }

        // Every chain needs the "must book correctly" direction. A chain with no
        // A fixtures cannot notice that a real payment stopped being captured.
        chains.forEach { chain ->
            val dims = fixtures(chain).map { it.getString("dimension") }.toSet()
            check("A" in dims) { "$chain has no A (must-book) fixtures" }
        }

        println("golden suite: $total fixtures — $counts")
    }
}
