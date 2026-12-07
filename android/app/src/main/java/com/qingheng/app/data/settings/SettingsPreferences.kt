package com.qingheng.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.qingheng.app.billexport.BillExportField
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.merchant.MerchantRules
import com.qingheng.app.notification.CategoryLearning
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

// 顶层属性：app 全局只有一份 settings DataStore
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings_prefs")

// 全局设置项。目前只放前台保活开关，后续可以扩展。
@Singleton
class SettingsPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val parseFailureLock = Any()
    @Volatile private var lastParseFailureReportMs = 0L

    fun observeKeepAliveEnabled(): Flow<Boolean> =
        context.settingsDataStore.data.map { it[KEY_KEEP_ALIVE] ?: false }

    suspend fun setKeepAliveEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_KEEP_ALIVE] = enabled }
    }

    fun observeSuccessNotificationsEnabled(): Flow<Boolean> =
        context.settingsDataStore.data.map { it[KEY_SUCCESS_NOTIFICATIONS] ?: true }

    suspend fun setSuccessNotificationsEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[KEY_SUCCESS_NOTIFICATIONS] = enabled }
    }

    suspend fun successNotificationsEnabledNow(): Boolean =
        context.settingsDataStore.data.first()[KEY_SUCCESS_NOTIFICATIONS] ?: true

    /**
     * Export field selection, stored as comma-separated [BillExportField]
     * names. A missing value means the default combination; unknown names are
     * ignored and the locked fields are always restored.
     */
    internal suspend fun setExportFields(fields: Set<BillExportField>) {
        context.settingsDataStore.edit {
            it[KEY_EXPORT_FIELDS] = BillExportField.encodeStored(fields)
        }
    }

    internal suspend fun exportFieldsNow(): Set<BillExportField> =
        BillExportField.parseStored(context.settingsDataStore.data.first()[KEY_EXPORT_FIELDS])

    /**
     * 采集自动合并的一次性纠正标记。只写 prefs，不动数据库结构；版本号变化
     * （例如以后规则再收紧）会重新跑一遍纠正。
     */
    suspend fun captureDuplicateRepairDone(): Boolean =
        context.settingsDataStore.data.first()[KEY_CAPTURE_DUPLICATE_REPAIR] ==
            CAPTURE_DUPLICATE_REPAIR_VERSION

    suspend fun markCaptureDuplicateRepairDone() {
        context.settingsDataStore.edit {
            it[KEY_CAPTURE_DUPLICATE_REPAIR] = CAPTURE_DUPLICATE_REPAIR_VERSION
        }
    }

    // 同步读快照值。在 MainActivity.onCreate 里只需要"当前值"决定是否启动 Service，
    // 不需要 observe；用 runBlocking 拿一下，DataStore 本地读很快不会卡 UI。
    fun keepAliveEnabledBlocking(): Boolean = runBlocking {
        context.settingsDataStore.data.first()[KEY_KEEP_ALIVE] ?: false
    }

    fun observeMerchantRules(): Flow<Map<String, String>> =
        context.settingsDataStore.data.map { prefs ->
            val (counts, disabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val learned = counts.mapNotNull { (merchant, categories) ->
                if (merchant in disabled) return@mapNotNull null
                val sorted = categories.entries.sortedByDescending { it.value }
                val first = sorted.firstOrNull() ?: return@mapNotNull null
                val second = sorted.getOrNull(1)?.value ?: 0
                if (first.value >= 2 && first.value > second) merchant to first.key else null
            }.toMap()
            learned + parseMerchantRules(prefs[KEY_MERCHANT_RULES])
        }

    fun merchantRulesBlocking(): Map<String, String> = runBlocking {
        parseMerchantRules(context.settingsDataStore.data.first()[KEY_MERCHANT_RULES])
    }

    fun observeLearningDisabled(): Flow<Set<String>> =
        context.settingsDataStore.data.map { prefs ->
            parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING]).second
        }

    /**
     * True when the stored JSON cannot be parsed at all. The rules flow degrades
     * to an empty map; the settings row uses this to say so instead of showing
     * "修改分类即记住" as if nothing had ever been configured.
     */
    fun observeMerchantRulesCorrupt(): Flow<Boolean> =
        context.settingsDataStore.data.map { prefs ->
            parseMerchantRulesJson(prefs[KEY_MERCHANT_RULES]).corrupt ||
                parseCategoryLearningJson(prefs[KEY_CATEGORY_LEARNING]).corrupt
        }

    fun categoryLearningBlocking(): Pair<Map<String, Map<String, Int>>, Set<String>> =
        runBlocking {
            parseCategoryLearning(context.settingsDataStore.data.first()[KEY_CATEGORY_LEARNING])
        }

    suspend fun recordCategoryLearning(merchant: String, categoryKey: String) {
        val key = MerchantRules.normalize(merchant)
        val category = categoryKey.trim()
        if (key.isBlank() || category.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val (counts, disabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val updated = counts.toMutableMap()
            val merchantCounts = updated[key].orEmpty().toMutableMap()
            merchantCounts[category] = (merchantCounts[category] ?: 0) + 1
            updated[key] = merchantCounts
            prefs[KEY_CATEGORY_LEARNING] = encodeCategoryLearning(updated, disabled)
        }
        CategoryLearning.record(key, category)
    }

    suspend fun removeCategoryLearning(merchant: String) {
        val key = MerchantRules.normalize(merchant)
        if (key.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val (counts, disabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val updated = counts.toMutableMap()
            updated.remove(key)
            val updatedDisabled = disabled.toMutableSet().also { it.remove(key) }
            prefs[KEY_CATEGORY_LEARNING] = encodeCategoryLearning(updated, updatedDisabled)
        }
        CategoryLearning.remove(key)
    }

    suspend fun disableCategoryLearning(merchant: String, disabled: Boolean) {
        val key = MerchantRules.normalize(merchant)
        if (key.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val (counts, currentDisabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val updatedDisabled = currentDisabled.toMutableSet()
            if (disabled) updatedDisabled.add(key) else updatedDisabled.remove(key)
            prefs[KEY_CATEGORY_LEARNING] = encodeCategoryLearning(counts, updatedDisabled)
        }
        if (disabled) CategoryLearning.disable(key) else CategoryLearning.enable(key)
    }

    suspend fun rememberMerchantCategory(merchant: String, categoryKey: String) {
        val key = MerchantRules.normalize(merchant)
        val category = categoryKey.trim()
        if (key.isBlank() || category.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val rules = parseMerchantRules(prefs[KEY_MERCHANT_RULES]).toMutableMap()
            rules[key] = category
            val json = JSONObject()
            rules.forEach { (merchant, value) -> json.put(merchant, value) }
            prefs[KEY_MERCHANT_RULES] = json.toString()
        }
        MerchantRules.put(key, category)
    }

    /**
     * 商户分类记忆页的一次保存：改商户名（先 remove 旧 key 再写新 key）、改分类、
     * 设置「暂停学习」三件事写在同一次 DataStore edit 里，列表不会看到改了一半的规则。
     *
     * [previousMerchant] 为 null 表示新增；改名前后的学习暂停状态跟着 key 一起搬过去。
     * 存储格式与同步协议不变。
     */
    suspend fun saveMerchantRule(
        previousMerchant: String?,
        merchant: String,
        categoryKey: String,
        learningPaused: Boolean,
    ) {
        val newKey = MerchantRules.normalize(merchant)
        val category = categoryKey.trim()
        if (newKey.isBlank() || category.isEmpty()) return
        val oldKey = previousMerchant
            ?.let(MerchantRules::normalize)
            ?.takeIf { it.isNotBlank() && it != newKey }

        context.settingsDataStore.edit { prefs ->
            val rules = parseMerchantRules(prefs[KEY_MERCHANT_RULES]).toMutableMap()
            if (oldKey != null) rules.remove(oldKey)
            rules[newKey] = category
            val json = JSONObject()
            rules.forEach { (name, value) -> json.put(name, value) }
            prefs[KEY_MERCHANT_RULES] = json.toString()

            val (counts, disabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val updatedCounts = counts.toMutableMap()
            val updatedDisabled = disabled.toMutableSet()
            if (oldKey != null) {
                // 旧名字的学习计数和暂停标记都不再属于任何规则。
                updatedCounts.remove(oldKey)
                if (updatedDisabled.remove(oldKey)) updatedDisabled.add(newKey)
            }
            if (learningPaused) updatedDisabled.add(newKey) else updatedDisabled.remove(newKey)
            prefs[KEY_CATEGORY_LEARNING] = encodeCategoryLearning(updatedCounts, updatedDisabled)
        }

        if (oldKey != null) {
            MerchantRules.remove(oldKey)
            CategoryLearning.remove(oldKey)
        }
        MerchantRules.put(newKey, category)
        if (learningPaused) CategoryLearning.disable(newKey) else CategoryLearning.enable(newKey)
    }

    suspend fun clearMerchantRules() {
        context.settingsDataStore.edit {
            it.remove(KEY_MERCHANT_RULES)
            it.remove(KEY_CATEGORY_LEARNING)
        }
        MerchantRules.clear()
        CategoryLearning.clear()
    }

    suspend fun removeMerchantRule(merchant: String) {
        val key = MerchantRules.normalize(merchant)
        if (key.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val rules = parseMerchantRules(prefs[KEY_MERCHANT_RULES]).toMutableMap()
            rules.remove(key)
            val json = JSONObject()
            rules.forEach { (name, category) -> json.put(name, category) }
            prefs[KEY_MERCHANT_RULES] = json.toString()

            val (counts, disabled) = parseCategoryLearning(prefs[KEY_CATEGORY_LEARNING])
            val updatedCounts = counts.toMutableMap()
            updatedCounts.remove(key)
            val updatedDisabled = disabled.toMutableSet().also { it.remove(key) }
            prefs[KEY_CATEGORY_LEARNING] = encodeCategoryLearning(updatedCounts, updatedDisabled)
        }
        MerchantRules.remove(key)
        CategoryLearning.remove(key)
    }

    private fun parseCategoryLearning(
        raw: String?,
    ): Pair<Map<String, Map<String, Int>>, Set<String>> {
        val parsed = parseCategoryLearningJson(raw)
        reportCorruptJson(kind = "学习数据", raw = raw, corrupt = parsed.corrupt)
        return parsed.counts to parsed.disabled
    }

    private fun parseMerchantRules(raw: String?): Map<String, String> {
        val parsed = parseMerchantRulesJson(raw)
        reportCorruptJson(kind = "分类规则", raw = raw, corrupt = parsed.corrupt)
        return parsed.rules
    }

    private fun encodeCategoryLearning(
        counts: Map<String, Map<String, Int>>,
        disabled: Set<String>,
    ): String {
        val countsJson = JSONObject()
        counts.forEach { (merchant, categories) ->
            val merchantJson = JSONObject()
            categories.forEach { (category, count) -> merchantJson.put(category, count) }
            countsJson.put(merchant, merchantJson)
        }
        val disabledJson = org.json.JSONArray()
        disabled.sorted().forEach(disabledJson::put)
        return JSONObject().apply {
            put("counts", countsJson)
            put("disabled", disabledJson)
        }.toString()
    }

    /**
     * Parse failures used to degrade to an empty map with no trace. Log once per
     * interval so a flow re-reading the same broken value does not flood the
     * diagnostics ring; the raw text is never logged (it contains merchant names).
     */
    private fun reportCorruptJson(kind: String, raw: String?, corrupt: Boolean) {
        if (!corrupt || raw.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        synchronized(parseFailureLock) {
            if (now - lastParseFailureReportMs < PARSE_FAILURE_REPORT_INTERVAL_MS) return
            lastParseFailureReportMs = now
        }
        ServiceHealthLog.record(
            context = context,
            channel = ServiceHealthLog.CHANNEL_APP,
            event = ServiceHealthLog.EVENT_ERROR,
            summary = "商户${kind}读取失败，已按空数据继续",
            detail = "len=${raw.length}",
        )
    }

    companion object {
        private val KEY_KEEP_ALIVE = booleanPreferencesKey("keep_alive_enabled")
        private val KEY_SUCCESS_NOTIFICATIONS =
            booleanPreferencesKey("success_notifications_enabled")
        private val KEY_EXPORT_FIELDS = stringPreferencesKey("export_fields")
        private val KEY_MERCHANT_RULES = stringPreferencesKey("merchant_category_rules")
        private val KEY_CATEGORY_LEARNING = stringPreferencesKey("category_learning")
        private val KEY_CAPTURE_DUPLICATE_REPAIR =
            stringPreferencesKey("capture_duplicate_repair_version")
        private const val CAPTURE_DUPLICATE_REPAIR_VERSION = "1"
        /** 同一份坏 JSON 被流程反复读取时，诊断日志最多每分钟记一次。 */
        private const val PARSE_FAILURE_REPORT_INTERVAL_MS = 60_000L
        // Legacy success_page_capture_enabled and compatibility_accessibility_enabled
        // keys are intentionally ignored: page recognition now runs with the service.
    }
}

internal data class MerchantRulesParseResult(
    val rules: Map<String, String>,
    val corrupt: Boolean,
)

/**
 * Pure JSON decode. [corrupt] means the stored value could not be parsed at all,
 * not that one merchant's category was unknown; callers must not hide that behind
 * an empty map.
 *
 * The value is a category key, not necessarily an enum name: custom categories
 * (and server-only built-ins such as SUBSCRIPTION from older app versions) must
 * survive a read/edit/write cycle instead of being silently dropped.
 */
internal fun parseMerchantRulesJson(raw: String?): MerchantRulesParseResult {
    if (raw.isNullOrBlank()) return MerchantRulesParseResult(emptyMap(), corrupt = false)
    return runCatching {
        val json = JSONObject(raw)
        val rules = buildMap {
            json.keys().forEach { merchant ->
                if (merchant.isBlank()) return@forEach
                runCatching { json.getString(merchant).trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { put(merchant, it) }
            }
        }
        MerchantRulesParseResult(rules, corrupt = false)
    }.getOrElse {
        MerchantRulesParseResult(emptyMap(), corrupt = true)
    }
}

internal data class CategoryLearningParseResult(
    val counts: Map<String, Map<String, Int>>,
    val disabled: Set<String>,
    val corrupt: Boolean,
)

internal fun parseCategoryLearningJson(raw: String?): CategoryLearningParseResult {
    if (raw.isNullOrBlank()) {
        return CategoryLearningParseResult(emptyMap(), emptySet(), corrupt = false)
    }
    return runCatching {
        val json = JSONObject(raw)
        val countsJson = json.optJSONObject("counts") ?: JSONObject()
        val counts = buildMap {
            countsJson.keys().forEach { merchant ->
                val categoriesJson = countsJson.optJSONObject(merchant) ?: return@forEach
                val values = buildMap {
                    categoriesJson.keys().forEach { category ->
                        val key = category.trim()
                        val count = categoriesJson.optInt(category)
                        if (key.isNotEmpty() && count > 0) put(key, count)
                    }
                }
                if (values.isNotEmpty()) put(merchant, values)
            }
        }
        val disabledJson = json.optJSONArray("disabled") ?: org.json.JSONArray()
        val disabled = buildSet {
            for (index in 0 until disabledJson.length()) {
                disabledJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
        CategoryLearningParseResult(counts, disabled, corrupt = false)
    }.getOrElse {
        CategoryLearningParseResult(emptyMap(), emptySet(), corrupt = true)
    }
}
