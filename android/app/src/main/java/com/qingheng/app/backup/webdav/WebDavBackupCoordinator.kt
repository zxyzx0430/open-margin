package com.qingheng.app.backup.webdav

import android.content.Context
import com.qingheng.app.BuildConfig
import com.qingheng.app.backup.AndroidBackupStorage
import com.qingheng.app.backup.BackupManifest
import com.qingheng.app.backup.BackupPreview
import com.qingheng.app.backup.BackupRestoreOptions
import com.qingheng.app.backup.BackupRestoreResult
import com.qingheng.app.backup.FullBackupManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException

class WebDavBackupCoordinator(
    private val context: Context,
    private val storage: AndroidBackupStorage,
    private val prefs: WebDavPrefs = WebDavPrefs(context),
    private val client: WebDavClient = WebDavClient(),
) {
    private val backupManager = FullBackupManager(
        storage = storage,
        appVersion = BuildConfig.VERSION_NAME,
    )

    suspend fun testConnection(config: WebDavConfig): Int =
        client.testConnection(config)

    suspend fun backupNow(configOverride: WebDavConfig? = null): BackupManifest {
        val snap = prefs.read()
        val config = configOverride ?: WebDavConfig(snap.serverUrl, snap.username, snap.password)
        if (!config.isValid() || config.username.isBlank() || config.password.isBlank()) {
            throw WebDavException(null, "请先填写完整的网盘地址、账号和应用密码")
        }
        val watermark = computeWatermark()
        val out = ByteArrayOutputStream()
        val manifest = backupManager.exportToZip(out, includeEvidence = false)
        val fileName = buildFileName(System.currentTimeMillis())
        client.uploadZipAtomic(config, fileName, out.toByteArray())
        client.pruneOldBackups(config, keepCount = MAX_REMOTE_BACKUPS)
        val now = System.currentTimeMillis()
        prefs.recordBackupOutcome(
            timeMs = now,
            status = "备份成功（${manifest.transactionCount} 笔账单）",
            watermark = watermark,
        )
        return manifest
    }

    suspend fun runAutoBackupIfNeeded(): Boolean {
        val snap = prefs.read()
        if (!snap.autoEnabled || !snap.isConfigured) return false
        val now = System.currentTimeMillis()
        if (isSameDay(snap.lastBackupMs, now)) return false
        val currentWatermark = computeWatermark()
        if (currentWatermark == snap.lastBackupWatermark && snap.lastBackupMs > 0L) {
            return false
        }
        return runCatching {
            backupNow()
            true
        }.getOrElse { err ->
            // 协程取消不是备份失败：不能把进程收尾记成一次「自动备份失败」。
            if (err is CancellationException) throw err
            prefs.recordBackupOutcome(
                timeMs = 0L,
                status = err.message ?: "自动备份失败",
            )
            false
        }
    }

    suspend fun listRemoteBackups(): List<WebDavBackupFile> {
        val snap = prefs.read()
        val config = WebDavConfig(snap.serverUrl, snap.username, snap.password)
        return client.listBackups(config)
    }

    suspend fun downloadAndInspect(file: WebDavBackupFile): Pair<ByteArray, BackupPreview> {
        val snap = prefs.read()
        val config = WebDavConfig(snap.serverUrl, snap.username, snap.password)
        val bytes = client.downloadBackup(config, file.url)
        val preview = ByteArrayInputStream(bytes).use { backupManager.inspectZip(it) }
        return bytes to preview
    }

    suspend fun restoreFromBytes(
        zipBytes: ByteArray,
        options: BackupRestoreOptions,
    ): BackupRestoreResult =
        restoreWithSafetySnapshot(
            overwriteExistingConfigs = options.overwriteExistingConfigs,
            saveSafetySnapshot = ::saveLocalSafetySnapshot,
        ) {
            ByteArrayInputStream(zipBytes).use { backupManager.restoreFromZip(it, options) }
        }

    /**
     * 覆盖设置前的本地兜底快照是恢复流程的安全保证：快照失败必须中止恢复，
     * 不能继续覆盖设置。旧实现把异常吞在 runCatching 里，用户以为有回滚，
     * 实际没有。
     */
    private suspend fun saveLocalSafetySnapshot() {
        val dir = File(context.noBackupFilesDir, SAFETY_DIR)
        saveSafetySnapshotOrThrow(
            directory = dir,
            nowMs = System.currentTimeMillis(),
            export = { stream -> backupManager.exportToZip(stream, includeEvidence = false) },
        )
        // 只保留最近几份；清理失败不影响已经写好的兜底文件。
        runCatching {
            dir.listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(SAFETY_BACKUPS_KEPT)
                ?.forEach { it.delete() }
        }
    }

    private suspend fun computeWatermark(): String {
        val txs = storage.readTransactions().filter { !it.syncDeleted }
        val subs = storage.readSubscriptions().filter { it.deletedAtMs == null }
        val maxTxMod = txs.maxOfOrNull { maxOf(it.syncModifiedMs, it.timestamp) } ?: 0L
        val maxSubMod = subs.maxOfOrNull { it.updatedAtMs } ?: 0L
        return "${txs.size}:$maxTxMod:${subs.size}:$maxSubMod"
    }

    private fun buildFileName(timeMs: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(timeMs))
        return "open-margin-backup-$stamp.zip"
    }

    private fun isSameDay(aMs: Long, bMs: Long): Boolean {
        if (aMs <= 0L) return false
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
        return fmt.format(Date(aMs)) == fmt.format(Date(bMs))
    }

    companion object {
        const val MAX_REMOTE_BACKUPS = 10
    }
}

internal const val SAFETY_SNAPSHOT_FAILED_MESSAGE =
    "本地兜底备份失败，已取消覆盖，原有设置未改动"

private const val SAFETY_DIR = "safety_backups"
private const val SAFETY_BACKUPS_KEPT = 3

/**
 * The ordering contract for an overwrite restore: the safety snapshot runs first
 * and a failure propagates before [restore] is invoked. Extracted so the
 * "abort before destructive work" rule is testable without an Android context.
 */
internal suspend fun <T> restoreWithSafetySnapshot(
    overwriteExistingConfigs: Boolean,
    saveSafetySnapshot: suspend () -> Unit,
    restore: suspend () -> T,
): T {
    if (overwriteExistingConfigs) saveSafetySnapshot()
    return restore()
}

/**
 * Writes one safety snapshot or throws [WebDavException]. A partial file is
 * removed; a failed snapshot must never look like a usable rollback.
 */
internal suspend fun saveSafetySnapshotOrThrow(
    directory: File,
    nowMs: Long,
    export: suspend (OutputStream) -> Unit,
) {
    if (!directory.isDirectory && !directory.mkdirs()) {
        throw WebDavException(null, SAFETY_SNAPSHOT_FAILED_MESSAGE)
    }
    val safetyFile = File(directory, "pre-restore-$nowMs.zip")
    try {
        safetyFile.outputStream().use { stream -> export(stream) }
    } catch (failure: Exception) {
        runCatching { safetyFile.delete() }
        if (failure is CancellationException) throw failure
        throw WebDavException(null, SAFETY_SNAPSHOT_FAILED_MESSAGE, failure)
    }
}
