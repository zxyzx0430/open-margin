package com.qingheng.app.sync

import android.content.SharedPreferences
import androidx.room.withTransaction
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.category.CategoryCatalogStore
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.subscription.SubscriptionFxRatesCalculator
import com.qingheng.app.data.tag.TagRef
import com.qingheng.app.data.tag.TagRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Bidirectional transaction replication with tombstones and conflict guards. */
internal class BidirectionalSyncClient(
    private val db:BookkeepingDatabase,
    private val prefs:SharedPreferences,
    private val base:String,
    private val token:String,
    private val installationId:String,
    /**
     * Active category key -> parent key. A key absent from this map is a
     * category the local catalog does not know, so the payload omits the
     * parent field instead of clearing a hierarchy only another device knows.
     */
    private val categoryParents: () -> Map<String, String?> = { emptyMap() },
    /** Applies a parent learned from the server to the local catalog. */
    private val onRemoteCategoryParent: (String, String?) -> Unit = { _, _ -> },
    /** Catalog sync target; null disables the catalog phase entirely. */
    private val catalog: CategoryCatalogStore? = null,
    /** Budget keys follow a confirmed category tombstone remap. */
    private val budget: BudgetPreferences? = null,
) {
    private val dao=db.transactionDao()
    private val tags=TagRepository(db)
    private val diagnostics=TransactionDiagnostics(db.transactionDiagnosticDao())
    private val syncAttemptIds=mutableMapOf<Long,String>()
    private val ownPrefix="android:$installationId:"

    private suspend fun recordSync(
        transaction:TransactionEntity,
        result:String,
        details:String,
    ) {
        val attemptId=syncAttemptIds.getOrPut(transaction.id) { TransactionDiagnostics.newAttemptId() }
        diagnostics.record(
            attemptId=attemptId,
            stage=TransactionDiagnostics.STAGE_SYNC,
            result=result,
            details=details,
            transactionId=transaction.id.takeIf { it > 0L },
        )
    }

    private suspend fun recordSyncAttempt(result:String,details:String) {
        diagnostics.record(
            stage=TransactionDiagnostics.STAGE_SYNC,
            result=result,
            details=details,
        )
    }

    private fun request(method:String,path:String,data:JSONObject?=null):Pair<Int,JSONObject>? {
        val conn=(URL("$base/api/v2/sync/$path").openConnection() as HttpURLConnection)
        try {
            conn.instanceFollowRedirects=false
            conn.requestMethod=method
            conn.connectTimeout=12000
            conn.readTimeout=15000
            conn.setRequestProperty("X-Device-Token",token)
            if (path == "catalog/push") conn.setRequestProperty("X-OpenMargin-Catalog-Receipt", "2")
            if(data!=null) {
                conn.doOutput=true
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                conn.outputStream.use{it.write(data.toString().toByteArray(Charsets.UTF_8))}
            }
            val status=conn.responseCode
            val readConflict = status == 409 && (path == "push" || path == "catalog/push")
            val stream = when {
                status == 200 -> conn.inputStream
                readConflict -> conn.errorStream
                else -> null
            }
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (readConflict) {
                return status to (runCatching { JSONObject(body) }.getOrNull() ?: JSONObject())
            }
            return status to (if(body.isNotBlank())JSONObject(body) else JSONObject())
        }catch (_:java.io.IOException){return null}
        finally{conn.disconnect()}
    }

    private fun validateServerIdentity(document:JSONObject,cursor:Long):Boolean {
        val remoteId=document.optString("server_id","")
        val head=document.optLong("head_revision",-1L)
        val existing=prefs.getString("sync_server_id",null)
        val decision=SyncServerIdentityPolicy.evaluate(existing,cursor,remoteId,head)
        if(decision!=SyncServerIdentityPolicy.Decision.ACCEPT) {
            val message=when(decision) {
                SyncServerIdentityPolicy.Decision.DIFFERENT_SERVER ->
                    "服务器账本身份已变化：暂停同步，防止旧交易覆盖新数据库"
                SyncServerIdentityPolicy.Decision.CURSOR_AHEAD ->
                    "服务器数据可能回滚：同步游标超出日志末尾，暂停同步"
                SyncServerIdentityPolicy.Decision.UNKNOWN_OLD_CURSOR ->
                    "旧同步记录没有账本身份验证：需先核对数据库迁移"
                else -> "服务器缺少账本身份信息，暂停同步以保护交易"
            }
            val edit = prefs.edit().putString("sync_security_blocker",message)
                .putString("last_result",message)
            if (decision in setOf(SyncServerIdentityPolicy.Decision.DIFFERENT_SERVER, SyncServerIdentityPolicy.Decision.CURSOR_AHEAD)) {
                edit.putString("sync_recovery_candidate",remoteId)
            } else {
                edit.remove("sync_recovery_candidate").remove("sync_recovery_approved_server")
            }
            edit.commit()
            return false
        }
        if(existing.isNullOrBlank()) {
            if(!prefs.edit().putString("sync_server_id",remoteId).commit())
                return false
        }
        prefs.edit().remove("sync_security_blocker").remove("sync_recovery_candidate")
            .remove("sync_recovery_approved_server").apply()
        return true
    }

    /** Guard every upload, including legacy v1 uploads and rounding repairs. */
    suspend fun verifyServerIdentity():Boolean {
        val approved = prefs.getString("sync_recovery_approved_server", null)
        if (approved != null && approved == prefs.getString("sync_recovery_candidate", null)) {
            val response = request("GET", "changes?since=0&limit=1")
            if (response?.first != 200) return false
            val observed = response.second.optString("server_id")
            if (observed == approved && observed.length >= 16 && response.second.optLong("head_revision", -1) >= 0) {
                db.withTransaction {
                    // Existing dirty rows must conflict against the restored server, even if
                    // a recycled revision happens to equal their original base revision.
                    dao.resetServerRevisionsAfterRestore(Long.MAX_VALUE)
                    db.subscriptionDao().resetServerRevisionsAfterRestore()
                }
                val edit = prefs.edit().putString("sync_server_id", observed).putLong("last_pull_revision", 0L)
                    .remove("sync_security_blocker").remove("sync_recovery_approved_server").remove("sync_recovery_candidate")
                for (key in prefs.all.keys) if (key.startsWith("conflict_")) edit.remove(key)
                return edit.commit()
            }
            prefs.edit().remove("sync_recovery_approved_server").apply()
        }
        val cursor=prefs.getLong("last_pull_revision",0L)
        val response=request("GET","changes?since=$cursor&limit=1") ?: run {
            prefs.edit().putString("last_result","同步服务器连接超时或不可达，将自动重试").commit()
            return false
        }
        if(response.first!=200) {
            val detail = when (response.first) {
                401, 403 -> "同步授权校验失败（HTTP ${response.first}），请检查同步口令"
                in 500..599 -> "同步服务器暂不可用（HTTP ${response.first}），将自动重试"
                else -> "同步校验异常（HTTP ${response.first}），将自动重试"
            }
            prefs.edit().putString("last_result", detail).commit()
            return false
        }
        return validateServerIdentity(response.second,cursor)
    }

    private suspend fun local(eventId:String):TransactionEntity? {
        dao.getByRemoteEventId(eventId)?.let { return it }
        if(!eventId.startsWith(ownPrefix))return null
        val id=eventId.removePrefix(ownPrefix).toLongOrNull() ?: return null
        val row=dao.getById(id) ?: return null
        return if(row.remoteEventId==null || row.remoteEventId==eventId)row else null
    }

    private fun serverValue(row:TransactionEntity?,id:String,revision:Long,
                            action:String,payload:JSONObject?):TransactionEntity? {
        if(action=="delete")return row?.copy(
            remoteEventId=id,remoteRevision=revision,syncDeleted=true,
            syncDirty=false,syncMutationId=null
        )
        if(payload==null)return null
        val source=payload.optString("source","OTHER").takeIf{
            it in setOf("WECHAT","ALIPAY","BANK_SMS","MANUAL","OTHER")
        } ?: "OTHER"
        val direction=payload.optString("direction","EXPENSE").takeIf{
            it=="EXPENSE" || it=="INCOME"
        } ?: "EXPENSE"
        val reviewStatus=payload.optString("review_status",ReviewStatus.UNVERIFIED)
        val eventTimeNeedsConfirmation = EventTimeConfirmationPolicy.mergeRemote(
            if (payload.has("event_time_needs_confirmation") &&
                !payload.isNull("event_time_needs_confirmation")
            ) payload.optBoolean("event_time_needs_confirmation") else null,
            row?.eventTimeNeedsConfirmation ?: false,
        )
        return TransactionEntity(
            id=row?.id ?: 0,
            amountCents=payload.getLong("amount_cents"),
            currency=payload.optString("currency", "CNY"),
            type=direction,
            category=payload.optString("category","OTHER"),
            merchant=payload.optString("merchant",""),
            note=row?.note ?: "",
            source=source,
            account=row?.account,
            timestamp=payload.getLong("timestamp_ms"),
            remoteEventId=id,
            remoteRevision=revision,
            syncDirty=false,
            syncDeleted=false,
            syncModifiedMs=row?.syncModifiedMs ?: 0,
            remoteReviewStatus=reviewStatus,
            syncMutationId=null,
            // A resolution made on another device clears the local review marker.
            duplicateOfId=if (reviewStatus in ReviewStatus.CLEARS_LOCAL_DUPLICATE_MARKER) null
                          else row?.duplicateOfId,
            // Order IDs are local import evidence; keep them across server pulls.
            sourceTransactionId=row?.sourceTransactionId,
            evidenceImageName=row?.evidenceImageName,
            eventTimeNeedsConfirmation=eventTimeNeedsConfirmation,
        )
    }

    internal fun hasSameBusinessContent(local: TransactionEntity, remote: TransactionEntity): Boolean =
        local.syncDeleted == remote.syncDeleted &&
            (local.syncDeleted || (UploadPayload.v2Record(local) == UploadPayload.v2Record(remote) &&
                local.remoteReviewStatus == remote.remoteReviewStatus))

    /**
     * Applies the optional category/tag fields from a pulled record.
     *
     * A missing field means "old server": the local value stays untouched.
     * An empty `tags` array is explicit and clears the local links. None of
     * this marks the row dirty — the server value is the new baseline.
     */
    private suspend fun applyRemoteMetadata(row:TransactionEntity,record:JSONObject?) {
        if(record==null)return
        // A key the local catalog does not know is still a valid category for
        // this transaction. Adopt it as a placeholder so the row is readable
        // and usable; a later snapshot confirms (or corrects) it.
        catalog?.adoptFromTransaction(
            key=row.category,
            name=SyncPayloadPolicy.parseCategoryName(record),
            builtin=SyncPayloadPolicy.parseCategoryBuiltin(record),
        )
        // `tag_refs` carries immutable keys; the plain name array is the old
        // wire shape. Prefer keys, but never treat absence as "no tags".
        val refs=SyncPayloadPolicy.parseTagRefs(record)
        if(refs!=null) {
            tags.replaceRefsFromSync(row.id,refs)
        } else {
            SyncPayloadPolicy.parseTags(record)?.let{ tags.replaceFromSync(row.id,it) }
        }
        when(val parent=SyncPayloadPolicy.parseParent(record)) {
            is SyncPayloadPolicy.RemoteParent.Absent -> Unit
            is SyncPayloadPolicy.RemoteParent.Present ->
                onRemoteCategoryParent(row.category,parent.parentId)
        }
    }

    private suspend fun hasSameTags(row:TransactionEntity,record:JSONObject?):Boolean {
        val refs=SyncPayloadPolicy.parseTagRefs(record)
        if(refs!=null) return SyncPayloadPolicy.sameTagRefs(tags.tagsFor(row.id),refs)
        val remote=SyncPayloadPolicy.parseTags(record) ?: return true
        return SyncPayloadPolicy.sameTags(tags.tagsFor(row.id),remote)
    }

    private suspend fun applyChange(change:JSONObject) {
        val id=change.getString("event_id")
        val revision=change.getLong("revision")
        val previous=local(id)
        if(previous!=null && previous.remoteRevision>=revision){
            return
        }
        val action=change.getString("action")
        if(SyncTombstonePolicy.localTombstoneWins(previous,action)){
            // 本地删除是用户的最终意图：服务端 upsert 不能把墓碑写回活跃。
            // 把 base revision 对齐到这条 upsert 并重新排队删除，两端收敛到「已删除」。
            val row=previous!!
            val reasserted=SyncTombstonePolicy.reassertDelete(
                previous=row,
                revision=revision,
                nowMs=System.currentTimeMillis(),
                mutationId=UUID.randomUUID().toString(),
            )
            try {
                dao.updateIfUnchanged(row,reasserted)
            } catch(failure:Exception) {
                recordSync(row,TransactionDiagnostics.RESULT_FAILURE,diagnosticError())
                throw failure
            }
            recordSync(reasserted,TransactionDiagnostics.RESULT_WARNING,
                "Remote upsert ignored because the local transaction is deleted")
            return
        }
        if(previous?.syncDirty==true){
            // Pull can contain revisions superseded by later entries, so only
            // a push result may acknowledge an unsent local edit.
            try {
                if(previous.remoteEventId==null)dao.updateIfUnchanged(previous,previous.copy(remoteEventId=id))
            } catch(failure:Exception) {
                recordSync(previous,TransactionDiagnostics.RESULT_FAILURE,diagnosticError())
                throw failure
            }
            recordSync(previous,TransactionDiagnostics.RESULT_WARNING,"Remote change held because the local transaction has unsent edits")
            return
        }
        val record=change.optJSONObject("record")
        val next=serverValue(previous,id,revision,action,record)
        if(next==null){
            recordSyncAttempt(
                TransactionDiagnostics.RESULT_WARNING,
                "Remote change could not be applied to a local transaction",
            )
            return
        }
        try {
            // Row and tag links commit together: a failure must not leave a
            // saved revision whose tags were never applied (the next pull
            // would skip it as already seen).
            val saved=db.withTransaction {
                val row=if(previous==null) {
                    next.copy(id=dao.insert(next))
                } else {
                    if(!dao.updateIfUnchanged(previous,next)) return@withTransaction null
                    next
                }
                applyRemoteMetadata(row,record)
                row
            } ?: return
            recordSync(saved,TransactionDiagnostics.RESULT_SUCCESS,"Server transaction change applied locally")
        } catch(failure:Exception) {
            recordSync(previous ?: next,TransactionDiagnostics.RESULT_FAILURE,diagnosticError())
            throw failure
        }
    }

    private fun diagnosticError(): String = "Sync operation failed"

    private suspend fun pull():Boolean {
        var cursor=prefs.getLong("last_pull_revision",0L)
        repeat(1000){
            val response=request("GET","changes?since=$cursor&limit=200") ?: return false
            if(response.first!=200)return false
            val doc=response.second
            if(!validateServerIdentity(doc,cursor))return false
            val changes=doc.getJSONArray("items")
            for(i in 0 until changes.length())applyChange(changes.getJSONObject(i))
            cursor=doc.getLong("cursor")
            // Commit cursor only after the data is safely written to Room.
            if(!prefs.edit().putLong("last_pull_revision",cursor).commit())return false
            if(!doc.getBoolean("has_more"))return true
        }
        return false
    }

    private suspend fun payload(row:TransactionEntity):JSONObject {
        val record=UploadPayload.v2Record(row)
        return JSONObject().apply {
            put("timestamp_ms",record.timestampMs)
            put("amount_cents",record.amountCents)
            put("currency",record.currency)
            put("direction",record.direction)
            put("source",record.source)
            put("category",record.category)
            put("merchant",record.merchant)
            put("review_status",record.reviewStatus)
            put("event_time_needs_confirmation",record.eventTimeNeedsConfirmation)
            // Always send the current set, including an empty one: removing
            // the last tag must be an explicit clear, not an omitted field.
            val tagEntities=tags.tagEntitiesFor(row.id)
            put("tags",SyncPayloadPolicy.tagsJson(tagEntities.map { it.name }))
            // The keyed form lets a newer server follow a renamed tag without
            // guessing by name. Old servers ignore the extra field.
            put("tag_refs",SyncPayloadPolicy.tagRefsJson(tagEntities.map { entity ->
                TagRef(
                    key=entity.key.ifBlank { entity.name },
                    name=entity.name,
                    icon=entity.icon,
                )
            }))
            when(val parent=SyncPayloadPolicy.parentField(record.category,categoryParents())) {
                is SyncPayloadPolicy.ParentField.Omit -> Unit
                is SyncPayloadPolicy.ParentField.Value ->
                    put("category_parent_id",parent.parentId ?: JSONObject.NULL)
            }
        }
    }

    private suspend fun send(
        row: TransactionEntity,
        snapshots: SyncOperationSnapshots,
        overrideRevision: Long? = null,
    ): JSONObject? {
        val id=row.remoteEventId ?: ownPrefix + row.id
        val mutation = row.syncMutationId
            ?: UUID.randomUUID().toString().also {
                if (!dao.updateIfUnchanged(row,row.copy(syncMutationId=it))) return null
            }
        val key = if (overrideRevision == null) mutation else "$mutation/$overrideRevision"
        val saved = snapshots.read(key)
        val op = saved ?: JSONObject().apply {
            put("mutation_id", if (overrideRevision == null) mutation else UUID.randomUUID().toString())
            put("event_id",id)
            put("base_revision",overrideRevision ?: row.remoteRevision)
            put("action",if(row.syncDeleted)"delete" else "upsert")
            if(!row.syncDeleted)put("record",payload(row))
        }
        val operations = snapshots.freeze(JSONArray().put(op)) { key } ?: return null
        val body = JSONObject()
            .put("protocol_version", 2)
            .put("operations", operations)
        saved?.optJSONObject("record")?.let { original ->
            SyncPayloadPolicy.retryCatalogGuard(original, payload(row))?.let { guard ->
                body.put("retry_catalog_guard", guard)
            }
        }
        val answer = request("POST", "push", body) ?: return null
        if (answer.first == 422) {
            // This request contains one operation, which was definitively
            // rejected. A later catalog pull can repair its derived fields.
            snapshots.forget(key)
            return null
        }
        if (answer.first == 409) {
            val current = answer.second.optJSONObject("failed")?.optJSONObject("current")
            return JSONObject()
                .put("status", if (current == null) "mutation_id_conflict" else "conflict")
                .put("mutation_id_conflict", true)
                .put("current", current)
        }
        if(answer.first!=200)return null
        return answer.second.getJSONArray("results").getJSONObject(0)
    }

    private fun clearConflictApproval(eventId:String) {
        prefs.edit()
            .remove("conflict_choice:$eventId")
            .remove("conflict_choice_revision:$eventId")
            .remove("conflict_choice_local_modified_ms:$eventId")
            .remove("conflict_choice_mutation_id:$eventId")
            .remove("conflict_server_preview:$eventId")
            .apply()
    }

    private suspend fun acknowledgeUpload(
        row: TransactionEntity,
        eventId: String,
        receipt: JSONObject,
    ): TransactionEntity? {
        val category = receipt.optString("category_reassigned_to").trim().ifEmpty { row.category }
        val updated = row.copy(category = category, remoteEventId = eventId,
            remoteRevision = receipt.getLong("revision"), syncDirty = false, syncMutationId = null)
        return db.withTransaction {
            if (!dao.updateIfUnchanged(row, updated)) return@withTransaction null
            applyDroppedTags(row.id, receipt)
            updated
        }
    }

    private data class PushOutcome(
        val success: Boolean,
        /** 两端都改过、需要用户逐笔决定的 event id。 */
        val conflicts: Set<String>,
        /** 服务器上已经找不到这条记录的 event id（current == null）。 */
        val missingOnServer: Set<String>,
    )

    private suspend fun push(): PushOutcome {
        val snapshots = SyncOperationSnapshots(prefs, "transactions", prefs.getString("sync_server_id", null).orEmpty())
        snapshots.keepOnly(dao.pendingMutationIds().toSet())
        val conflictIds=mutableSetOf<String>()
        val missingIds=mutableSetOf<String>()
        var skipped=0
        repeat(1000){
            val pending=dao.getPendingMutations(50,skipped)
            if(pending.isEmpty())return PushOutcome(true,conflictIds,missingIds)
            var progress=false
            for(row in pending){
                recordSync(row,TransactionDiagnostics.RESULT_STARTED,"Transaction sync push started")
                val result=send(row,snapshots)
                if(result==null){
                    recordSync(row,TransactionDiagnostics.RESULT_FAILURE,"Transaction sync push failed")
                    return PushOutcome(false,conflictIds,missingIds)
                }
                val live=dao.getById(row.id)
                if(live==null){
                    recordSync(row,TransactionDiagnostics.RESULT_WARNING,"Transaction was removed while sync push was in progress")
                    continue
                }
                if(live.copy(syncMutationId=row.syncMutationId)!=row ||
                   (row.syncMutationId!=null && live.syncMutationId!=row.syncMutationId)){
                    recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Local transaction changed during sync; stale response ignored")
                    continue
                }
                val id=live.remoteEventId ?: ownPrefix+live.id
                when(result.getString("status")){
                    "applied"->{
                        val acknowledged = acknowledgeUpload(live, id, result) ?: continue
                        snapshots.forget(live.syncMutationId)
                        clearConflictApproval(id)
                        conflictIds.remove(id)
                        missingIds.remove(id)
                        recordSync(
                            acknowledged,
                            TransactionDiagnostics.RESULT_SUCCESS,
                            "Server applied transaction change",
                        )
                        progress=true
                    }
                    "mutation_id_conflict" -> {
                        recordSync(live,TransactionDiagnostics.RESULT_WARNING,"This transaction request conflicts with an earlier upload")
                    }
                    "conflict"->{
                        val current=result.optJSONObject("current")
                        if(current==null){
                            // 服务器上查不到这笔：没有可比对的服务器版本，
                            // 状态页要单独说「服务器上找不到这条」，不能笼统算冲突。
                            conflictIds.add(id)
                            missingIds.add(id)
                            recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Server reports a conflict and no current record")
                            continue
                        }
                        val serverMs=current.optLong("changed_at_ms",0L)
                        val phoneMs=live.syncModifiedMs
                        val serverRevision=current.getLong("revision")
                        val serverRecord=current.optJSONObject("record")
                        if(SyncTombstonePolicy.localTombstoneWins(live,current.optString("action"))){
                            // 本地已删而服务器仍是 upsert：冲突回执里不能把
                            // 「业务内容相同」当成已确认，否则 delete 永远推不上去。
                            val reasserted=SyncTombstonePolicy.reassertDelete(
                                previous=live,
                                revision=serverRevision,
                                nowMs=System.currentTimeMillis(),
                                mutationId=UUID.randomUUID().toString(),
                            )
                            if (!dao.updateIfUnchanged(live,reasserted)) continue
                            snapshots.forget(live.syncMutationId)
                            recordSync(reasserted,TransactionDiagnostics.RESULT_WARNING,
                                "Local delete kept; the delete will be pushed again")
                            continue
                        }
                        val equivalent = serverValue(live,id,serverRevision,
                            current.getString("action"),serverRecord)
                        if(equivalent != null && hasSameBusinessContent(live,equivalent) &&
                            hasSameTags(live,serverRecord)){
                            if (!dao.updateIfUnchanged(live,live.copy(remoteEventId=id,remoteRevision=serverRevision,
                                syncDirty=false,syncMutationId=null))) continue
                            snapshots.forget(live.syncMutationId)
                            clearConflictApproval(id)
                            conflictIds.remove(id)
                            missingIds.remove(id)
                            progress=true
                            recordSync(live,TransactionDiagnostics.RESULT_SUCCESS,"Equivalent server revision acknowledged")
                            continue
                        }
                        // Show this exact server revision in the settings UI.
                        // If either side changes after the user taps a decision,
                        // do not silently apply that old choice to new contents.
                        prefs.edit().putString("conflict_server_preview:$id",
                            current.toString()).apply()
                        val explicitChoice=prefs.getString("conflict_choice:$id",null)
                        val hasChoice=explicitChoice in setOf("keep_phone","keep_server")
                        val validChoice=SyncConflictApproval.valid(
                            explicitChoice,
                            prefs.getLong("conflict_choice_revision:$id",-1L),
                            serverRevision,
                            prefs.getLong("conflict_choice_local_modified_ms:$id",-1L),
                            phoneMs,
                            prefs.getString("conflict_choice_mutation_id:$id",null),
                            live.syncMutationId
                        )
                        val decision=if(!validChoice && (hasChoice || result.optBoolean("mutation_id_conflict")))
                            SyncConflictPolicy.Decision.HOLD
                        else SyncConflictPolicy.decide(
                            phoneMs,serverMs,System.currentTimeMillis(),
                            if(validChoice) explicitChoice ?: "auto" else "auto",
                            serverDeleted=current.optString("action")=="delete",
                            phoneDeleted=live.syncDeleted
                        )
                        if(decision==SyncConflictPolicy.Decision.KEEP_PHONE){
                            val retry=send(live,snapshots,serverRevision)
                            if(retry?.optString("status")=="applied"){
                                val applied = acknowledgeUpload(live, id, retry) ?: continue
                                snapshots.forget(live.syncMutationId)
                                snapshots.forget("${live.syncMutationId}/$serverRevision")
                                clearConflictApproval(id)
                                conflictIds.remove(id)
                                missingIds.remove(id)
                                recordSync(applied,TransactionDiagnostics.RESULT_SUCCESS,"User-approved local transaction change applied")
                                progress=true
                            }else {
                                conflictIds.add(id)
                                recordSync(live,TransactionDiagnostics.RESULT_WARNING,"User-approved local change was not applied")
                            }
                        }else if(decision==SyncConflictPolicy.Decision.KEEP_SERVER){
                            val updated=serverValue(live,id,serverRevision,
                                current.getString("action"),serverRecord)
                            if(updated!=null){
                                val applied=db.withTransaction {
                                    if (!dao.updateIfUnchanged(live,updated)) return@withTransaction false
                                    applyRemoteMetadata(updated,serverRecord)
                                    true
                                }
                                if(!applied) continue
                                snapshots.forget(live.syncMutationId)
                                clearConflictApproval(id)
                                conflictIds.remove(id)
                                missingIds.remove(id)
                                recordSync(updated,TransactionDiagnostics.RESULT_SUCCESS,"User-approved server transaction change applied")
                                progress=true
                            } else {
                                conflictIds.add(id)
                                recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Server conflict resolution could not be applied")
                            }
                        }else {
                            conflictIds.add(id)
                            recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Transaction sync conflict awaits resolution")
                        }
                    }
                    "before_start"->{
                        // 只有旧版服务端才会回 before_start（当前服务端不再按
                        // 账本起始日拒收任何记录）。这条修改仍留在手机里等重试，
                        // 不能被当作已同步：悄悄确认会让手机与服务器的流水
                        // 在无人察觉的情况下分叉。这是版本落差，不是安全事件，
                        // 也不阻断其他记录的同步。
                        recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Older server did not accept this transaction before its start boundary")
                    }
                    else->recordSync(live,TransactionDiagnostics.RESULT_WARNING,"Unknown transaction sync result")
                }
            }
            if(progress) skipped=0 else skipped+=pending.size
        }
        return PushOutcome(false,conflictIds,missingIds)
    }

    /**
     * Removes tags the server dropped because they hit a tag tombstone. The
     * row was just acknowledged, so this is a baseline correction, not an
     * edit: links change but the row is not marked dirty.
     */
    private suspend fun applyDroppedTags(transactionId: Long, result: JSONObject) {
        val dropped = result.optJSONArray("dropped_tags") ?: return
        if (dropped.length() == 0) return
        val names = mutableSetOf<String>()
        for (index in 0 until dropped.length()) {
            val name = dropped.optString(index).trim()
            if (name.isNotEmpty()) names += name.lowercase()
        }
        if (names.isEmpty()) return
        val remaining = tags.tagsFor(transactionId).filterNot { it.lowercase() in names }
        tags.replaceFromSync(transactionId, remaining)
    }

    /**
     * Runs the catalog phase. Every failure is contained here: catalog sync
     * must never prevent money/time/ownership from landing.
     */
    private suspend fun syncCatalog(): String {
        val store = catalog ?: return CatalogSyncStatus.OK
        val client = CatalogSyncClient(
            store = store,
            tags = tags,
            transactionDao = dao,
            budget = budget,
            prefs = prefs,
            request = { method, path, data -> request(method, path, data) },
        )
        fun fail() {
            prefs.edit()
                .putString(CatalogSyncStatus.STATUS, CatalogSyncStatus.RETRY)
                .putString(CatalogSyncStatus.NOTICE, "分类目录同步异常，将自动重试")
                .putLong(CatalogSyncStatus.MS, System.currentTimeMillis())
                .apply()
        }
        val pullStatus = try {
            client.pull()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fail()
            CatalogSyncStatus.RETRY
        }
        val pushStatus = if (pullStatus == CatalogSyncStatus.UNSUPPORTED) {
            pullStatus
        } else {
            try {
                client.push()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fail()
                CatalogSyncStatus.RETRY
            }
        }
        val combined = when {
            pullStatus == CatalogSyncStatus.UNSUPPORTED ||
                pushStatus == CatalogSyncStatus.UNSUPPORTED -> CatalogSyncStatus.UNSUPPORTED
            pullStatus == CatalogSyncStatus.RETRY ||
                pushStatus == CatalogSyncStatus.RETRY -> CatalogSyncStatus.RETRY
            pullStatus == CatalogSyncStatus.CONFLICT ||
                pushStatus == CatalogSyncStatus.CONFLICT -> CatalogSyncStatus.CONFLICT
            pullStatus == CatalogSyncStatus.PENDING_STATUS ||
                pushStatus == CatalogSyncStatus.PENDING_STATUS -> CatalogSyncStatus.PENDING_STATUS
            else -> CatalogSyncStatus.OK
        }
        prefs.edit().putString(CatalogSyncStatus.STATUS, combined).apply()
        return combined
    }

    private suspend fun syncSubscriptions() {
        val subDao = db.subscriptionDao()
        val pending = subDao.getDirty()
        val ready = pending.filter { SubscriptionSyncValidation.problem(SubscriptionSyncValidation.forUpload(it)) == null }
        val batches = ready.chunked(200).ifEmpty { listOf(emptyList()) }
        for (batch in batches) {
            val response = if (batch.isEmpty()) {
                request("GET", "subscriptions")
            } else {
                val items = JSONArray()
                for (original in batch) {
                    val row = SubscriptionSyncValidation.forUpload(original)
                    items.put(JSONObject().apply {
                        put("sync_uuid", row.syncUuid)
                        row.wallosId?.let { put("wallos_id", it) }
                        if (row.serverRevision != null) put("base_revision", row.serverRevision)
                        else if (row.wallosId == null) put("base_revision", 0)
                        if (row.restoreOnSync) put("restore", true)
                        put("name", row.name)
                        put("amount_cents", row.amountCents)
                        put("currency", row.currency)
                        put("cadence", row.cadence)
                        put("next_due_ms", row.nextDueMs)
                        row.startMs?.let { put("start_ms", it) }
                        put("payment_channel", row.paymentChannel)
                        put("auto_renew", row.autoRenew)
                        put("pending_cancel", row.pendingCancel)
                        put("notify_enabled", row.notifyEnabled)
                        put("notify_days_before", row.notifyDaysBefore)
                        put("active", row.active)
                        put("note", row.note)
                        put("updated_at_ms", row.updatedAtMs)
                        row.deletedAtMs?.let { put("deleted_at_ms", it) }
                    })
                }
                request("POST", "subscriptions/push", JSONObject().put("protocol_version", 2).put("items", items))
            }
            if (response?.first != 200) {
                prefs.edit().putString("subscription_sync_status", when (response?.first) {
                    404, 405, 501 -> "unsupported"
                    409 -> "conflict"
                    else -> "retry"
                }).apply()
                return
            }

            val doc = response.second
            val expectedServerId = prefs.getString("sync_server_id", null)
            if (doc.optString("server_id") != expectedServerId) {
                prefs.edit().putString("subscription_sync_status", "identity").apply()
                return
            }
            val fxRates = doc.optJSONObject("fx_rates")?.let { rates ->
                val merged = SubscriptionFxRatesCalculator.mergeRatesJson(rates)
                prefs.edit().putString(SubscriptionFxRatesCalculator.PREFS_KEY_FX_RATES,
                    SubscriptionFxRatesCalculator.encodeRatesJson(merged)).apply()
                merged
            } ?: SubscriptionFxRatesCalculator.parseRatesJson(
                prefs.getString(SubscriptionFxRatesCalculator.PREFS_KEY_FX_RATES, null),
            )

            val snapshots = listOfNotNull(doc.optJSONArray("items"), doc.optJSONArray("tombstones"))
                .flatMap { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it) } }
            val byUuid = snapshots.associateBy { it.optString("sync_uuid") }
            val sent = batch.associateBy { it.syncUuid }
            val results = doc.optJSONArray("results") ?: JSONArray()
            for (index in 0 until results.length()) {
                val result = results.optJSONObject(index) ?: continue
                val row = sent[result.optString("sync_uuid")] ?: continue
                val current = result.optJSONObject("current") ?: byUuid[row.syncUuid]
                when (result.optString("status")) {
                    "created", "updated", "deleted" -> subDao.acknowledge(
                        row,
                        result.optLong("wallos_id").takeIf { it > 0 },
                        (current?.optLong("revision") ?: result.optLong("revision")).takeIf { it > 0 },
                    )
                    "conflict", "server_wins" -> subDao.holdConflict(
                        row, (current ?: JSONObject().put("missing", true)).toString(),
                    )
                }
            }
            for (item in snapshots) {
                val uuid = item.optString("sync_uuid")
                val previous = subDao.getBySyncUuid(uuid)
                subscriptionFromServer(item, previous, fxRates)?.let { subDao.mergeRemote(it) }
            }
        }
        val status = prefs.edit()
        if (ready.size == pending.size) status.remove("subscription_sync_status")
        else status.putString("subscription_sync_status", "invalid")
        status.apply()
    }

    suspend fun run():Boolean=withContext(Dispatchers.IO){
        // Catalog first: a local pending create gets the newest base revision,
        // and a confirmed tombstone has already remapped local rows before the
        // transaction pull. Failures are isolated inside syncCatalog().
        syncCatalog()
        if(!pull())return@withContext false
        val push=push()
        if(!push.success)return@withContext false
        if(!pull())return@withContext false
        try {
            syncSubscriptions()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Subscription sync errors must never fail or block transaction sync.
            prefs.edit().putString("subscription_sync_status", "retry").apply()
        }
        // 两个数字分开写：pending 是还没推上去的本地修改（正常现象），
        // conflictIds 才是两端都改过、需要用户逐笔决定的冲突。
        val waiting=dao.pendingCount()
        prefs.edit()
            .putInt(TransactionSyncWorker.PENDING_UPLOADS,waiting)
            .putInt(TransactionSyncWorker.PENDING_CONFLICTS,push.conflicts.size)
            .putStringSet(TransactionSyncWorker.PENDING_CONFLICT_IDS,push.conflicts.toSet())
            .putStringSet(
                TransactionSyncWorker.PENDING_CONFLICT_MISSING_IDS,
                push.missingOnServer.toSet(),
            )
            .putString("last_result",
            when{
                push.conflicts.isNotEmpty()->
                    "有 ${push.conflicts.size} 笔冲突待处理；其余修改已上传"
                waiting>0->"已同步；还有 $waiting 笔修改待上传"
                else->"双向同步成功：手机和服务器交易已更新"
            }
        ).putLong(TransactionSyncWorker.LAST_RESULT_MS,System.currentTimeMillis())
            .putLong("last_success_ms",System.currentTimeMillis()).apply()
        true
    }
}
