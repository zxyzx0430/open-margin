package com.qingheng.app.ui.screen.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.entry.EntryOrderStore
import com.qingheng.app.data.entry.applyStoredOrder
import com.qingheng.app.data.entry.defaultUsageOrder
import com.qingheng.app.data.entry.shouldShowTagSection
import com.qingheng.app.data.entry.syncSelectedTagOnRename
import com.qingheng.app.data.entry.syncSelectedTagsOnDelete
import com.qingheng.app.data.entry.tagMoreOrder
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.screen.settings.TagManagerSheet
import com.qingheng.app.ui.components.CategoryIconCatalog
import com.qingheng.app.ui.components.MerchantHistorySuggestions
import com.qingheng.app.ui.components.QingGestureSheet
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

internal fun tagIconKey(icon: String): String =
    icon.trim().ifEmpty { DEFAULT_TAG_ICON_KEY }

internal fun tagIconKey(tag: TagUsageRow): String = tagIconKey(tag.icon)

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
    val amountLabel = tr("金额")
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
                        .heightIn(min = 48.dp)
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = amountLabel },
                    decorationBox = { innerTextField ->
                        Column {
                            Text(
                                text = amountLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = QingTextSecondary,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "¥",
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accentColor,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (amountText.isEmpty()) {
                                        Text(
                                            text = placeholder,
                                            fontSize = 34.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = QingTextSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                    innerTextField()
                                }
                            }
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

/** 表单行标题的唯一排版：分类 / 标签 / 账户共用。 */
@Composable
internal fun EntryRowLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = QingTextSecondary,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * 排序入口：13sp 文字按钮。点它进入排序态，效果与长按格子完全一致；
 * 排序态中文字变成「完成」，再点退出。格子本身不因此改尺寸或视觉。
 */
@Composable
private fun EntrySortToggle(
    sorting: Boolean,
    onToggle: () -> Unit,
) {
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (sorting) tr("完成") else tr("排序"),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
            color = QingPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * The icon grid: a labelled category row (four tiles plus "更多"), an optional
 * subdivision chip row, and — directly below, with the same tile geometry — a
 * labelled tag row. Both "更多" tiles open the same [EntryMoreSheet] component.
 *
 * Long-pressing a category or tag tile starts a drag reorder. The order is
 * persisted by stable id in [EntryOrderStore], so both the new-bill and
 * edit-bill forms render from the same local order.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryCategoryGrid(
    activeCategories: List<CategoryDefinition>,
    selectedCategory: String,
    isExpense: Boolean,
    onSelect: (String) -> Unit,
    onManageCategories: (() -> Unit)? = null,
    onManageTags: (() -> Unit)? = null,
    tags: List<TagUsageRow> = emptyList(),
    selectedTags: List<String> = emptyList(),
    onToggleTag: (String) -> Unit = {},
    onDeleteTag: (suspend (Long) -> Unit)? = null,
    onTagDeleted: (TagUsageRow) -> Unit = {},
) {
    val context = LocalContext.current
    val orderStore = remember(context) { EntryOrderStore.get(context) }
    val storedCategoryOrder by orderStore.categoryOrder.collectAsState()
    val storedTagOrder by orderStore.tagOrder.collectAsState()
    var moreTarget by remember { mutableStateOf<EntryMoreTarget?>(null) }
    var categorySortMode by remember { mutableStateOf(false) }
    var tagSortMode by remember { mutableStateOf(false) }
    // 删除协程必须比标签行活得久：删掉最后一个标签时 ReorderableTagRow 会
    // 立刻离开组合，若用它自己的 rememberCoroutineScope，删除成功后清选择的
    // 那一步会被取消，保存时又把刚删的标签重新建出来。
    val tagDeleteScope = rememberCoroutineScope()
    // 标签被删光后不要留下一个看不见的排序态，下次有新标签时又自己冒出来。
    LaunchedEffect(tags.isEmpty()) {
        if (tags.isEmpty()) tagSortMode = false
    }

    val pickerState = remember(activeCategories, selectedCategory) {
        buildCategoryPickerState(activeCategories, selectedCategory)
    }
    val selectedParent = pickerState.selectedParentKey?.let { key ->
        activeCategories.firstOrNull { it.id == key }
    }
    // Default order keeps the v1.49.4 preference (common categories first);
    // a stored order then overrides it without dropping unknown/new rows.
    val defaultTopIds = remember(isExpense, pickerState.topLevel) {
        val preferred = (if (isExpense) COMMON_EXPENSE_CATEGORIES else COMMON_INCOME_CATEGORIES)
            .filter { key -> pickerState.topLevel.any { it.id == key } }
        (preferred + pickerState.topLevel.map { it.id }).distinct()
    }
    val orderedTopLevel = remember(defaultTopIds, pickerState.topLevel, storedCategoryOrder) {
        val byId = pickerState.topLevel.associateBy { it.id }
        applyStoredOrder(defaultTopIds.mapNotNull(byId::get), storedCategoryOrder) { it.id }
    }
    val topCategories = remember(orderedTopLevel, pickerState.selectedParentKey) {
        val base = orderedTopLevel.take(4)
        val current = pickerState.selectedParentKey
            ?.takeIf { key -> orderedTopLevel.any { it.id == key } }
        if (current == null || base.any { it.id == current }) {
            base
        } else {
            (listOfNotNull(orderedTopLevel.firstOrNull { it.id == current }) + base).take(4)
        }
    }
    // 默认顺序 = 使用次数降序，同次数按最近使用时间；一旦用户拖动过，
    // EntryOrderStore 里的本机手动顺序就整体覆盖它（applyStoredOrder）。
    val usageOrderedTags = remember(tags) {
        defaultUsageOrder(
            items = tags,
            usageCount = { it.usageCount },
            lastUsedAtMs = { it.lastUsedAtMs },
            nameOf = { it.name },
        )
    }
    val orderedTags = remember(usageOrderedTags, storedTagOrder) {
        applyStoredOrder(usageOrderedTags, storedTagOrder) { it.id.toString() }
    }
    // 一行只有 4 个标签位 + 「更多」；已选标签无论排第几都必须占一个位置，
    // 否则会出现「在更多里选了却看不见」。选中超过 4 个时全部显示，行内可横向滚动。
    val visibleTags = remember(orderedTags, selectedTags) {
        val chosen = LinkedHashSet<Long>()
        orderedTags.filter { isTagSelected(selectedTags, it.name) }.forEach { chosen += it.id }
        val slots = maxOf(4, chosen.size)
        for (tag in orderedTags) {
            if (chosen.size >= slots) break
            chosen += tag.id
        }
        orderedTags.filter { it.id in chosen }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EntryRowLabel(tr("分类"))
            Spacer(Modifier.weight(1f))
            EntrySortToggle(
                sorting = categorySortMode,
                onToggle = { categorySortMode = !categorySortMode },
            )
        }
        ReorderableCategoryRow(
            categories = topCategories,
            selectedKey = pickerState.selectedParentKey,
            sortMode = categorySortMode,
            onSelect = onSelect,
            onOrderChange = { visibleIds ->
                // Persist the whole top-level order: the dragged prefix first,
                // then every hidden category in its previous relative order.
                val rest = orderedTopLevel.map { it.id }.filterNot { it in visibleIds }
                orderStore.setCategoryOrder(visibleIds + rest)
            },
            onMore = { moreTarget = EntryMoreTarget.CATEGORY },
        )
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
        // 一个标签都没有的新用户也要看到标题行和「更多」瓦片：那是进入
        // 「管理标签」→「新建标签」的唯一入口。没有接管理入口时保持旧行为。
        if (shouldShowTagSection(tags.size, onManageTags != null)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EntryRowLabel(tr("标签"))
                Spacer(Modifier.weight(1f))
                // 没有标签时排序态没有可拖的格子，入口只在有标签时出现。
                if (tags.isNotEmpty()) {
                    EntrySortToggle(
                        sorting = tagSortMode,
                        onToggle = { tagSortMode = !tagSortMode },
                    )
                }
            }
            ReorderableTagRow(
                tags = visibleTags,
                selectedTags = selectedTags,
                sortMode = tagSortMode,
                onSortModeChange = { tagSortMode = it },
                onToggleTag = onToggleTag,
                onDeleteTag = onDeleteTag,
                deleteScope = tagDeleteScope,
                onDeleted = { tag ->
                    // 墓碑后本机顺序里的旧 id 也该清掉，避免以后新建标签复用了
                    // 同一个 id 时被旧位置拎走。
                    if (tag.id.toString() in storedTagOrder) {
                        orderStore.setTagOrder(storedTagOrder - tag.id.toString())
                    }
                    onTagDeleted(tag)
                },
                onOrderChange = { visibleIds ->
                    // Persist the whole tag order: the dragged visible prefix
                    // first, then every hidden tag in its previous relative order.
                    val rest = orderedTags.map { it.id.toString() }
                        .filterNot { it in visibleIds }
                    orderStore.setTagOrder(visibleIds + rest)
                },
                onMore = { moreTarget = EntryMoreTarget.TAG },
            )
        }
    }

    when (moreTarget) {
        EntryMoreTarget.CATEGORY -> EntryMoreSheet(
            title = tr("全部分类"),
            groups = categoryMoreGroups(orderedTopLevel, pickerState.selectedParentKey),
            onItemClick = { item ->
                onSelect(item.key)
                moreTarget = null
            },
            onManage = onManageCategories?.let { manage ->
                {
                    moreTarget = null
                    manage()
                }
            },
            onDismiss = { moreTarget = null },
        )
        EntryMoreTarget.TAG -> EntryMoreSheet(
            title = tr("全部标签"),
            groups = tagMoreGroups(orderedTags, selectedTags),
            onItemClick = { item -> onToggleTag(item.key) },
            onManage = onManageTags?.let { manage ->
                {
                    moreTarget = null
                    manage()
                }
            },
            manageLabel = tr("管理标签"),
            onDismiss = { moreTarget = null },
        )
        null -> Unit
    }
}

/**
 * Single wiring point for the tag manager opened from an entry form's tag
 * "更多" sheet. Both the new-bill dialog and the edit-bill screen go through
 * this host, so the selected-tag sync on rename/delete cannot drift between
 * the two forms.
 */
@Composable
internal fun EntryTagManagerHost(
    visible: Boolean,
    tags: List<TagUsageRow>,
    selectedTags: List<String>,
    onSelectedTagsChange: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    onCreate: suspend (String) -> Unit,
    onRename: suspend (Long, String) -> Unit,
    onDelete: suspend (Long) -> Unit,
    onUsageCount: suspend (Long) -> Int,
) {
    if (!visible) return
    TagManagerSheet(
        tags = tags,
        onDismiss = onDismiss,
        onCreate = onCreate,
        onRename = { tagId, name ->
            // 先记下旧名再把已选标签换成新名；否则保存时会按旧名把标签建回来。
            val previous = tags.firstOrNull { it.id == tagId }?.name
            onRename(tagId, name)
            if (previous != null) {
                onSelectedTagsChange(
                    syncSelectedTagOnRename(selectedTags, previous, name)
                )
            }
        },
        onDelete = { tagId ->
            // 删掉的标签不能留在已选里，否则保存时又把它建回来（与行内删除一致）。
            val deleted = tags.firstOrNull { it.id == tagId }?.name
            onDelete(tagId)
            if (deleted != null) {
                onSelectedTagsChange(syncSelectedTagsOnDelete(selectedTags, deleted))
            }
        },
        onUsageCount = onUsageCount,
    )
}

private enum class EntryMoreTarget { CATEGORY, TAG }

private data class EntryMoreItem(
    val key: String,
    val label: String,
    val selected: Boolean,
    val categoryKey: String? = null,
    val tagIconKey: String? = null,
)

private data class EntryMoreGroup(
    val title: String,
    val items: List<EntryMoreItem>,
)

@Composable
private fun categoryMoreGroups(
    categories: List<CategoryDefinition>,
    selectedKey: String?,
): List<EntryMoreGroup> {
    val selected = categories.filter { it.id == selectedKey }
    val rest = categories.filterNot { it.id == selectedKey }
    fun items(rows: List<CategoryDefinition>, checked: Boolean) = rows.map { category ->
        EntryMoreItem(
            key = category.id,
            label = tr(category.name),
            selected = checked,
            categoryKey = category.id,
        )
    }
    return listOf(
        EntryMoreGroup(tr("已选"), items(selected, true)),
        EntryMoreGroup(tr("全部分类"), items(rest, false)),
    )
}

@Composable
private fun tagMoreGroups(
    tags: List<TagUsageRow>,
    selectedTags: List<String>,
): List<EntryMoreGroup> {
    val order = tagMoreOrder(tags) { isTagSelected(selectedTags, it.name) }
    fun items(rows: List<TagUsageRow>, checked: Boolean) = rows.map { tag ->
        EntryMoreItem(
            key = tag.name,
            label = tag.name,
            selected = checked,
            tagIconKey = tagIconKey(tag),
        )
    }
    return listOf(
        EntryMoreGroup(tr("已选"), items(order.selected, true)),
        EntryMoreGroup(tr("全部标签"), items(order.rest, false)),
    )
}

/**
 * Shared "更多" sheet for categories and tags: same five-column tile geometry
 * as the inline rows, same selected tile, and group titles only when more than
 * one group actually has items (a single tag group never shows an empty title).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryMoreSheet(
    title: String,
    groups: List<EntryMoreGroup>,
    onItemClick: (EntryMoreItem) -> Unit,
    onManage: (() -> Unit)? = null,
    manageLabel: String = tr("管理分类"),
    onDismiss: () -> Unit,
) {
    QingGestureSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = tr("关闭"),
                    )
                }
            }
            val nonEmpty = groups.filter { it.items.isNotEmpty() }
            val showGroupTitles = nonEmpty.size > 1
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (nonEmpty.isEmpty()) {
                    Text(
                        text = tr("还没有可选项"),
                        style = MaterialTheme.typography.bodySmall,
                        color = QingTextSecondary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                nonEmpty.forEach { group ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (showGroupTitles) EntryRowLabel(group.title)
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val tileWidth = (maxWidth - 8.dp * 4) / 5
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                group.items.forEach { item ->
                                    EntryIconTile(
                                        label = item.label,
                                        selected = item.selected,
                                        onClick = { onItemClick(item) },
                                        modifier = Modifier.width(tileWidth),
                                        icon = {
                                            if (item.categoryKey != null) {
                                                CategoryIcon(
                                                    categoryKey = item.categoryKey,
                                                    size = 24.dp,
                                                )
                                            } else {
                                                EntryTagIcon(
                                                    iconKey = item.tagIconKey
                                                        ?: DEFAULT_TAG_ICON_KEY,
                                                    size = 24.dp,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onManage != null) {
                    TextButton(onClick = onManage) {
                        Text(manageLabel)
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = onDismiss, shape = RoundedCornerShape(14.dp)) {
                    Text(tr("完成"))
                }
            }
        }
    }
}

@Composable
private fun ReorderableCategoryRow(
    categories: List<CategoryDefinition>,
    selectedKey: String?,
    sortMode: Boolean,
    onSelect: (String) -> Unit,
    onOrderChange: (List<String>) -> Unit,
    onMore: () -> Unit,
) {
    val orderState = remember(categories) { mutableStateOf(categories) }
    val latestCategories by rememberUpdatedState(categories)
    val draggingIdState = remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth - 8.dp * 4) / 5
        val tileWidthPx = with(LocalDensity.current) { tileWidth.toPx() }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            orderState.value.forEach { category ->
                key(category.id) {
                    val dragging = draggingIdState.value == category.id
                    EntryCategoryTile(
                    category = category,
                    selected = selectedKey == category.id,
                    // 排序态下的点击留给拖动，避免整理顺序时误改分类。
                    onClick = { if (!sortMode) onSelect(category.id) },
                    modifier = Modifier
                        .width(tileWidth)
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationX = if (dragging) dragOffset else 0f
                        }
                        .pointerInput(category.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    draggingIdState.value = category.id
                                    dragOffset = 0f
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    if (draggingIdState.value == category.id) {
                                        dragOffset += amount.x
                                        val currentOrder = orderState.value
                                        val current = currentOrder
                                            .indexOfFirst { it.id == category.id }
                                        if (current >= 0) {
                                            val threshold = tileWidthPx / 2f
                                            val target = when {
                                                dragOffset > threshold &&
                                                    current < currentOrder.lastIndex ->
                                                    current + 1
                                                dragOffset < -threshold && current > 0 ->
                                                    current - 1
                                                else -> current
                                            }
                                            if (target != current) {
                                                orderState.value =
                                                    currentOrder.toMutableList().apply {
                                                        add(target, removeAt(current))
                                                    }
                                                dragOffset +=
                                                    if (target > current) -tileWidthPx
                                                    else tileWidthPx
                                            }
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (draggingIdState.value == category.id) {
                                        draggingIdState.value = null
                                        dragOffset = 0f
                                        val changed = orderState.value.map { it.id } !=
                                            latestCategories.map { it.id }
                                        if (changed) {
                                            onOrderChange(orderState.value.map { it.id })
                                        }
                                    }
                                },
                                onDragCancel = {
                                    draggingIdState.value = null
                                    dragOffset = 0f
                                    orderState.value = latestCategories
                                },
                            )
                        },
                    )
                }
            }
            EntryMoreCategoriesTile(
                expanded = false,
                onClick = onMore,
                modifier = Modifier.width(tileWidth),
            )
        }
    }
}

@Composable
private fun ReorderableTagRow(
    tags: List<TagUsageRow>,
    selectedTags: List<String>,
    sortMode: Boolean,
    onSortModeChange: (Boolean) -> Unit,
    onToggleTag: (String) -> Unit,
    onDeleteTag: (suspend (Long) -> Unit)?,
    deleteScope: CoroutineScope,
    onDeleted: (TagUsageRow) -> Unit,
    onOrderChange: (List<String>) -> Unit,
    onMore: () -> Unit,
) {
    val orderState = remember(tags) { mutableStateOf(tags) }
    val latestTags by rememberUpdatedState(tags)
    val draggingIdState = remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var pendingDelete by remember { mutableStateOf<TagUsageRow?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth - 8.dp * 4) / 5
        val tileWidthPx = with(LocalDensity.current) { tileWidth.toPx() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            orderState.value.forEach { tag ->
                key(tag.id) {
                    val dragging = draggingIdState.value == tag.id
                    Box(
                        modifier = Modifier
                            .width(tileWidth)
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationX = if (dragging) dragOffset else 0f
                            }
                            .pointerInput(tag.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        // 长按本身就进入排序态；重复设为 true 是幂等的。
                                        onSortModeChange(true)
                                        draggingIdState.value = tag.id
                                        dragOffset = 0f
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        if (draggingIdState.value == tag.id) {
                                            dragOffset += amount.x
                                            val currentOrder = orderState.value
                                            val current = currentOrder
                                                .indexOfFirst { it.id == tag.id }
                                            if (current >= 0) {
                                                val threshold = tileWidthPx / 2f
                                                val target = when {
                                                    dragOffset > threshold &&
                                                        current < currentOrder.lastIndex ->
                                                        current + 1
                                                    dragOffset < -threshold && current > 0 ->
                                                        current - 1
                                                    else -> current
                                                }
                                                if (target != current) {
                                                    orderState.value =
                                                        currentOrder.toMutableList().apply {
                                                            add(target, removeAt(current))
                                                        }
                                                    dragOffset +=
                                                        if (target > current) -tileWidthPx
                                                        else tileWidthPx
                                                }
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        if (draggingIdState.value == tag.id) {
                                            draggingIdState.value = null
                                            dragOffset = 0f
                                            val changed = orderState.value.map { it.id } !=
                                                latestTags.map { it.id }
                                            if (changed) {
                                                onOrderChange(
                                                    orderState.value.map { it.id.toString() },
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        draggingIdState.value = null
                                        dragOffset = 0f
                                        orderState.value = latestTags
                                    },
                                )
                            },
                    ) {
                        EntryIconTile(
                            label = tag.name,
                            selected = isTagSelected(selectedTags, tag.name),
                            // 排序态下的点击留给拖动与删除角标，避免整理顺序时误改选中。
                            onClick = { if (!sortMode) onToggleTag(tag.name) },
                            modifier = Modifier.fillMaxWidth(),
                            icon = { EntryTagIcon(iconKey = tagIconKey(tag), size = 24.dp) },
                        )
                        if (sortMode && onDeleteTag != null) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 4.dp, y = (-4).dp)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                                    .clickable {
                                        deleteError = null
                                        pendingDelete = tag
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = tr("删除标签"),
                                    tint = MaterialTheme.colorScheme.onError,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
            EntryMoreCategoriesTile(
                expanded = false,
                onClick = onMore,
                modifier = Modifier.width(tileWidth),
            )
        }
    }

    pendingDelete?.let { tag ->
        val delete = onDeleteTag
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            title = { Text(tr("删除标签「%s」？").format(tag.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        // 文案由需求钉死：N 必须与当前实际使用笔数一致；末尾追加设置入口提示。
                        text = TagDeleteCopy.body(tag.usageCount),
                    )
                    deleteError?.let { message ->
                        Text(
                            text = tr(message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting && delete != null,
                    onClick = {
                        if (delete == null) return@TextButton
                        deleting = true
                        deleteError = null
                        deleteScope.launch {
                            try {
                                delete(tag.id)
                                pendingDelete = null
                                onDeleted(tag)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                deleteError = error.message ?: tr("删除失败")
                            } finally {
                                deleting = false
                            }
                        }
                    },
                ) {
                    Text(tr("删除标签"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { pendingDelete = null }) {
                    Text(tr("取消"))
                }
            },
        )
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
        EntryRowLabel(tr("账户"))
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

/**
 * The single card container used by the entry form: white surface, 16dp
 * corners, 1dp outline. The merchant/note card and the edit page's dropdown
 * fields both use this, so there is no second grey-filled field style.
 */
@Composable
internal fun EntryCardSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = QingSurface,
        border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.7f)),
    ) {
        content()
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
    EntryCardSurface {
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
