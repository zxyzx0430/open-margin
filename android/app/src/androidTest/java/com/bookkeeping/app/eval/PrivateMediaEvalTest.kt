package com.bookkeeping.app.eval

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bookkeeping.app.BuildConfig
import com.bookkeeping.app.capture.screenshot.IntakeSource
import com.bookkeeping.app.capture.screenshot.ScreenshotImportPipeline
import com.bookkeeping.app.capture.screenshot.ScreenshotIntakeRequest
import com.bookkeeping.app.capture.screenshot.TextBlock
import com.bookkeeping.app.ocr.PaddleOcrEngine
import com.bookkeeping.app.voice.VoiceTransactionParser
import com.bookkeeping.app.voice.asr.AsrEvent
import com.bookkeeping.app.voice.asr.SherpaStreamingAsrEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.TimeZone
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateMediaEvalTest {
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")
    private var timestamp = 1795064400000L
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun evaluateStagedAsset() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("openMarginPrivateEval") == "true")
        val staging = File(context.cacheDir, "open-margin-private-eval")
        val outcome = try {
            val spec = JSONObject(File(staging, "case.json").readText())
            val input = File(staging, "source.bin")
            val expected = spec.getJSONObject("expected")
            when (spec.getString("mode")) {
                "ocr" -> ocr(input, spec, expected)
                "asr" -> asr(input, spec, expected)
                else -> error("Unknown input mode")
            }.put("status", "executed")
        } catch (e: Exception) {
            JSONObject().put("status", "error").put("error", e.javaClass.simpleName)
        } catch (e: LinkageError) {
            JSONObject().put("status", "error").put("error", e.javaClass.simpleName)
        }
        File(staging, "observation.json").writeText(outcome.put("version", BuildConfig.VERSION_NAME).toString())
    }

    // Observational lane: no oracle is fabricated for unlabelled real media.
    @Test
    fun observePrivateBatch() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("openMarginPrivateBatch") == "true")
        val staging = File(context.cacheDir, "open-margin-private-batch")
        val cases = org.json.JSONArray(File(staging, "manifest.json").readText())
        val output = File(staging, "observations.jsonl")
        check(!output.exists())
        for (i in 0 until cases.length()) {
            val spec = cases.getJSONObject(i)
            val id = spec.getString("id")
            require(Regex("[a-z]+-[0-9]{3}").matches(id))
            timestamp = spec.getLong("captured_at_ms")
            val started = android.os.SystemClock.elapsedRealtime()
            val row = try {
                val input = File(staging, "$id.bin")
                when (spec.getString("mode")) {
                    "ocr" -> ocr(input, spec, JSONObject())
                    "asr" -> asr(input, spec, JSONObject())
                    else -> error("unknown mode")
                }.put("status", "executed")
            } catch(e: Exception) {
                JSONObject().put("status", "error").put("error",e.javaClass.simpleName)
            } catch(e: LinkageError) {
                JSONObject().put("status", "error").put("error",e.javaClass.simpleName)
            }
            row.put("id",id).put("mode",spec.getString("mode")).put("origin",spec.getString("origin"))
                .put("duration_ms",android.os.SystemClock.elapsedRealtime()-started)
                .put("version",BuildConfig.VERSION_NAME)
            output.appendText(row.toString()+"\n",Charsets.UTF_8)
        }
    }

    private suspend fun ocr(input: File, spec: JSONObject, expected: JSONObject): JSONObject {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(input.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 28_000_000)
        val bitmap = checkNotNull(BitmapFactory.decodeFile(input.path))
        val engine = PaddleOcrEngine(context)
        val recognized = try {
            engine.recognize(bitmap)
        } finally {
            bitmap.recycle()
            engine.close()
        }
        check(recognized.error == null) { "OCR engine unavailable" }
        val blocks = recognized.lines.map { line ->
            val rect = line.bounds
            if (rect == null) TextBlock(line.text) else TextBlock(line.text, rect.left, rect.top, rect.right, rect.bottom)
        }
        val textResult = spec.optJSONArray("reference")?.let { lines ->
            route((0 until lines.length()).map { index ->
                val line = lines.getJSONObject(index)
                val box = line.getJSONArray("bounds")
                TextBlock(line.getString("text"), box.getInt(0), box.getInt(1), box.getInt(2), box.getInt(3))
            })
        }
        if (spec.optBoolean("unscored")) return JSONObject().put("engine","paddle")
            .put("observed",route(blocks)).put("line_count",blocks.size)
        return comparison("paddle", expected, route(blocks), textResult)
    }

    private fun route(lines: List<TextBlock>): JSONObject {
        val request = ScreenshotIntakeRequest(IntakeSource.SHARE, "content://private-eval/asset", "image/png", timestamp)
        val plan = ScreenshotImportPipeline.plan(request, lines, emptyList(), timeZone = zone)
        val first = plan.decisions.firstOrNull()
        val action = first?.action?.name ?: "IGNORE"
        return JSONObject().put("is_bill", plan.decisions.any { it.action.name != "IGNORE" }).put("expected_action", action)
            .put("amount_cents", first?.draft?.amountCents).put("direction", first?.draft?.direction)
            .put("merchant", first?.draft?.merchantCandidates?.firstOrNull()).put("account", first?.draft?.account)
            .put("occurred_date", date(first?.draft?.eventTimeMs))
            .put("decisions",org.json.JSONArray(plan.decisions.map { d ->
                JSONObject().put("action",d.action.name).put("amount_cents",d.draft.amountCents)
                    .put("direction",d.draft.direction).put("kind",d.draft.kind)
            }))
            .put("booking_count",plan.bookings.size)
            .put("planned_bookings",org.json.JSONArray(plan.bookings.map { b ->
                val candidate=com.bookkeeping.app.capture.screenshot.ScreenshotCandidateFactory.create(
                    b, IntakeSource.SHARE, timestamp, "private-eval")
                val merchant=candidate.merchantCandidates.firstOrNull().orEmpty()
                val mapping=com.bookkeeping.app.ui.screen.capture.CaptureReviewMapping
                val entity=mapping.toTransactionEntity(candidate,merchant,
                    mapping.classificationFor(candidate,merchant,merchant).category)
                JSONObject().put("amount_cents",entity.amountCents).put("direction",entity.type)
                    .put("currency",entity.currency)
            }))
    }

    private suspend fun asr(input: File, spec: JSONObject, expected: JSONObject): JSONObject = coroutineScope {
        val pcm = ByteBuffer.wrap(input.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = ShortArray(pcm.remaining())
        pcm.get(samples)
        val engine = SherpaStreamingAsrEngine(context, captureFromMicrophone = false)
        try {
            engine.prepare().getOrThrow()
            val session = checkNotNull(engine.startSession(spec.getString("language")))
            val final = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(90_000) {
                    engine.events.first { event ->
                        event is AsrEvent.Final && event.sessionId == session ||
                            event is AsrEvent.Error && event.sessionId == session
                    }
                }
            }
            // Two queue entries keep the bounded decoder queue from dropping frames.
            engine.acceptAudio(samples, 16_000)
            engine.finishInput()
            val recognized = final.await() as? AsrEvent.Final ?: error("ASR engine failed")
            if (spec.optBoolean("unscored")) return@coroutineScope JSONObject().put("engine","sherpa-onnx")
                .put("observed",parseVoice(recognized.text)).put("transcript_length",recognized.text.length)
            val reference = if (spec.isNull("reference")) null else parseVoice(spec.getString("reference"))
            comparison("sherpa-onnx", expected, parseVoice(recognized.text), reference)
        } finally {
            engine.close()
        }
    }

    private fun parseVoice(text: String): JSONObject {
        val draft = VoiceTransactionParser.parse(text, timestamp, zone)
        return JSONObject().put("is_bill", (draft.amountCents ?: 0) > 0)
            .put("amount_cents", draft.amountCents).put("direction", draft.type.name)
            .put("merchant", draft.merchant).put("account", draft.account)
            .put("occurred_date", date(draft.occurredAtMs?.takeIf { draft.dateKnown }))
    }

    private fun date(ms: Long?) = ms?.let { Instant.ofEpochMilli(it).atZone(zone.toZoneId()).toLocalDate().toString() }

    private fun comparison(engine: String, expected: JSONObject, media: JSONObject, text: JSONObject?): JSONObject {
        fun matches(actual: JSONObject) = expected.keys().asSequence().all { key ->
            // JSON numbers can be represented as Int or Long on the device.
            val label = expected.get(key)
            val observed = actual.opt(key)
            if (label is Number && observed is Number) label.toLong() == observed.toLong() else label == observed
        }
        return JSONObject().put("engine", engine).put("media_exact", matches(media))
            .put("text_exact", text?.let(::matches) ?: JSONObject.NULL)
    }
}
