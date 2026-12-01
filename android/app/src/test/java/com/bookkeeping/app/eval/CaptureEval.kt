package com.bookkeeping.app.eval

import com.bookkeeping.app.capture.screenshot.*
import com.bookkeeping.app.capture.success.CapturePrivacy
import com.bookkeeping.app.capture.success.PaymentGate
import com.bookkeeping.app.capture.success.PaymentPage
import com.bookkeeping.app.capture.success.PaymentPageDetector as ActivePaymentDetector
import com.bookkeeping.app.notification.accessibility.*
import com.bookkeeping.app.notification.capture.CaptureCandidate
import com.bookkeeping.app.notification.capture.ScreenshotWaitingCorrelation
import com.bookkeeping.app.ui.screen.capture.CaptureReviewMapping
import org.json.JSONArray
import org.json.JSONObject

internal object CaptureEval {
    fun evaluate(op: String, input: JSONObject): JSONObject = when (op) {
        "a11y" -> a11y(input)
        "taobao" -> taobao(input)
        "screenshot" -> screenshot(input)
        "precheck" -> {
            val state = ScreenshotImportPipeline.validate(request(input, input.getString("scenario")))
            JSONObject().put("ready", state == IntakeValidation.Ready)
                .put("validation", (state as? IntakeValidation.Rejected)?.reason?.name ?: "READY")
        }
        "batch" -> {
            val result = ScreenshotBatchPolicy.capSelection(List(input.getInt("count")) { it })
            JSONObject().put("accepted", result.accepted.size).put("dropped", result.droppedCount)
        }
        "waiting" -> waiting(input)
        else -> throw UnsupportedOperationException("Unknown capture evaluation operation")
    }

    private fun a11y(input: JSONObject): JSONObject {
        val pkg = input.getString("pkg")
        val activity = input.getString("activity")
        val texts = input.getJSONArray("texts").strings()
        val nodes = texts.mapIndexed { i, line ->
            SnapshotNode(text = line, bounds = SnapshotRect(30, i * 71 + 20, 620, i * 71 + 60),
                password = i == 0 && input.optBoolean("password"),
                editable = i == texts.lastIndex && input.optBoolean("editable"))
        }
        val snapshot = ScreenSnapshot(pkg, EVAL_TIME, SnapshotNode(children = nodes), nodes.size + 1, false)
        val page = PaymentPage(pkg, 1, activity, texts, input.optBoolean("editable"))
        val sensitive = CapturePrivacy.sensitive(page)
        val active = ActivePaymentDetector.detect(page)
        val layout = AccessibilityPaymentPageDetector.detect(pkg, snapshot, EVAL_TIME)
        val activityBlocked = PageActivityGuard.isChatOrHomePage(pkg, activity, texts.joinToString("\n"))
        val privacyBlocked = sensitive || nodes.any { it.password || it.editable }
        val blocked = privacyBlocked || activityBlocked
        val raw = if (blocked) emptyList() else PaymentCardDetector.fromSnapshot(pkg, snapshot, EVAL_TIME)
        val actionable = PassivePaymentEvidencePolicy.actionable(raw)
        val legacy = if (blocked) emptyList() else WechatBillCardDetector.fromSnapshot(pkg, snapshot, EVAL_TIME)
        val card = actionable.firstOrNull()
        val admitted = !blocked && (active != null || card != null)
        return JSONObject().put("is_bill", admitted).put("expected_action", if (admitted) "CAPTURE" else "IGNORE")
            .put("active_result", active != null).put("layout_result", layout.isSuccessPage)
            .put("privacy_blocked", privacyBlocked).put("activity_blocked", activityBlocked)
            .put("raw_card_count", raw.size).put("legacy_card_count", legacy.size)
            .put("passive_requires_ocr", PassivePaymentEvidencePolicy.requiresOcr(raw, actionable))
            .put("amount_cents", card?.amountCents ?: layout.amountCents)
            .put("direction", card?.direction?.name).put("kind", card?.kind?.name)
            .put("merchant", card?.merchantCandidates?.firstOrNull()).also { it.addDate(card?.eventTimeMs) }
    }

    private fun taobao(input: JSONObject): JSONObject {
        val page = PaymentPage(input.getString("pkg"), 1, input.getString("activity"),
            input.getJSONArray("texts").strings())
        val scenario = input.getString("scenario")
        val gate = PaymentGate()
        val first = ActivePaymentDetector.detect(page, "visit-one")
        if (scenario in setOf("REPEAT", "NEW_VISIT") && first != null) {
            check(gate.observe(first) && gate.claim(first))
        }
        val match = ActivePaymentDetector.detect(page, if (scenario == "NEW_VISIT") "visit-two" else "visit-one")
        val admitted = gate.observe(match) && match != null && gate.claim(match)
        return JSONObject().put("is_bill", admitted).put("expected_action", if (admitted) "CAPTURE" else "IGNORE")
            .put("initial_detected", first != null)
            .put("eligible_activity", ActivePaymentDetector.eligibleActivity(page.packageName, page.activity))
    }

