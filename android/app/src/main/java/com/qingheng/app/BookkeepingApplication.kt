package com.qingheng.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.diagnostics.TransactionDiagnosticRetentionWorker
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.DatabaseOpenGuard
import com.qingheng.app.data.merchant.MerchantRules
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.data.tag.TagRepository
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.capture.screenshot.ScreenshotWatchController
import com.qingheng.app.notification.CaptureHealthWorker
import com.qingheng.app.notification.SubscriptionReminderWorker
import com.qingheng.app.notification.capture.CaptureCandidateStore
import com.qingheng.app.notification.capture.ScreenshotEvidenceRetentionWorker
import com.qingheng.app.notification.CategoryLearning
import com.qingheng.app.sync.CatalogReconciler
import com.qingheng.app.sync.SyncCredentialStore
import com.qingheng.app.sync.SyncResultCode
import com.qingheng.app.sync.TransactionSyncWorker
import com.qingheng.app.voice.asr.AsrMemoryAction
import com.qingheng.app.voice.asr.AsrTrimMemoryPolicy
import com.qingheng.app.voice.asr.VoiceAsrHolder
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Application 同时是 `ComponentCallbacks2`（[android.app.Application] 本来就实现了它），
 * 系统内存紧张时会回调 [onTrimMemory]。这里只把「真的紧张」的级别转成释放 ASR 模型：
 * 常驻策略见 [AsrTrimMemoryPolicy] 与 docs/VOICE_POLISH.md。
 */
