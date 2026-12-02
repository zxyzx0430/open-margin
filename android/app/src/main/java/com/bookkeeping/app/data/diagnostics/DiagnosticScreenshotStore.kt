package com.bookkeeping.app.data.diagnostics

import com.bookkeeping.app.data.local.entity.TransactionDiagnosticEventEntity
import java.io.File
import java.util.Locale

/**
 * On-disk storage for the failure-page screenshot of one capture attempt.
 *
 * Only the bitmap of a page that ended with **zero cards** (or a capture that
 * failed outright) is ever written, so a successful capture never leaves a
 * picture of the user's balance or order number on disk. The picture is
 * app-private, named after the attempt so the exported txt can point at it, and
 * pruned by the same 7-day window as the diagnostic rows plus a hard cap of
 * [MAX_FILES] pictures.
 *
 * Retention lives here rather than in Room because the bytes are not in the
 * database: [prune] deletes files that outlived the window and the oldest files
 * above the cap, so a burst of failures cannot fill the disk.
 *
 * Pure java.io on a directory the caller passes in, so every rule is unit tested
 * without an Android context.
 */
object DiagnosticScreenshotStore {
    /** Longest edge of the stored JPEG; the OCR text is what matters, not resolution. */
    const val MAX_EDGE_PX = 720

    /** JPEG quality: small enough to zip 20 of them, sharp enough to read a page. */
    const val JPEG_QUALITY = 70

    /** Hard cap on stored pictures. */
    const val MAX_FILES = 20

    /** Same window as [TransactionDiagnosticRetention]. */
    const val RETENTION_MS: Long = TransactionDiagnosticRetention.RETENTION_MS

    private const val DAY_MS = 24L * 60L * 60L * 1_000L
    private const val DIRECTORY = "diagnostics/shots"
    private const val PREFIX = "shot_"
    private const val SUFFIX = ".jpg"

    /** The app-private directory, created on first use. */
    fun directory(filesDir: File): File = File(filesDir, DIRECTORY).apply { mkdirs() }

    /** `shot_<attemptId>.jpg`; exactly the string the exported txt prints. */
    fun fileName(attemptId: String): String = "$PREFIX$attemptId$SUFFIX"

    fun file(filesDir: File, attemptId: String): File = File(directory(filesDir), fileName(attemptId))

    /**
     * Store a failure screenshot and prune. Returns the file when it was written.
     *
     * [jpeg] arrives already compressed: the capture service owns the bitmap, so
     * this object stays pure file I/O and is testable with a handful of bytes.
     */
    fun save(filesDir: File, attemptId: String, jpeg: ByteArray, nowMs: Long): File? {
        if (jpeg.isEmpty()) return null
        val target = file(filesDir, attemptId)
        return try {
            target.parentFile?.mkdirs()
            target.writeBytes(jpeg)
            // The name must stay `shot_<attemptId>.jpg`, so recency comes from
            // the file's own mtime rather than a timestamp in the name.
            target.setLastModified(nowMs)
            prune(filesDir, nowMs)
            target.takeIf { it.isFile }
        } catch (_: Exception) {
            target.delete()
            null
        }
    }

    /** Attempt ids that currently have a stored picture. */
    fun attempts(filesDir: File): Set<String> =
        listFiles(filesDir).mapTo(LinkedHashSet()) { attemptIdOf(it.name) }

    fun read(filesDir: File, attemptId: String): File? =
        file(filesDir, attemptId).takeIf { it.isFile && it.length() > 0L }

    /**
     * Delete expired pictures, then the oldest ones above [MAX_FILES].
     *
     * Runs on every save and again at export, so no scheduled job is needed.
     * Returns how many files were removed.
     */
    fun prune(filesDir: File, nowMs: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMs - RETENTION_MS
        var removed = 0
        val alive = mutableListOf<File>()
        listFiles(filesDir).forEach { file ->
            if (lastModified(file) < cutoff) {
                if (file.delete()) removed++
            } else {
                alive += file
            }
        }
        if (alive.size > MAX_FILES) {
            alive.sortedBy(::lastModified)
                .take(alive.size - MAX_FILES)
                .forEach { if (it.delete()) removed++ }
        }
        return removed
    }

    /**
     * Copy the pictures of [attemptIds] into [targetDir], skipping any that are
     * missing so the txt manifest can never list a file the archive lacks.
     */
    fun copyInto(filesDir: File, attemptIds: Collection<String>, targetDir: File): List<File> {
        if (attemptIds.isEmpty()) return emptyList()
        targetDir.mkdirs()
        return attemptIds.sorted().mapNotNull { attemptId ->
            val source = read(filesDir, attemptId) ?: return@mapNotNull null
            runCatching { source.copyTo(File(targetDir, fileName(attemptId)), overwrite = true) }
                .getOrNull()
        }
    }

    /** Locale-free one-liner for the export's environment snapshot. */
    fun describe(filesDir: File, nowMs: Long = System.currentTimeMillis()): String {
        val files = listFiles(filesDir)
        val cap = "上限 $MAX_FILES 张 / ${RETENTION_MS / DAY_MS} 天"
        if (files.isEmpty()) return "0 张（$cap）"
        val oldest = files.minOf(::lastModified)
        val days = ((nowMs - oldest) / DAY_MS).coerceAtLeast(0L)
        return String.format(
            Locale.US,
            "%d 张（%s，最早一张 %d 天前）",
            files.size,
            cap,
            days,
        )
    }

    private fun listFiles(filesDir: File): List<File> {
        val dir = File(filesDir, DIRECTORY)
        if (!dir.isDirectory) return emptyList()
        // Only files this object wrote; anything else in the directory is left alone.
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }
            .orEmpty()
    }

    private fun attemptIdOf(name: String): String = name.removePrefix(PREFIX).removeSuffix(SUFFIX)

    private fun lastModified(file: File): Long = file.lastModified().takeIf { it > 0L } ?: 0L
}

/**
 * Which attempts a /export may ship a picture for.
 *
 * Read from the rows themselves: an attempt qualifies only when it ended in a
 * page that produced no card, or a capture that failed outright. A successful
 * capture never qualifies, even if a stale file exists — the whole purpose of
 * the picture is to explain a page the pipeline could not read.
 *
 * This is the export-side filter. The capture service decides what to *write*
 * with its own zero-card branch; both read the same evidence strings.
 */
object DiagnosticScreenshotPolicy {
    private const val STAGE_CAPTURE = "capture"
    private const val STAGE_PARSE = "parse"
    private const val RESULT_WARNING = "warning"
    private const val RESULT_FAILURE = "failure"

    fun eligible(eventsNewestFirst: List<TransactionDiagnosticEventEntity>): Set<String> =
        eventsNewestFirst
            .filter { it.isFailurePage() }
            .mapTo(LinkedHashSet()) { it.attemptId }

    private fun TransactionDiagnosticEventEntity.isFailurePage(): Boolean {
        if (result != RESULT_WARNING && result != RESULT_FAILURE) return false
        if (stage != STAGE_PARSE && stage != STAGE_CAPTURE) return false
        if (outputSummary?.contains("cards=0") == true) return true
        // Prefix match: the OCR detail carries stage 1's appended geometry suffix.
        return details.startsWith("OCR did not identify transaction fields") ||
            details.startsWith("OCR did not identify one completed bill") ||
            details.startsWith("OCR returned no text") ||
            details == "Screenshot capture failed" ||
            details == "Screenshot could not be decoded"
    }
}
