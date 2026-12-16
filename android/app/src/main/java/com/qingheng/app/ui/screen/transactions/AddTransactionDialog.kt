package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.ui.motion.journeyDrawerEntry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.qingheng.app.capture.screenshot.ScreenshotImportActivity
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.MoneyAmount
import com.qingheng.app.data.diagnostics.DiagnosticRawText
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import androidx.compose.ui.platform.LocalContext
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.entry.canManageTags
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.ui.screen.settings.CategoryManagerSheet
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CategoryClassifier
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.components.QuickEntryBar
import com.qingheng.app.ui.components.QuickEntryRule
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.voice.VoiceTransactionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 点「保存」时算好的待写入内容；重复检查是异步的，命中后还要拿它继续记账。 */
private data class PendingSave(
    val amountCents: Long,
    val type: TransactionType,
    val currency: String,
    val categoryKey: String,
    val merchant: String,
    val note: String,
    val timestamp: Long,
    val account: String,
    val timePrecision: TimePrecision,
    val diagnosticInput: TransactionDiagnosticInput,
    val tags: List<String>,
)

// "新建账单"底部面板
// 所有数据从外部传入、所有事件通过回调传出；表单状态只在面板存活期间存在。
// 顶部那句「一句话记账」只做预填（解析结果写进表单），保存仍然走 onConfirm。
@Composable
fun AddTransactionDialog(
    onDismiss: () -> Unit,
    initial: TransactionEntity? = null,
    initialTags: List<String> = emptyList(),
    availableTags: List<TagUsageRow> = emptyList(),
    onDeleteTag: (suspend (Long) -> Unit)? = null,
    // 标签管理入口由这三个回调一起启用：缺一个就不显示「管理标签」，
    // 免得打开一个改不了、删不掉的空壳。新建走同一个仓库路径。
    onCreateTag: (suspend (String) -> Unit)? = null,
    onRenameTag: (suspend (Long, String) -> Unit)? = null,
    onTagUsageCount: (suspend (Long) -> Int)? = null,
    onConfirm: suspend (
        amountCents: Long,
        type: TransactionType,
        categoryKey: String,
        merchant: String,
        note: String,
        timestamp: Long,
        account: String,
        diagnosticInput: TransactionDiagnosticInput,
        tags: List<String>,
    ) -> Long,
    onSaved: (TransactionEntity) -> Unit = {},
    // 语音识别结果带进来的原文：为空就是普通新建。填了就在打开时先解析一次，
    // 让 ASR 那边只管把文本传进来，不用重复写「填哪个字段」的逻辑。
    initialQuickEntry: String = "",
    initialDiagnosticAttemptId: String? = null,
    // 保存前的疑似重复检查。由调用方接到 DAO 的只读查询上；
    // 为 null 表示不检查（例如预留给编辑路径）。命中只会多问一句，不阻止保存。
    checkDuplicate: (suspend (
        transaction: TransactionEntity,
        diagnosticInput: TransactionDiagnosticInput,
        precision: TimePrecision,
    ) -> DuplicateCandidate?)? = null,
    countByCategory: suspend (String) -> Int = { 0 },
    reassignCategory: suspend (String, String) -> Int = { _, _ -> 0 },
    onDiagnostic: suspend (
        input: TransactionDiagnosticInput,
        stage: String,
        result: String,
        details: String,
    ) -> Unit = { _, _, _, _ -> },
) {
    val scope = rememberCoroutineScope()
    // 用户输入的本地 UI 状态（对话框关闭就丢弃，不存到 ViewModel）
    var amountText by rememberSaveable(initial?.id) {
        mutableStateOf(initial?.let {
            (it.amountCents / 100).toString() + "." +
                (it.amountCents % 100).toString().padStart(2,'0')
        } ?: "")
    }
    var amountInputError by rememberSaveable(initial?.id) { mutableStateOf<String?>(null) }
    var selectedType by rememberSaveable(initial?.id) {
        mutableStateOf(runCatching { TransactionType.valueOf(initial?.type ?: "EXPENSE") }
            .getOrDefault(TransactionType.EXPENSE))
    }
    val context = LocalContext.current
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val allCatalogCategories by categoryCatalog.categories.collectAsState()
    val activeCategories = remember(allCatalogCategories) {
        allCatalogCategories.filter { !it.isDeleted }
    }
    var showCategoryManager by remember { mutableStateOf(false) }
    var showTagManager by remember { mutableStateOf(false) }
    // 「更多」里的「管理标签」只在新建/改名/删除/计数四条回调都接好时出现，
    // 否则打开的是一个改不了也删不掉的空壳。
    val tagManagerAvailable = canManageTags(
        hasCreate = onCreateTag != null,
        hasRename = onRenameTag != null,
        hasDelete = onDeleteTag != null,
        hasUsageCount = onTagUsageCount != null,
    )
    val openTagManager: (() -> Unit)? =
        if (tagManagerAvailable) {
            { showTagManager = true }
        } else {
            null
        }
    var selectedCategory by rememberSaveable(initial?.id) {
        mutableStateOf(initial?.category?.takeIf { it.isNotBlank() } ?: TransactionCategory.OTHER.name)
    }
    var merchant by rememberSaveable(initial?.id) { mutableStateOf(initial?.merchant ?: "") }
    var note by rememberSaveable(initial?.id) { mutableStateOf(initial?.note ?: "") }
    // 账户：空串 = 「不填」，写库时转成 null。编辑已有账单时回填原值。
    var account by rememberSaveable(initial?.id) { mutableStateOf(initial?.account.orEmpty()) }
    // 标签只在面板存活期间维护；保存时与账目同一条 onConfirm 路径写入。
    var selectedTags by rememberSaveable(initial?.id) {
        mutableStateOf(initialTags.distinctBy { it.lowercase() })
    }
    var amountTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var typeTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var categoryTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var merchantTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var noteTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var accountTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var timestampTouched by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    val defaultTimestamp = rememberSaveable(initial?.id) {
        initial?.timestamp ?: System.currentTimeMillis()
    }
    var timestamp by rememberSaveable(initial?.id) { mutableLongStateOf(defaultTimestamp) }
    var showDatePicker by remember { mutableStateOf(false) }
    // 一句话记账的原文：解析失败要能改两个字重提，所以提交后不清空。
    var quickEntry by rememberSaveable(initial?.id, initialQuickEntry) { mutableStateOf(initialQuickEntry) }
    var quickEntryNotice by remember(initial?.id) { mutableStateOf<QuickEntryNotice?>(null) }
    var quickEntryPreview by remember(initial?.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var lastAutoPrefill by remember(initial?.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var quickEntryTimePrecision by rememberSaveable(initial?.id) { mutableStateOf(TimePrecision.NONE) }
    val amountFocusRequester = remember(initial?.id) { FocusRequester() }
    // 保存路径的三个状态：正在查 / 查到的疑似重复 / 待写入内容（命中后还要用它继续记账）。
    var checking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var duplicateHit by remember { mutableStateOf<DuplicateCandidate?>(null) }
    var pendingSave by remember { mutableStateOf<PendingSave?>(null) }

    // 解析一句话 → 回填字段。只写解析出来的那一部分，且只覆盖用户没亲手改过的字段。
    // 分类额外走现有商户记忆：用户规则优先，之后才用解析器分类。
    var voiceOpen by remember { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var replacement by rememberSaveable { mutableStateOf<String?>(null) }
    var replacementId by rememberSaveable { mutableStateOf<String?>(null) }
    var attemptId by rememberSaveable(initial?.id) { mutableStateOf(initialDiagnosticAttemptId) }
    var quickEntryDiagnostic by remember(initial?.id, initialQuickEntry, attemptId) {
        mutableStateOf<Pair<String, TransactionDiagnosticInput>?>(null)
    }
    val applyQuickEntry: (String) -> QuickEntryPrefill = { raw ->
        val parsedAt = System.currentTimeMillis()
        val input = quickEntryDiagnostic?.takeIf { it.first == raw }?.second
            ?: TransactionDiagnosticInput(
                attemptId = attemptId ?: TransactionDiagnostics.newAttemptId(),
                // The verbatim sentence the user typed or spoke. This is the only
                // place the ASR transcript still exists; losing it here means a
                // "语音记错了" report can never be reproduced.
                rawText = DiagnosticRawText.store(raw),
            ).also {
                quickEntryDiagnostic = raw to it
            }
        var parseFailure: Exception? = null
        val prefill = try {
            QuickEntryPrefill.from(
                VoiceTransactionParser.parse(raw, parsedAt),
                parsedAt,
                categoryResolver = { merchant, _ -> CategoryClassifier.rememberedCategory(merchant) },
            )
        } catch (failure: Exception) {
            parseFailure = failure
            QuickEntryPrefill(notice = QuickEntryNotice.AMOUNT_MISSING)
        }
        scope.launch {
            onDiagnostic(input, TransactionDiagnostics.STAGE_PARSE, TransactionDiagnostics.RESULT_STARTED,
                "Quick-entry parsing started")
            val result = when {
                parseFailure != null -> TransactionDiagnostics.RESULT_FAILURE
                prefill.notice == QuickEntryNotice.AMOUNT_MISSING -> TransactionDiagnostics.RESULT_FAILURE
                prefill.notice == QuickEntryNotice.NEEDS_REVIEW -> TransactionDiagnostics.RESULT_WARNING
                else -> TransactionDiagnostics.RESULT_SUCCESS
            }
            val details = if (parseFailure != null) {
                "Quick-entry parsing failed"
            } else when (prefill.notice) {
                QuickEntryNotice.AMOUNT_MISSING -> "Amount not recognized"
                QuickEntryNotice.NEEDS_REVIEW -> "Parsed with review warnings"
                null -> "Quick-entry text parsed"
            }
            onDiagnostic(input, TransactionDiagnostics.STAGE_PARSE, result, details)
        }
        val previous = lastAutoPrefill
        if (!amountTouched) {
            if (prefill.amountText != null) {
                amountText = prefill.amountText
                amountInputError = null
            } else if (previous?.amountText != null) {
                amountText = ""
                amountInputError = null
            }
        }
        if (!typeTouched) prefill.type?.let { selectedType = it }
        if (!categoryTouched) prefill.category?.let { selectedCategory = it.name }
        if (!merchantTouched) {
            merchant = prefill.merchant ?: if (previous?.merchant != null) "" else merchant
        }
        if (!noteTouched) note = prefill.note ?: if (previous?.note != null) "" else note
        if (!accountTouched) account = prefill.account ?: if (previous?.account != null) "" else account
        if (!timestampTouched) {
            timestamp = prefill.timestampMs
                ?: if (previous?.timestampMs != null) defaultTimestamp else timestamp
        }
        quickEntryNotice = prefill.notice
        quickEntryTimePrecision = prefill.timePrecision
        lastAutoPrefill = prefill
        quickEntryPreview = prefill.copy(
            amountText = prefill.amountText.takeUnless { amountTouched },
            category = prefill.category.takeUnless { categoryTouched },
            merchant = prefill.merchant.takeUnless { merchantTouched },
            account = prefill.account.takeUnless { accountTouched },
        )
        prefill
    }

    // 真正写入：只有持久化成功后才关闭面板；失败时保留表单与原文。
    val submitSave: (PendingSave) -> Unit = { payload ->
        duplicateHit = null
        pendingSave = null
        saveError = null
        saving = true
        scope.launch {
            val savedId = try {
                onConfirm(
                    payload.amountCents,
                    payload.type,
                    payload.categoryKey,
                    payload.merchant,
                    payload.note,
                    payload.timestamp,
                    payload.account,
                    payload.diagnosticInput,
                    payload.tags,
                )
            } catch (cancellation: CancellationException) {
                saving = false
                throw cancellation
            } catch (_: Exception) {
                saving = false
                saveError = tr("保存失败，请重试")
                return@launch
            }
            saving = false
            val saved = TransactionEntity(
                id = savedId,
                amountCents = payload.amountCents,
                type = payload.type.name,
                category = payload.categoryKey,
                merchant = payload.merchant,
                note = payload.note,
                account = payload.account.trim().ifBlank { null },
                source = initial?.source ?: "MANUAL",
                timestamp = payload.timestamp,
            )
            onDismiss()
            onSaved(saved)
        }
    }

    // 手填了金额就用表单值；只写了一句话就解析一次。解析不出金额返回 null，绝不猜。
    // 手填没有「说了哪天/几点」这句话：时间取「现在」或用户改的日期，保守按精确档查重
    // （表单只有日期选择器，没有改时分的入口，判断不了就默认精确）。
    val entryCurrency = initial?.currency?.trim()?.takeIf { it.isNotEmpty() } ?: "CNY"
    val buildPayload: () -> PendingSave? = {
        if (QuickEntryRule.canSubmit(quickEntry)) applyQuickEntry(quickEntry)
        val typed = MoneyAmount.cents(amountText)
        val diagnosticInput = quickEntryDiagnostic?.takeIf { it.first == quickEntry }?.second
            ?: TransactionDiagnosticInput(
                attemptId = attemptId ?: TransactionDiagnostics.newAttemptId(),
                rawText = DiagnosticRawText.store(quickEntry),
            )
        when {
            typed != null -> PendingSave(
                amountCents = typed,
                type = selectedType,
                currency = entryCurrency,
                categoryKey = selectedCategory,
                merchant = merchant,
                note = note,
                timestamp = timestamp,
                account = account,
                timePrecision = if (
                    !timestampTouched && quickEntryTimePrecision != TimePrecision.NONE
                ) quickEntryTimePrecision else TimePrecision.PRECISE,
                diagnosticInput = diagnosticInput,
                tags = selectedTags,
            )
            else -> null
        }
    }

    // 「确认记账」：先查疑似重复。手动新建和语音（同一句话预填）都走这一条路径。
    val requestSave: () -> Unit = requestSave@{
        if (checking || saving) return@requestSave
        saveError = null
        // 先落到本地 val：suspend lambda 里不再依赖对可空参数的智能转换。
        val checker = checkDuplicate
        val payload = buildPayload()
        when {
            payload == null -> Unit
            checker == null -> submitSave(payload)
            else -> {
                pendingSave = payload
                checking = true
                scope.launch {
                    // 读库失败按「没命中」处理；协程取消原样抛出，避免弹窗已关还继续保存。
                    val hit = try {
                        checker(
                            TransactionEntity(
                                amountCents = payload.amountCents,
                                type = payload.type.name,
                                category = payload.categoryKey,
                                merchant = payload.merchant,
                                note = payload.note,
                                source = initial?.source ?: "MANUAL",
                                account = payload.account.trim().ifBlank { null },
                                timestamp = payload.timestamp,
                                currency = payload.currency,
                            ),
                            payload.diagnosticInput,
                            payload.timePrecision,
                        )
                    } catch (cancellation: CancellationException) {
                        checking = false
                        throw cancellation
                    } catch (_: Exception) {
                        null
                    }
                    checking = false
                    if (hit == null) submitSave(payload) else duplicateHit = hit
                }
            }
        }
    }

    // The voice sheet has already obtained final text. Do not make its handoff wait for a typing debounce.
    LaunchedEffect(initialQuickEntry) {
        if (quickEntry == initialQuickEntry && QuickEntryRule.canSubmit(initialQuickEntry)) {
            applyQuickEntry(initialQuickEntry)
        }
    }

    // 一句话停顿约 500ms 后自动预填；清空原文不会清掉已填表单。
    LaunchedEffect(quickEntry) {
        if (!QuickEntryRule.canSubmit(quickEntry) || quickEntry == initialQuickEntry) return@LaunchedEffect
        delay(500)
        applyQuickEntry(quickEntry)
    }

    val amountIsNegative = amountText.contains('-') || amountText.contains('−') ||
        (amountText.toDoubleOrNull()?.let { it < 0.0 } == true)
    val amountError = when {
        amountIsNegative -> tr("金额不能为负数，请用支出/收入切换方向")
        amountInputError != null -> amountInputError
        amountText.isNotEmpty() && MoneyAmount.cents(amountText) == null -> tr("请输入有效金额")
        else -> null
    }
    val amountValid = amountError == null && MoneyAmount.cents(amountText) != null
    val dismissQuickEntryPreview: (QuickEntryPreviewField) -> Unit = { field ->
        quickEntryPreview = when (field) {
            QuickEntryPreviewField.AMOUNT -> quickEntryPreview?.copy(amountText = null)
            QuickEntryPreviewField.CATEGORY -> quickEntryPreview?.copy(category = null)
            QuickEntryPreviewField.MERCHANT -> quickEntryPreview?.copy(merchant = null)
            QuickEntryPreviewField.ACCOUNT -> quickEntryPreview?.copy(account = null)
        }
        when (field) {
            QuickEntryPreviewField.AMOUNT -> {
                amountTouched = true
                amountText = ""
                amountInputError = null
            }
            QuickEntryPreviewField.CATEGORY -> {
                categoryTouched = true
                selectedCategory = TransactionCategory.OTHER.name
            }
            QuickEntryPreviewField.MERCHANT -> {
                merchantTouched = true
                merchant = ""
            }
            QuickEntryPreviewField.ACCOUNT -> {
                accountTouched = true
                account = ""
            }
        }
    }

    val isExpense = selectedType == TransactionType.EXPENSE
    val accentColor = if (isExpense) QingExpense else QingIncome
    val activeIds = remember(activeCategories) { activeCategories.map { it.id }.toSet() }

    // Leave the form state above these alternate panels. Neither cancelling
    // voice nor returning from the picker may create a new blank transaction.
    if (voiceOpen) {
        VoiceCapturePanel(
            onCancel = { voiceOpen = false },
            onSubmit = { text, id ->
                voiceOpen = false
                if (text.isNotBlank()) {
                    if (quickEntry.isNotBlank() && text != quickEntry) {
                        replacement = text
                        replacementId = id
                    } else {
                        attemptId = id
                        quickEntry = text
                    }
                }
            },
            onDiagnostic = { id, result, details ->
                onDiagnostic(TransactionDiagnosticInput(attemptId = id), TransactionDiagnostics.STAGE_CAPTURE, result, details)
            },
        )
        return
    }
    if (confirmDiscard) {
        QingConfirmationSheet(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(tr("放弃这笔未保存的账单？")) },
            text = { Text(tr("放弃后，已填写的内容会被清空。")) },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(tr("放弃草稿"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(tr("继续填写")) } },
        )
        return
    }
    replacement?.let { text ->
        QingConfirmationSheet(
            onDismissRequest = { replacement = null },
            title = { Text(tr("用语音替换原句？")) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    attemptId = replacementId
                    quickEntry = text
                    replacement = null
                }) { Text(tr("替换原句")) }
            },
            dismissButton = { TextButton(onClick = { replacement = null }) { Text(tr("保留原句")) } },
        )
        return
    }

    EntryPanelLayout(
        title = if (initial == null) tr("新建账单") else tr("编辑账单"),
        onDismiss = {
            if (!checking && !saving) {
                val dirty = amountText.isNotBlank() || quickEntry.isNotBlank() || merchant.isNotBlank() ||
                    note.isNotBlank() || account.isNotBlank() || selectedTags.isNotEmpty() ||
                    timestampTouched || categoryTouched || typeTouched
                if (initial == null && dirty) confirmDiscard = true else onDismiss()
            }
        },
        canDismiss = !saving && !checking,
        headerTrailing = {
            TransactionTypeSegmentedPill(
                selectedType = selectedType,
                onSelect = { nextType ->
                    selectedType = nextType
                    typeTouched = true
                    if (nextType == TransactionType.EXPENSE && selectedCategory == TransactionCategory.SALARY.name) {
                        selectedCategory = TransactionCategory.OTHER.name
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    } else if (nextType == TransactionType.INCOME && selectedCategory == TransactionCategory.FOOD.name) {
                        selectedCategory = TransactionCategory.OTHER.name
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    }
                },
            )
        },
        footer = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                saveError?.let { error ->
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = requestSave,
                    enabled = !checking && !saving &&
                        (amountValid || (amountText.isBlank() && QuickEntryRule.canSubmit(quickEntry))),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        when {
                            checking -> tr("正在检查…")
                            saving -> tr("正在保存…")
                            else -> tr("保存")
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        },
    ) {
        // 不自动聚焦金额框。
        // 以前新建账单打开就抢焦点、弹键盘，用户还没想好记什么，屏幕先被键盘占掉一半，
        // 分类、时间、备注全被盖住，只能先关键盘再操作——顺序是反的。
        // 现在打开先看到完整表单，点金额框才开始输入。
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Hero 金额区 + 右侧日期胶囊（v1.49.4 原样）
            EntryAmountHero(
                amountText = amountText,
                onValueChange = { raw ->
                    if (raw.contains('-') || raw.contains('−')) {
                        amountInputError = tr("金额不能为负数，请用支出/收入切换方向")
                    } else {
                        val candidate = raw.filter { c -> c.isDigit() || c == '.' }
                        if (candidate.hasMoreThanTwoFractionDigits()) {
                            amountInputError = tr("金额最多保留两位小数")
                        } else {
                            amountText = candidate
                            amountTouched = true
                            quickEntryPreview = quickEntryPreview?.copy(amountText = null)
                            amountInputError = null
                        }
                    }
                },
                amountError = amountError,
                timestamp = timestamp,
                onPickDate = { showDatePicker = true },
                placeholder = if (initialQuickEntry.isNotBlank()) tr("请输入金额") else "0.00",
                accentColor = accentColor,
                focusRequester = amountFocusRequester,
            )

            if (initial == null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(enabled = !saving && !checking, onClick = { voiceOpen = true }) {
                        Text(tr("语音记账"))
                    }
                    TextButton(enabled = !saving && !checking, onClick = {
                        runCatching { context.startActivity(ScreenshotImportActivity.intent(context)) }
                            .onFailure {
                                android.widget.Toast.makeText(
                                    context, tr("无法打开截图导入"), android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                    }) { Text(tr("选付款截图")) }
                }
            }

            // 2. 一句话快记轻条（保留最详细的单条示例）
            QuickEntryBar(
                value = quickEntry,
                onValueChange = { raw ->
                    quickEntry = raw
                    quickEntryNotice = null
                    quickEntryPreview = null
                },
                onSubmit = { raw -> applyQuickEntry(raw) },
                previewContent = {
                    if (quickEntryPreview != null || selectedTags.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            quickEntryPreview?.let { preview ->
                                Box(Modifier.journeyDrawerEntry()) {
                                    QuickEntryPreviewRow(
                                        prefill = preview,
                                        onDismiss = dismissQuickEntryPreview,
                                    )
                                }
                            }
                            // 已选标签与解析 chips 同一行样式，点掉即取消。
                            EntryTagChipRow(
                                selected = selectedTags,
                                onRemove = { removed ->
                                    selectedTags = selectedTags.filterNot {
                                        it.equals(removed, ignoreCase = true)
                                    }
                                },
                            )
                        }
                    }
                },
                warning = quickEntryNotice?.let {
                    tr(
                        if (it == QuickEntryNotice.AMOUNT_MISSING) {
                            "没认出金额，请手填"
                        } else {
                            it.message
                        },
                    )
                },
            )

            // 3. 分类图标网格 + 紧贴其下的标签行（同一套 tile，同一块）
            if (initial == null && !categoryTouched && selectedCategory == TransactionCategory.OTHER.name) {
                Text(tr("未选分类时，保存为「其他」"), style = MaterialTheme.typography.bodySmall)
            }
            EntryCategoryGrid(
                activeCategories = activeCategories,
                selectedCategory = selectedCategory,
                isExpense = isExpense,
                onSelect = { key ->
                    selectedCategory = key
                    categoryTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(category = null)
                },
                onManageCategories = { showCategoryManager = true },
                onManageTags = openTagManager,
                tags = availableTags,
                selectedTags = selectedTags,
                onToggleTag = { name ->
                    selectedTags = toggleTagSelection(selectedTags, name)
                },
                onDeleteTag = onDeleteTag,
                onTagDeleted = { tag ->
                    selectedTags = selectedTags.filterNot {
                        it.equals(tag.name, ignoreCase = true)
                    }
                },
            )

            // 4. 账户柔和胶囊（再点一次已选项即取消，去掉占位的「不填」）
            EntryAccountRow(
                account = account,
                onAccountChange = { value ->
                    account = value
                    accountTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(account = null)
                },
            )

            // 5. 商户 + 备注合并分组卡片（v1.49.4 原样）
            EntryMerchantNoteCard(
                merchant = merchant,
                onMerchantChange = { value ->
                    merchant = value
                    merchantTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(merchant = null)
                },
                note = note,
                onNoteChange = {
                    note = it
                    noteTouched = true
                },
                onMerchantCategorySuggested = { categoryKey ->
                    // 分类目录里没有这个 key（已删除）时不动，避免存进无效分类。
                    if (categoryKey in activeIds) {
                        selectedCategory = categoryKey
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    }
                },
            )
        }
    }

    // 疑似重复：只提示，不合并、不静默去重。取消回到表单，数据一个都不丢。
    duplicateHit?.let { hit ->
        QingConfirmationSheet(
            onDismissRequest = {
                duplicateHit = null
                pendingSave = null
            },
            title = { Text(tr("可能重复")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("账本里已有一笔相似的账单。"))
                    Text("${tr("时间")}：${formatDateTime(hit.timestampMs)}")
                    Text("${tr("商户")}：${hit.merchant.ifBlank { "—" }}")
                    Text("${tr("金额")}：¥${QuickEntryPrefill.centsToText(hit.amountCents)}")
                    Text("${tr("来源")}：${saveDuplicateSourceLabel(hit.source)}")
                }
            },
            confirmButton = {
                TextButton(onClick = { pendingSave?.let(submitSave) }) {
                    Text(tr("仍然记这一笔"))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    duplicateHit = null
                    pendingSave = null
                }) { Text(tr("取消")) }
            },
        )
    }

    if (showCategoryManager) {
        CategoryManagerSheet(
            onDismiss = { showCategoryManager = false },
            countByCategory = countByCategory,
            reassignCategory = reassignCategory,
            onCategoryCreated = { newId ->
                selectedCategory = newId
                categoryTouched = true
            },
        )
    }

    if (tagManagerAvailable) {
        EntryTagManagerHost(
            visible = showTagManager,
            tags = availableTags,
            selectedTags = selectedTags,
            onSelectedTagsChange = { selectedTags = it },
            onDismiss = { showTagManager = false },
            onCreate = { name -> onCreateTag?.invoke(name) },
            onRename = { tagId, name -> onRenameTag?.invoke(tagId, name) },
            onDelete = { tagId -> onDeleteTag?.invoke(tagId) },
            onUsageCount = { tagId -> onTagUsageCount?.invoke(tagId) ?: 0 },
        )
    }

    if (showDatePicker) {
        com.qingheng.app.ui.components.LedgerDateTimePickerDialog(
            initialTimestampMs = timestamp,
            onDismiss = { showDatePicker = false },
            onConfirm = { pickedMs ->
                timestamp = pickedMs
                timestampTouched = true
                showDatePicker = false
            },
        )
    }
}

/** 疑似重复弹框里的对方时间：日期 + 时分，够用来判断是不是同一笔。 */
private fun formatDateTime(timestampMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))

/** 对方记录的来源；口径与详情页一致（自动采集 / 手动）。 */
private fun saveDuplicateSourceLabel(source: String): String = when (source) {
    "ALIPAY" -> tr("支付宝")
    "WECHAT" -> tr("微信")
    "BANK_SMS" -> tr("银行短信")
    "MANUAL" -> tr("手动")
    else -> tr("其他来源")
}

private fun String.hasMoreThanTwoFractionDigits(): Boolean =
    contains('.') && substringAfter('.').count { it.isDigit() } > 2