@HiltAndroidApp
class BookkeepingApplication : Application() {
    @Inject lateinit var settings: SettingsPreferences
    @Inject lateinit var transactionRepository: TransactionRepository
    @Inject lateinit var transactionDiagnostics: TransactionDiagnostics
    @Inject lateinit var database: BookkeepingDatabase
    @Inject lateinit var tagRepository: TagRepository

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Restore the saved per-app locale before any Activity creates resources.
        AppLanguage.restoreApplicationLocale(this)
        // 最先安装：后面任何初始化出错都能留下堆栈
        CrashCatcher.install(this)
        ServiceHealthLog.record(
            context = this,
            channel = ServiceHealthLog.CHANNEL_APP,
            event = ServiceHealthLog.EVENT_COLD_START,
            summary = "应用进程冷启动",
        )
        installVoiceAsr()
        // A local hierarchy edit must reach the server even when no ledger row
        // changed; queue that category's rows off the main thread. Sync-applied
        // parents do not call this, so they never echo back as local edits.
        CategoryCatalog.onHierarchyChanged = { categories ->
            applicationScope.launch { queueCategoryHierarchyChange(categories) }
        }
        applicationScope.launch {
            // 升级首启：明文 token 必须在任何同步/界面读取之前迁移成密文。
            // 失败会留下可见的「需要重新认证」标记，不会静默退回明文。
            runCatching { SyncCredentialStore(applicationContext).migrateLegacyPlaintext() }
                .onFailure { Log.w(TAG, "同步凭据迁移失败", it) }
            // Open the ledger once, off the main thread. A failed schema
            // upgrade must leave a readable message (and the original file)
            // instead of surfacing later as an unrelated empty-looking state.
            verifyDatabaseOpens()
            // Six built-in tags on the first run against an empty tag table.
            // The marker is written even when nothing was inserted, so deleting
            // every tag later never brings the presets back.
            seedBuiltInTagsOnce()
            // Catalog identity migration (plan §7.3): adopt transaction-only
            // category strings and normalize the proven built-in labels once.
            // Failure writes no version marker, so the next start retries; it
            // never blocks launch or sync.
            runCatching {
                CatalogReconciler.run(
                    context = applicationContext,
                    store = CategoryCatalog.get(applicationContext),
                    dao = database.transactionDao(),
                )
            }.onFailure { Log.w(TAG, "分类目录迁移失败，下次启动重试", it) }
            MerchantRules.replace(settings.merchantRulesBlocking())
            val (counts, disabled) = settings.categoryLearningBlocking()
            CategoryLearning.replace(counts, disabled)
            // 一次性纠正升级前已经各插一条的重复采集（prefs 版本标记保证只跑一次）。
            // 纯本地写，失败不影响启动。
            runCatching { transactionRepository.repairCapturedDuplicatesOnce() }
            runCatching { transactionDiagnostics.pruneExpired() }
            // 截图证据 7 天到期：启动先清一次，再交给定期任务。
            runCatching { CaptureCandidateStore(applicationContext).pruneExpired() }
        }
        scheduleCaptureHealthRecovery()
        scheduleDiagnosticRetention()
        scheduleScreenshotRetention()
        SubscriptionReminderWorker.scheduleDaily(this)
        // 新截图监听默认关闭；只有用户在设置里开启并授权后才会真正注册。
        runCatching { ScreenshotWatchController.start(this) }
        // 观察者可能在上次进程里被 MIUI 静默丢掉回调：启动时按 _ID 水位补扫一次。
        runCatching { ScreenshotWatchController.catchUp(this) }
    }

    /**
     * Writes the six built-in tags once, only into a completely empty tag
     * table. A failed write leaves the marker unset so the next cold start
     * retries; a successful one (including "the table already had tags")
     * persists the marker, which is what makes deletion final.
     */
    private suspend fun seedBuiltInTagsOnce() {
        val prefs = getSharedPreferences(TAG_PRESET_PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(TAG_PRESET_SEEDED, false)) return
        runCatching { tagRepository.seedBuiltInTagsIfEmpty() }
            .onSuccess {
                prefs.edit().putBoolean(TAG_PRESET_SEEDED, true).commit()
            }
            .onFailure { Log.w(TAG, "内置标签初始化失败，下次启动重试", it) }
    }

    /**
     * Startup-side schema check. Never deletes or recreates the database:
     * Room has no destructive fallback, so a failed migration keeps every
     * local row, and the status surfaces reuse `last_result` (already shown
     * on the transaction list and sync status screens).
     */
    private fun verifyDatabaseOpens() {
        try {
            database.openHelper.writableDatabase
        } catch (failure: Exception) {
            val message = DatabaseOpenGuard.READABLE_MESSAGE
            Log.e(TAG, message, failure)
            getSharedPreferences(TransactionSyncWorker.PREFS, MODE_PRIVATE)
                .edit()
                .putString("last_result", message)
                .putString(
                    TransactionSyncWorker.LAST_RESULT_CODE,
                    SyncResultCode.RETRY.preferenceValue,
                )
                .putLong(TransactionSyncWorker.LAST_RESULT_MS, System.currentTimeMillis())
                .commit()
        }
    }

    /**
     * Queues one category's ledger rows after a local hierarchy edit.
     *
     * Category parents travel inside transaction payloads, so an edit that
     * touches no money fields would otherwise stay on this device forever.
     * Failures are only logged: the startup guard already surfaces a broken
     * database, and the next successful sync attempt retries the same rows.
     */
    private suspend fun queueCategoryHierarchyChange(categories: Set<String>) {
        if (categories.isEmpty()) return
        runCatching {
            val now = System.currentTimeMillis()
            categories.forEach { category ->
                database.tagDao().markTransactionsDirtyForCategory(category, now)
            }
        }.onFailure { Log.w(TAG, "无法把分类层级变更加入同步队列", it) }
    }

    /** 截图副本 / OCR 候选 / 诊断的 7 天清理，进程重启后仍然生效。 */
    private fun scheduleScreenshotRetention() {
        val request = PeriodicWorkRequestBuilder<ScreenshotEvidenceRetentionWorker>(12, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "screenshot_evidence_retention",
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * 语音引擎常驻：不在这里加载模型（不能拖慢启动），只安装 Context 并排一个
     * 延迟 2.5s 的后台预热；真正加载失败也不影响其他功能，用户长按时会再试。
     */
    private fun installVoiceAsr() {
        // 纯 JVM 侧的常量是平台常量的镜像：启动时核对一次，防止以后有人改错数字。
        check(AsrTrimMemoryPolicy.RUNNING_LOW == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            "AsrTrimMemoryPolicy.RUNNING_LOW 与平台常量不一致"
        }
        check(AsrTrimMemoryPolicy.RUNNING_CRITICAL == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            "AsrTrimMemoryPolicy.RUNNING_CRITICAL 与平台常量不一致"
        }
        check(AsrTrimMemoryPolicy.COMPLETE == ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            "AsrTrimMemoryPolicy.COMPLETE 与平台常量不一致"
        }
        VoiceAsrHolder.install(this)
        VoiceAsrHolder.schedulePrewarm()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (AsrTrimMemoryPolicy.actionFor(level)) {
            AsrMemoryAction.RELEASE -> {
                Log.d(TAG, "内存紧张（level=$level），释放 ASR 模型")
                VoiceAsrHolder.releaseNow("trim-memory level=$level")
            }

            // RUNNING_LOW 不释放：这时候释放，下一次记账就得重新等模型加载。
            AsrMemoryAction.LOG_ONLY -> Log.d(TAG, "内存偏低（level=$level），ASR 模型保持常驻")

            AsrMemoryAction.NONE -> Unit
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Log.d(TAG, "onLowMemory：释放 ASR 模型")
        VoiceAsrHolder.releaseNow("onLowMemory")
    }

    private fun scheduleCaptureHealthRecovery() {
        val request = PeriodicWorkRequestBuilder<CaptureHealthWorker>(
            15,
            TimeUnit.MINUTES,
        ).build()
        runCatching {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "capture-health-recovery",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }

    private fun scheduleDiagnosticRetention() {
        val request = PeriodicWorkRequestBuilder<TransactionDiagnosticRetentionWorker>(
            15,
            TimeUnit.MINUTES,
        ).build()
        runCatching {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "transaction-diagnostic-retention",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }

    private companion object {
        const val TAG = "BookkeepingApplication"
        const val TAG_PRESET_PREFS = "tag_presets"
        const val TAG_PRESET_SEEDED = "built_ins_seeded_v1"
    }
}
