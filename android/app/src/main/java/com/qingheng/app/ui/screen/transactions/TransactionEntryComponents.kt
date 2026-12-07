package com.qingheng.app.ui.screen.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.CategoryIconCatalog
import com.qingheng.app.ui.components.MerchantHistorySuggestions
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.animateQingColor
import com.qingheng.app.ui.theme.rememberReduceMotion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared building blocks for the manual entry form (new bill) and the full
 * screen editor. Both screens must look like one form; keeping the pieces here
 * is what stops the two layouts from drifting apart again.
 */

/** 表单账户一栏的常用值；account 本身是自由文本，存进库里的就是这里的中文。 */
internal val ACCOUNT_PRESETS = listOf("微信", "支付宝", "现金", "银行卡")

private val COMMON_EXPENSE_CATEGORIES = listOf(
    "FOOD",
    "TRANSPORT",
    "SHOPPING",
    "ENTERTAINMENT",
)

private val COMMON_INCOME_CATEGORIES = listOf(
    "SALARY",
    "BONUS",
    "INVESTMENT",
    "GIFT",
)

/**
 * Tag rows written before icons existed store the empty string. A user-created
 * tag keeps that default until an icon is chosen, so the tile always has a
 * real [CategoryIconCatalog] key to draw.
 */
internal const val DEFAULT_TAG_ICON_KEY = "star"

internal fun tagIconKey(tag: TagEntity): String =
    tag.icon.trim().ifEmpty { DEFAULT_TAG_ICON_KEY }

/**
 * Adds or removes one tag name case-insensitively, bounded by the same 20-tag
 * rule the DAO and the server enforce.
 */
internal fun toggleTagSelection(selected: List<String>, name: String): List<String> {
    val existing = selected.firstOrNull { it.equals(name, ignoreCase = true) }
    return when {
        existing != null -> selected - existing
        selected.size < TagNames.MAX_TAGS_PER_TRANSACTION -> selected + name
        else -> selected
    }
}

internal fun isTagSelected(selected: List<String>, name: String): Boolean =
    selected.any { it.equals(name, ignoreCase = true) }

/** Which parsed field a quick-entry chip clears; shared by the add and edit forms. */
internal enum class QuickEntryPreviewField { AMOUNT, CATEGORY, MERCHANT, ACCOUNT }

