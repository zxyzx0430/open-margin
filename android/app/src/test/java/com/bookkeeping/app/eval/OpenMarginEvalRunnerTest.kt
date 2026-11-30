package com.bookkeeping.app.eval

import com.bookkeeping.app.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

internal const val EVAL_TIME = 1795064400000L
internal val evalZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

internal fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
internal fun JSONArray.strings() = (0 until length()).map(::getString)
internal fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
internal fun JSONObject.addDate(time: Long?) {
    if (time != null) put("occurred_date", Instant.ofEpochMilli(time).atZone(ZoneId.of(evalZone.id)).toLocalDate().toString())
}

class OpenMarginEvalRunnerTest {
    @Test
    fun evaluatePublicCases() {
        val output = File(requireNotNull(System.getProperty("openMargin.eval.out"))).absoluteFile
        val dataset = File(requireNotNull(System.getProperty("openMargin.eval.datasets")))
        val inputs = dataset.listFiles { file -> file.extension == "jsonl" && file.name.take(2) in "01".."07" }
            .orEmpty().sortedBy { it.name }
        require(inputs.size == 7)
        val digest = MessageDigest.getInstance("SHA-256")
        val rows = JSONArray()
        for (file in inputs) {
            val content = file.readText().replace("\r\n", "\n")
            digest.update(content.toByteArray(Charsets.UTF_8))
            for (line in content.lineSequence().filter { it.isNotBlank() }) {
                val case = JSONObject(line)
                if (case.getString("owner") == "android") rows.put(runCase(case))
            }
        }
        check(rows.length() == 505)
        val report = JSONObject()
            .put("schema_version", 1)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("commit", requireNotNull(System.getProperty("openMargin.eval.commit")))
            .put("dataset_sha256", digest.digest().joinToString("") { "%02x".format(it) })
            .put("environment", JSONObject().put("java", System.getProperty("java.version"))
                .put("os", System.getProperty("os.name")).put("timezone", evalZone.id))
            .put("results", rows)
        output.parentFile.mkdirs()
        val staged = Files.createTempFile(output.parentFile.toPath(), "android-eval-", ".tmp")
        try {
            Files.write(staged, (report.toString(2) + "\n").toByteArray(Charsets.UTF_8))
            Files.move(staged, output.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staged)
        }
    }

    private fun runCase(case: JSONObject): JSONObject {
        val input = case.getJSONObject("input")
        val op = input.getString("op")
        val start = System.nanoTime()
        val row = JSONObject().put("id", case.getString("id")).put("subset", case.getString("subset"))
            .put("split", case.getString("split")).put("source", op).put("engine", "android-jvm/$op")
            .put("expected", case.getJSONObject("expected"))
        try {
            val actual = when (case.getString("subset")) {
                "01", "02" -> CaptureEval.evaluate(op, input)
                "03", "04", "05", "06", "07" -> LedgerEval.evaluate(op, input)
                else -> throw UnsupportedOperationException("Unknown Android evaluation subset")
            }
            row.put("actual", actual).put("status", "executed").put("error", JSONObject.NULL)
        } catch (e: Exception) {
            val message = if (e is UnsupportedOperationException) e.message else "$op raised " + e.javaClass.simpleName
            row.put("status", "error").put("error", message).put("actual", JSONObject())
        } catch (e: LinkageError) {
            row.put("status", "error").put("error", "$op raised " + e.javaClass.simpleName).put("actual", JSONObject())
        }
        return row.put("duration_ms", (System.nanoTime() - start) / 1_000_000.0)
    }
}
