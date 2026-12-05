package com.qingheng.app.ui.screen.diagnostics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.qingheng.app.data.diagnostics.DiagnosticScreenshotStore
import com.qingheng.app.notification.capture.CaptureCandidateStore
import java.io.File
import java.io.FileOutputStream

/**
 * One screenshot ready to upload: [file] is the compressed copy, [bytes] its
 * size after compression, so the summary the user sees matches the package.
 */
data class FeedbackAttachment(
    val file: File,
    val attemptId: String,
    val bytes: Long,
    val capturedAtMs: Long,
    val source: String,
)

/**
 * Collects the screenshots a feedback report carries, from the two places the
 * app already keeps them for its own use - the recognised candidate pages
 * (page_capture/) and failure-page shots (diagnostics/shots/) - never from the
 * user's photo library.
 */
object FeedbackAttachmentCollector {
    const val WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1_000L
    const val SOURCE_PAGE_CAPTURE = "page_capture"
    const val SOURCE_DIAGNOSTIC = "diagnostics"
    private const val CACHE_DIRECTORY = "feedback_attachments"

    /**
     * How many screenshots exist in the 7-day window. Shares [sources] with
     * [collect], so the summary line cannot drift from what is sent.
     */
    fun availableCount(context: Context, nowMs: Long): Int = sources(context, nowMs).size

    /**
     * Compress and select screenshots newest-first until the package budget is
     * reached. [reservedBytes] is the room the log payload and framing need;
     * the result plus that reserve never exceeds the 7.5 MiB client cap.
     */
    fun collect(
        context: Context,
        nowMs: Long,
        reservedBytes: Long = 0L,
    ): List<FeedbackAttachment> {
        val appContext = context.applicationContext
        val cacheDir = File(appContext.cacheDir, CACHE_DIRECTORY).apply {
            runCatching { deleteRecursively() }
            mkdirs()
        }
        val compressed = HashMap<String, File>()
        val budget = FeedbackAttachmentPlanner.attachmentBudget(reservedBytes)
        val planned = FeedbackAttachmentPlanner.select(sources(appContext, nowMs), budget) { shot ->
            val target = File(cacheDir, FeedbackAttachmentPlanner.safeName(shot.attemptId) + ".jpg")
            val bytes = compressInto(shot.file, target)
            if (bytes != null) compressed[shot.attemptId] = target
            bytes
        }
        return planned.mapNotNull { attachment ->
            val file = compressed[attachment.source.attemptId] ?: return@mapNotNull null
            FeedbackAttachment(
                file = file,
                attemptId = attachment.source.attemptId,
                bytes = attachment.bytes,
                capturedAtMs = attachment.source.capturedAtMs,
                source = attachment.source.source,
            )
        }
    }

    private fun sources(context: Context, nowMs: Long): List<FeedbackShotSource> {
        val since = nowMs - WINDOW_MS
        val shots = ArrayList<FeedbackShotSource>()
        val linkedAttempts = HashSet<String>()
        // Only the app's own page_capture/ directory counts; a candidate whose
        // screenshot lives anywhere else (an older intake path, an import) is
        // left out so the package can never carry a library image.
        val pageCaptureRoot = File(context.filesDir, "page_capture").canonicalPath
        val candidates = runCatching { CaptureCandidateStore(context).latest() }.getOrDefault(emptyList())
        for (candidate in candidates) {
            if (candidate.capturedAtMs < since) continue
            val path = candidate.screenshotPath ?: continue
            val file = File(path)
            if (!file.isFile || file.length() <= 0L) continue
            if (!file.canonicalPath.startsWith(pageCaptureRoot + File.separator)) continue
            candidate.diagnosticAttemptId?.let(linkedAttempts::add)
            shots.add(
                FeedbackShotSource(
                    file = file,
                    attemptId = candidate.candidateId,
                    capturedAtMs = candidate.capturedAtMs,
                    source = SOURCE_PAGE_CAPTURE,
                ),
            )
        }
        val filesDir = context.filesDir
        val attempts = runCatching { DiagnosticScreenshotStore.attempts(filesDir) }.getOrDefault(emptySet())
        for (attemptId in attempts) {
            // A page already carried by its candidate is not sent twice.
            if (attemptId in linkedAttempts) continue
            val file = DiagnosticScreenshotStore.file(filesDir, attemptId)
            if (!file.isFile || file.length() <= 0L) continue
            val modified = file.lastModified()
            if (modified in 1 until since) continue
            shots.add(
                FeedbackShotSource(
                    file = file,
                    attemptId = attemptId,
                    capturedAtMs = modified.takeIf { it > 0L } ?: nowMs,
                    source = SOURCE_DIAGNOSTIC,
                ),
            )
        }
        return FeedbackAttachmentPlanner.dedupe(shots)
    }

    private fun compressInto(source: File, target: File): Long? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
        }
        val decoded = BitmapFactory.decodeFile(source.absolutePath, options) ?: return null
        val scaled = fitLongestEdge(decoded)
        return try {
            val written = FileOutputStream(target).use { output ->
                scaled.compress(Bitmap.CompressFormat.JPEG, FeedbackAttachmentPlanner.JPEG_QUALITY, output)
            }
            if (!written) return null
            target.length().takeIf { it > 0L }
        } finally {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        var longest = maxOf(width, height)
        while (longest / 2 >= FeedbackAttachmentPlanner.MAX_EDGE_PX) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    private fun fitLongestEdge(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= FeedbackAttachmentPlanner.MAX_EDGE_PX) return bitmap
        val ratio = FeedbackAttachmentPlanner.MAX_EDGE_PX.toFloat() / longest
        val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }
}
