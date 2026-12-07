package com.qingheng.app.ui.screen.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.billexport.BillExport
import com.qingheng.app.billexport.BillExportFilter
import com.qingheng.app.billexport.BillExportFormat
import com.qingheng.app.billexport.BillExportLabels
import com.qingheng.app.billexport.BillExportRequest
import com.qingheng.app.billexport.BillExportRequestCodec
import com.qingheng.app.billexport.BillExportSnapshot
import com.qingheng.app.billexport.BillExportSummary
import com.qingheng.app.billexport.BillExportXlsx
import com.qingheng.app.billexport.summarize
import com.qingheng.app.data.MoneyAmount
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.CalendarDateText
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import com.qingheng.app.ui.components.LedgerFilterChip
import com.qingheng.app.ui.components.LedgerFilterRow
import com.qingheng.app.ui.components.QingGestureSheet
import com.qingheng.app.ui.components.QingSwitch
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.screen.transactions.LedgerDateRange
import com.qingheng.app.ui.screen.transactions.LedgerDateRangePolicy
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.qingColors
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class ExportStep { RANGE, FORMAT }

private enum class ExportPicker(val zh: String, val en: String) {
    MERCHANT("选择商户", "Choose merchants"),
    CATEGORY("选择分类", "Choose categories"),
    TAG("选择标签", "Choose tags"),
    ACCOUNT("选择账户", "Choose accounts"),
}

private enum class ExportDateEnd { START, END }

private enum class ExportTimePreset(val zh: String, val en: String) {
    ALL("全部", "All time"),
    THIS_MONTH("本月", "This month"),
    LAST_MONTH("上月", "Last month"),
    LAST_3_MONTHS("近3月", "Last 3 months"),
    THIS_YEAR("今年", "This year"),
    CUSTOM("自定义", "Custom"),
}

private data class ExportPickerItem(
    val key: String,
    val label: String,
    val depth: Int = 0,
    val note: String? = null,
    val checked: Boolean = false,
    val enabled: Boolean = true,
)

private fun bilingual(zh: String, en: String): String =
    if (AppLanguage.current() == AppLanguage.ENGLISH) en else zh

/**
 * Keeps an in-flight export alive when Android recreates the activity while
 * the system document picker is in front: the launcher re-registers with the
 * same saved key, and this request tells the result callback what to write.
 */
private val BillExportRequestSaver = Saver<BillExportRequest?, String>(
    save = { request -> request?.let(BillExportRequestCodec::encode) ?: "" },
    restore = { encoded -> BillExportRequestCodec.decode(encoded) },
)

/**
 * Export flow: choose scope, see the exact "N 笔 · 合计 ¥X" preview, then pick
 * CSV or Excel. The sheet owns the document launchers so both entry points
 * (Settings and the ledger toolbar) share one flow.
 */
