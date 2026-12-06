package com.qingheng.app.eval

import com.qingheng.app.BuildConfig
import com.qingheng.app.backup.BackupRestoreOptions
import com.qingheng.app.backup.BackupStorage
import com.qingheng.app.backup.BudgetMonthBackup
import com.qingheng.app.backup.FullBackupManager
import com.qingheng.app.backup.MerchantRulesBackup
import com.qingheng.app.backup.SettingsWriteResult
import com.qingheng.app.data.budget.BudgetSettings
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryCatalogStore
import com.qingheng.app.data.local.entity.SubscriptionEntity
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.tag.TagBackupEntry
import com.qingheng.app.data.tag.TagRestoreResult
import com.qingheng.app.data.tag.TransactionTagBackupEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Storage port for synthetic rows and preferences. All ZIP semantics are exercised by FullBackupManager. */
private class LocalStorage(private val evidence: File, initial: List<TransactionEntity> = emptyList()) : BackupStorage {
    val rows = initial.toMutableList()

    override suspend fun readTransactions() = rows.toList()
    override suspend fun insertTransactions(inserts: List<TransactionEntity>): List<Long> =
        inserts.map { transaction ->
            val id = if (transaction.id > 0L && rows.none { it.id == transaction.id }) {
                transaction.id
            } else {
                (rows.maxOfOrNull { it.id } ?: 0L) + 1L
            }
            rows += transaction.copy(id = id)
            id
        }

    override suspend fun readTags() = emptyList<TagBackupEntry>()
    override suspend fun readTransactionTags() = emptyList<TransactionTagBackupEntry>()
    override suspend fun restoreTags(
        tags: List<TagBackupEntry>,
        links: List<TransactionTagBackupEntry>,
        transactionIds: Map<Long, Long>,
    ) = TagRestoreResult()

    override suspend fun updateTransactions(updates: List<TransactionEntity>): Int {
        for (update in updates) rows[rows.indexOfFirst { it.id == update.id }] = update
        return updates.size
    }

    override suspend fun readSubscriptions() = emptyList<SubscriptionEntity>()
    override suspend fun upsertSubscription(subscription: SubscriptionEntity) = error("Unexpected subscription")
    override suspend fun readBudgets(transactionMonths: Set<String>) = emptyList<BudgetMonthBackup>()
    override suspend fun writeBudget(month: String, settings: BudgetSettings, overwrite: Boolean) = error("Unexpected budget")
    override suspend fun readMerchantRules() = MerchantRulesBackup()
    override suspend fun writeMerchantRules(data: MerchantRulesBackup, overwrite: Boolean) = 0 to 0
    override suspend fun readNonSensitiveSettings() = emptyMap<String, Any?>()
    override suspend fun writeNonSensitiveSettings(settings: Map<String, Any?>, overwrite: Boolean) = SettingsWriteResult(0, 0)
    override fun listEvidenceFiles() = emptyMap<String, File>()
    override fun evidenceTargetDir() = evidence
}

private fun preferences(): CategoryCatalogStore {
    var raw: String? = null
    return CategoryCatalogStore(loadRaw = { raw }, saveRaw = { raw = it })
}

internal fun androidBackup(input: JSONObject): JSONObject = runBlocking {
    val directory = Files.createTempDirectory("open-margin-zip-eval").toFile()
    // Replace the platform SharedPreferences-backed singleton with the real store
    // over isolated test preferences. Production export, merge and restore remain in use.
    val slot = CategoryCatalog::class.java.getDeclaredField("store").apply { isAccessible = true }
    val previous = slot.get(CategoryCatalog)
    try {
        val sourceCatalog = preferences()
        val target = preferences()
        val scenario = input.getString("scenario")
        val custom = if (scenario == "android_merged_categories") "临时食材" else "岛上通勤"
        check(sourceCatalog.addCustomCategory(custom, "tag", 0xFF9C7860L).isSuccess)
        if (scenario == "android_tombstone_categories") check(sourceCatalog.deleteCategory("SHOPPING").isSuccess)
        if (scenario == "android_merged_categories") {
            check(target.addCustomCategory("山下书房", "tag", 0xFF9C7850L).isSuccess)
        }
        val raw = input.getJSONArray("amounts")
        val sourceRows = List(raw.length()) { i ->
            evalEntity(raw.getLong(i), "Archive fixture " + (i + 1)).copy(
                id = i.toLong() + 1, timestamp = EVAL_TIME + i * 163_000L,
                category = custom, type = if (i == 1) "INCOME" else "EXPENSE",
            )
        }
        val bytes = ByteArrayOutputStream()
        slot.set(CategoryCatalog, sourceCatalog)
        val exported = FullBackupManager(
            LocalStorage(directory, sourceRows),
            BuildConfig.VERSION_NAME,
            evalZone,
            nowProvider = { EVAL_TIME },
        ).exportToZip(bytes, includeEvidence = false)
        slot.set(CategoryCatalog, target)
        val destination = LocalStorage(directory)
        FullBackupManager(
            destination,
            BuildConfig.VERSION_NAME,
            evalZone,
            nowProvider = { EVAL_TIME },
        ).restoreFromZip(
                bytes.toByteArray().inputStream(),
                BackupRestoreOptions(
                    restoreEvidence = false,
                    overwriteExistingConfigs = scenario == "android_tombstone_categories",
                ),
            )

        val categories = FullBackupManager.ENTRY_CATEGORIES in exported.checksums &&
            target.find(custom) != null &&
            (scenario != "android_tombstone_categories" || target.find("SHOPPING")?.isDeleted == true) &&
            (scenario != "android_merged_categories" || target.find("山下书房") != null)
        val expected = sourceRows.associateBy { it.merchant }
        val actual = destination.rows.associateBy { it.merchant }
        val deviation = (expected.keys + actual.keys).sumOf {
            abs((expected[it]?.amountCents ?: 0L) - (actual[it]?.amountCents ?: 0L))
        }
        val faithful = categories && expected.keys == actual.keys && destination.rows.size == sourceRows.size &&
            expected.all { (key, tx) ->
                actual[key]?.let { it.amountCents == tx.amountCents && it.type == tx.type &&
                    it.category == tx.category && it.timestamp == tx.timestamp } == true
            }
        JSONObject().put("backup_fidelity", faithful).put("backup_amount_deviation_cents", deviation)
            .put("category_restored", categories).put("restored_count", destination.rows.size)
    } finally {
        slot.set(CategoryCatalog, previous)
        directory.deleteRecursively()
    }
}
