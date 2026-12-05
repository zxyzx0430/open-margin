package com.qingheng.app.ui.screen.diagnostics

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

data class FeedbackUploadResult(
    val ok: Boolean,
    val feedbackId: String? = null,
    val errorMessage: String? = null,
    val errorCode: String? = null,
)

object DiagnosticFeedbackUploader {
    const val DEFAULT_ENDPOINT = "https://zxyzx.me/open-margin/feedback/upload"
    const val MAX_LOG_UTF8_BYTES = 1_800_000
    /** The server answers an oversized package with this code, not a plain 413. */
    const val ERROR_PAYLOAD_TOO_LARGE = "payload_too_large"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val SHOTS_FIELD = "shots"
    private const val PAYLOAD_FIELD = "payload"

    internal fun buildPayloadJson(
        logText: String,
        description: String,
        contact: String,
        appVersion: String,
        versionCode: Int,
        deviceModel: String,
        androidVersion: String,
        fileName: String,
    ): String {
        val safeLog = truncateUtf8(logText, MAX_LOG_UTF8_BYTES)
        return JSONObject().apply {
            put("log_text", safeLog)
            put("description", description.trim().take(2000))
            put("contact", contact.trim().take(200))
            put("app_version", appVersion.trim())
            put("version_code", versionCode)
            put("device_model", deviceModel.trim())
            put("android_version", androidVersion.trim())
            put("file_name", fileName.trim())
        }.toString()
    }

    internal fun parseResponse(statusCode: Int, body: String): FeedbackUploadResult {
        if (statusCode !in 200..299) {
            val code = runCatching { JSONObject(body).optString("error") }.getOrNull()
                ?.takeIf { it.isNotBlank() }
            return FeedbackUploadResult(
                ok = false,
                errorMessage = code ?: "HTTP $statusCode",
                errorCode = code,
            )
        }
        return try {
            val json = JSONObject(body)
            val ok = json.optBoolean("ok", false)
            val feedbackId = json.optString("feedback_id").takeIf { it.isNotBlank() }
            if (ok) {
                FeedbackUploadResult(ok = true, feedbackId = feedbackId)
            } else {
                val error = json.optString("error").takeIf { it.isNotBlank() }
                FeedbackUploadResult(ok = false, errorMessage = error ?: "upload rejected", errorCode = error)
            }
        } catch (failure: Exception) {
            FeedbackUploadResult(ok = false, errorMessage = failure.message ?: "invalid response")
        }
    }

    fun upload(
        logText: String,
        description: String,
        contact: String,
        appVersion: String,
        versionCode: Int,
        deviceModel: String,
        androidVersion: String,
        fileName: String,
        endpoint: String = DEFAULT_ENDPOINT,
    ): FeedbackUploadResult {
        val payload = buildPayloadJson(
            logText = logText,
            description = description,
            contact = contact,
            appVersion = appVersion,
            versionCode = versionCode,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            fileName = fileName,
        )
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            parseResponse(code, body)
        } catch (failure: IOException) {
            FeedbackUploadResult(ok = false, errorMessage = failure.message ?: "network error")
        } catch (failure: Exception) {
            FeedbackUploadResult(ok = false, errorMessage = failure.message ?: "upload error")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Uploads the payload plus screenshots as multipart/form-data.
     *
     * The total length is known before the first byte goes out, so the body is
     * streamed with a fixed length instead of being copied into memory; the
     * package the user was shown is the package that is sent.
     */
    fun uploadWithAttachments(
        payloadJson: String,
        attachments: List<FeedbackAttachment>,
        endpoint: String = DEFAULT_ENDPOINT,
    ): FeedbackUploadResult {
        val bundle = buildMultipartPackage(payloadJson, attachments)
        val boundary = bundle.boundary
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
            }
            conn.setFixedLengthStreamingMode(bundle.totalBytes)
            BufferedOutputStream(conn.outputStream, 64 * 1024).use { output ->
                output.write(bundle.payloadHeader)
                output.write(bundle.payloadBytes)
                output.write(CRLF)
                for ((attachment, header) in bundle.shots) {
                    output.write(header)
                    attachment.file.inputStream().use { it.copyTo(output, 64 * 1024) }
                    output.write(CRLF)
                }
                output.write(bundle.closing)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            parseResponse(code, body)
        } catch (failure: IOException) {
            FeedbackUploadResult(ok = false, errorMessage = failure.message ?: "network error")
        } catch (failure: Exception) {
            FeedbackUploadResult(ok = false, errorMessage = failure.message ?: "upload error")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * The exact byte layout of the request. Kept separate so the fixed length
     * can be checked on the JVM: a length that disagrees with what is written
     * stalls the request instead of failing it.
     */
    internal data class MultipartPackage(
        val boundary: String,
        val payloadHeader: ByteArray,
        val payloadBytes: ByteArray,
        val shots: List<Pair<FeedbackAttachment, ByteArray>>,
        val closing: ByteArray,
    ) {
        val totalBytes: Long = payloadHeader.size + payloadBytes.size + CRLF.size +
            shots.sumOf { (attachment, header) -> header.size + attachment.file.length() + CRLF.size } +
            closing.size
    }

    internal fun buildMultipartPackage(
        payloadJson: String,
        attachments: List<FeedbackAttachment>,
        boundary: String = "----OpenMarginFeedback" + randomBoundaryToken(),
    ): MultipartPackage = MultipartPackage(
        boundary = boundary,
        payloadHeader = partHeader(boundary, PAYLOAD_FIELD, fileName = null).toByteArray(Charsets.UTF_8),
        payloadBytes = payloadJson.toByteArray(Charsets.UTF_8),
        shots = attachments
            .filter { it.file.isFile && it.file.length() > 0L }
            .map { attachment ->
                attachment to partHeader(boundary, SHOTS_FIELD, attachment.file.name).toByteArray(Charsets.UTF_8)
            },
        closing = "--$boundary--\r\n".toByteArray(Charsets.UTF_8),
    )

    private val CRLF = "\r\n".toByteArray(Charsets.UTF_8)

    private fun partHeader(boundary: String, field: String, fileName: String?): String {
        val disposition = if (fileName == null) {
            "Content-Disposition: form-data; name=\"$field\"\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n\r\n"
        } else {
            "Content-Disposition: form-data; name=\"$field\"; filename=\"$fileName\"\r\n" +
                "Content-Type: image/jpeg\r\n\r\n"
        }
        return "--$boundary\r\n$disposition"
    }

    private fun randomBoundaryToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        if (raw.size <= maxBytes) return text
        val suffix = "\n\n...[truncated to fit 1.8MB limit]..."
        val limit = (maxBytes - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
        var end = limit
        while (end > 0 && (raw[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return String(raw, 0, end, Charsets.UTF_8) + suffix
    }
}