@Composable
internal fun BillExportSheet(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
) {
    var snapshot by remember { mutableStateOf<BillExportSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshot = runCatching { viewModel.loadExportSnapshot() }.getOrNull()
        loadFailed = snapshot == null
        loading = false
    }

    var step by remember { mutableStateOf(ExportStep.RANGE) }
    var preset by remember { mutableStateOf(ExportTimePreset.ALL) }
    var customRange by remember { mutableStateOf<LedgerDateRange?>(null) }
    var merchants by remember { mutableStateOf<Set<String>>(emptySet()) }
    var categoryKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var tagNames by remember { mutableStateOf<Set<String>>(emptySet()) }
    var accounts by remember { mutableStateOf<Set<String>>(emptySet()) }
    var statuses by remember { mutableStateOf(BillExportFilter.DEFAULT_REVIEW_STATUSES) }
    var minAmount by remember { mutableStateOf("") }
    var maxAmount by remember { mutableStateOf("") }
    var picker by remember { mutableStateOf<ExportPicker?>(null) }
    var pickerQuery by remember { mutableStateOf("") }
    var dateEnd by remember { mutableStateOf<ExportDateEnd?>(null) }
    var format by remember { mutableStateOf(BillExportFormat.CSV) }
    val includeOptionalColumns by viewModel.csvIncludeOptionalColumns.collectAsState()
    var exporting by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var pendingRequest by rememberSaveable(stateSaver = BillExportRequestSaver) {
        mutableStateOf<BillExportRequest?>(null)
    }

    val minCents = remember(minAmount) {
        minAmount.takeIf { it.isNotBlank() }?.let(MoneyAmount::cents)
    }
    val maxCents = remember(maxAmount) {
        maxAmount.takeIf { it.isNotBlank() }?.let(MoneyAmount::cents)
    }
    val amountInvalid = (minAmount.isNotBlank() && minCents == null) ||
        (maxAmount.isNotBlank() && maxCents == null) ||
        (minCents != null && maxCents != null && minCents > maxCents)

    val filter = remember(
        preset, customRange, merchants, categoryKeys, tagNames, accounts,
        statuses, minCents, maxCents,
    ) {
        val range = exportRangeMs(preset, customRange)
        BillExportFilter(
            startMs = range.first,
            endMs = range.second,
            merchants = merchants,
            categoryKeys = categoryKeys,
            tagNames = tagNames,
            accounts = accounts,
            reviewStatuses = statuses,
            minAmountCents = minCents,
            maxAmountCents = maxCents,
        )
    }

    val preview by produceState<BillExportSummary?>(null, snapshot, filter) {
        val current = snapshot
        value = if (current == null) {
            null
        } else {
            withContext(Dispatchers.Default) { filter.summarize(current) }
        }
    }

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val request = pendingRequest
        pendingRequest = null
        if (uri != null && request != null) {
            exporting = true
            feedback = null
            viewModel.exportBills(
                uri,
                request.filter,
                request.format,
                request.includeOptionalColumns,
            ) { message ->
                feedback = message
                exporting = false
            }
        }
    }
    val xlsxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ),
    ) { uri ->
        val request = pendingRequest
        pendingRequest = null
        if (uri != null && request != null) {
            exporting = true
            feedback = null
            viewModel.exportBills(
                uri,
                request.filter,
                request.format,
                request.includeOptionalColumns,
            ) { message ->
                feedback = message
                exporting = false
            }
        }
    }

    fun launchExport() {
        if (amountInvalid || preview == null) return
        val request = BillExportRequest(filter, format, includeOptionalColumns)
        pendingRequest = request
        when (format) {
            BillExportFormat.CSV -> csvLauncher.launch(BillExport.defaultFileName())
            BillExportFormat.XLSX -> xlsxLauncher.launch(BillExportXlsx.defaultFileName())
        }
    }

    fun clearAll() {
        preset = ExportTimePreset.ALL
        customRange = null
        merchants = emptySet()
        categoryKeys = emptySet()
        tagNames = emptySet()
        accounts = emptySet()
        statuses = BillExportFilter.DEFAULT_REVIEW_STATUSES
        minAmount = ""
        maxAmount = ""
    }

    BackHandler(enabled = !exporting && picker != null) {
        picker = null
        pickerQuery = ""
    }
    BackHandler(enabled = !exporting && picker == null && step == ExportStep.FORMAT) {
        step = ExportStep.RANGE
    }

    QingGestureSheet(onDismissRequest = onDismiss, canDismiss = !exporting) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 760.dp)
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val activePicker = picker
            when {
                activePicker != null -> {
                    val items = pickerItems(
                        picker = activePicker,
                        snapshot = snapshot,
                        selected = when (activePicker) {
                            ExportPicker.MERCHANT -> merchants
                            ExportPicker.CATEGORY -> categoryKeys
                            ExportPicker.TAG -> tagNames
                            ExportPicker.ACCOUNT -> accounts
                        },
                    )
                    ExportPickerPage(
                        picker = activePicker,
                        items = items,
                        query = pickerQuery,
                        onQueryChange = { pickerQuery = it },
                        onToggle = { key ->
                            when (activePicker) {
                                ExportPicker.MERCHANT -> merchants = merchants.toggle(key)
                                ExportPicker.CATEGORY -> categoryKeys = categoryKeys.toggle(key)
                                ExportPicker.TAG -> tagNames = tagNames.toggle(key)
                                ExportPicker.ACCOUNT -> accounts = accounts.toggle(key)
                            }
                        },
                        onClear = {
                            when (activePicker) {
                                ExportPicker.MERCHANT -> merchants = emptySet()
                                ExportPicker.CATEGORY -> categoryKeys = emptySet()
                                ExportPicker.TAG -> tagNames = emptySet()
                                ExportPicker.ACCOUNT -> accounts = emptySet()
                            }
                        },
                        onBack = {
                            picker = null
                            pickerQuery = ""
                        },
                    )
                }
                step == ExportStep.RANGE -> ExportRangeStep(
                    loading = loading || preview == null,
                    loadFailed = loadFailed,
                    preview = preview,
                    preset = preset,
                    customRange = customRange,
                    selectedMerchants = merchants.size,
                    selectedCategories = categoryKeys.size,
                    selectedTags = tagNames.size,
                    selectedAccounts = accounts.size,
                    selectedStatuses = statuses,
                    minAmount = minAmount,
                    maxAmount = maxAmount,
                    amountInvalid = amountInvalid,
                    onPreset = { preset = it },
                    onPickDate = { dateEnd = it },
                    onOpenPicker = { requested ->
                        pickerQuery = ""
                        picker = requested
                    },
                    onToggleStatus = { status ->
                        statuses = if (status in statuses) statuses - status else statuses + status
                    },
                    onMinAmount = { minAmount = it },
                    onMaxAmount = { maxAmount = it },
                    onClear = ::clearAll,
                    onNext = { step = ExportStep.FORMAT },
                    onClose = onDismiss,
                    exporting = exporting,
                )
                else -> ExportFormatStep(
                    format = format,
                    includeOptionalColumns = includeOptionalColumns,
                    preview = preview,
                    loading = loading || preview == null,
                    exporting = exporting,
                    feedback = feedback,
                    onFormat = { format = it },
                    onIncludeOptionalColumns = viewModel::setCsvIncludeOptionalColumns,
                    onBack = { step = ExportStep.RANGE },
                    onExport = ::launchExport,
                    onClose = onDismiss,
                )
            }
        }
    }

    dateEnd?.let { end ->
        LedgerDateTimePickerDialog(
            initialTimestampMs = when (end) {
                ExportDateEnd.START ->
                    customRange?.start?.let { LedgerDateRangePolicy.startOfDayMs(it) }
                ExportDateEnd.END ->
                    customRange?.end?.let { LedgerDateRangePolicy.startOfDayMs(it) }
            } ?: System.currentTimeMillis(),
            dateOnly = true,
            allowFuture = true,
            onDismiss = { dateEnd = null },
            onConfirm = { timestampMs ->
                val day = LedgerDateRangePolicy.dayOf(timestampMs)
                customRange = when (end) {
                    ExportDateEnd.START -> (customRange ?: LedgerDateRange()).copy(start = day)
                    ExportDateEnd.END -> (customRange ?: LedgerDateRange()).copy(end = day)
                }.normalized()
                preset = ExportTimePreset.CUSTOM
                dateEnd = null
            },
        )
    }
}