@Composable
internal fun EntryAmountHero(
    amountText: String,
    onValueChange: (String) -> Unit,
    amountError: String?,
    timestamp: Long,
    onPickDate: () -> Unit,
    placeholder: String,
    accentColor: Color,
    focusRequester: FocusRequester,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QingSurfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(
                width = 1.dp,
                color = if (amountError != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    QingOutline.copy(alpha = 0.55f)
                },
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
                    onValueChange = onValueChange,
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
                        .focusRequester(focusRequester),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (amountText.isEmpty()) {
                                Text(
                                    text = placeholder,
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
                EntryDatePill(timestamp = timestamp, onClick = onPickDate)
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
}

@Composable
private fun EntryDatePill(timestamp: Long, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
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
                text = formatCompactEntryDate(timestamp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = QingPrimary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * The icon grid: four common parent categories plus an inline "more" tile,
 * an optional subdivision chip row, and — directly below, with the same tile
 * geometry — the tag row. Tags scroll horizontally; there is deliberately no
 * "more" tile for them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryCategoryGrid(
    activeCategories: List<CategoryDefinition>,
    selectedCategory: String,
    isExpense: Boolean,
    onSelect: (String) -> Unit,
    onManageCategories: (() -> Unit)? = null,
    tags: List<TagEntity> = emptyList(),
    selectedTags: List<String> = emptyList(),
    onToggleTag: (String) -> Unit = {},
) {
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    val pickerState = remember(activeCategories, selectedCategory) {
        buildCategoryPickerState(activeCategories, selectedCategory)
    }
    val selectedParent = pickerState.selectedParentKey?.let { key ->
        activeCategories.firstOrNull { it.id == key }
    }
    val commonBase = remember(isExpense, pickerState.topLevel) {
        val preferred = (if (isExpense) COMMON_EXPENSE_CATEGORIES else COMMON_INCOME_CATEGORIES)
            .filter { key -> pickerState.topLevel.any { it.id == key } }
        (preferred + pickerState.topLevel.map { it.id }).distinct().take(4)
    }
    val topCategoryIds = remember(commonBase, pickerState.selectedParentKey, pickerState.topLevel) {
        val current = pickerState.selectedParentKey
            ?.takeIf { key -> pickerState.topLevel.any { it.id == key } }
            ?: commonBase.firstOrNull()
            ?: "OTHER"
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

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            topCategories.forEach { category ->
                EntryCategoryTile(
                    category = category,
                    selected = pickerState.selectedParentKey == category.id,
                    onClick = { onSelect(category.id) },
                    modifier = Modifier.weight(1f),
                )
            }
            EntryMoreCategoriesTile(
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
                    EntrySubdivisionChip(
                        label = tr("只记在「%s」").format(tr(selectedParent.name)),
                        selected = selectedCategory == selectedParent.id,
                        onClick = { onSelect(selectedParent.id) },
                    )
                    pickerState.childOptions.forEach { child ->
                        EntrySubdivisionChip(
                            label = tr(child.name),
                            selected = selectedCategory == child.id,
                            onClick = { onSelect(child.id) },
                        )
                    }
                }
            }
        }
        if (categoryMenuExpanded) {
            val manageCategories = onManageCategories
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val gridItems: List<CategoryDefinition?> =
                    if (manageCategories != null) {
                        extraCategories + listOf<CategoryDefinition?>(null)
                    } else {
                        extraCategories.map { it as CategoryDefinition? }
                    }
                gridItems.chunked(5).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowItems.forEach { item ->
                            if (item != null) {
                                EntryCategoryTile(
                                    category = item,
                                    selected = pickerState.selectedParentKey == item.id,
                                    onClick = {
                                        onSelect(item.id)
                                        categoryMenuExpanded = false
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            } else if (manageCategories != null) {
                                EntryManageCategoriesTile(
                                    onClick = manageCategories,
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
        if (tags.isNotEmpty()) {
            EntryTagTileRow(
                tags = tags,
                selectedTags = selectedTags,
                onToggleTag = onToggleTag,
            )
        }
    }
}

@Composable
private fun EntryTagTileRow(
    tags: List<TagEntity>,
    selectedTags: List<String>,
    onToggleTag: (String) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Same five-column geometry as the category row above, so a tag tile
        // is exactly the size of a category tile on the same screen.
        val tileWidth = (maxWidth - 8.dp * 4) / 5
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tags.forEach { tag ->
                EntryIconTile(
                    label = tag.name,
                    selected = isTagSelected(selectedTags, tag.name),
                    onClick = { onToggleTag(tag.name) },
                    modifier = Modifier.width(tileWidth),
                    icon = { EntryTagIcon(iconKey = tagIconKey(tag), size = 24.dp) },
                )
            }
        }
    }
}

@Composable
private fun EntryTagIcon(iconKey: String, size: Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.34f))
            .background(QingPrimaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = CategoryIconCatalog.iconForKey(iconKey),
            contentDescription = null,
            tint = QingPrimary,
            modifier = Modifier.size(size * 0.48f),
        )
    }
}

@Composable
private fun EntryCategoryTile(
    category: CategoryDefinition,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    EntryIconTile(
        label = tr(category.name),
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        icon = { CategoryIcon(categoryKey = category.id, size = 24.dp) },
    )
}

@Composable
private fun EntryIconTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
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
            icon()
            Text(
                text = label,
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
private fun EntrySubdivisionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) QingPrimaryContainer else QingSurfaceVariant.copy(alpha = 0.45f),
        border = if (selected) {
            BorderStroke(1.2.dp, QingPrimary)
        } else {
            BorderStroke(1.dp, QingOutline.copy(alpha = 0.5f))
        },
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
private fun EntryManageCategoriesTile(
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
private fun EntryMoreCategoriesTile(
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
                    imageVector = if (expanded) {
                        Icons.Outlined.ExpandLess
                    } else {
                        Icons.Outlined.ExpandMore
                    },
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

/** 账户柔和胶囊（再点一次已选项即取消，去掉占位的「不填」）。 */
@Composable
internal fun EntryAccountRow(
    account: String,
    onAccountChange: (String) -> Unit,
) {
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
                EntryAccountPill(
                    label = tr(preset),
                    selected = account == preset,
                    onClick = { onAccountChange(if (account == preset) "" else preset) },
                )
            }
            val custom = account.trim()
            if (custom.isNotEmpty() && custom !in ACCOUNT_PRESETS) {
                EntryAccountPill(
                    label = custom,
                    selected = true,
                    onClick = { onAccountChange("") },
                )
            }
        }
    }
}

@Composable
private fun EntryAccountPill(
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

/** 商户 + 备注合并分组卡片（v1.49.4 原样）。 */
@Composable
internal fun EntryMerchantNoteCard(
    merchant: String,
    onMerchantChange: (String) -> Unit,
    note: String,
    onNoteChange: (String) -> Unit,
    onMerchantCategorySuggested: (String) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = QingSurface,
        border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            CompactCardTextField(
                value = merchant,
                onValueChange = onMerchantChange,
                placeholder = tr("商户/对方（可选）"),
                singleLine = true,
            )
            // 商户联想：先给「你自己记过的商户」（前缀优先、同档按次数），内置品牌补足。
            // 选中后按该商户的常用分类强制覆盖——用户要求「强制覆盖，但用户可以改」，
            // 所以这里不判断当前分类是不是默认值，也不弹确认。
            MerchantHistorySuggestions(
                query = merchant,
                onPick = { picked -> onMerchantChange(picked.name) },
                onCategorySuggested = onMerchantCategorySuggested,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                color = QingOutline.copy(alpha = 0.55f),
            )
            CompactCardTextField(
                value = note,
                onValueChange = onNoteChange,
                placeholder = tr("备注（可选）"),
                singleLine = false,
                maxLines = 2,
            )
        }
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

/**
 * One removable chip in the same style as the quick-entry parse chips. The
 * selected tag list sits under the natural-language input and disappears when
 * the last tag is removed, exactly like the parse preview.
 */
@Composable
internal fun EntryTagChipRow(
    selected: List<String>,
    onRemove: (String) -> Unit,
) {
    if (selected.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        selected.forEach { name ->
            EntryDismissChip(label = name, onDismiss = { onRemove(name) })
        }
    }
}

/** 解析结果 chips：与已选标签 chips 同一套样式，也在同一行区域展示。 */
@Composable
internal fun QuickEntryPreviewRow(
    prefill: QuickEntryPrefill,
    onDismiss: (QuickEntryPreviewField) -> Unit,
) {
    if (
        prefill.amountText == null && prefill.category == null &&
        prefill.merchant == null && prefill.account == null
    ) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        prefill.amountText?.let { amount ->
            val compactAmount = amount.removeSuffix(".00")
            EntryDismissChip("¥$compactAmount") {
                onDismiss(QuickEntryPreviewField.AMOUNT)
            }
        }
        prefill.category?.let { category ->
            EntryDismissChip(tr(category.displayName)) {
                onDismiss(QuickEntryPreviewField.CATEGORY)
            }
        }
        prefill.merchant?.let { value ->
            EntryDismissChip(value) { onDismiss(QuickEntryPreviewField.MERCHANT) }
        }
        prefill.account?.let { value ->
            EntryDismissChip(tr(value)) { onDismiss(QuickEntryPreviewField.ACCOUNT) }
        }
    }
}

/** 解析结果 chips 和已选标签 chips 共用的样式。 */
@Composable
internal fun EntryDismissChip(label: String, onDismiss: () -> Unit) {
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

@Composable
internal fun TransactionTypeSegmentedPill(
    selectedType: TransactionType,
    onSelect: (TransactionType) -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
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
                val background by animateQingColor(
                    targetValue = if (selected) QingSurface else Color.Transparent,
                    animationSpec = QingMotionTokens.tweenSpec(
                        reduceMotion,
                        QingMotionTokens.durationFast,
                    ),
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

internal fun formatCompactEntryDate(timestampMs: Long): String =
    SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(timestampMs))
