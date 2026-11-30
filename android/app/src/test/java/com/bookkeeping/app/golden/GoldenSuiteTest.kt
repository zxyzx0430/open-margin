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
import com.bookkeeping.app.voice.VoiceTransactionParser
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * Golden suite runner — replays fixtures stored in `src/test/resources/golden/`.
 *
 * This suite is a regression gate, not a discovery tool: every fixture states what
 * the app must do, and a failure names the fixture plus the exact mismatch.
 *
 * When behaviour legitimately changes, update the fixture in the SAME commit and
 * explain why in the commit message. Never relax a fixture just to make CI green —
 * that converts a real money bug into a green check.
 *
 * NOT covered here (needs a device): real Paddle OCR accuracy, real notification
 * delivery, real microphone capture, ROM keep-alive. See the
 * `open-margin-golden-suite` skill for the L2/L3 gates.
 */
class GoldenSuiteTest {

    private val root: File = File("src/test/resources/golden")

    // ── loading helpers ────────────────────────────────────────────────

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

    private class Report {
        val failures = mutableListOf<String>()
        var passed = 0
        fun ok() { passed++ }
        fun fail(id: String, msg: String) { failures += "[$id] $msg" }
        fun assertAll(total: Int, chain: String) {
            if (failures.isNotEmpty()) {
                fail(
                    "$chain: ${failures.size} of $total fixtures failed\n" +
                        failures.joinToString("\n"),
                )
            }
            check(passed == total) { "$chain: only $passed of $total evaluated — fixture skipped" }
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
            val id = f.getString("id")
            try {
                val evidence = ScreenshotPageInterpreter.interpret(
                    blocks = loadBlocks(f),
                    capturedAtMs = f.getLong("capturedAtMs"),
                    timeZone = TimeZone.getTimeZone(f.optString("timezone", "Asia/Shanghai")),
                )

                f.expInt("drafts")?.let { want ->
                    if (evidence.drafts.size != want) {
                        report.fail(
                            id,
                            "drafts expected $want, got ${evidence.drafts.size} " +
                                "amounts=${evidence.drafts.map { it.amountCents }}",
                        )
                    }
                }
                f.expBool("transactionLike")?.let { want ->
                    if (evidence.transactionLike != want) {
                        report.fail(id, "transactionLike expected $want, got ${evidence.transactionLike}")
                    }
                }
                f.expString("pageType")?.let { want ->
                    if (evidence.pageType != want) {
                        report.fail(id, "pageType expected $want, got ${evidence.pageType} (reason=${evidence.reason})")
                    }
                }
                f.expLong("amountCents")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.amountCents
                    if (got != want) report.fail(id, "amountCents expected $want, got $got")
                }
                f.expString("direction")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.direction
                    if (got != want) report.fail(id, "direction expected $want, got $got")
                }
                f.expString("completionStatus")?.let { want ->
                    val got = evidence.drafts.firstOrNull()?.completionStatus
                    if (got != want) report.fail(id, "completionStatus expected $want, got $got")
                }
                f.exp().optJSONArray("amounts")?.let { want ->
                    val got = evidence.drafts.map { it.amountCents }
                    val wantList = (0 until want.length()).map { want.getLong(it) }
                    if (got != wantList) report.fail(id, "amounts expected $wantList, got $got")
                }
                f.exp().optJSONArray("directions")?.let { want ->
                    val got = evidence.drafts.map { it.direction }
                    val wantList = (0 until want.length()).map { want.getString(it) }
                    if (got != wantList) report.fail(id, "directions expected $wantList, got $got")
                }
                // A page showing only a weekday must not be given a fabricated date.
                if (f.exp().optBoolean("timeSourceNotFabricated", false)) {
                    val draft = evidence.drafts.firstOrNull()
                    if (draft == null) {
                        report.fail(id, "no draft to check time provenance")
                    } else if (draft.eventTimeMs != null && draft.eventTimeMs != f.getLong("capturedAtMs")) {
                        report.fail(
                            id,
                            "fabricated eventTime ${draft.eventTimeMs}; capture time is " +
                                f.getLong("capturedAtMs"),
                        )
                    }
                }

