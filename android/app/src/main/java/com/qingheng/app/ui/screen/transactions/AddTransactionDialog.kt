package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.animateQingColor
import com.qingheng.app.ui.theme.rememberReduceMotion

import com.qingheng.app.ui.motion.journeyDrawerEntry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingheng.app.data.MoneyAmount
import com.qingheng.app.data.diagnostics.DiagnosticRawText
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.platform.LocalContext
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.screen.settings.CategoryManagerSheet
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CategoryClassifier
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.MerchantHistorySuggestions
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.components.QuickEntryBar
import com.qingheng.app.ui.components.QuickEntryRule
import com.qingheng.app.ui.components.TagPickerSheet
import com.qingheng.app.ui.components.TagSelectionField
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.voice.VoiceTransactionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 新建账单里账户一栏的常用值；account 本身是自由文本，存进库里的就是这里的中文。 */
private val ACCOUNT_PRESETS = listOf("微信", "支付宝", "现金", "银行卡")

private val COMMON_EXPENSE_CATEGORIES = listOf(
    TransactionCategory.FOOD,
    TransactionCategory.TRANSPORT,
    TransactionCategory.SHOPPING,
    TransactionCategory.ENTERTAINMENT,
)

private val COMMON_INCOME_CATEGORIES = listOf(
    TransactionCategory.SALARY,
    TransactionCategory.BONUS,
    TransactionCategory.INVESTMENT,
    TransactionCategory.GIFT,
)