@Composable
private fun ColumnScope.ExportRangeStep(
    loading: Boolean,
    loadFailed: Boolean,
    preview: BillExportSummary?,
    preset: ExportTimePreset,
    customRange: LedgerDateRange?,
    selectedMerchants: Int,
    selectedCategories: Int,
    selectedTags: Int,
    selectedAccounts: Int,
    selectedStatuses: Set<String>,
    minAmount: String,
    maxAmount: String,
    amountInvalid: Boolean,
    onPreset: (ExportTimePreset) -> Unit,
    onPickDate: (ExportDateEnd) -> Unit,
    onOpenPicker: (ExportPicker) -> Unit,
    onToggleStatus: (String) -> Unit,
    onMinAmount: (String) -> Unit,
    onMaxAmount: (String) -> Unit,
    onClear: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    exporting: Boolean,
) {
    ExportHeader(
        title = bilingual("导出账单", "Export bills"),
        showBack = false,
        onBack = {},
        onClose = onClose,
        closeEnabled = !exporting,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ExportSectionTitle("时间范围", "Time range")
        LedgerFilterRow {
            ExportTimePreset.entries.forEach { option ->
                LedgerFilterChip(
                    label = bilingual(option.zh, option.en),
                    selected = preset == option,
                    onClick = { onPreset(option) },
                )
            }
        }
        if (preset == ExportTimePreset.CUSTOM) {
            ExportDateRow(
                label = bilingual("开始日期", "Start date"),
                value = customRange?.start?.let {
                    CalendarDateText.date(it.year, it.month, it.day)
                } ?: bilingual("不限", "Any"),
                onClick = { onPickDate(ExportDateEnd.START) },
            )
            ExportDateRow(
                label = bilingual("结束日期", "End date"),
                value = customRange?.end?.let {
                    CalendarDateText.date(it.year, it.month, it.day)
                } ?: bilingual("不限", "Any"),
                onClick = { onPickDate(ExportDateEnd.END) },
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        ExportSectionTitle("账单维度", "Dimensions")
        ExportSelectRow(
            label = bilingual("商户", "Merchant"),
            value = selectionLabel(selectedMerchants, bilingual("全部商户", "All merchants")),
            onClick = { onOpenPicker(ExportPicker.MERCHANT) },
        )
        ExportSelectRow(
            label = bilingual("分类", "Category"),
            value = selectionLabel(selectedCategories, bilingual("全部分类", "All categories")),
            onClick = { onOpenPicker(ExportPicker.CATEGORY) },
        )
        ExportSelectRow(
            label = bilingual("标签", "Tag"),
            value = selectionLabel(selectedTags, bilingual("全部标签", "All tags")),
            onClick = { onOpenPicker(ExportPicker.TAG) },
        )
        ExportSelectRow(
            label = bilingual("账户", "Account"),
            value = selectionLabel(selectedAccounts, bilingual("全部账户", "All accounts")),
            onClick = { onOpenPicker(ExportPicker.ACCOUNT) },
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        ExportSectionTitle("审核状态", "Review status")
        LedgerFilterRow {
            BillExportLabels.reviewStatuses.forEach { (status, label) ->
                LedgerFilterChip(
                    label = label,
                    selected = status in selectedStatuses,
                    onClick = { onToggleStatus(status) },
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        ExportSectionTitle("金额范围（元）", "Amount range (CNY)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ExportAmountField(
                value = minAmount,
                onValueChange = onMinAmount,
                label = bilingual("最低", "Min"),
                modifier = Modifier.weight(1f),
            )
            ExportAmountField(
                value = maxAmount,
                onValueChange = onMaxAmount,
                label = bilingual("最高", "Max"),
                modifier = Modifier.weight(1f),
            )
        }
        if (amountInvalid) {
            Text(
                text = bilingual(
                    "请输入有效金额，且最低不能高于最高。",
                    "Enter valid amounts; the minimum cannot exceed the maximum.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        ExportPreviewCard(loading = loading, preview = preview)
        if (loadFailed) {
            Text(
                text = bilingual(
                    "读取账单失败，请关闭后重试。",
                    "Could not read the ledger. Close and try again.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onClear, enabled = !exporting) {
            Text(bilingual("一键清空条件", "Clear all filters"), maxLines = 2)
        }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = onNext,
            enabled = !loading && !amountInvalid,
        ) {
            Text(
                bilingual("下一步：选格式", "Next: choose format"),
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ColumnScope.ExportFormatStep(
    format: BillExportFormat,
    includeOptionalColumns: Boolean,
    preview: BillExportSummary?,
    loading: Boolean,
    exporting: Boolean,
    feedback: String?,
    onFormat: (BillExportFormat) -> Unit,
    onIncludeOptionalColumns: (Boolean) -> Unit,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit,
) {
    ExportHeader(
        title = bilingual("选择导出格式", "Choose export format"),
        showBack = true,
        onBack = onBack,
        onClose = onClose,
        closeEnabled = !exporting,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ExportPreviewCard(loading = loading, preview = preview)
        Text(
            text = bilingual(
                "CSV 适合再导入或写脚本；Excel 适合直接发给别人看。",
                "CSV is best for re-importing or scripting; Excel is best for sharing.",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
        ExportFormatCard(
            selected = format == BillExportFormat.CSV,
            title = "CSV",
            subtitle = bilingual(
                "通用表格格式，可继续导入清衡；可选标签、父分类、审核状态、币种四列。",
                "Universal table format that can be imported back. Optional tags, parent category, review status and currency columns.",
            ),
            onClick = { onFormat(BillExportFormat.CSV) },
        )
        ExportFormatCard(
            selected = format == BillExportFormat.XLSX,
            title = "Excel (.xlsx)",
            subtitle = bilingual(
                "中文表头；金额是数值、日期是真日期，末行带合计，打开即可阅读。",
                "Chinese headers, numeric amounts, real date cells and a total row, ready to read.",
            ),
            onClick = { onFormat(BillExportFormat.XLSX) },
        )
        if (format == BillExportFormat.CSV) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !exporting) {
                        onIncludeOptionalColumns(!includeOptionalColumns)
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = bilingual(
                            "CSV 含标签、父分类、审核状态、币种",
                            "CSV includes tags, parent category, review status, currency",
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = bilingual(
                            "关闭后只导出旧的 8 列，表头和前 8 列与历史文件逐字节一致。",
                            "Turning it off exports the frozen 8 columns, byte-identical to older files.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = QingTextSecondary,
                    )
                }
                QingSwitch(
                    checked = includeOptionalColumns,
                    onCheckedChange = onIncludeOptionalColumns,
                    enabled = !exporting,
                )
            }
        }
        if (preview?.count == 0) {
            Text(
                text = bilingual(
                    "当前条件没有匹配的账单，将生成只有表头的文件。",
                    "No transactions match these filters; the file will contain only headers.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (exporting) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        feedback?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (message.contains(
                        AppLanguage.tr("账单导出失败"),
                        ignoreCase = true,
                    )
                ) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onBack,
            enabled = !exporting,
            modifier = Modifier.weight(1f),
        ) {
            Text(bilingual("返回", "Back"))
        }
        Button(
            onClick = onExport,
            enabled = !exporting && !loading && preview != null,
            modifier = Modifier.weight(2f),
        ) {
            Text(
                if (exporting) {
                    bilingual("正在导出…", "Exporting…")
                } else {
                    bilingual("导出", "Export")
                },
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (feedback != null && !exporting) {
        TextButton(
            onClick = onClose,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(bilingual("完成", "Done"))
        }
    }
}

@Composable
private fun ColumnScope.ExportPickerPage(
    picker: ExportPicker,
    items: List<ExportPickerItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    ExportHeader(
        title = bilingual(picker.zh, picker.en),
        showBack = true,
        onBack = onBack,
        onClose = onBack,
        closeEnabled = true,
    )
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        leadingIcon = {
            Icon(Icons.Outlined.Search, contentDescription = null, tint = QingTextSecondary)
        },
        placeholder = {
            Text(
                text = bilingual("搜索", "Search"),
                style = MaterialTheme.typography.bodyMedium,
                color = QingTextSecondary,
            )
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = QingSurface,
            unfocusedContainerColor = QingSurface,
            focusedBorderColor = QingPrimary,
            unfocusedBorderColor = QingOutline,
            cursorColor = QingPrimary,
        ),
    )
    val needle = query.trim()
    val visible = remember(items, needle) {
        if (needle.isEmpty()) {
            items
        } else {
            items.filter { it.label.contains(needle, ignoreCase = true) }
        }
    }
    if (visible.isEmpty()) {
        Text(
            text = bilingual("没有匹配项", "Nothing matches"),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
            modifier = Modifier.padding(vertical = 18.dp),
        )
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 430.dp),
        ) {
            items(visible, key = { it.key }) { item ->
                ExportPickerRow(item = item, onToggle = { onToggle(item.key) })
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onClear) {
            Text(bilingual("清空", "Clear"))
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = onBack) {
            Text(bilingual("完成", "Done"))
        }
    }
}

@Composable
private fun ExportPickerRow(item: ExportPickerItem, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.enabled, role = Role.Checkbox, onClick = onToggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(
            checked = item.checked,
            onCheckedChange = null,
            enabled = item.enabled,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = (item.depth * 14).dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            item.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                )
            }
        }
    }
}

@Composable
private fun ExportHeader(
    title: String,
    showBack: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
    closeEnabled: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = bilingual("返回", "Back"),
                )
            }
        }
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onClose, enabled = closeEnabled) {
            Icon(Icons.Filled.Close, contentDescription = bilingual("关闭", "Close"))
        }
    }
}

@Composable
private fun ExportSectionTitle(zh: String, en: String) {
    Text(
        text = bilingual(zh, en),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun ExportSelectRow(
    label: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = if (value.startsWith(bilingual("全部", "All"))) {
                QingTextSecondary
            } else {
                QingPrimary
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = QingTextSecondary,
        )
    }
}

@Composable
private fun ExportDateRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = QingPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = QingTextSecondary,
        )
    }
}

@Composable
private fun ExportAmountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = QingSurface,
            unfocusedContainerColor = QingSurface,
            focusedBorderColor = QingPrimary,
            unfocusedBorderColor = QingOutline,
            cursorColor = QingPrimary,
        ),
    )
}

@Composable
private fun ExportPreviewCard(loading: Boolean, preview: BillExportSummary?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = qingColors.surfaceElevated,
        border = BorderStroke(1.dp, qingColors.strokeHairline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = bilingual("导出预览", "Export preview"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
            )
            Text(
                text = if (loading || preview == null) {
                    bilingual("正在统计…", "Preparing…")
                } else {
                    String.format(
                        Locale.ROOT,
                        bilingual("将导出 %d 笔 · 合计 %s", "Export %d transactions · Total %s"),
                        preview.count,
                        formatCny(preview.totals.grossCents),
                    )
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = bilingual(
                    "与账单页同一口径：非人民币、退款、排除和重复不计入合计；转账分类的支出也不计入。",
                    "Same rule as the bill page: foreign currency, refunds, excluded and duplicate rows are not totaled; TRANSFER expenses are excluded.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
        }
    }
}

@Composable
private fun ExportFormatCard(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.RadioButton, onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            QingPrimary.copy(alpha = 0.10f)
        } else {
            qingColors.surfaceElevated
        },
        border = BorderStroke(
            1.dp,
            if (selected) QingPrimary else qingColors.strokeHairline,
        ),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = QingPrimary,
                )
            }
        }
    }
}

