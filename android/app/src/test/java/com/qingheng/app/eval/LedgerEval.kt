package com.qingheng.app.eval

import com.qingheng.app.billimport.BillImportParser
import com.qingheng.app.capture.merchant.MerchantInput
import com.qingheng.app.capture.merchant.MerchantResolver
import com.qingheng.app.data.category.CategoryCatalogStore
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.merchant.otherMerchantGroups
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.notification.*
import com.qingheng.app.notification.capture.NotificationReviewCandidateFactory
import com.qingheng.app.sync.SyncServerIdentityPolicy
import com.qingheng.app.voice.VoiceEnglishParser
import com.qingheng.app.voice.VoiceTransactionParser
import java.nio.charset.Charset
import org.json.JSONArray
import org.json.JSONObject

internal object LedgerEval {
    fun evaluate(op: String, input: JSONObject): JSONObject = when (op) {
        "notification", "sms" -> notice(op, input)
        "voice" -> voice(input)
        "classify", "learn" -> classify(op, input)
        "catalog" -> catalog(input)
        "cleanup" -> cleanup(input)
        "merchant" -> {
            val resolved = MerchantResolver.resolve(MerchantInput(page = input.getString("raw")))
            JSONObject().put("merchant", resolved.canonical).put("requires_confirmation", resolved.needsConfirmation)
        }
        "bill_import" -> billImport(input)
        "capture_merge", "duplicate" -> duplicate(op, input)
        "sync_identity" -> syncIdentity(input)
        "android_backup" -> androidBackup(input)
        else -> throw UnsupportedOperationException("Unknown ledger evaluation operation")
    }

    private fun notice(op: String, input: JSONObject): JSONObject {
        val text = input.getString("text")
        val tx = if (op == "sms") SmsParser.parse(input.getString("sender"), text, EVAL_TIME)
            else NotificationParser.parse(input.getString("pkg"), input.getString("title"), text, EVAL_TIME)
        val review = tx?.let { NotificationReviewCandidateFactory.create(it, EVAL_TIME, "Evaluation candidate") }
        return JSONObject().put("is_bill", tx != null).put("review_candidate", review != null)
            .put("amount_cents", tx?.amountCents).put("direction", tx?.type).put("semantic_kind", tx?.captureKind).put("category", tx?.category)
            .put("merchant", tx?.merchant).put("account", tx?.account)
    }

    private fun voice(input: JSONObject): JSONObject {
        val text = input.getString("text")
        val draft = VoiceTransactionParser.parse(text, EVAL_TIME, evalZone)
        return JSONObject().put("is_bill", (draft.amountCents ?: 0) > 0)
            .put("amount_cents", draft.amountCents).put("direction", draft.type.name)
            .put("category", draft.category?.name).put("merchant", draft.merchant)
            .put("account", draft.account).put("note", draft.note)
            .put("language_lane", if (VoiceEnglishParser.looksEnglish(text)) "en" else "zh_mixed")
            .put("warnings", JSONArray(draft.warnings.map { it.name }.sorted()))
            .also { if (draft.dateKnown) it.addDate(draft.occurredAtMs) }
    }

    private fun classify(op: String, input: JSONObject): JSONObject {
        val merchant = input.getString("merchant")
        val classification = ClassificationInput(merchantRaw = merchant, contextText = input.getString("context"),
            direction = ClassificationDirection.valueOf(input.optString("direction", "EXPENSE")))
        CategoryLearning.clear()
        try {
            val before = CategoryClassifier.classify(classification)
            if (op == "learn") {
                val corrected = TransactionCategory.valueOf(input.getString("category"))
                repeat(input.getInt("repeats")) { CategoryLearning.record(merchant, corrected) }
            }
            val after = CategoryClassifier.classify(classification)
            return JSONObject().put("category", after.category.name).put("before_category", before.category.name)
                .put("rule", after.ruleId)
        } finally {
            CategoryLearning.clear()
        }
    }