    private fun request(input: JSONObject, scenario: String = "") = ScreenshotIntakeRequest(
        source = IntakeSource.valueOf(input.optString("source", "SHARE")),
        uri = when (scenario) {
            "file" -> "file:///fixture.png"
            "null" -> null
            else -> "content://media/external/images/media/21"
        },
        mimeType = when (scenario) {
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "heic" -> "image/heic"
            else -> "image/png"
        },
        capturedAtMs = EVAL_TIME, permissionGranted = scenario != "permission", readable = scenario != "read",
        byteSize = if (scenario == "size") 13L * 1024 * 1024 else 350_104L,
    )

    private fun fingerprint(entry: JSONObject) = LedgerFingerprint(
        transactionId = entry.getLong("id"), platform = entry.getString("platform"),
        amountCents = entry.getLong("amount"), direction = entry.getString("direction"),
        orderId = entry.optional("order"), merchant = entry.optional("merchant"), eventTimeMs = EVAL_TIME - 30_000L,
    )

    private fun screenshot(input: JSONObject): JSONObject {
        val blocks = input.getJSONArray("lines").strings().mapIndexed { i, text ->
            val wide = input.optBoolean("landscape")
            val left = if (wide && i % 2 == 1) 1050 else 30
            val y = if (wide) 70 + i / 2 * 50 else 40 + i * 52
            TextBlock(text, left, y, left + 430, y + 24)
        }
        val existing = input.optJSONArray("existing")?.objects().orEmpty().map(::fingerprint)
        val crosses = listOfNotNull(input.optJSONObject("cross")?.let(::fingerprint))
        val evidence = ScreenshotPageInterpreter.interpret(blocks, EVAL_TIME, evalZone)
        val plan = ScreenshotImportPipeline.plan(request(input), blocks, existing,
            previewOnly = input.optBoolean("preview"), timeZone = evalZone, crossChannelRows = crosses)
        val first = plan.decisions.firstOrNull()
        val action = first?.action?.name ?: "IGNORE"
        return JSONObject().put("is_bill", plan.decisions.any { it.action.name != "IGNORE" })
            .put("expected_action", action).put("amount_cents", first?.draft?.amountCents)
            .put("direction", first?.draft?.direction).put("semantic_kind", first?.draft?.kind).put("merchant", first?.draft?.merchantCandidates?.firstOrNull())
            .put("account", first?.draft?.account).put("duplicate_hint", first?.duplicateHint?.name)
            .put("page_type", evidence.pageType).put("conflicting_fields", evidence.conflictingFields)
            .put("decision_count", plan.decisions.size).put("booking_count", plan.bookings.size)
            .put("observed_routes", JSONArray(plan.decisions.map { it.action.name }))
            .put("planned_bookings", JSONArray(plan.bookings.map { booking ->
                val candidate = ScreenshotCandidateFactory.create(booking, IntakeSource.SHARE, EVAL_TIME, "eval-fixture")
                val merchant = candidate.merchantCandidates.firstOrNull().orEmpty()
                val entity = CaptureReviewMapping.toTransactionEntity(candidate, merchant,
                    CaptureReviewMapping.classificationFor(candidate, merchant, merchant).category)
                JSONObject().put("amount_cents", entity.amountCents)
                    .put("direction", entity.type).put("currency", entity.currency)
            }))
            .put("failure_reason", plan.failure?.name).also { it.addDate(first?.draft?.eventTimeMs) }
    }

    private fun waiting(input: JSONObject): JSONObject {
        val scenario = input.getString("scenario")
        val platform = input.getString("platform")
        val incoming = CaptureCandidate(
            packageName = if (platform == "WECHAT") CaptureCandidate.WECHAT else CaptureCandidate.ALIPAY,
            pageIdentity = "settled bill detail", amountCents = input.getLong("amount"),
            merchantCandidates = listOf("陆阿姨"), orderId = if (scenario == "settled_order") "EV120041171" else null,
            capturedAtMs = EVAL_TIME, screenshotPath = null, confidence = 0.9f, reason = "Synthetic fixture",
            kind = CaptureCandidate.KIND_TRANSFER, candidateId = "settled",
        )
        val candidates = List(input.getInt("count")) { i ->
            incoming.copy(
                status = CaptureCandidate.STATUS_WAITING, completionStatus = CaptureCandidate.COMPLETION_PENDING,
                capturedAtMs = EVAL_TIME - if (scenario == "expired") 720_000L else 75_000L,
                amountCents = incoming.amountCents!! + if (scenario == "wrong_amount") 26 else 0,
                paymentPlatform = if (scenario == "different_platform") "WECHAT" else platform,
                candidateId = "waiting-$i",
            )
        }
        val matched = ScreenshotWaitingCorrelation.settleTarget(incoming, candidates, EVAL_TIME)
        return JSONObject().put("correlates", ScreenshotWaitingCorrelation.isSettlingEvidence(incoming) && matched != null)
            .put("waiting_count", candidates.size)
    }
}