private fun selectionLabel(count: Int, allLabel: String): String =
    if (count == 0) allLabel else bilingual("已选 %d 个", "%d selected").format(count)

private fun Set<String>.toggle(value: String): Set<String> =
    if (value in this) this - value else this + value

private fun exportRangeMs(
    preset: ExportTimePreset,
    custom: LedgerDateRange?,
): Pair<Long?, Long?> = when (preset) {
    ExportTimePreset.ALL -> null to null
    ExportTimePreset.THIS_MONTH -> BudgetMonth.range(BudgetMonth.currentKey())
    ExportTimePreset.LAST_MONTH -> BudgetMonth.range(
        BudgetMonth.previousKey(BudgetMonth.currentKey()),
    )
    ExportTimePreset.LAST_3_MONTHS -> {
        val current = BudgetMonth.currentKey()
        val start = BudgetMonth.range(
            BudgetMonth.previousKey(BudgetMonth.previousKey(current)),
        ).first
        val end = BudgetMonth.range(current).second
        start to end
    }
    ExportTimePreset.THIS_YEAR -> {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val start = Calendar.getInstance().apply {
            clear()
            set(year, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val end = Calendar.getInstance().apply {
            clear()
            set(year + 1, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        start to end
    }
    ExportTimePreset.CUSTOM -> LedgerDateRangePolicy.rangeMs(custom)
}

private fun pickerItems(
    picker: ExportPicker,
    snapshot: BillExportSnapshot?,
    selected: Set<String>,
): List<ExportPickerItem> {
    val current = snapshot ?: return emptyList()
    return when (picker) {
        ExportPicker.MERCHANT -> current.merchantOptions.map { merchant ->
            ExportPickerItem(
                key = merchant,
                label = merchant,
                checked = selected.any { it.equals(merchant, ignoreCase = true) },
            )
        }
        ExportPicker.ACCOUNT -> current.accountOptions.map { account ->
            ExportPickerItem(
                key = account,
                label = account,
                checked = selected.any { it.equals(account, ignoreCase = true) },
            )
        }
        ExportPicker.TAG -> current.tagOptions.map { tag ->
            ExportPickerItem(
                key = tag,
                label = tag,
                checked = selected.any { it.equals(tag, ignoreCase = true) },
            )
        }
        ExportPicker.CATEGORY -> categoryPickerItems(current.categories, selected)
    }
}

private fun categoryPickerItems(
    categories: List<CategoryDefinition>,
    selected: Set<String>,
): List<ExportPickerItem> {
    val active = categories.filter { !it.isDeleted }
    val childrenByParent = active
        .filter { it.parentId != null }
        .groupBy { it.parentId }
    val items = mutableListOf<ExportPickerItem>()
    active.filter { it.parentId == null }.forEach { parent ->
        val parentSelected = parent.id in selected
        items += ExportPickerItem(
            key = parent.id,
            label = parent.name,
            checked = parentSelected,
        )
        childrenByParent[parent.id].orEmpty().forEach { child ->
            items += ExportPickerItem(
                key = child.id,
                label = child.name,
                depth = 1,
                note = if (parentSelected) {
                    bilingual("已随父分类选中", "Selected with parent")
                } else {
                    null
                },
                checked = parentSelected || child.id in selected,
                enabled = !parentSelected,
            )
        }
    }
    val shown = items.mapTo(mutableSetOf()) { it.key }
    // A synced child can outlive a deleted parent. Keep it selectable instead
    // of hiding a category that still has ledger rows.
    active.filter { it.parentId != null && it.id !in shown }.forEach { child ->
        items += ExportPickerItem(
            key = child.id,
            label = child.name,
            checked = child.id in selected,
        )
    }
    return items
}