    private fun catalog(input: JSONObject): JSONObject {
        var raw: String? = null
        val store = CategoryCatalogStore(loadRaw = { raw }, saveRaw = { raw = it })
        val name = input.getString("name")
        val target = input.optional("target")
        fun create(value: String) = store.addCustomCategory(value, "tag", 0xFF56928AL)
        val ok = when (input.getString("scenario")) {
            "create" -> create(name).isSuccess && store.find(name)?.isBuiltIn == false
            "rename" -> create(name).isSuccess &&
                store.updateCustomCategory(name, target!!, "tag", 0xFF56928AL).isSuccess &&
                // Identity is the immutable key: the old key still resolves and
                // the display name moves; the new name resolves to the same id.
                store.find(name)?.name == target && store.find(target)?.id == name
            "duplicate_name" -> create(name).isSuccess && create(name).isSuccess
            "blank_name" -> create(name).isSuccess
            "delete_one" -> create(name).isSuccess && store.deleteCategory(name).isSuccess && store.find(name) == null
            "delete_builtin" -> store.deleteCategory(name).isSuccess && store.find(name)?.isDeleted == true
            "restore_builtin" -> store.deleteCategory(name).isSuccess && store.restoreBuiltIn(name) && store.find(name)?.isDeleted == false
            "protect_other", "protect_transfer" -> store.deleteCategory(name).isSuccess
            "merge", "overwrite" -> {
                check(create(name).isSuccess)
                var incoming: String? = null
                val imported = CategoryCatalogStore(loadRaw = { incoming }, saveRaw = { incoming = it })
                val importedName = target ?: "外来分类"
                check(imported.addCustomCategory(importedName, "tag", 0xFF53928AL).isSuccess)
                val overwrite = input.getString("scenario") == "overwrite"
                store.importMerge(imported.exportJson(), overwrite)
                (store.find(name) == null) == overwrite && store.find(importedName) != null
            }
            else -> throw UnsupportedOperationException("Unknown catalog scenario")
        }
        return JSONObject().put("ok", ok).put("active_category_count", store.activeCategories().size)
    }

    private fun cleanup(input: JSONObject): JSONObject {
        val counts = input.getJSONArray("counts")
        val names = listOf("海潮集市", "白鹭果摊", "柏木杂货", "朝露亭")
        val rows = (0 until counts.length()).flatMap { i ->
            List(counts.getInt(i)) { j -> evalEntity(500L + j, names[i]).copy(id = i * 100L + j + 1) }
        }
        return JSONObject().put("groups", otherMerchantGroups(rows).size)
    }

    private fun billImport(input: JSONObject): JSONObject {
        val data = input.getString("data")
        val bytes = when (val encoding = input.getString("encoding")) {
            "UTF8_BOM" -> ("\uFEFF" + data).toByteArray()
            else -> data.toByteArray(Charset.forName(encoding))
        }
        val preview = BillImportParser.parse(bytes, input.getString("file"))
        val first = preview.validRows.firstOrNull()
        return JSONObject().put("count", preview.validRows.size).put("import_source", preview.source.name)
            .put("amount_cents", first?.amountCents).put("merchant", first?.merchant)
            .put("direction", first?.direction?.name).put("bill_status", first?.status?.name)
            .put("skipped", preview.skippedRows.size).put("parse_error_count", preview.errorRows.size)
            .also { it.addDate(first?.occurredAtMs) }
    }

    private fun duplicate(op: String, input: JSONObject): JSONObject {
        val amount = input.getLong("amount")
        val then = EVAL_TIME - input.getLong("delta")
        val merchant = input.getString("merchant")
        val previousMerchant = input.getString("existingMerchant")
        fun source(key: String): TransactionSource {
            val raw = input.getString(key)
            return TransactionSource.valueOf(if (raw == "SMS") "BANK_SMS" else raw)
        }
        val incomingSource = source("source")
        val existingSource = source("previous")
        val order = input.optional("order")
        val previousOrder = input.optional("existingOrder")
        val decision = if (op == "capture_merge") {
            val incoming = evalEntity(amount, merchant).copy(source = incomingSource.name, sourceTransactionId = order)
            val existing = evalEntity(amount, previousMerchant).copy(source = existingSource.name,
                sourceTransactionId = previousOrder, timestamp = then, id = 5)
            if (CaptureMergePolicy.isSamePayment(existing, incoming)) "SAME" else "NEW"
        } else {
            val incoming = TransactionCandidate(amount, TransactionType.EXPENSE, CandidateNature.PAYMENT,
                CompletionEvidence.SETTLED, EVAL_TIME, EVAL_TIME, incomingSource, order, merchant)
            val existing = DuplicateResolver.ExistingTx(5, amount, TransactionType.EXPENSE, then,
                existingSource, previousMerchant, previousOrder)
            DuplicateResolver.resolve(incoming, listOf(existing)).decision.name
        }
        return JSONObject().put("duplicate", decision == "SAME").put("decision", decision)
    }

    private fun syncIdentity(input: JSONObject): JSONObject {
        val known = "6c60e23993704df88a96791155b46cba"
        val next = "4a308147396648e7b6ad603041015981"
        val decision = when (input.getString("scenario")) {
            "identity_different" -> SyncServerIdentityPolicy.evaluate(known, 51, next, 76)
            "identity_cursor_ahead" -> SyncServerIdentityPolicy.evaluate(known, 92, known, 76)
            "identity_unknown_cursor" -> SyncServerIdentityPolicy.evaluate(null, 44, known, 76)
            else -> throw UnsupportedOperationException("Unknown server identity scenario")
        }
        return JSONObject().put("expected_action", decision.name)
    }
}

internal fun evalEntity(amount: Long, merchant: String) = TransactionEntity(
    amountCents = amount, type = "EXPENSE", category = "OTHER", merchant = merchant,
    source = "WECHAT", timestamp = EVAL_TIME,
)
