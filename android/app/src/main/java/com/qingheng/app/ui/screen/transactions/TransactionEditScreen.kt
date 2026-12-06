package com.qingheng.app.ui.screen.transactions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.qingheng.app.ui.components.QingField
import com.qingheng.app.ui.components.QingFieldBox
import com.qingheng.app.ui.components.QingFieldLabel
import com.qingheng.app.ui.components.QingFieldSpec
import com.qingheng.app.ui.components.QingSegmentedControl
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingTypeTokens
import com.qingheng.app.ui.theme.qingColors
import com.qingheng.app.capture.screenshot.ReceiptEvidenceStore
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.DateTimePickerTab
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import com.qingheng.app.ui.components.MerchantHistorySuggestions
import com.qingheng.app.ui.components.TagPickerSheet
import com.qingheng.app.ui.components.TagSelectionField
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.screen.capture.CaptureImagePreview
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全屏「编辑账单」页：详情页点「编辑」后替换整页显示，可改全部业务字段。
 *
 * 只读：记录 ID、服务器同步状态、本地改动标记、重复标记。
 * 底部固定动作：左「删除」（二次确认留在调用方），右「取消」「保存」。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionEditScreen(
    initial: TransactionEntity,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TransactionEditFields, List<String>, (Boolean) -> Unit) -> Unit,
    initialTags: List<String> = emptyList(),
    availableTags: List<String> = emptyList(),
    onCreateTag: (suspend (String) -> String)? = null,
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
    var showTagPicker by remember { mutableStateOf(false) }
    // The tag flow can arrive after the edit page opens; adopt it until the user
    // touches the tag field, then never overwrite their selection.
    LaunchedEffect(initialTags) {
        if (!tagsTouched) selectedTags = initialTags
    }

    val storedReviewStatus = initial.remoteReviewStatus
    var selectedReviewStatus by remember(initial.id) {
        mutableStateOf(TransactionEditRules.initialReviewStatus(storedReviewStatus))
    }
    var reviewStatusTouched by remember(initial.id) { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    // 保存是异步写库：写成功前不关页，失败留在页面上给出可见提示，
    // 避免「页面已经退出、账单其实没保存」（C1）。
    var saving by remember(initial.id) { mutableStateOf(false) }
    var saveError by remember(initial.id) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    // 分类下拉吃目录而不是枚举：新建/删除/重命名自定义分类后，编辑页立即跟着变。
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val catalogCategories by categoryCatalog.categories.collectAsState()
    val categoryChoices = remember(catalogCategories, selectedCategory) {
        buildCategoryChoices(
            categories = catalogCategories,
            selectedKey = selectedCategory,
            displayNameOf = { key -> categoryDisplayName(key) },
        )
    }
    val categoryKeys = remember(categoryChoices) { categoryChoices.map { it.key } }
    val categoryLabel: (String) -> String = { key ->
        val choice = categoryChoices.firstOrNull { it.key == key }
        when {
            choice == null -> tr(categoryDisplayName(key))
            choice.parentName == null -> tr(choice.name)
            else -> tr(choice.parentName) + " · " + tr(choice.name)
        }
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier.height(44.dp),
                        ) {
                            Text(tr("删除"), color = MaterialTheme.colorScheme.error, maxLines = 1)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.height(44.dp),
                        ) {
                            Text(tr("取消"), color = qingColors.textSecondary, maxLines = 1)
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
                            modifier = Modifier.height(44.dp),
                        ) {
                            Text(tr("保存"), maxLines = 1)
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        val colors = qingColors
        val fieldShape = RoundedCornerShape(QingRadiusTokens.radiusControl)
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
            verticalArrangement = Arrangement.spacedBy(QingFieldSpec.FIELD_GAP_DP.dp),
        ) {
            // 收支类型：与其余字段同一节奏——标签在框外，控件本身已是实底。
            Column(verticalArrangement = Arrangement.spacedBy(QingFieldSpec.LABEL_GAP_DP.dp)) {
                QingFieldLabel(tr("收支类型"))
                QingSegmentedControl(
                    labels = listOf(tr("支出"), tr("收入")),
                    selectedIndex = if (selectedType == TransactionType.EXPENSE) 0 else 1,
                    onSelect = { idx ->
                        selectedType = if (idx == 0) TransactionType.EXPENSE else TransactionType.INCOME
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 金额
            QingField(
                label = tr("金额（元）"),
                value = amountText,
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
                            amountInputError = null
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                textStyle = QingTypeTokens.rowAmount,
                errorText = amountError?.let { tr(it) },
                modifier = Modifier.fillMaxWidth(),
            )

            ChoiceField(
                label = tr("分类"),
                selected = selectedCategory,
                options = categoryKeys,
                optionLabel = { key -> categoryLabel(key) },
                onSelect = { selectedCategory = it },
                error = errors.category,
            )

            // 商户联想：你自己记过的排在前面，内置品牌补足；选中后按该商户的常用分类
            // 强制覆盖（用户可再改）。查不到确定分类时不回调，下面的选择器保持原值。
            // 与输入框包在同一个 Column 里：联想条收起时是零高节点，放在父级 spacedBy 里会
            // 多出一个 14dp 的空隙。
            Column {
                QingField(
                    label = tr("商户/对方（可选）"),
                    value = merchant,
                    onValueChange = { merchant = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MerchantHistorySuggestions(
                    query = merchant,
                    onPick = { picked -> merchant = picked.name },
                    // 商户记忆目前仍按内置枚举学习；自定义分类不会被历史建议覆盖。
                    onCategorySuggested = { suggested -> selectedCategory = suggested.name },
                )
            }

            QingField(
                label = tr("备注（可选）"),
                value = note,
                onValueChange = { note = it },
                singleLine = false,
                minLines = QingFieldSpec.NOTE_MIN_LINES,
                maxLines = QingFieldSpec.NOTE_MAX_LINES,
                modifier = Modifier.fillMaxWidth(),
            )

            // 账户：自由文本 + 常用值快捷填入（取值与自动抓取写入的中文一致）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QingField(
                    label = tr("账户（可选）"),
                    value = account,
                    onValueChange = { account = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TransactionEditRules.ACCOUNT_PRESETS.forEach { preset ->
                        EditPillChip(
                            label = tr(preset),
                            selected = account.trim() == preset,
                            onClick = { account = preset },
                        )
                    }
                }
            }

            TagSelectionField(
                selected = selectedTags,
                onAdd = { showTagPicker = true },
                onRemove = { removed ->
                    selectedTags = selectedTags.filterNot { it.equals(removed, ignoreCase = true) }
                    tagsTouched = true
                },
            )

            ChoiceField(
                label = tr("来源"),
                selected = selectedSource,
                options = TransactionSource.entries,
                optionLabel = { sourceLabel(it) },
                onSelect = { selectedSource = it },
                error = errors.source,
            )

            // 发生时间：日期 + 时间两个入口
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QingFieldLabel(tr("发生时间"))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(fieldShape)
                            .clickable { showDatePicker = true },
                        shape = fieldShape,
                        color = colors.surfaceElevated,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CalendarMonth,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("${tr("日期")}：${formatEditDate(timestamp)}", maxLines = 1)
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(fieldShape)
                            .clickable { showTimePicker = true },
                        shape = fieldShape,
                        color = colors.surfaceElevated,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("${tr("时间")}：${formatEditTime(timestamp)}", maxLines = 1)
                        }
                    }
                }
                errors.timestamp?.let {
                    Text(
                        text = tr(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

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

    if (showDatePicker || showTimePicker) {
        LedgerDateTimePickerDialog(
            initialTimestampMs = timestamp,
            initialTab = if (showTimePicker) DateTimePickerTab.TIME else DateTimePickerTab.DATE,
            onDismiss = {
                showDatePicker = false
                showTimePicker = false
            },
            onConfirm = { pickedMs ->
                timestamp = pickedMs
                showDatePicker = false
                showTimePicker = false
            },
        )
    }

    if (showTagPicker) {
        TagPickerSheet(
            selected = selectedTags.toSet(),
            tags = availableTags,
            onToggle = { name ->
                tagsTouched = true
                val existing = selectedTags.firstOrNull { it.equals(name, ignoreCase = true) }
                selectedTags = if (existing != null) {
                    selectedTags - existing
                } else if (selectedTags.size < TagNames.MAX_TAGS_PER_TRANSACTION) {
                    selectedTags + name
                } else {
                    selectedTags
                }
            },
            onClear = {
                tagsTouched = true
                selectedTags = emptyList()
            },
            onDismiss = { showTagPicker = false },
            onCreateTag = onCreateTag,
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

@Composable
private fun EditPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = qingColors
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            colors.surfaceElevated
        },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                colors.textSecondary
            },
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** 单选下拉：分类 / 来源 / 审核状态共用，与文本字段同一个容器规格。 */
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
            QingFieldBox(
                modifier = Modifier
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusControl))
                    .clickable { expanded = true },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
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

private fun formatEditDate(timestampMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(timestampMs))

private fun formatEditTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
