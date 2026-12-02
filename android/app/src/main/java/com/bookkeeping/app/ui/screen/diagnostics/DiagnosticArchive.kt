package com.bookkeeping.app.ui.screen.diagnostics

import com.bookkeeping.app.data.diagnostics.DiagnosticScreenshotStore
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds the export archive.
 *
 * With screenshots off the export stays exactly what it was — one `.txt` written
 * by the caller. With screenshots on this writes a single zip:
 *
 * ```
 * 清衡诊断日志-20261202-1802.txt
 * screenshots/shot_<attemptId>.jpg
 * ```
 *
 * The archive is created from files that already exist on disk, so a caller can
 * hand over exactly the manifest it printed in the txt. An attempt whose picture
 * vanished between formatting and zipping is dropped from *both* — [build]
 * returns the entries it actually wrote so the caller can log the difference
 * instead of shipping a txt that points at a missing file.
 *
 * Pure java.util.zip on paths the caller owns; no Android type is touched.
 */
object DiagnosticArchive {

    const val TEXT_ENTRY_NAME_FALLBACK = "diagnostics.txt"
    const val SCREENSHOT_DIR = "screenshots"

    data class Result(
        val archive: File?,
        /** Entry names actually written, in archive order. */
        val entries: List<String>,
        /** Attempt ids whose picture could not be read and were therefore omitted. */
        val missingShots: List<String>,
        val error: String? = null,
    ) {
        val ok: Boolean get() = archive != null && error == null
    }

    /**
     * Write [targetZip] containing [textFileName] with [text] and every readable
     * picture of [shotAttemptIds].
     *
     * Returns [Result.archive] null on failure rather than throwing: an export is
     * a user-facing action and the screen shows a retry notice instead.
     */
    fun build(
        targetZip: File,
        textFileName: String,
        text: String,
        filesDir: File,
        shotAttemptIds: Collection<String>,
    ): Result {
        val entries = mutableListOf<String>()
        val missing = mutableListOf<String>()
        return try {
            targetZip.parentFile?.mkdirs()
            ZipOutputStream(targetZip.outputStream().buffered()).use { zip ->
                val textName = textFileName.ifBlank { TEXT_ENTRY_NAME_FALLBACK }
                zip.putNextEntry(ZipEntry(textName))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                entries += textName

                shotAttemptIds.sorted().forEach { attemptId ->
                    val source = DiagnosticScreenshotStore.read(filesDir, attemptId)
                    if (source == null) {
                        missing += attemptId
                        return@forEach
                    }
                    val entryName = "$SCREENSHOT_DIR/${DiagnosticScreenshotStore.fileName(attemptId)}"
                    zip.putNextEntry(ZipEntry(entryName))
                    source.inputStream().buffered().use { input -> input.copyTo(zip) }
                    zip.closeEntry()
                    entries += entryName
                }
            }
            Result(archive = targetZip.takeIf { it.isFile && it.length() > 0L }, entries, missing)
        } catch (failure: Exception) {
            targetZip.delete()
            Result(archive = null, entries = emptyList(), missingShots = missing, error = failure.message)
        }
    }

    /**
     * The archive name: the txt name with a `.zip` extension.
     *
     * `清衡诊断日志-20261202-1802.txt` becomes `清衡诊断日志-20261202-1802.zip`, so a
     * developer receiving both can tell they belong to the same export.
     */
    fun archiveNameFor(textFileName: String): String =
        textFileName.substringBeforeLast('.', textFileName) + ".zip"

    /** The MIME type a share sheet needs for the archive vs the plain text file. */
    fun mimeTypeFor(fileName: String): String =
        if (fileName.endsWith(".zip", ignoreCase = true)) "application/zip" else "text/plain"
}
