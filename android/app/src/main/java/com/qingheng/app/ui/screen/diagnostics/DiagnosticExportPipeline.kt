package com.qingheng.app.ui.screen.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.qingheng.app.data.diagnostics.DiagnosticScreenshotPolicy
import com.qingheng.app.data.diagnostics.DiagnosticScreenshotStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One prepared export: the txt, the attempts it may carry pictures for, and the name.
 *
 * Shared by the diagnostics page and the help drawer so both entries promise the
 * same artifact for the same switch state.
 */
internal data class PreparedExport(
    val text: String,
    val fileName: String,
    /** Empty when the screenshot switch is off — then the export stays a plain txt. */
    val shotAttemptIds: Set<String>,
    /**
     * How many pictures exist for this export *regardless of the switch*.
     *
     * The upload button needs this: it must stay a plain txt, but the user still
     * has to be told that pictures exist and where to send them.
     */
    val availableShotCount: Int,
) {
    val withShots: Boolean get() = shotAttemptIds.isNotEmpty()
}

/**
 * Build the export once, for every send/save/share button.
 *
 * Eligibility comes from the rows ([DiagnosticScreenshotPolicy]) *and* the
 * switch: with the switch off the set is empty, which is what keeps the txt a
 * plain txt and the archive a single file. The pictures are also pruned here so
 * an export never ships a picture that outlived its window.
 */
internal suspend fun prepareExport(
    context: Context,
    viewModel: TransactionDiagnosticsViewModel,
    exportAll: Boolean,
    channelFilter: DiagnosticChannelFilter,
    outcomeFilter: DiagnosticOutcomeFilter,
    query: String,
    includeRawText: Boolean,
    includeScreenshot: Boolean,
): PreparedExport = withContext(Dispatchers.IO) {
    val events = viewModel.loadEventsForExport(exportAll = exportAll)
    val ledgerDupCount = viewModel.countLedgerPossibleDuplicates()
    val meta = DiagnosticExportFormatter.collectMeta(
        context = context,
        selectedTransactionId = null,
        query = query,
        channelFilter = channelFilter,
        outcomeFilter = outcomeFilter,
        exportAll = exportAll,
        ledgerPossibleDuplicateCount = ledgerDupCount,
    )
    val filesDir = context.applicationContext.filesDir
    // Prune first: the manifest must list only what the archive can hold.
    runCatching { DiagnosticScreenshotStore.prune(filesDir) }
    val available = DiagnosticScreenshotPolicy.eligible(events)
        .filterTo(LinkedHashSet()) { DiagnosticScreenshotStore.read(filesDir, it) != null }
    // The switch decides what the txt promises; existence decides what exists.
    val shots = if (includeScreenshot) available else emptySet()
    val result = DiagnosticExportFormatter.formatWithReport(
        meta = meta,
        eventsNewestFirst = events,
        includeRawText = includeRawText,
        shotAttemptIds = shots,
    )
    PreparedExport(
        text = result.text,
        fileName = DiagnosticExportFormatter.defaultFileName(),
        shotAttemptIds = shots,
        availableShotCount = available.size,
    )
}

/**
 * Hand [prepared] to the system chooser: a zip when pictures are included,
 * otherwise the plain txt. Returns false when the artifact could not be built.
 */
internal suspend fun sharePreparedExport(
    context: Context,
    prepared: PreparedExport,
    chooserTitle: String,
): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        val shareFile = buildShareFile(context, prepared)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.updates",
            shareFile,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = DiagnosticArchive.mimeTypeFor(shareFile.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, shareFile.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, chooserTitle))
        true
    }.getOrDefault(false)
}

private fun buildShareFile(context: Context, prepared: PreparedExport): File {
    val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
    if (!prepared.withShots) {
        return File(dir, prepared.fileName).apply { writeText(prepared.text, Charsets.UTF_8) }
    }
    val zip = File(dir, DiagnosticArchive.archiveNameFor(prepared.fileName))
    val result = DiagnosticArchive.build(
        targetZip = zip,
        textFileName = prepared.fileName,
        text = prepared.text,
        filesDir = context.applicationContext.filesDir,
        shotAttemptIds = prepared.shotAttemptIds,
    )
    return result.archive ?: error(result.error ?: "archive failed")
}
