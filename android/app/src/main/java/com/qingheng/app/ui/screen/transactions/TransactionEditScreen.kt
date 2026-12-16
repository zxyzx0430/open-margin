package com.qingheng.app.ui.screen.transactions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qingheng.app.capture.screenshot.ReceiptEvidenceStore
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.entry.canManageTags
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CategoryClassifier
import com.qingheng.app.ui.components.DateTimePickerTab
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import com.qingheng.app.ui.components.QingFieldLabel
import com.qingheng.app.ui.components.QingFieldSpec
import com.qingheng.app.ui.components.QuickEntryBar
import com.qingheng.app.ui.components.QuickEntryRule
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.screen.capture.CaptureImagePreview
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.qingColors
import com.qingheng.app.voice.VoiceTransactionParser
import kotlinx.coroutines.delay

/**
 * 全屏「编辑账单」页：详情页点「编辑」后替换整页显示，可改全部业务字段。
 *
 * 表单主体与新建账单共用同一套组件（金额、一句话快记、图标分类网格 + 标签行、
 * 账户、商户/备注卡片、全宽保存），避免两处布局再次分叉。
 * 只读：记录 ID、服务器同步状态、本地改动标记、重复标记。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionEditScreen(
    initial: TransactionEntity,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TransactionEditFields, List<String>, (Boolean) -> Unit) -> Unit,
    initialTags: List<String> = emptyList(),
    availableTags: List<TagUsageRow> = emptyList(),
    onDeleteTag: (suspend (Long) -> Unit)? = null,
    // 与新建账单同一套标签管理入口：四条回调缺一就不显示「管理标签」。
    onCreateTag: (suspend (String) -> Unit)? = null,
    onRenameTag: (suspend (Long, String) -> Unit)? = null,
    onTagUsageCount: (suspend (Long) -> Int)? = null,
) {
    // 状态都以 initial.id 为 key：同步把新行刷进来时不会覆盖用户正在编辑的内容。
    var amountText by remember(initial.id) {
        mutableStateOf(TransactionEditRules.formatAmount(initial.amountCents))
    }
    var amountInputError by remember(initial.id) { mutableStateOf<String?>(null) }
    var selectedType by remember(initial.id) {
        mutableStateOf(
            runCatching { TransactionType.valueOf(initial.type) }
                .getOrDefault(TransactionType.EXPENSE)
        )
    }
    // 分类键直接按库里的原值保存：自定义分类不是枚举，任何 valueOf 回落都会
    // 在用户只改金额时把分类写坏（AC-35）。空键才交给校验提示。
    var selectedCategory by remember(initial.id) {
        mutableStateOf(initial.category)
    }
    var selectedSource by remember(initial.id) {
        mutableStateOf(
            runCatching { TransactionSource.valueOf(initial.source) }
                .getOrDefault(TransactionSource.OTHER)
        )
    }
    var merchant by remember(initial.id) { mutableStateOf(initial.merchant) }
    var note by remember(initial.id) { mutableStateOf(initial.note) }
    var account by remember(initial.id) { mutableStateOf(initial.account ?: "") }
    var timestamp by remember(initial.id) { mutableLongStateOf(initial.timestamp) }
    var selectedTags by remember(initial.id) { mutableStateOf(initialTags) }
    var tagsTouched by remember(initial.id) { mutableStateOf(false) }
    // The tag flow can arrive after the edit page opens; adopt it until the user
    // touches the tag field, then never overwrite their selection.
    LaunchedEffect(initialTags) {
        if (!tagsTouched) selectedTags = initialTags
    }

    // 一句话快记：和新建账单同一套解析与 chips。编辑页的字段已有原值，
    // 所以只在用户没亲手改过该字段时用解析结果覆盖；点掉 chip 则恢复原值。
    var quickEntry by remember(initial.id) { mutableStateOf("") }
    var quickEntryNotice by remember(initial.id) { mutableStateOf<QuickEntryNotice?>(null) }
    var quickEntryPreview by remember(initial.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var lastAutoPrefill by remember(initial.id) { mutableStateOf<QuickEntryPrefill?>(null) }
    var amountTouched by remember(initial.id) { mutableStateOf(false) }
    var typeTouched by remember(initial.id) { mutableStateOf(false) }
    var categoryTouched by remember(initial.id) { mutableStateOf(false) }
    var merchantTouched by remember(initial.id) { mutableStateOf(false) }
    var accountTouched by remember(initial.id) { mutableStateOf(false) }

    val storedReviewStatus = initial.remoteReviewStatus
    var selectedReviewStatus by remember(initial.id) {
        mutableStateOf(TransactionEditRules.initialReviewStatus(storedReviewStatus))
    }
    var reviewStatusTouched by remember(initial.id) { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTagManager by remember { mutableStateOf(false) }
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
    // 保存是异步写库：写成功前不关页，失败留在页面上给出可见提示，
    // 避免「页面已经退出、账单其实没保存」（C1）。
    var saving by remember(initial.id) { mutableStateOf(false) }
    var saveError by remember(initial.id) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    // 分类网格吃目录而不是枚举：新建/删除/重命名自定义分类后，编辑页立即跟着变。
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val catalogCategories by categoryCatalog.categories.collectAsState()
    val activeCategories = remember(catalogCategories) {
        catalogCategories.filter { !it.isDeleted }
    }
    val evidenceImagePath = remember(initial.id, initial.evidenceImageName) {
        ReceiptEvidenceStore(context).readablePath(initial.evidenceImageName)
    }
    var previewingEvidence by remember(initial.id) { mutableStateOf(false) }

    // possible_duplicate / duplicate 由采集或旧账本写入，不在下拉框里；
    // 用户没动过就原样保留，不能因为下拉框没有这一项就改写成别的状态。
    val reviewStatus = if (reviewStatusTouched || storedReviewStatus in
        TransactionEditRules.SELECTABLE_REVIEW_STATUSES
    ) {
        selectedReviewStatus
    } else {
        storedReviewStatus
    }

    val amountError = amountInputError ?: TransactionEditRules.amountError(amountText)
    val amountCents = TransactionEditRules.amountCents(amountText)
    val fields = amountCents?.let {
        TransactionEditFields(
            amountCents = it,
            type = selectedType.name,
            category = selectedCategory,
            merchant = merchant,
            note = note,
            account = account,
            source = selectedSource.name,
            timestampMs = timestamp,
            reviewStatus = reviewStatus,
        )
    }
    val errors = fields?.let {
        TransactionEditRules.errorsOf(it, System.currentTimeMillis())
    } ?: TransactionEditErrors(amount = amountError ?: "请输入有效金额")
    val tagsChanged = !TagNames.sameTags(initialTags, selectedTags)
    val canSave = fields != null && amountError == null && errors.isValid &&
        (TransactionEditRules.hasChanges(initial, fields) || tagsChanged)

    // 解析一句话 → 只覆盖没被用户亲手改过的字段；时间保持账单原值不动。
    val applyQuickEntry: (String) -> Unit = { raw ->
        val parsedAt = System.currentTimeMillis()
        val prefill = try {
            QuickEntryPrefill.from(
                VoiceTransactionParser.parse(raw, parsedAt),
                parsedAt,
                categoryResolver = { merchantName, _ ->
                    CategoryClassifier.rememberedCategory(merchantName)
                },
            )
        } catch (_: Exception) {
            QuickEntryPrefill(notice = QuickEntryNotice.AMOUNT_MISSING)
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
        if (!accountTouched) {
            account = prefill.account ?: if (previous?.account != null) "" else account
        }
        quickEntryNotice = prefill.notice
        lastAutoPrefill = prefill
        quickEntryPreview = prefill.copy(
            amountText = prefill.amountText.takeUnless { amountTouched },
            category = prefill.category.takeUnless { categoryTouched },
            merchant = prefill.merchant.takeUnless { merchantTouched },
            account = prefill.account.takeUnless { accountTouched },
        )
    }

    val dismissQuickEntryPreview: (QuickEntryPreviewField) -> Unit = { field ->
        quickEntryPreview = when (field) {
            QuickEntryPreviewField.AMOUNT -> quickEntryPreview?.copy(amountText = null)
            QuickEntryPreviewField.CATEGORY -> quickEntryPreview?.copy(category = null)
            QuickEntryPreviewField.MERCHANT -> quickEntryPreview?.copy(merchant = null)
            QuickEntryPreviewField.ACCOUNT -> quickEntryPreview?.copy(account = null)
        }
        // 点掉 chip = 不要这一项解析结果：恢复打开编辑页时的原值。
        when (field) {
            QuickEntryPreviewField.AMOUNT -> {
                amountTouched = true
                amountText = TransactionEditRules.formatAmount(initial.amountCents)
                amountInputError = null
            }
            QuickEntryPreviewField.CATEGORY -> {
                categoryTouched = true
                selectedCategory = initial.category
            }
            QuickEntryPreviewField.MERCHANT -> {
                merchantTouched = true
                merchant = initial.merchant
            }
            QuickEntryPreviewField.ACCOUNT -> {
                accountTouched = true
                account = initial.account.orEmpty()
            }
        }
    }

    // 一句话停顿约 500ms 后自动预填。
    LaunchedEffect(quickEntry) {
        if (!QuickEntryRule.canSubmit(quickEntry)) return@LaunchedEffect
        delay(500)
        applyQuickEntry(quickEntry)
    }

    BackHandler(onBack = onCancel)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Text(
                        text = tr("编辑账单"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr("返回"),
                        )
                    }
                },
                actions = {
                    if (evidenceImagePath != null) {
                        TextButton(onClick = { previewingEvidence = true }) {
                            Text(tr("查看原图"))
                        }
                    }
                    TextButton(onClick = onDelete) {
                        Text(
                            text = tr("删除"),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                        )
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    saveError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    Button(
                        onClick = {
                            fields?.let { current ->
                                saving = true
                                saveError = null
                                onSave(current, selectedTags) { saved ->
                                    saving = false
                                    if (!saved) saveError = tr("保存失败，账单未保存，请重试")
                                }
                            }
                        },
                        enabled = canSave && !saving,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .height(48.dp),
                    ) {
                        Text(
                            when {
                                saving -> tr("正在保存…")
                                else -> tr("保存")
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        val colors = qingColors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = QingFieldSpec.PAGE_HORIZONTAL_PADDING_DP.dp,
                    vertical = 12.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TransactionTypeSegmentedPill(
                    selectedType = selectedType,
                    onSelect = { nextType ->
                        selectedType = nextType
                        typeTouched = true
                    },
                )
            }

            // 1. Hero 金额区 + 右侧日期胶囊（与新建账单一致）
            EntryAmountHero(
                amountText = amountText,
                onValueChange = { raw ->
                    if (raw.contains('-') || raw.contains('−')) {
                        // 保留上一个金额，但把被拒绝的负号明确告诉用户。
                        amountInputError = "金额不能为负数，请用支出/收入切换方向"
                    } else {
                        val candidate = raw.filter { char -> char.isDigit() || char == '.' }
                        if (candidate.substringAfter('.', "").count { it.isDigit() } > 2) {
                            // 不静默截断小数位，直接拒绝这次输入。
                            amountInputError = "金额最多保留两位小数"
                        } else {
                            amountText = candidate
                            amountTouched = true
                            amountInputError = null
                        }
                    }
                },
                amountError = amountError?.let { tr(it) },
                timestamp = timestamp,
                onPickDate = { showDatePicker = true },
                placeholder = "0.00",
                accentColor = if (selectedType == TransactionType.EXPENSE) {
                    QingExpense
                } else {
                    QingIncome
                },
                focusRequester = remember(initial.id) { FocusRequester() },
            )
            errors.timestamp?.let {
                Text(
                    text = tr(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // 2. 一句话快记轻条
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
                                QuickEntryPreviewRow(
                                    prefill = preview,
                                    onDismiss = dismissQuickEntryPreview,
                                )
                            }
                            EntryTagChipRow(
                                selected = selectedTags,
                                onRemove = { removed ->
                                    tagsTouched = true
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

            // 3. 分类图标网格 + 紧贴其下的标签行（与新建账单同一套 tile）
            EntryCategoryGrid(
                activeCategories = activeCategories,
                selectedCategory = selectedCategory,
                isExpense = selectedType == TransactionType.EXPENSE,
                onSelect = { key ->
                    selectedCategory = key
                    categoryTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(category = null)
                },
                onManageCategories = null,
                onManageTags = openTagManager,
                tags = availableTags,
                selectedTags = selectedTags,
                onToggleTag = { name ->
                    tagsTouched = true
                    selectedTags = toggleTagSelection(selectedTags, name)
                },
                onDeleteTag = onDeleteTag,
                onTagDeleted = { tag ->
                    selectedTags = selectedTags.filterNot {
                        it.equals(tag.name, ignoreCase = true)
                    }
                },
            )
            errors.category?.let {
                Text(
                    text = tr(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // 4. 账户柔和胶囊
            EntryAccountRow(
                account = account,
                onAccountChange = { value ->
                    account = value
                    accountTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(account = null)
                },
            )

            // 5. 商户 + 备注合并分组卡片
            EntryMerchantNoteCard(
                merchant = merchant,
                onMerchantChange = { value ->
                    merchant = value
                    merchantTouched = true
                    quickEntryPreview = quickEntryPreview?.copy(merchant = null)
                },
                note = note,
                onNoteChange = { note = it },
                onMerchantCategorySuggested = { suggested ->
                    // 商户记忆按分类 key 保存，历史建议同样可以给出自定义分类。
                    if (activeCategories.any { it.id == suggested }) {
                        selectedCategory = suggested
                        categoryTouched = true
                        quickEntryPreview = quickEntryPreview?.copy(category = null)
                    }
                },
            )

            // 6. 编辑页独有字段：来源 / 审核状态
            ChoiceField(
                label = tr("来源"),
                selected = selectedSource,
                options = TransactionSource.entries,
                optionLabel = { sourceLabel(it) },
                onSelect = { selectedSource = it },
                error = errors.source,
            )

            ChoiceField(
                label = tr("审核状态"),
                selected = reviewStatus,
                options = TransactionEditRules.SELECTABLE_REVIEW_STATUSES,
                optionLabel = { reviewStatusLabel(it) },
                onSelect = {
                    selectedReviewStatus = it
                    reviewStatusTouched = true
                },
                error = errors.reviewStatus,
            )

            // 只读信息：弱化收拢到底部，保持详情/编辑一致的安静感。
            WalletCardSurface(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = tr("记录信息"),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.textSecondary,
                    )
                    ReadOnlyField(
                        tr("记录 ID 后 6 位"),
                        "#" + initial.id.toString().takeLast(6),
                    )
                    ReadOnlyField(
                        tr("服务器同步"),
                        if (initial.remoteEventId != null) tr("已同步到服务器") else tr("尚未同步到服务器"),
                    )
                    ReadOnlyField(
                        tr("本地改动"),
                        if (initial.syncDirty || initial.remoteEventId == null) {
                            tr("有本地改动未上传")
                        } else {
                            tr("没有待上传的本地改动")
                        },
                    )
                    initial.duplicateOfId?.let { originalId ->
                        ReadOnlyField(
                            tr("疑似重复原记录"),
                            "#" + originalId.toString().takeLast(6),
                        )
                    }
                }
            }
        }
    }

    if (tagManagerAvailable) {
        EntryTagManagerHost(
            visible = showTagManager,
            tags = availableTags,
            selectedTags = selectedTags,
            onSelectedTagsChange = { updated ->
                tagsTouched = true
                selectedTags = updated
            },
            onDismiss = { showTagManager = false },
            onCreate = { name -> onCreateTag?.invoke(name) },
            onRename = { tagId, name -> onRenameTag?.invoke(tagId, name) },
            onDelete = { tagId -> onDeleteTag?.invoke(tagId) },
            onUsageCount = { tagId -> onTagUsageCount?.invoke(tagId) ?: 0 },
        )
    }

    if (showDatePicker) {
        LedgerDateTimePickerDialog(
            initialTimestampMs = timestamp,
            initialTab = DateTimePickerTab.DATE,
            onDismiss = { showDatePicker = false },
            onConfirm = { pickedMs ->
                timestamp = pickedMs
                showDatePicker = false
            },
        )
    }

    if (previewingEvidence && evidenceImagePath != null) {
        CaptureImagePreview(
            path = evidenceImagePath,
            onDismiss = { previewingEvidence = false },
        )
    }
}

@Composable
private fun ReadOnlyField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** 单选下拉：来源 / 审核状态共用，与文本字段同一个容器规格。 */
@Composable
private fun <T> ChoiceField(
    label: String,
    selected: T,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    error: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(QingFieldSpec.LABEL_GAP_DP.dp)) {
        QingFieldLabel(label)
        Box(modifier = Modifier.fillMaxWidth()) {
            EntryCardSurface(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { expanded = true },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = QingFieldSpec.CONTROL_MIN_HEIGHT_DP.dp)
                        .padding(
                            horizontal = QingFieldSpec.CONTROL_HORIZONTAL_PADDING_DP.dp,
                            vertical = QingFieldSpec.CONTROL_VERTICAL_PADDING_DP.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = optionLabel(selected),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Icon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = 320.dp),
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(optionLabel(option)) },
                        onClick = {
                            onSelect(option)
                            expanded = false
                        },
                    )
                }
            }
        }
        if (error != null) {
            Text(
                text = tr(error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun sourceLabel(source: TransactionSource): String = when (source) {
    TransactionSource.WECHAT -> tr("微信")
    TransactionSource.ALIPAY -> tr("支付宝")
    TransactionSource.BANK_SMS -> tr("银行短信")
    TransactionSource.MANUAL -> tr("手动")
    TransactionSource.OTHER -> tr("其他")
}

private fun reviewStatusLabel(status: String): String = when (status) {
    ReviewStatus.UNVERIFIED -> tr("未核实")
    ReviewStatus.CONFIRMED -> tr("已确认")
    ReviewStatus.EXCLUDED -> tr("不计入")
    ReviewStatus.TRANSFER -> tr("转账")
    ReviewStatus.REFUND -> tr("退款")
    ReviewStatus.POSSIBLE_DUPLICATE -> tr("待确认重复")
    ReviewStatus.DUPLICATE -> tr("已确认重复")
    // Unknown values are shown verbatim instead of pretending to be "unverified".
    else -> status
}
