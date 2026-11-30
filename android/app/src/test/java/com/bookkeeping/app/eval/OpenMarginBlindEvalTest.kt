package com.bookkeeping.app.eval

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Test

/** External sealed blind manifest. No per-case evidence is written to the report or test logs. */
class OpenMarginBlindEvalTest {
    private data class Tally(
        var count: Int = 0, var passed: Int = 0, var errors: Int = 0, var semanticPassed: Int = 0,
        var positives: Int = 0, var negatives: Int = 0,
        var recognizedPositive: Int = 0, var falseRecognition: Int = 0,
        var autoEligible: Int = 0, var correctAuto: Int = 0,
        var fatalNegativeAuto: Int = 0, var forbiddenAuto: Int = 0,
        var wrongMoneyAuto: Int = 0, var verifiedAuto: Int = 0,
    ) {
        fun json() = JSONObject()
            .put("count", count).put("pass", passed).put("fail", count - passed - errors)
            .put("error", errors).put("semantic_pass", semanticPassed).put("positives", positives).put("negatives", negatives)
            .put("recognized_positive", recognizedPositive).put("false_recognition", falseRecognition)
            .put("auto_eligible", autoEligible).put("correct_auto", correctAuto)
            .put("wrong_money_auto", wrongMoneyAuto).put("verified_auto", verifiedAuto)
            .put("fatal_negative_auto", fatalNegativeAuto).put("forbidden_auto", forbiddenAuto)
    }

    @Test fun evaluateSealedManifest() {
        val file = File(requireNotNull(System.getProperty("openMargin.blind.manifest")))
        val output = File(requireNotNull(System.getProperty("openMargin.blind.out")))
        val candidate = requireNotNull(System.getProperty("openMargin.blind.commit"))
        val bytes = file.readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val envelope = JSONObject(bytes.toString(Charsets.UTF_8))
        check(envelope.getString("candidate_commit") == candidate) { "Candidate is not the sealed revision" }
        val cases = envelope.getJSONArray("cases").objects()
        check(cases.size == 120 && cases.map { it.getString("id") }.toSet().size == 120)
        val sources = setOf("screenshot", "notification", "sms", "voice")
        check(cases.groupingBy { it.getJSONObject("input").getString("op") }.eachCount() ==
            sources.associateWith { 30 })
        val overall = Tally()
        val groups = sources.associateWith { Tally() }
        for (case in cases) {
            val input = case.getJSONObject("input")
            val op = input.getString("op")
            val expected = case.getJSONObject("expected")
            val tallies = listOf(overall, groups.getValue(op))
            val positive = expected.getBoolean("is_bill")
            val shouldAuto = op == "screenshot" && expected.optString("expected_action") == "AUTO_BOOK"
            for (t in tallies) {
                t.count++
                if (positive) t.positives++ else t.negatives++
                if (shouldAuto) t.autoEligible++
            }
            val actual = try {
                if (op == "screenshot") CaptureEval.evaluate(op, input) else LedgerEval.evaluate(op, input)
            } catch (_: Exception) {
                tallies.forEach { it.errors++ }
                continue
            } catch (_: LinkageError) {
                tallies.forEach { it.errors++ }
                continue
            }
            val match = expected.keys().asSequence().all { key ->
                val e = expected.get(key)
                val v = actual.opt(key)
                if (e is Number && v is Number) e.toLong() == v.toLong() else e == v
            }
            // The independent author used REFUND/TRANSFER in a direction field.
            // Preserve raw exact-match scores, additionally score those values
            // as transaction kinds (not cash-flow direction) when observable.
            val semanticMatch = expected.keys().asSequence().all { key ->
                val e = expected.get(key)
                val v = actual.opt(key)
                if (key == "direction" && op != "voice" && e == "REFUND")
                    actual.optString("semantic_kind") == "REFUND"
                else if (key == "direction" && op != "voice" && e == "TRANSFER")
                    actual.optString("semantic_kind") in setOf("TRANSFER", "WITHDRAWAL")
                else if (e is Number && v is Number) e.toLong() == v.toLong()
                else e == v
            }
            val auto = op == "screenshot" && (actual.optInt("booking_count") > 0 ||
                actual.optJSONArray("observed_routes")?.strings()?.contains("AUTO_BOOK") == true)
            val bookings = actual.optJSONArray("planned_bookings")?.objects().orEmpty()
            val moneyVerified = shouldAuto && expected.optInt("booking_count") == 1 &&
                expected.has("amount_cents") && expected.has("direction") && bookings.isNotEmpty()
            val wrongMoney = moneyVerified && (bookings.size != 1 ||
                bookings.single().optLong("amount_cents", -1L) != expected.getLong("amount_cents") ||
                bookings.single().optString("direction") != expected.getString("direction"))
            for (t in tallies) {
                if (moneyVerified) t.verifiedAuto++
                if (wrongMoney) t.wrongMoneyAuto++
                if (match) t.passed++
                if (semanticMatch) t.semanticPassed++
                if (positive && actual.optBoolean("is_bill")) t.recognizedPositive++
                if (!positive && actual.optBoolean("is_bill")) t.falseRecognition++
                if (shouldAuto && match && auto) t.correctAuto++
                if (!positive && auto) t.fatalNegativeAuto++
                if (auto && !shouldAuto) t.forbiddenAuto++
            }
        }
        val report = JSONObject().put("schema_version", 1)
            .put("candidate_commit", candidate).put("manifest_sha256", hash)
            .put("author_sha256", envelope.getString("author_sha256"))
            .put("families", envelope.getInt("families"))
            .put("overall", overall.json())
            .put("sources", JSONObject().also { o -> groups.toSortedMap().forEach { (k,v) -> o.put(k,v.json()) } })
        output.parentFile.mkdirs()
        output.writeText(report.toString(2) + "\n", Charsets.UTF_8)
        // No hard-coded target percentage: safety is mandatory; score and recall are measured.
        check(overall.errors == 0 && overall.fatalNegativeAuto == 0 && overall.forbiddenAuto == 0 && overall.wrongMoneyAuto == 0) {
            "Blind safety/coverage gate failed; inspect aggregate report only"
        }
    }
}