                // Decision layer: "may this page become a ledger row at all?"
                // Parsing happily produces drafts for unfinished pages; only
                // ScreenshotCapturePolicy decides to wait or ignore.
                f.expString("action")?.let { wantAction ->
                    val draft = evidence.drafts.firstOrNull()
                    val allowAuto = f.exp().optBoolean("allowAuto", true)
                    val previewOnly = f.exp().optBoolean("previewOnly", false)
                    val supportedPage = f.exp().has("supportedPaymentPage")
                        .let { has ->
                            if (has) f.exp().getBoolean("supportedPaymentPage")
                            else evidence.platform != com.bookkeeping.app.notification.capture
                                .CaptureCandidate.PLATFORM_UNKNOWN
                        }
                    val platformKnown = f.exp().has("paymentPlatformKnown")
                        .let { has ->
                            if (has) f.exp().getBoolean("paymentPlatformKnown")
                            else evidence.platform != com.bookkeeping.app.notification.capture
                                .CaptureCandidate.PLATFORM_UNKNOWN
                        }
                    val assessment = com.bookkeeping.app.notification.capture
                        .ScreenshotCapturePolicy.assess(
                            evidence = com.bookkeeping.app.notification.capture
                                .ScreenshotCapturePolicy.Evidence(
                                    supportedPaymentPage = supportedPage,
                                    paymentPlatformKnown = platformKnown,
                                    transactionLike = evidence.transactionLike,
                                    amountCents = draft?.amountCents,
                                    amountUnambiguous = draft?.amountUnambiguous ?: false,
                                    direction = draft?.direction
                                        ?: com.bookkeeping.app.notification.capture
                                            .CaptureCandidate.DIRECTION_UNKNOWN,
                                    directionExplicit = draft?.directionExplicit ?: false,
                                    completionStatus = draft?.completionStatus
                                        ?: com.bookkeeping.app.notification.capture
                                            .CaptureCandidate.COMPLETION_UNKNOWN,
                                    completionExplicit = draft?.completionExplicit ?: false,
                                    completionInferredFromList = draft?.completionInferredFromList ?: false,
                                    kind = draft?.kind
                                        ?: com.bookkeeping.app.notification.capture
                                            .CaptureCandidate.KIND_PAYMENT,
                                    conflictingFields = evidence.conflictingFields,
                                ),
                            allowAuto = allowAuto,
                            previewOnly = previewOnly,
                        )
                    val got = assessment.action.name
                    if (got != wantAction) {
                        report.fail(
                            id,
                            "action expected $wantAction, got $got " +
                                "(tier=${assessment.tier}, drafts=${evidence.drafts.size}, " +
                                "completion=${draft?.completionStatus}, direction=${draft?.direction})",
                        )
                    }
                }
                report.ok()
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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
            val id = f.getString("id")
            try {
                val entity = NotificationParser.parse(
                    packageName = f.getString("packageName"),
                    title = f.optString("notificationTitle").takeIf { it.isNotEmpty() },
                    text = f.optString("text").takeIf { it.isNotEmpty() },
                    timestampMs = f.getLong("timestampMs"),
                )
                if (f.expBool("isNull") == true) {
                    if (entity != null) {
                        report.fail(id, "expected no transaction, got amount=${entity.amountCents}")
                    }
                } else {
                    if (entity == null) {
                        report.fail(id, "expected a transaction, got null")
                    } else {
                        f.expLong("amountCents")?.let { want ->
                            if (entity.amountCents != want) {
                                report.fail(id, "amountCents expected $want, got ${entity.amountCents}")
                            }
                        }
                        f.expString("direction")?.let { want ->
                            if (entity.type != want) {
                                report.fail(id, "type expected $want, got ${entity.type}")
                            }
                        }
                    }
                }
                report.ok()
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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
            val id = f.getString("id")
            try {
                val entity = SmsParser.parse(
                    sender = f.optString("sender").takeIf { it.isNotEmpty() },
                    body = f.getString("body"),
                    timestampMs = f.getLong("timestampMs"),
                )
                if (f.expBool("isNull") == true) {
                    if (entity != null) {
                        report.fail(id, "expected no transaction, got amount=${entity.amountCents}")
                    }
                } else {
                    if (entity == null) {
                        report.fail(id, "expected a transaction, got null")
                    } else {
                        f.expLong("amountCents")?.let { want ->
                            if (entity.amountCents != want) {
                                report.fail(id, "amountCents expected $want, got ${entity.amountCents}")
                            }
                        }
                        f.expString("direction")?.let { want ->
                            if (entity.type != want) {
                                report.fail(id, "type expected $want, got ${entity.type}")
                            }
                        }
                    }
                }
                report.ok()
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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
            val id = f.getString("id")
            try {
                val draft = VoiceTransactionParser.parse(
                    raw = f.getString("text"),
                    nowMs = f.getLong("nowMs"),
                    zone = TimeZone.getTimeZone(f.optString("timezone", "Asia/Shanghai")),
                )
                // amountCents may be legitimately null; only assert when the fixture states it.
                if (f.exp().has("amountCents")) {
                    val want = f.exp().opt("amountCents")
                    val wantLong = if (want == JSONObject.NULL) null else f.exp().getLong("amountCents")
                    if (draft.amountCents != wantLong) {
                        report.fail(id, "amountCents expected $wantLong, got ${draft.amountCents}")
                    }
                }
                f.expString("type")?.let { want ->
                    if (draft.type.name != want) {
                        report.fail(id, "type expected $want, got ${draft.type.name}")
                    }
                }
                f.expBool("preciseTime")?.let { want ->
                    if (draft.preciseTime != want) {
                        report.fail(id, "preciseTime expected $want, got ${draft.preciseTime}")
                    }
                }
                f.exp().optJSONArray("warningsContain")?.let { want ->
                    val got = draft.warnings.map { it.name }
                    (0 until want.length()).forEach { i ->
                        val needed = want.getString(i)
                        if (needed !in got) report.fail(id, "warning $needed missing, got $got")
                    }
                }
                report.ok()
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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
            val id = f.getString("id")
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
                    if (want && text.isBlank()) report.fail(id, "expected visible text, got blank")
                }
                f.expBool("isEmpty")?.let { want ->
                    if (want) {
                        // These pages must not become a transaction. WeChat transfer
                        // pages are the only rule wired so far; other packages are
                        // rejected before any rule runs.
                        val candidates =
                            com.bookkeeping.app.notification.accessibility.WechatTransferPageRule
                                .classifyAll(snapshot)
                        if (candidates.isNotEmpty()) {
                            report.fail(id, "expected no candidates, got ${candidates.size}")
                        }
                    }
                }
                // Fixture must be structurally loadable; a crash here means the
                // snapshot model or the node loader is broken.
                f.expBool("mustNotCrash")?.let { want ->
                    if (want && snapshot.nodeCount <= 0) {
                        report.fail(id, "node count not computed")
                    }
                }
                report.ok()
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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
            val id = f.getString("id")
            try {
                val preview = BillImportParser.parseText(
                    text = f.getString("content"),
                    fileName = f.optString("fileName").takeIf { it.isNotEmpty() },
                )
                if (f.expBool("mustNotCrash") == true) {
                    report.ok()
                } else {
                    f.expInt("totalRows")?.let { want ->
                        if (preview.rows.size != want) {
                            report.fail(id, "totalRows expected $want, got ${preview.rows.size}")
                        }
                    }
                    f.expInt("valid")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.VALID }
                        if (got != want) report.fail(id, "valid expected $want, got $got")
                    }
                    f.expInt("duplicate")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.DUPLICATE }
                        if (got != want) report.fail(id, "duplicate expected $want, got $got")
                    }
                    f.expInt("error")?.let { want ->
                        val got = preview.rows.count { it.kind == BillPreviewKind.ERROR }
                        if (got != want) report.fail(id, "error expected $want, got $got")
                    }
                    report.ok()
                }
            } catch (t: Throwable) {
                report.fail(id, "threw ${t.javaClass.simpleName}: ${t.message}")
            }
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

        // Every chain must cover the two dimensions that cause money bugs:
        // A (must book correctly) and B (must never book).
        chains.forEach { chain ->
            val dims = fixtures(chain).map { it.getString("dimension") }.toSet()
            if (chain != "notification" && chain != "sms" && chain != "voice") {
                check("B" in dims) { "$chain has no B (never-book) fixtures — the costly gap" }
            }
            check("A" in dims) { "$chain has no A (must-book) fixtures" }
        }

        println("golden suite: $total fixtures — $counts")
    }
}
