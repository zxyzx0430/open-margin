package com.qingheng.app.ui.screen.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.billexport.BillExport
import com.qingheng.app.billexport.BillExportField
import com.qingheng.app.billexport.BillExportFilter
import com.qingheng.app.billexport.BillExportFormat
import com.qingheng.app.billexport.BillExportRequest
import com.qingheng.app.billexport.BillExportRequestCodec
import com.qingheng.app.billexport.BillExportSnapshot
import com.qingheng.app.billexport.BillExportSummary
import com.qingheng.app.billexport.BillExportXlsx
import com.qingheng.app.billexport.BillReportContract
import com.qingheng.app.billexport.summarize
import com.qingheng.app.data.MoneyAmount
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.CalendarDateText
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import com.qingheng.app.ui.components.LedgerFilterChip
import com.qingheng.app.ui.components.LedgerFilterRow
import com.qingheng.app.ui.components.QingGestureSheet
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
 * CSV or Excel and the columns on the same screen. The sheet owns the document
 * launchers so both entry points (Settings and the ledger toolbar) share one
 * flow. Field selection is shared by both formats and persisted on every tap.
 */
@Composable
internal fun BillExportSheet(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
    onOpenBackup: () -> Unit,
) {
    val context = LocalContext.current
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
    var minAmount by remember { mutableStateOf("") }
    var maxAmount by remember { mutableStateOf("") }
    var picker by remember { mutableStateOf<ExportPicker?>(null) }
    var pickerQuery by remember { mutableStateOf("") }
    var dateEnd by remember { mutableStateOf<ExportDateEnd?>(null) }
    var format by remember { mutableStateOf(BillExportFormat.CSV) }
    // null until the persisted selection is read; export waits for it so a slow
    // DataStore read cannot silently export the default combination instead.
    var fields by remember { mutableStateOf<Set<BillExportField>?>(null) }
    LaunchedEffect(Unit) {
        fields = runCatching { viewModel.loadExportFields() }
            .getOrDefault(BillExportField.DEFAULT_SELECTION)
    }
    var exporting by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<BillExportOutcome?>(null) }
    var exportedFormat by remember { mutableStateOf<BillExportFormat?>(null) }
    var pendingRequest by rememberSaveable(stateSaver = BillExportRequestSaver) {
        mutableStateOf<BillExportRequest?>(null)
    }

    fun updateFields(next: Set<BillExportField>) {
        // sanitize re-adds the two locked fields, so no path can drop them.
        val sanitized = BillExportField.sanitize(next)
        fields = sanitized
        viewModel.setExportFields(sanitized)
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
        minCents, maxCents,
    ) {
        val range = exportRangeMs(preset, customRange)
        BillExportFilter(
            startMs = range.first,
            endMs = range.second,
            merchants = merchants,
            categoryKeys = categoryKeys,
            tagNames = tagNames,
            accounts = accounts,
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

    fun handleExportResult(uri: Uri?, request: BillExportRequest?) {
        pendingRequest = null
        if (uri == null || request == null) return
        exporting = true
        outcome = null
        viewModel.exportBills(uri, request.filter, request.format, request.fields) { result ->
            outcome = result
            exportedFormat = request.format
            exporting = false
        }
    }

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri -> handleExportResult(uri, pendingRequest) }
    val xlsxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ),
    ) { uri -> handleExportResult(uri, pendingRequest) }

    fun launchExport() {
        if (amountInvalid || preview == null) return
        val selected = fields ?: return
        val request = BillExportRequest(filter, format, selected)
        pendingRequest = request
        outcome = null
        when (format) {
            BillExportFormat.CSV -> csvLauncher.launch(BillReportContract.reportName(BillExport.defaultFileName()))
            BillExportFormat.XLSX -> xlsxLauncher.launch(BillReportContract.reportName(BillExportXlsx.defaultFileName()))
        }
    }

    fun clearAll() {
        preset = ExportTimePreset.ALL
        customRange = null
        merchants = emptySet()
        categoryKeys = emptySet()
        tagNames = emptySet()
        accounts = emptySet()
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
                    minAmount = minAmount,
                    maxAmount = maxAmount,
                    amountInvalid = amountInvalid,
                    onPreset = { preset = it },
                    onPickDate = { dateEnd = it },
                    onOpenPicker = { requested ->
                        pickerQuery = ""
                        picker = requested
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
                    fields = fields,
                    preview = preview,
                    loading = loading || preview == null,
                    exporting = exporting,
                    outcome = outcome,
                    exportedFormat = exportedFormat,
                    onFormat = { format = it },
                    onToggleField = { field ->
                        if (field.locked) {
                            Toast.makeText(
                                context,
                                bilingual(
                                    "日期和金额是账单行必需，不能去掉",
                                    "Date and amount are required for every bill and cannot be removed.",
                                ),
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            updateFields(fields.orEmpty().toggle(field))
                        }
                    },
                    onPresetFields = ::updateFields,
                    onBack = { step = ExportStep.RANGE },
                    onExport = ::launchExport,
                onOpenBackup = onOpenBackup,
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
    minAmount: String,
    maxAmount: String,
    amountInvalid: Boolean,
    onPreset: (ExportTimePreset) -> Unit,
    onPickDate: (ExportDateEnd) -> Unit,
    onOpenPicker: (ExportPicker) -> Unit,
    onMinAmount: (String) -> Unit,
    onMaxAmount: (String) -> Unit,
    onClear: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    exporting: Boolean,
) {
    ExportHeader(
        title = bilingual("导出报表", "Export report"),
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
    fields: Set<BillExportField>?,
    preview: BillExportSummary?,
    loading: Boolean,
    exporting: Boolean,
    outcome: BillExportOutcome?,
    exportedFormat: BillExportFormat?,
    onFormat: (BillExportFormat) -> Unit,
    onToggleField: (BillExportField) -> Unit,
    onPresetFields: (Set<BillExportField>) -> Unit,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onOpenBackup: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var fieldMenuOpen by remember { mutableStateOf(false) }

    ExportHeader(
        title = bilingual("选择报表格式", "Choose report format"),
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
        Text(
            text = bilingual(
                "报表用于查看或分享，不是账本备份。它不保留审核状态，日期也可能不含具体时间。",
                "Reports are for viewing or sharing, not for restoring your ledger. Review status is omitted and times may be lost.",
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        OutlinedButton(onClick = onOpenBackup, enabled = !exporting, modifier = Modifier.fillMaxWidth()) {
            Text(bilingual("改用完整备份 (.zip)", "Use full backup (.zip) instead"))
        }
        ExportPreviewCard(
            loading = loading || fields == null,
            preview = preview,
            fieldCount = fields?.size,
        )
        ExportFormatCard(
            selected = format == BillExportFormat.CSV,
            title = "CSV",
            subtitle = bilingual(
                "适合用表格软件或脚本分析。",
                "For spreadsheet tools and scripts.",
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExportSectionTitle("导出字段", "Export fields")
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(
                    onClick = { fieldMenuOpen = true },
                    enabled = !exporting,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Filled.MoreHoriz,
                        contentDescription = bilingual("字段组合", "Field presets"),
                    )
                }
                DropdownMenu(
                    expanded = fieldMenuOpen,
                    onDismissRequest = { fieldMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(bilingual("默认组合", "Default")) },
                        onClick = {
                            fieldMenuOpen = false
                            onPresetFields(BillExportField.DEFAULT_SELECTION)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(bilingual("全选", "Select all")) },
                        onClick = {
                            fieldMenuOpen = false
                            onPresetFields(BillExportField.ALL_SELECTION)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(bilingual("简洁 8 列", "Compact 8 columns")) },
                        onClick = {
                            fieldMenuOpen = false
                            // 只有恰好这 8 个字段时 CSV 才复用冻结的 v1 写入器，
                            // 表头与前 8 列和历史文件逐字节一致；其它组合不保证。
                            onPresetFields(BillExportField.LEGACY_SELECTION)
                        },
                    )
                }
            }
        }
        BillExportField.FIXED_ORDER.chunked(4).forEach { rowFields ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowFields.forEach { field ->
                    ExportFieldPill(
                        field = field,
                        selected = fields?.contains(field) == true,
                        enabled = !exporting && fields != null,
                        onClick = { onToggleField(field) },
                        modifier = Modifier.weight(1f),
                    )
                }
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
        outcome?.let { completed ->
            Text(
                text = if (completed.failed) {
                    bilingual("账单导出失败", "Export failed")
                } else {
                    String.format(
                        Locale.ROOT,
                        bilingual(
                            "已导出 %d 个字段 · %d 笔",
                            "Exported %d fields · %d rows",
                        ),
                        completed.fieldCount,
                        completed.count,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (completed.failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            val uri = completed.uri
            val mimeType = exportedFormat?.mimeType
            if (!completed.failed && uri != null && mimeType != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { openExportedFile(context, uri, mimeType) },
                    ) {
                        Text(bilingual("打开", "Open"))
                    }
                    TextButton(
                        onClick = { shareExportedFile(context, uri, mimeType) },
                    ) {
                        Text(bilingual("分享", "Share"))
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onClose) {
                        Text(bilingual("完成", "Done"))
                    }
                }
            } else {
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(bilingual("完成", "Done"))
                }
            }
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
            enabled = !exporting && !loading && preview != null && fields != null,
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
private fun ExportPreviewCard(
    loading: Boolean,
    preview: BillExportSummary?,
    fieldCount: Int? = null,
) {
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
                } else if (fieldCount != null) {
                    String.format(
                        Locale.ROOT,
                        bilingual(
                            "%d 个字段 · 将导出 %d 笔 · 合计 %s",
                            "%d fields · Export %d transactions · Total %s",
                        ),
                        fieldCount,
                        preview.count,
                        formatCny(preview.totals.grossCents),
                    )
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
        }
    }
}

/**
 * One column toggle. Selected styling intentionally matches [ExportFormatCard]:
 * tinted fill, green border and a check mark (top-right so four pills fit per
 * row). Locked fields still emit [onClick] so the sheet can explain why they
 * cannot be removed.
 */
@Composable
private fun ExportFieldPill(
    field: BillExportField,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clickable(enabled = enabled, role = Role.Checkbox, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) QingPrimary.copy(alpha = 0.10f) else qingColors.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) QingPrimary else qingColors.strokeHairline),
    ) {
        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(end = if (selected) 10.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (field.locked) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = bilingual("必选字段", "Required field"),
                        tint = QingTextSecondary,
                        modifier = Modifier.size(11.dp),
                    )
                }
                Text(
                    text = bilingual(field.zh, field.en),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(12.dp),
                )
            }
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

private fun Set<BillExportField>.toggle(field: BillExportField): Set<BillExportField> =
    if (field in this) this - field else this + field

/** Opens the freshly written document; a missing viewer shows a hint instead of crashing. */
private fun openExportedFile(context: Context, uri: Uri, mimeType: String) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(
            context,
            bilingual("没有可打开此文件的应用", "No app can open this file"),
            Toast.LENGTH_SHORT,
        ).show()
    }
}

/** Shares the freshly written document through the system chooser. */
private fun shareExportedFile(context: Context, uri: Uri, mimeType: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(send, bilingual("分享账单", "Share bills"))
    runCatching { context.startActivity(chooser) }.onFailure {
        Toast.makeText(
            context,
            bilingual("没有可分享此文件的应用", "No app can share this file"),
            Toast.LENGTH_SHORT,
        ).show()
    }
}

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
