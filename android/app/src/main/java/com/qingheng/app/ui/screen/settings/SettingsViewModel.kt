package com.qingheng.app.ui.screen.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.billexport.BillExport
import com.qingheng.app.billexport.BillExportFilter
import com.qingheng.app.billexport.BillExportFormat
import com.qingheng.app.billexport.BillExportSnapshot
import com.qingheng.app.billexport.BillExportXlsx
import com.qingheng.app.billexport.select
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.tag.TagRepository
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.notification.KeepAliveService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val prefs: SettingsPreferences,
    private val transactionDao: TransactionDao,
    private val repository: TransactionRepository,
    private val tagRepository: TagRepository,
) : ViewModel() {

    val tags: StateFlow<List<TagUsageRow>> = tagRepository.observeActiveWithUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val keepAliveEnabled: StateFlow<Boolean> = prefs.observeKeepAliveEnabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val successNotificationsEnabled: StateFlow<Boolean> =
        prefs.observeSuccessNotificationsEnabled()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** CSV export keeps the four optional columns unless the user turns them off. */
    val csvIncludeOptionalColumns: StateFlow<Boolean> =
        prefs.observeCsvIncludeOptionalColumns()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setCsvIncludeOptionalColumns(enabled: Boolean) {
        viewModelScope.launch { prefs.setCsvIncludeOptionalColumns(enabled) }
    }

    val merchantRules: StateFlow<Map<String, String>> =
        prefs.observeMerchantRules()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** 存储里的规则 JSON 解析失败时不再假装「还没有规则」。 */
    val merchantRulesCorrupt: StateFlow<Boolean> =
        prefs.observeMerchantRulesCorrupt()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val learningDisabled: StateFlow<Set<String>> = prefs.observeLearningDisabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    // 「添加规则」面板的候选：只在进入页面时读一次，商户名不会频繁变化，
    // 不值得为它常驻一个数据库观察者。
    private val _recentMerchants = MutableStateFlow<List<String>>(emptyList())
    val recentMerchants: StateFlow<List<String>> = _recentMerchants.asStateFlow()

    init {
        viewModelScope.launch {
            _recentMerchants.value = runCatching {
                transactionDao.recentMerchants(RECENT_MERCHANT_LIMIT)
            }.getOrDefault(emptyList())
        }
    }

    val cleanupTransactions = repository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun categorizeOther(
        merchant: String,
        singleId: Long?,
        categoryKey: String,
        remember: Boolean,
        onComplete: (Int) -> Unit = {},
    ) {
        viewModelScope.launch {
            val updated = repository.categorizeOther(merchant, singleId, categoryKey, remember)
            onComplete(updated)
        }
    }

    fun clearMerchantRules() {
        viewModelScope.launch { prefs.clearMerchantRules() }
    }

    /**
     * 商户分类记忆页的保存：新增时 [previousMerchant] 为 null，编辑时传原商户名，
     * 改名会先删旧 key 再写新 key（见 SettingsPreferences.saveMerchantRule）。
     */
    fun saveMerchantRule(
        previousMerchant: String?,
        merchant: String,
        categoryKey: String,
        learningPaused: Boolean,
        applyToHistory: Boolean = true,
        onComplete: (Int) -> Unit = {},
    ) {
        viewModelScope.launch {
            prefs.saveMerchantRule(previousMerchant, merchant, categoryKey, learningPaused)
            val updated = if (applyToHistory) {
                repository.applyMerchantRuleToHistory(merchant, categoryKey)
            } else {
                0
            }
            onComplete(updated)
        }
    }

    fun removeMerchantRule(merchant: String) {
        viewModelScope.launch { prefs.removeMerchantRule(merchant) }
    }

    fun setLearningDisabled(merchant: String, disabled: Boolean) {
        viewModelScope.launch { prefs.disableCategoryLearning(merchant, disabled) }
    }

    suspend fun countByCategory(categoryKey: String): Int = withContext(Dispatchers.IO) {
        repository.countByCategory(categoryKey)
    }

    suspend fun reassignCategory(sourceKey: String, targetKey: String): Int = withContext(Dispatchers.IO) {
        repository.reassignCategory(sourceKey, targetKey)
    }

    suspend fun createTag(name: String) = withContext(Dispatchers.IO) {
        tagRepository.createTag(name)
    }

    suspend fun renameTag(tagId: Long, name: String) = withContext(Dispatchers.IO) {
        tagRepository.renameTag(tagId, name)
    }

    suspend fun deleteTag(tagId: Long) = withContext(Dispatchers.IO) {
        tagRepository.deleteTag(tagId)
    }

    suspend fun tagUsageCount(tagId: Long): Int = withContext(Dispatchers.IO) {
        tagRepository.usageCount(tagId)
    }

    fun setKeepAlive(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setKeepAliveEnabled(enabled)
            if (enabled) KeepAliveService.start(appContext) else KeepAliveService.stop(appContext)
        }
    }

    fun setSuccessNotifications(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setSuccessNotificationsEnabled(enabled)
        }
    }

    /** Snapshot used by the export sheet's live preview. */
    internal suspend fun loadExportSnapshot(): BillExportSnapshot = withContext(Dispatchers.IO) {
        BillExportSnapshot(
            transactions = transactionDao.observeAll().first(),
            tagsByTransaction = tagRepository.observeLinks().first()
                .groupBy({ it.transactionId }, { it.name }),
            categories = CategoryCatalog.get(appContext).activeCategories(),
        )
    }

    /**
     * Writes the selected scope as CSV or XLSX. The file is read from a fresh
     * snapshot so a ledger change between preview and save cannot produce a
     * file that disagrees with the last preview more than the data changed.
     */
    internal fun exportBills(
        uri: Uri,
        filter: BillExportFilter,
        format: BillExportFormat,
        includeOptionalColumns: Boolean,
        onResult: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    val selection = filter.select(loadExportSnapshot())
                    val output = appContext.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Unable to open document output stream")
                    output.use {
                        when (format) {
                            BillExportFormat.CSV -> it.write(
                                BillExport.csvBytes(
                                    selection.records,
                                    includeOptional = includeOptionalColumns,
                                ),
                            )
                            BillExportFormat.XLSX -> it.write(
                                BillExportXlsx.bytes(
                                    selection.records,
                                    totalCents = selection.totals.grossCents,
                                ),
                            )
                        }
                    }
                }
                AppLanguage.tr(appContext, "账单已导出")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppLanguage.tr(appContext, "账单导出失败")
            }
            onResult(message)
        }
    }

    fun refreshRecentMerchants() {
        viewModelScope.launch {
            _recentMerchants.value = runCatching {
                transactionDao.recentMerchants(RECENT_MERCHANT_LIMIT)
            }.getOrDefault(emptyList())
        }
    }

    fun refreshAllLedgerIcons(onResult: (Int) -> Unit) {
        viewModelScope.launch {
            val store = com.qingheng.app.data.merchant.CustomMerchantIconStore.get(appContext)
            val updated = repository.refreshAllLedgerIcons(store)
            onResult(updated)
        }
    }

    fun applyCustomMerchantIcon(
        merchant: String,
        iconKey: String?,
        iconPath: String?,
        applyToAllHistory: Boolean,
        onComplete: (Int) -> Unit = {},
    ) {
        viewModelScope.launch {
            val count = repository.applyMerchantIcon(
                transactionId = null,
                merchant = merchant,
                iconKey = iconKey,
                iconPath = iconPath,
                applyToAllHistory = applyToAllHistory,
            )
            onComplete(count)
        }
    }

    companion object {
        /** 「最近商户」候选数量：覆盖常用与历史商户。 */
        const val RECENT_MERCHANT_LIMIT = 150
    }
}
