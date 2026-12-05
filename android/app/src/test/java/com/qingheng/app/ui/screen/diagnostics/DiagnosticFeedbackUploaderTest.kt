package com.qingheng.app.ui.screen.diagnostics

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class DiagnosticFeedbackUploaderTest {
    @Test
    fun `buildPayloadJson serializes metadata and truncates oversized logs`() {
        val oversized = "a".repeat(2_000_000)
        val payload = DiagnosticFeedbackUploader.buildPayloadJson(
            logText = oversized,
            description = "  微信支付后出现两笔待确认  ",
            contact = "  测试用户A  ",
            appVersion = "1.47",
            versionCode = 48,
            deviceModel = "Xiaomi 2210132C",
            androidVersion = "Android 16 (API 36)",
            fileName = "diag.txt",
        )
        val json = JSONObject(payload)
        assertEquals("微信支付后出现两笔待确认", json.getString("description"))
        assertEquals("测试用户A", json.getString("contact"))
        assertEquals("1.47", json.getString("app_version"))
        assertEquals(48, json.getInt("version_code"))
        assertTrue(json.getString("log_text").toByteArray(Charsets.UTF_8).size <= 1_800_000)
    }

    @Test
    fun `parseResponse extracts feedback_id on 200 and rejects error status`() {
        val ok = DiagnosticFeedbackUploader.parseResponse(
            200,
            """{"ok":true,"feedback_id":"FB-1124-A1B2"}""",
        )
        assertTrue(ok.ok)
        assertEquals("FB-1124-A1B2", ok.feedbackId)

        val rateLimited = DiagnosticFeedbackUploader.parseResponse(429, """{"ok":false}""")
        assertFalse(rateLimited.ok)
    }

    @Test
    fun `parseResponse keeps the server error code so the drawer can explain the limit`() {
        val tooLarge = DiagnosticFeedbackUploader.parseResponse(
            413,
            """{"ok":false,"error":"payload_too_large"}""",
        )
        assertFalse(tooLarge.ok)
        assertEquals(DiagnosticFeedbackUploader.ERROR_PAYLOAD_TOO_LARGE, tooLarge.errorCode)
        assertEquals("payload_too_large", tooLarge.errorMessage)
    }

    @Test
    fun `multipart package carries one payload part and one part per screenshot`() {
        val first = File.createTempFile("shot_a", ".jpg").apply { writeBytes(ByteArray(1024) { 1 }) }
        val second = File.createTempFile("shot_b", ".jpg").apply { writeBytes(ByteArray(2048) { 2 }) }
        try {
            val bundle = DiagnosticFeedbackUploader.buildMultipartPackage(
                payloadJson = """{"log_text":"hello"}""",
                attachments = listOf(
                    FeedbackAttachment(first, "a", first.length(), 1L, "page_capture"),
                    FeedbackAttachment(second, "b", second.length(), 2L, "diagnostics"),
                ),
                boundary = "----testboundary",
            )

            val body = ByteArrayOutputStream().apply {
                write(bundle.payloadHeader)
                write(bundle.payloadBytes)
                write("\r\n".toByteArray())
                bundle.shots.forEach { (attachment, header) ->
                    write(header)
                    write(attachment.file.readBytes())
                    write("\r\n".toByteArray())
                }
                write(bundle.closing)
            }.toByteArray()

            // A fixed length that disagrees with the bytes written stalls the request.
            assertEquals(body.size.toLong(), bundle.totalBytes)
            val text = String(body, Charsets.ISO_8859_1)
            assertEquals(1, Regex("name=\"payload\"").findAll(text).count())
            assertEquals(2, Regex("name=\"shots\"; filename=").findAll(text).count())
            assertTrue(text.contains("""{"log_text":"hello"}"""))
            assertTrue(text.trimEnd().endsWith("----testboundary--"))
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun `multipart package skips a screenshot file that no longer exists`() {
        val missing = File.createTempFile("shot_gone", ".jpg")
        missing.delete()
        val bundle = DiagnosticFeedbackUploader.buildMultipartPackage(
            payloadJson = """{"log_text":"x"}""",
            attachments = listOf(FeedbackAttachment(missing, "gone", 10L, 1L, "page_capture")),
            boundary = "----testboundary",
        )
        assertTrue(bundle.shots.isEmpty())
        assertEquals(
            bundle.payloadHeader.size + bundle.payloadBytes.size + 2 + bundle.closing.size,
            bundle.totalBytes.toInt(),
        )
    }
}
