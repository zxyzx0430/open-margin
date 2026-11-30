package com.bookkeeping.app.golden

import com.bookkeeping.app.billimport.BillImportParser
import com.bookkeeping.app.capture.screenshot.ScreenshotPageInterpreter
import com.bookkeeping.app.capture.screenshot.TextBlock
import com.bookkeeping.app.notification.NotificationParser
import com.bookkeeping.app.notification.SmsParser
import com.bookkeeping.app.notification.capture.CaptureCandidate
import com.bookkeeping.app.notification.capture.ScreenshotCapturePolicy
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * Diagnostic probe, not a gate.
 *
 * Some fixtures are suspected defects but the exact wrong value is unknown, and
 * guessing it produces a fixture that asserts a lie. This prints what the parser
 * and the policy actually do, so a defect can be described with the real numbers
 * before it is turned into a [GoldenSuiteTest] assertion.
 *
 * Run with: ./gradlew testDebugUnitTest --tests 'com.bookkeeping.app.golden.GoldenProbeTest'
 * Output goes to the test's system-out; it never fails the build.
 */
class GoldenProbeTest {

    private val root = File("src/test/resources/golden")

    private fun load(chain: String, id: String): JSONObject =
        JSONObject(File(root, "$chain/$id.json").readText())

    private fun blocks(f: JSONObject): List<TextBlock> {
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

    private fun probe(chain: String, id: String) {
        val f = load(chain, id)
        val evidence = ScreenshotPageInterpreter.interpret(
            blocks = blocks(f),
            capturedAtMs = f.getLong("capturedAtMs"),
            timeZone = TimeZone.getTimeZone(f.optString("timezone", "Asia/Shanghai")),
        )
        println("=== PROBE $id")
        println("  pageType=${evidence.pageType} transactionLike=${evidence.transactionLike}")
        println("  platform=${evidence.platform} reason=${evidence.reason}")
        println("  conflictingFields=${evidence.conflictingFields}")
        println("  drafts=${evidence.drafts.size}")
        evidence.drafts.forEachIndexed { i, d ->
            println(
                "    [$i] amount=${d.amountCents} unambiguous=${d.amountUnambiguous} " +
                    "dir=${d.direction} dirExplicit=${d.directionExplicit} " +
                    "completion=${d.completionStatus} completionExplicit=${d.completionExplicit} " +
                    "inferredFromList=${d.completionInferredFromList} kind=${d.kind} " +
                    "eventTime=${d.eventTimeMs}",
            )
            println("        reason=${d.reason}")

            val platformKnown = evidence.platform != CaptureCandidate.PLATFORM_UNKNOWN
            val a = ScreenshotCapturePolicy.assess(
                evidence = ScreenshotCapturePolicy.Evidence(
                    supportedPaymentPage = platformKnown,
                    paymentPlatformKnown = platformKnown,
                    transactionLike = evidence.transactionLike,
                    amountCents = d.amountCents,
                    amountUnambiguous = d.amountUnambiguous,
                    direction = d.direction,
                    directionExplicit = d.directionExplicit,
                    completionStatus = d.completionStatus,
                    completionExplicit = d.completionExplicit,
                    completionInferredFromList = d.completionInferredFromList,
                    kind = d.kind,
                    conflictingFields = evidence.conflictingFields,
                ),
                allowAuto = true,
                previewOnly = false,
            )
            println("        -> action=${a.action} tier=${a.tier}")
        }
    }

    @Test
    fun probeUncertainFixtures() {
        // Suspected defects whose real wrong value I do not yet know.
        probe("screenshot", "shot-E-refund-status-unbound")
    }

    /**
     * Non-screenshot chains: the runner asserts one number, but I need to see
     * what actually comes out before deciding whether the fixture is right.
     */
    @Test
    fun probeNonScreenshotChains() {
        run {
            val f = JSONObject(File(root, "import/imp-B-header-only.json").readText())
            val preview = BillImportParser.parseText(
                text = f.getString("content"),
                fileName = f.optString("fileName").takeIf { it.isNotEmpty() },
            )
            println("=== PROBE imp-B-header-only")
            println("  rows=${preview.rows.size}")
            preview.rows.forEach { r ->
                println(
                    "    kind=${r.kind} row=${r.rowNumber} " +
                        "fields=${r.rawFields} parsed=${r.parsed} note=${r.message ?: ""}",
                )
            }
        }
        run {
            val f = JSONObject(File(root, "sms/sms-E-fullwidth.json").readText())
            val entity = SmsParser.parse(
                sender = f.optString("sender").takeIf { it.isNotEmpty() },
                body = f.getString("body"),
                timestampMs = f.getLong("timestampMs"),
            )
            println("=== PROBE sms-E-fullwidth")
            println("  entity=${entity?.amountCents} type=${entity?.type}")
            println("  body=${f.getString("body")}")
        }
        run {
            val f = JSONObject(File(root, "notification/notif-C-english-paid.json").readText())
            val entity = NotificationParser.parse(
                packageName = f.getString("packageName"),
                title = f.optString("notificationTitle").takeIf { it.isNotEmpty() },
                text = f.optString("text").takeIf { it.isNotEmpty() },
                timestampMs = f.getLong("timestampMs"),
            )
            println("=== PROBE notif-C-english-paid (was a defect, now fixed)")
            println("  entity=${entity?.amountCents} type=${entity?.type} merchant=${entity?.merchant}")
        }
    }
}
