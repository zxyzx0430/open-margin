package com.qingheng.app.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.work.*
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.DatabaseMigrationException
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.MoneyAmount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class SyncResultCode(val preferenceValue: String, val label: String) {
    OK("ok", "同步正常"),
    RETRY("retry", "同步异常"),
    BLOCKED("blocked", "同步已阻断"),
    AUTH("auth", "授权失败"),
    REAUTH("reauth", "需要重新认证"),
    CONFIG("config", "未配置");

    companion object {
        fun from(value: String?): SyncResultCode? =
            values().firstOrNull { it.preferenceValue == value }
    }
}

/** New transactions are uploaded promptly; 15-minute periodic work remains fallback. */
class TransactionSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = mutex.withLock {
        withContext(Dispatchers.IO) { upload() }
    }

    private suspend fun upload(): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) {
            return finish(prefs, SyncResultCode.CONFIG, "同步未开启", Result.success())
        }
        val base = prefs.getString("url", "")?.trimEnd('/') ?: ""
        // 凭据只能从 SyncCredentialStore 读：明文兜底在升级迁移后已被彻底移除。
        val credential = SyncCredentialStore(applicationContext).read()
        if (credential is SyncCredentialState.NeedsReauth) {
            return finish(prefs, SyncResultCode.REAUTH, credential.message, Result.failure())
        }
        val token = (credential as? SyncCredentialState.Available)?.token.orEmpty()
        if (!base.startsWith("https://") || token.length < 16) {
            return finish(
                prefs, SyncResultCode.CONFIG, "未配置有效 HTTPS 地址或密钥", Result.failure()
            )
        }
        val installation = readOrCreateInstallationId(prefs)
            ?: return finish(
                prefs,
                SyncResultCode.RETRY,
                "同步标识保存失败，将自动重试",
                Result.retry(),
            )
        val db = try {
            BookkeepingDatabase.openChecked(applicationContext)
        } catch (failure: DatabaseMigrationException) {
            return finish(prefs, SyncResultCode.BLOCKED, failure.readableMessage, Result.failure())
        } catch (_: Exception) {
            return finish(prefs, SyncResultCode.RETRY, "同步异常，将自动重试", Result.retry())
        }
        val diagnostics = TransactionDiagnostics(db.transactionDiagnosticDao())
        val diagnosticAttemptIds = mutableMapOf<Long, String>()
        suspend fun recordSyncEvent(transaction: TransactionEntity, result: String, details: String) {
            val attemptId = diagnosticAttemptIds.getOrPut(transaction.id) {
                TransactionDiagnostics.newAttemptId()
            }
            diagnostics.record(
                attemptId = attemptId,
                stage = TransactionDiagnostics.STAGE_SYNC,
                result = result,
                details = details,
                transactionId = transaction.id.takeIf { it > 0L },
            )
        }
        suspend fun recordBatchFailure(batch: List<TransactionEntity>, details: String) {
            batch.forEach { transaction ->
                recordSyncEvent(transaction, TransactionDiagnostics.RESULT_FAILURE, details)
            }
        }
        try {
            val catalog = CategoryCatalog.get(applicationContext)
            val sync=BidirectionalSyncClient(
                db,prefs,base,token,installation,
                // Read the catalog at payload time: the pull that runs before
                // the push may have applied a new parent from the server.
                categoryParents={ catalog.allParentLinks() },
                onRemoteCategoryParent={ key,parentId ->
                    catalog.applySyncedParent(key,parentId)
                },
                catalog=catalog,
                budget=BudgetPreferences(applicationContext),
            )
            // Do not write even legacy v1 batches to a new/reset server at the
            // same URL. The old cursor belongs to the original ledger only.
            if (!sync.verifyServerIdentity()) {
                val blocker = prefs.getString("sync_security_blocker", null)
                if (blocker != null) {
                    return finish(prefs, SyncResultCode.BLOCKED, blocker, Result.failure())
                }
                val fallbackMessage = prefs.getString("last_result", null)
                    ?: "无法验证服务器账本身份，将自动重试"
                return finish(
                    prefs, SyncResultCode.RETRY,
                    fallbackMessage, Result.retry()
                )
            }
            val auditCode = auditLegacyAmounts(db, prefs, base, token, installation)
            if (auditCode != SyncResultCode.OK) {
                val message = prefs.getString("last_result", null)
                    ?: "同步异常，将自动重试"
                return finish(
                    prefs,
                    auditCode,
                    message,
                    if (auditCode == SyncResultCode.AUTH) Result.failure() else Result.retry(),
                )
            }
            var cursor = prefs.getLong("last_synced_id", 0L)
            repeat(30) {
                val batch = db.transactionDao().getUnsynced(cursor, 100)
                if (batch.isEmpty()) {
                    val ok=sync.run()
                    if (!ok) {
                        val blocker = prefs.getString("sync_security_blocker", null)
                        if (blocker != null) {
                            diagnostics.record(
                                stage = TransactionDiagnostics.STAGE_SYNC,
                                result = TransactionDiagnostics.RESULT_FAILURE,
                                details = "Sync blocked by security state",
                            )
                            return finish(prefs, SyncResultCode.BLOCKED, blocker, Result.failure())
                        }
                        diagnostics.record(
                            stage = TransactionDiagnostics.STAGE_SYNC,
                            result = TransactionDiagnostics.RESULT_FAILURE,
                            details = "Bidirectional sync failed",
                        )
                        return finish(
                            prefs, SyncResultCode.RETRY,
                            "双向同步暂不可用，将自动重试", Result.retry()
                        )
                    }
                    val message = prefs.getString("last_result", "双向同步成功")
                        ?: "双向同步成功"
                    return finish(prefs, SyncResultCode.OK, message, Result.success())
                }
                val events = JSONArray()
                for (t in batch) {
                    if (!UploadPayload.isUploadable(t)) {
                        recordSyncEvent(
                            t,
                            TransactionDiagnostics.RESULT_FAILURE,
                            "Transaction is not uploadable; batch stopped",
                        )
                        batch.filterNot { it.id == t.id }.forEach { blocked ->
                            recordSyncEvent(
                                blocked,
                                TransactionDiagnostics.RESULT_WARNING,
                                "Upload not attempted because another transaction is invalid",
                            )
                        }
                        return finish(
                            prefs, SyncResultCode.BLOCKED,
                            "本地交易 ${t.id} 数据异常，无法同步", Result.failure()
                        )
                    }
                    recordSyncEvent(
                        t,
                        TransactionDiagnostics.RESULT_STARTED,
                        "Transaction upload started",
                    )
                    val event = UploadPayload.v1Event(t, installation)
                    events.put(JSONObject().apply {
                        put("event_id", event.eventId)
                        put("timestamp_ms", event.timestampMs)
                        put("amount_cents", event.amountCents)
                        put("currency", event.currency)
                        put("direction", event.direction)
                        put("source", event.source)
                        put("category", event.category)
                        put("merchant", event.merchant)
                        event.reviewStatus?.let { put("review_status", it) }
                        put("event_time_needs_confirmation", event.eventTimeNeedsConfirmation)
                    })
                }
                val response = postBatch("$base/api/v1/transactions/batch", token, events)
                if (response == null) {
                    recordBatchFailure(batch, "Upload request failed or returned no response")
                    return finish(
                        prefs, SyncResultCode.RETRY,
                        "网络或服务器异常，将自动重试", Result.retry()
                    )
                }
                if (response.first == 401 || response.first == 403) {
                    recordBatchFailure(batch, "Upload authorization failed")
                    return finish(
                        prefs, SyncResultCode.AUTH,
                        "同步授权失败，请核对设备密钥", Result.failure()
                    )
                }
                if (response.first != 200 && response.first != 201) {
                    val rejected = response.first in 400..499
                    recordBatchFailure(batch, "Upload rejected by server")
                    return finish(
                        prefs,
                        if (rejected) SyncResultCode.BLOCKED else SyncResultCode.RETRY,
                        "服务器返回 ${response.first}，${if (rejected) "同步已停止" else "稍后重试"}",
                        if (rejected) Result.failure() else Result.retry(),
                    )
                }
                val confirmation = JSONObject(response.second)
                // 条数对不上说明回执不可信，必须重试；条数一致但
                // ignored_before_start>0 只说明对面是旧服务端、丢了几条历史
                // 记录，本地记录仍在手机里：提示即可，绝不能因此阻断同步。
                val ignoredBeforeStart = confirmation.optInt("ignored_before_start", 0)
                when (LegacyUploadAckPolicy.decide(
                    events.length(), confirmation.optInt("accepted", -1), ignoredBeforeStart
                )) {
                    LegacyUploadAckPolicy.Decision.RETRY -> {
                        recordBatchFailure(batch, "Server acknowledgement count did not match upload")
                        return finish(
                            prefs, SyncResultCode.RETRY,
                            "服务器确认条数不一致，将重试", Result.retry()
                        )
                    }
                    LegacyUploadAckPolicy.Decision.ADVANCE_CURSOR -> Unit
                }
                cursor = batch.last().id
                if (!prefs.edit().putLong("last_synced_id", cursor)
                    .putLong("last_success_ms", System.currentTimeMillis())
                    .putString("last_result", if (ignoredBeforeStart > 0)
                        "已上传；其中 $ignoredBeforeStart 条未被旧版服务端接收，记录仍保留在手机"
                    else "已上传，正在拉取最新变更")
                    .putLong(LAST_RESULT_MS, System.currentTimeMillis())
                    .putString(LAST_RESULT_CODE, SyncResultCode.RETRY.preferenceValue)
                    .commit()) {
                    recordBatchFailure(batch, "Server acknowledged upload, but local sync cursor save failed")
                    return finish(
                        prefs, SyncResultCode.RETRY,
                        "同步异常，将自动重试", Result.retry()
                    )
                }
                val batchResult = if (ignoredBeforeStart > 0) {
                    TransactionDiagnostics.RESULT_WARNING
                } else {
                    TransactionDiagnostics.RESULT_SUCCESS
                }
                val batchDetails = if (ignoredBeforeStart > 0) {
                    "Upload batch acknowledged; historical rows were ignored by the remote server"
                } else {
                    "Server acknowledged transaction upload"
                }
                batch.forEach { transaction -> recordSyncEvent(transaction, batchResult, batchDetails) }
            }
            return finish(
                prefs, SyncResultCode.RETRY,
                "同步异常，将自动重试", Result.retry()
            )
        } catch (failure: Exception) {
            diagnostics.record(
                stage = TransactionDiagnostics.STAGE_SYNC,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = "Transaction sync operation failed",
            )
            return finish(
                prefs, SyncResultCode.RETRY,
                "同步异常，将自动重试", Result.retry()
            )
        } finally { db.close() }
    }

    private fun finish(
        prefs: SharedPreferences,
        code: SyncResultCode,
        message: String,
        result: Result,
    ): Result {
        val storedMessage = when (code) {
            SyncResultCode.BLOCKED -> if (message.contains("失败")) message
                else "同步失败，已阻断：$message"
            SyncResultCode.CONFIG -> if (message.contains("失败")) message
                else "同步配置失败：$message"
            SyncResultCode.RETRY -> if (
                message.contains("失败") || message.contains("异常") ||
                message.contains("不可用") || message.contains("401") || message.contains("403")
            ) message else "同步异常：$message"
            SyncResultCode.REAUTH -> message
            else -> message
        }
        prefs.edit()
            .putString("last_result", storedMessage)
            .putString(LAST_RESULT_CODE, code.preferenceValue)
            .putLong(LAST_RESULT_MS, System.currentTimeMillis())
            .apply()
        return result
    }

    /**
     * Repair ONLY provable one-cent truncation errors retained in the local
     * notification excerpt. For a previously synced event, the server performs
     * a guarded idempotent correction before we update the local copy.
     */
    private suspend fun auditLegacyAmounts(
        db: BookkeepingDatabase,
        prefs: android.content.SharedPreferences,
        base: String,
        token: String,
        installation: String,
    ): SyncResultCode {
        if (prefs.getBoolean("rounding_audit_v2_complete", false)) return SyncResultCode.OK
        val candidates = db.transactionDao().getAutoCapturedForRoundingAudit()
        var cursor = prefs.getLong("last_synced_id", 0L)
        val symbol = Regex("""[¥￥]\\s*(\\d+(?:\\.\\d{1,2})?)""")
        val yuan = Regex("""(\\d+(?:\\.\\d{1,2})?)\\s*元""")
        for (entry in candidates) {
            val prefix = when(entry.source) {
                "BANK_SMS" -> "[银行短信] "
                "WECHAT", "ALIPAY" -> "[自动抓取] "
                else -> continue
            }
            if (!entry.note.startsWith(prefix)) continue
            val excerpt=entry.note.removePrefix(prefix)
            val decimal = symbol.find(excerpt)?.groupValues?.get(1)
                ?: yuan.find(excerpt)?.groupValues?.get(1)
                ?: continue
            val exact = MoneyAmount.cents(decimal) ?: continue
            if (exact != entry.amountCents + 1L) continue
            if (entry.id <= cursor) {
                val body = JSONObject().apply {
                    put("event_id", "android:$installation:${entry.id}")
                    put("old_cents", entry.amountCents)
                    put("corrected_cents", exact)
                }
                val answer=postJson("$base/api/v1/transactions/correct-rounding",token,body)
                    ?: run {
                        prefs.edit().putString("last_result", "网络或服务器异常，将自动重试").apply()
                        return SyncResultCode.RETRY
                    }
                if (answer.first == 401 || answer.first == 403) {
                    prefs.edit().putString("last_result", "同步授权失败，请核对设备密钥").apply()
                    return SyncResultCode.AUTH
                }
                if(answer.first != 200) {
                    prefs.edit().putString(
                        "last_result",
                        "旧交易 ${entry.id} 金额待核对；未擅自修改${if (answer.first >= 500) "，将自动重试" else ""}"
                    ).apply()
                    if (answer.first >= 500) return SyncResultCode.RETRY
                    continue
                }
                val result=JSONObject(answer.second)
                if(!result.optBoolean("ok",false)) {
                    prefs.edit().putString("last_result", "同步异常，将自动重试").apply()
                    return SyncResultCode.RETRY
                }
                if(result.optBoolean("not_found",false)) {
                    cursor=minOf(cursor,entry.id-1)
                    if(!prefs.edit().putLong("last_synced_id",cursor).commit()) {
                        prefs.edit().putString("last_result", "同步异常，将自动重试").apply()
                        return SyncResultCode.RETRY
                    }
                }
            }
            db.transactionDao().update(entry.copy(amountCents=exact))
        }
        prefs.edit().putBoolean("rounding_audit_v2_complete", true).apply()
        return SyncResultCode.OK
    }

    private fun postJson(url:String, token:String, payload:JSONObject):Pair<Int,String>? {
        val conn=(URL(url).openConnection() as HttpURLConnection)
        try{
            conn.instanceFollowRedirects=false
            conn.requestMethod="POST"
            conn.connectTimeout=12000
            conn.readTimeout=12000
            conn.doOutput=true
            conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
            conn.setRequestProperty("X-Device-Token",token)
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code=conn.responseCode
            val body=if(code==200)conn.inputStream.bufferedReader().use{it.readText()} else ""
            return code to body
        }catch (_:java.io.IOException){return null}
        finally{conn.disconnect()}
    }

    private fun postBatch(url: String, token: String, events: JSONArray): Pair<Int, String>? {
        val conn = (URL(url).openConnection() as HttpURLConnection)
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 12000
            conn.readTimeout = 12000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("X-Device-Token", token)
            conn.outputStream.use { it.write(JSONObject().put("events", events).toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = if (code == 200 || code == 201) conn.inputStream.bufferedReader().use { it.readText() } else ""
            return code to body
        } catch (_: java.io.IOException) {
            return null
        } finally { conn.disconnect() }
    }

    companion object {
        const val PREFS = "finance_sync"
        const val LAST_RESULT_CODE = "last_result_code"

        /**
         * 最近一次同步结果的写入时间（毫秒）。状态页要显示「结果词 + 时间」，
         * 只写 last_result 不写时间就没法回答「这是什么时候的结果」。
         */
        const val LAST_RESULT_MS = "last_result_ms"

        /**
         * 两个数字必须分开存，不能混：
         * - PENDING_UPLOADS：还没推送的本地修改（正常现象，中性色）
         * - PENDING_CONFLICTS：同一笔在两端都被改过、需要用户逐笔决定（警告色）
         * 混成一个数字会让用户把自己的本地修改当成冲突。
         *
         * 注意语义变更：v1.2.0 及更早写进 PENDING_CONFLICTS 的是 dao.pendingCount()
         * （全部待推送修改）。升级后到下一次同步之间读不到 PENDING_UPLOADS，
         * 此时按待上传处理，见 readPendingCounts()。
         */
        const val PENDING_UPLOADS = "pending_sync_uploads"
        const val PENDING_CONFLICTS = "pending_sync_conflicts"
        const val PENDING_CONFLICT_IDS = "pending_conflict_event_ids"
        /** 服务器上已经找不到对应记录的 event id；文案要和普通冲突分开讲。 */
        const val PENDING_CONFLICT_MISSING_IDS = "pending_conflict_missing_ids"

        internal const val PERIODIC_WORK_NAME = "finance_periodic_sync"
        internal const val IMMEDIATE_WORK_NAME = "finance_immediate_sync"
        private val mutex = Mutex()

        /** Called after the Room insert has completed. */
        fun requestImmediate(context: Context) {
            if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)) return
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val job = OneTimeWorkRequestBuilder<TransactionSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, job)
        }

        /**
         * @param token 明文设备密钥；null 表示保持已存密文不动（例如解密失败后只想
         *   关闭自动同步），空串表示主动清除。加密失败会抛 [SyncCredentialException]，
         *   且不会写入任何配置。
         */
        fun configure(context: Context, url: String, token: String?, enabled: Boolean) {
            val normalized = url.trim().trimEnd('/')
            require(!enabled || (normalized.startsWith("https://") && (token?.length ?: 0) >= 16)) {
                "需要有效 HTTPS 地址及至少16位的设备密钥"
            }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val oldUrl=prefs.getString("url","")?.trim()?.trimEnd('/') ?: ""
            require(SyncEndpointPolicy.canChangeServer(
                prefs.getString("url", "") ?: "", normalized,
                prefs.getLong("last_synced_id", 0L),
                prefs.getLong("last_pull_revision", 0L),
                prefs.getLong("last_success_ms", 0L)
            )) {
                "已同步账本不能直接更换服务器；请先迁移数据库，避免跨服务器丢失或重复交易"
            }
            val changesServer=oldUrl.isNotBlank() && oldUrl!=normalized
            val store=SyncCredentialStore(context)
            // 换了密钥，旧的成功/失败结果就不再对应当前连接；不清掉会让重新
            // 配对后仍显示上一次的「需要重新认证」。
            val previous=store.read()
            val tokenChanged=token!=null && when(previous) {
                is SyncCredentialState.Available -> previous.token!=token
                SyncCredentialState.Missing -> token.isNotBlank()
                is SyncCredentialState.NeedsReauth -> token.isNotBlank()
            }
            // 先加密再写：加密失败时 editor 尚未提交，原配置和原密文保持原状。
            val edit=prefs.edit()
            store.writeToken(edit, token)
            edit.putString("url", normalized)
                .putBoolean("enabled", enabled)
            if(tokenChanged) {
                edit.remove(LAST_RESULT_CODE).remove(LAST_RESULT_MS).remove("last_result")
            }
            if(changesServer) {
                // Safe only before any successful upload/download, as enforced
                // by SyncEndpointPolicy above.
                edit.remove("sync_server_id").remove("sync_security_blocker")
                    .remove("sync_recovery_candidate").remove("sync_recovery_approved_server")
            }
            if (!edit.commit()) throw SyncCredentialException(SyncCredentialStore.ENCRYPT_FAILED_MESSAGE)
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val periodic = PeriodicWorkRequestBuilder<TransactionSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints).build()
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, periodic)
            requestImmediate(context)
        }

        /** Clear credentials while retaining ledger identity, cursors and local transactions. */
        fun resetConnection(context: Context) {
            val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            SyncCredentialStore(context).clear(edit)
            edit.remove("url")
                .remove("sync_recovery_candidate")
                .remove("sync_recovery_approved_server")
                .putBoolean("enabled", false)
                .apply()
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
            workManager.cancelUniqueWork(IMMEDIATE_WORK_NAME)
        }
    }
}

/**
 * Persists a generated installation id before it is used. A failed commit used
 * to be ignored; the next run then generated a different id and looked like a
 * new device. Returning null forces a retry instead of proceeding with an id
 * that was never saved.
 */
internal fun readOrCreateInstallationId(
    prefs: SharedPreferences,
    createId: () -> String = { UUID.randomUUID().toString() },
): String? {
    prefs.getString("installation_id", null)?.takeIf { it.isNotBlank() }?.let { return it }
    val created = createId()
    return if (prefs.edit().putString("installation_id", created).commit()) created else null
}