private enum class QuickEntryPreviewField { AMOUNT, CATEGORY, MERCHANT, ACCOUNT }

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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddTransactionDialog(
    onDismiss: () -> Unit,
    initial: TransactionEntity? = null,
    initialTags: List<String> = emptyList(),
    availableTags: List<String> = emptyList(),
    onCreateTag: (suspend (String) -> String)? = null,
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
    var amountText by remember(initial?.id) {
        mutableStateOf(initial?.let {
            (it.amountCents / 100).toString() + "." +
                (it.amountCents % 100).toString().padStart(2,'0')
        } ?: "")
    }
    var amountInputError by remember(initial?.id) { mutableStateOf<String?>(null) }
    var selectedType by remember(initial?.id) {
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
    var selectedCategory by remember(initial?.id) {
        mutableStateOf(initial?.category?.takeIf { it.isNotBlank() } ?: TransactionCategory.FOOD.name)
    }
    var merchant by remember(initial?.id) { mutableStateOf(initial?.merchant ?: "") }
    var note by remember(initial?.id) { mutableStateOf(initial?.note ?: "") }
    // 账户：空串 = 「不填」，写库时转成 null。编辑已有账单时回填原值。
    var account by remember(initial?.id) { mutableStateOf(initial?.account.orEmpty()) }
    // 标签只在面板存活期间维护；保存时与账目同一条 onConfirm 路径写入。
    var selectedTags by remember(initial?.id) {
        mutableStateOf(initialTags.distinctBy { it.lowercase() })
    }
    var showTagPicker by remember { mutableStateOf(false) }
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var amountTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var typeTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var categoryTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var merchantTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var noteTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var accountTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    var timestampTouched by remember(initial?.id) { mutableStateOf(initial != null) }
    val defaultTimestamp = remember(initial?.id) {
        initial?.timestamp ?: System.currentTimeMillis()
    }
    var timestamp by remember(initial?.id) { mutableLongStateOf(defaultTimestamp) }
    var showDatePicker by remember { mutableStateOf(false) }
    // 一句话记账的原文：解析失败要能改两个字重提，所以提交后不清空。
    var quickEntry by remember(initial?.id, initialQuickEntry) { mutableStateOf(initialQuickEntry) }
    var quickEntryNotice by remember(initial?.id) { mutableStateOf<QuickEntryNotice?>(null) }
    var quickEntryPreview by remember(initial?.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var lastAutoPrefill by remember(initial?.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var quickEntryTimePrecision by remember(initial?.id) { mutableStateOf(TimePrecision.NONE) }
    val amountFocusRequester = remember(initial?.id) { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // 保存路径的三个状态：正在查 / 查到的疑似重复 / 待写入内容（命中后还要用它继续记账）。
    var checking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var duplicateHit by remember { mutableStateOf<DuplicateCandidate?>(null) }
    var pendingSave by remember { mutableStateOf<PendingSave?>(null) }

    // 解析一句话 → 回填字段。只写解析出来的那一部分，且只覆盖用户没亲手改过的字段。
    // 分类额外走现有商户记忆：用户规则优先，之后才用解析器分类。
    var quickEntryDiagnostic by remember(initial?.id, initialQuickEntry, initialDiagnosticAttemptId) {
        mutableStateOf<Pair<String, TransactionDiagnosticInput>?>(null)
    }
    val applyQuickEntry: (String) -> QuickEntryPrefill = { raw ->
        val parsedAt = System.currentTimeMillis()
        val input = quickEntryDiagnostic?.takeIf { it.first == raw }?.second
            ?: TransactionDiagnosticInput(
                attemptId = initialDiagnosticAttemptId ?: TransactionDiagnostics.newAttemptId(),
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
                attemptId = initialDiagnosticAttemptId ?: TransactionDiagnostics.newAttemptId(),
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
        if (initialQuickEntry.isNotBlank() && QuickEntryRule.canSubmit(initialQuickEntry)) {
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
    // 两级选择：第一行只放父分类；选中的父分类若有子分类，再在下面给一排
    // 「可选细分」。选中父分类本身就是合法结果，不强制落到某个子分类。
    val pickerState = remember(activeCategories, selectedCategory) {
        buildCategoryPickerState(activeCategories, selectedCategory)
    }
    val selectedParent = pickerState.selectedParentKey?.let { key ->
        activeCategories.firstOrNull { it.id == key }
    }
    val commonBase = remember(isExpense, pickerState.topLevel) {
        val preferred = (if (isExpense) COMMON_EXPENSE_CATEGORIES else COMMON_INCOME_CATEGORIES)
            .map { it.name }
            .filter { key -> pickerState.topLevel.any { it.id == key } }
        (preferred + pickerState.topLevel.map { it.id }).distinct().take(4)
    }
    val topCategoryIds = remember(commonBase, pickerState.selectedParentKey, pickerState.topLevel) {
        val current = pickerState.selectedParentKey
            ?.takeIf { key -> pickerState.topLevel.any { it.id == key } }
            ?: commonBase.firstOrNull()
            ?: TransactionCategory.OTHER.name
        if (current in commonBase) {
            commonBase
        } else {
            (listOf(current) + commonBase).distinct().take(4)
        }
    }
    val topCategories = remember(topCategoryIds, activeCategories) {
        val byId = activeCategories.associateBy { it.id }
        topCategoryIds.mapNotNull { byId[it] }
    }
    val extraCategories = remember(topCategoryIds, pickerState.topLevel) {
        val topSet = topCategoryIds.toSet()
        pickerState.topLevel.filterNot { it.id in topSet }
    }

    EntryPanelLayout(
        title = if (initial == null) tr("新建账单") else tr("编辑账单"),
        onDismiss = { if (!saving) onDismiss() },
        canDismiss = !saving,
        headerTrailing = {
            TransactionTypeSegmentedPill(
                selectedType = selectedType,
                onSelect = { nextType ->
                    selectedType = nextType
                    typeTouched = true
                    if (nextType == TransactionType.EXPENSE && selectedCategory == TransactionCategory.SALARY.name) {
                        selectedCategory = if (TransactionCategory.FOOD.name in activeIds) TransactionCategory.FOOD.name else TransactionCategory.OTHER.name
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    } else if (nextType == TransactionType.INCOME && selectedCategory == TransactionCategory.FOOD.name) {
                        selectedCategory = if (TransactionCategory.SALARY.name in activeIds) TransactionCategory.SALARY.name else TransactionCategory.OTHER.name
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    }
                },
            )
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
            // 1. Hero 金额区 + 右侧日期胶囊
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = QingSurfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (amountError != null) MaterialTheme.colorScheme.error else QingOutline.copy(alpha = 0.55f),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "¥",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                        )
                        BasicTextField(
                            value = amountText,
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
                            singleLine = true,
                            textStyle = MaterialTheme.typography.headlineLarge.copy(
                                fontSize = 34.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = QingText,
                                fontFeatureSettings = "tnum",
                            ),
                            cursorBrush = SolidColor(accentColor),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(amountFocusRequester),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (amountText.isEmpty()) {
                                        Text(
                                            text = if (initialQuickEntry.isNotBlank()) tr("请输入金额") else "0.00",
                                            fontSize = 34.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = QingTextSecondary.copy(alpha = 0.35f),
                                            maxLines = 1,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                        Surface(
                            onClick = { showDatePicker = true },
                            shape = RoundedCornerShape(50),
                            color = QingSurface,
                            border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.75f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CalendarMonth,
                                    contentDescription = null,
                                    tint = QingPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = formatCompactDate(timestamp),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = QingPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                amountError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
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
                    quickEntryPreview?.let { preview ->
                        Box(Modifier.journeyDrawerEntry()) {
                            QuickEntryPreviewRow(
                                prefill = preview,
                                onDismiss = dismissQuickEntryPreview,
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

            // 3. 常用分类图标条（4 个常用父分类 +「更多」内联展开全部父分类）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    topCategories.forEach { cat ->
                        CategoryTile(
                            category = cat,
                            selected = pickerState.selectedParentKey == cat.id,
                            onClick = {
                                selectedCategory = cat.id
                                categoryTouched = true
                                quickEntryPreview = quickEntryPreview?.copy(category = null)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    MoreCategoriesTile(
                        expanded = categoryMenuExpanded,
                        onClick = { categoryMenuExpanded = !categoryMenuExpanded },
                        modifier = Modifier.weight(1f),
                    )
                }
                // 选中的父分类若有子分类：第二级是可选的，点父分类本身也能保存。
                if (selectedParent != null && pickerState.childOptions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = tr("细分（可选）"),
                            style = MaterialTheme.typography.labelMedium,
                            color = QingTextSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SubdivisionChip(
                                label = tr("只记在「%s」").format(tr(selectedParent.name)),
                                selected = selectedCategory == selectedParent.id,
                                onClick = {
                                    selectedCategory = selectedParent.id
                                    categoryTouched = true
                                    quickEntryPreview = quickEntryPreview?.copy(category = null)
                                },
                            )
                            pickerState.childOptions.forEach { child ->
                                SubdivisionChip(
                                    label = tr(child.name),
                                    selected = selectedCategory == child.id,
                                    onClick = {
                                        selectedCategory = child.id
                                        categoryTouched = true
                                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                                    },
                                )
                            }
                        }
                    }
                }
                if (categoryMenuExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val gridItems: List<CategoryDefinition?> = extraCategories + listOf<CategoryDefinition?>(null)
                        gridItems.chunked(5).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowItems.forEach { item ->
                                    if (item != null) {
                                        CategoryTile(
                                            category = item,
                                            selected = pickerState.selectedParentKey == item.id,
                                            onClick = {
                                                selectedCategory = item.id
                                                categoryTouched = true
                                                quickEntryPreview = quickEntryPreview?.copy(category = null)
                                                categoryMenuExpanded = false
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    } else {
                                        ManageCategoriesTile(
                                            onClick = { showCategoryManager = true },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                repeat(5 - rowItems.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // 4. 账户柔和胶囊（再点一次已选项即取消，去掉占位的「不填」）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = tr("账户"),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    color = QingTextSecondary,
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ACCOUNT_PRESETS.forEach { preset ->
                        AccountPill(
                            label = tr(preset),
                            selected = account == preset,
                            onClick = {
                                account = if (account == preset) "" else preset
                                accountTouched = true
                                quickEntryPreview = quickEntryPreview?.copy(account = null)
                            },
                        )
                    }
                    val custom = account.trim()
                    if (custom.isNotEmpty() && custom !in ACCOUNT_PRESETS) {
                        AccountPill(
                            label = custom,
                            selected = true,
                            onClick = {
                                account = ""
                                accountTouched = true
                                quickEntryPreview = quickEntryPreview?.copy(account = null)
                            },
                        )
                    }
                }
            }

            // 4b. 标签：多选，标签只做附加维度，不参与分类汇总。
            TagSelectionField(
                selected = selectedTags,
                onAdd = { showTagPicker = true },
                onRemove = { removed ->
                    selectedTags = selectedTags.filterNot { it.equals(removed, ignoreCase = true) }
                },
                enabled = !saving,
            )

            // 5. 商户 + 备注合并分组卡片
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = QingSurface,
                border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.7f)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    CompactCardTextField(
                        value = merchant,
                        onValueChange = {
                            merchant = it
                            merchantTouched = true
                            quickEntryPreview = quickEntryPreview?.copy(merchant = null)
                        },
                        placeholder = tr("商户/对方（可选）"),
                        singleLine = true,
                    )
                    // 商户联想：先给「你自己记过的商户」（前缀优先、同档按次数），内置品牌补足。
                    // 选中后按该商户的常用分类强制覆盖——用户要求「强制覆盖，但用户可以改」，
                    // 所以这里不判断当前分类是不是默认值，也不弹确认。
                    MerchantHistorySuggestions(
                        query = merchant,
                        onPick = { picked ->
                            merchant = picked.name
                            merchantTouched = true
                            quickEntryPreview = quickEntryPreview?.copy(merchant = null)
                        },
                        onCategorySuggested = { category ->
                            // 分类目录里没有这个 key（已删除 / 自定义）时不动，避免存进无效分类。
                            if (category.name in activeIds) {
                                selectedCategory = category.name
                                categoryTouched = true
                                quickEntryPreview = quickEntryPreview?.copy(category = null)
                            }
                        },
                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = QingOutline.copy(alpha = 0.55f),
                    )
                    CompactCardTextField(
                        value = note,
                        onValueChange = {
                            note = it
                            noteTouched = true
                        },
                        placeholder = tr("备注（可选）"),
                        singleLine = false,
                        maxLines = 2,
                    )
                }
            }
        }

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

    if (showTagPicker) {
        TagPickerSheet(
            selected = selectedTags.toSet(),
            tags = availableTags,
            onToggle = { name ->
                val existing = selectedTags.firstOrNull { it.equals(name, ignoreCase = true) }
                selectedTags = if (existing != null) {
                    selectedTags - existing
                } else if (selectedTags.size < com.qingheng.app.data.tag.TagNames.MAX_TAGS_PER_TRANSACTION) {
                    selectedTags + name
                } else {
                    selectedTags
                }
            },
            onClear = { selectedTags = emptyList() },
            onDismiss = { showTagPicker = false },
            onCreateTag = onCreateTag,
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
                categoryMenuExpanded = false
            },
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

@Composable
private fun TransactionTypeSegmentedPill(
    selectedType: TransactionType,
    onSelect: (TransactionType) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = QingSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                TransactionType.EXPENSE to tr("支出"),
                TransactionType.INCOME to tr("收入"),
            ).forEach { (type, label) ->
                val selected = selectedType == type
                val activeColor = if (type == TransactionType.EXPENSE) QingExpense else QingIncome
                val reduced = rememberReduceMotion()
                val background by animateQingColor(
                    targetValue = if (selected) QingSurface else Color.Transparent,
                    animationSpec = QingMotionTokens.tweenSpec(reduced, QingMotionTokens.durationFast),
                    label = "entryDirection",
                )
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelect(type) },
                    shape = RoundedCornerShape(50),
                    color = background,
                    shadowElevation = if (selected) 1.dp else 0.dp,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) activeColor else QingTextSecondary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryTile(
    category: CategoryDefinition,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) QingPrimaryContainer else QingSurfaceVariant.copy(alpha = 0.45f),
        border = if (selected) BorderStroke(1.2.dp, QingPrimary) else null,
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CategoryIcon(categoryKey = category.id, size = 24.dp)
            Text(
                text = tr(category.name),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) QingPrimary else QingText,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 两级选择里的子分类胶囊：可点选，也可点父分类那一枚回到「不细分」。 */
@Composable
private fun SubdivisionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) QingPrimaryContainer else QingSurfaceVariant.copy(alpha = 0.45f),
        border = if (selected) BorderStroke(1.2.dp, QingPrimary) else BorderStroke(1.dp, QingOutline.copy(alpha = 0.5f)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) QingPrimary else QingText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ManageCategoriesTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = QingSurfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = tr("管理"),
                style = MaterialTheme.typography.labelSmall,
                color = QingPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MoreCategoriesTile(
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = QingSurfaceVariant.copy(alpha = 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = QingTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = if (expanded) tr("收起") else tr("更多"),
                style = MaterialTheme.typography.labelSmall,
                color = QingTextSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AccountPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) QingPrimaryContainer else QingSurfaceVariant.copy(alpha = 0.55f),
        border = if (selected) BorderStroke(1.dp, QingPrimary) else null,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) QingPrimary else QingTextSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun CompactCardTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
    maxLines: Int = if (singleLine) 1 else 2,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        maxLines = maxLines,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = QingText),
        cursorBrush = SolidColor(QingPrimary),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 13.dp),
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = QingTextSecondary.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerTextField()
            }
        },
    )
}

@Composable
private fun QuickEntryPreviewRow(
    prefill: QuickEntryPrefill,
    onDismiss: (QuickEntryPreviewField) -> Unit,
) {
    if (
        prefill.amountText == null && prefill.category == null &&
        prefill.merchant == null && prefill.account == null
    ) return

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        prefill.amountText?.let { amount ->
            val compactAmount = amount.removeSuffix(".00")
            QuickEntryPreviewChip("¥$compactAmount") {
                onDismiss(QuickEntryPreviewField.AMOUNT)
            }
        }
        prefill.category?.let { category ->
            QuickEntryPreviewChip(tr(category.displayName)) {
                onDismiss(QuickEntryPreviewField.CATEGORY)
            }
        }
        prefill.merchant?.let { value ->
            QuickEntryPreviewChip(value) { onDismiss(QuickEntryPreviewField.MERCHANT) }
        }
        prefill.account?.let { value ->
            QuickEntryPreviewChip(tr(value)) { onDismiss(QuickEntryPreviewField.ACCOUNT) }
        }
    }
}

@Composable
private fun QuickEntryPreviewChip(label: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(50),
    ) {
        Row(
            modifier = Modifier.padding(start = 9.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.widthIn(max = 150.dp),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = tr("移除"),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private fun formatCompactDate(timestampMs: Long): String =
    SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(timestampMs))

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

private fun localDateToUtc(timestampMs: Long): Long {
    val local = Calendar.getInstance().apply { timeInMillis = timestampMs }
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(
            local.get(Calendar.YEAR),
            local.get(Calendar.MONTH),
            local.get(Calendar.DAY_OF_MONTH),
        )
    }.timeInMillis
}

private fun applyUtcDate(utcDateMs: Long, keepTimeFromMs: Long): Long {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = utcDateMs
    }
    val local = Calendar.getInstance().apply { timeInMillis = keepTimeFromMs }
    local.set(
        utc.get(Calendar.YEAR),
        utc.get(Calendar.MONTH),
        utc.get(Calendar.DAY_OF_MONTH),
    )
    return local.timeInMillis
}
