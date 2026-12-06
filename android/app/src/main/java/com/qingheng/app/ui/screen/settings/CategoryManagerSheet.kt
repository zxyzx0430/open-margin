package com.qingheng.app.ui.screen.settings

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.category.CategoryPendingChange
import com.qingheng.app.data.category.CategoryPresets
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.i18n.tr
import com.qingheng.app.sync.TransactionSyncWorker
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.CategoryIconCatalog
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import kotlinx.coroutines.launch

/** One visual row in the two-level manager list. */
private data class CategoryManagerRow(
    val category: CategoryDefinition,
    val depth: Int,
    val childCount: Int,
    val expanded: Boolean = false,
    /** Display name of the child's parent, when [depth] is 1. */
    val parentName: String? = null,
    /** Rendered under an expanded parent that has no children yet. */
    val isPlaceholder: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CategoryManagerSheet(
    onDismiss: () -> Unit,
    countByCategory: suspend (String) -> Int,
    reassignCategory: suspend (String, String) -> Int,
    onCategoryCreated: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val catalog = remember(context) { CategoryCatalog.get(context) }
    // Category budgets are stored by key across months; a rename/delete has to
    // carry or clear them or the UI would silently lose a visible budget.
    val budgetPreferences = remember(context) { BudgetPreferences(context.applicationContext) }
    // With catalog sync on, the server owns category deletion: it reassigns
    // ledger rows and reports the remap back. Only a local-only device still
    // rewrites transaction rows in the UI flow. `supported == false` means the
    // paired server is known to lack the catalog endpoint.
    val catalogSync = remember(catalog) {
        context.getSharedPreferences(TransactionSyncWorker.PREFS, Context.MODE_PRIVATE)
            .getBoolean("enabled", false) && catalog.meta().supported != false
    }
    val allCategories by catalog.categories.collectAsState()
    val activeCategories = remember(allCategories) { allCategories.filter { !it.isDeleted } }
    val deletedBuiltIns = remember(allCategories) { allCategories.filter { it.isBuiltIn && it.isDeleted } }
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var editorTarget by remember { mutableStateOf<CategoryDefinition?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var createParentId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<Pair<CategoryDefinition, Int>?>(null) }
    var targetReassignId by remember { mutableStateOf(TransactionCategory.OTHER.name) }
    var busy by remember { mutableStateOf(false) }
    var operationError by remember { mutableStateOf<String?>(null) }
    // 默认展开所有已有子分类的父分类：层级是管理页的主角，不该藏在一次点击后面。
    var expandedParents by remember(activeCategories) {
        mutableStateOf(
            activeCategories
                .filter { parent -> activeCategories.any { it.parentId == parent.id } }
                .map { it.id }
                .toSet(),
        )
    }
    val managerRows = remember(activeCategories, expandedParents) {
        buildList {
            CategoryHierarchy.topLevel(activeCategories).forEach { parent ->
                val children = CategoryHierarchy.childrenOf(activeCategories, parent.id)
                add(
                    CategoryManagerRow(
                        category = parent,
                        depth = 0,
                        childCount = children.size,
                        expanded = parent.id in expandedParents,
                    ),
                )
                if (parent.id in expandedParents) {
                    if (children.isEmpty()) {
                        add(
                            CategoryManagerRow(
                                category = parent,
                                depth = 1,
                                childCount = 0,
                                isPlaceholder = true,
                            ),
                        )
                    } else {
                        children.forEach { child ->
                            add(
                                CategoryManagerRow(
                                    category = child,
                                    depth = 1,
                                    childCount = 0,
                                    parentName = parent.name,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    fun openCreate(parentId: String?) {
        createParentId = parentId
        showCreateDialog = true
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("分类管理"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = tr("两级分类：父分类下可再分子分类；账单可以只记在父分类。「其他」和「转账」保底保留。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = tr("关闭"))
                }
            }

            Button(
                onClick = { openCreate(null) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = QingPrimary),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("新建分类"), fontWeight = FontWeight.SemiBold)
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(managerRows, key = { row ->
                    if (row.isPlaceholder) "placeholder:${row.category.id}" else row.category.id
                }) { row ->
                    if (row.isPlaceholder) {
                        EmptyChildrenRow(onAdd = { openCreate(row.category.id) })
                    } else {
                        CategoryManagerRowItem(
                            row = row,
                            busy = busy,
                            onToggleExpanded = {
                                expandedParents = if (row.expanded) {
                                    expandedParents - row.category.id
                                } else {
                                    expandedParents + row.category.id
                                }
                            },
                            onAddChild = if (row.depth == 0) {
                                { openCreate(row.category.id) }
                            } else {
                                null
                            },
                            onEdit = { editorTarget = row.category },
                            onDelete = {
                                if (busy) return@CategoryManagerRowItem
                                // 数据层也会拒绝，但在 UI 先拦住：删除流程会先转移账目，
                                // 走到数据层才失败会留下「账已转、分类没删」的半成品。
                                if (CategoryHierarchy.hasChildren(activeCategories, row.category.id)) {
                                    operationError = tr("这个父分类下还有子分类，请先删除或移动子分类。")
                                    return@CategoryManagerRowItem
                                }
                                busy = true
                                scope.launch {
                                    try {
                                        val count = countByCategory(row.category.id)
                                        targetReassignId = TransactionCategory.OTHER.name
                                        pendingDelete = row.category to count
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        operationError = tr(e.message ?: "Failed to count transactions")
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        )
                    }
                }

                if (deletedBuiltIns.isNotEmpty()) {
                    item(key = "deleted_builtins") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = tr("已删除的系统分类（点击可恢复）"),
                                style = MaterialTheme.typography.labelMedium,
                                color = QingTextSecondary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                deletedBuiltIns.forEach { hidden ->
                                    Surface(
                                        onClick = { catalog.restoreBuiltIn(hidden.id) },
                                        shape = RoundedCornerShape(50),
                                        color = QingPrimaryContainer,
                                        border = BorderStroke(1.dp, QingPrimary.copy(alpha = 0.25f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Restore,
                                                contentDescription = null,
                                                tint = QingPrimary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = tr(hidden.name),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = QingPrimary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog || editorTarget != null) {
        val editing = editorTarget
        val parentOptions = activeCategories.filter {
            it.parentId == null && it.id != editing?.id
        }
        CategoryEditorDialog(
            initial = editing,
            initialParentId = if (editing == null) createParentId else null,
            parentOptions = parentOptions,
            onDismiss = {
                showCreateDialog = false
                createParentId = null
                editorTarget = null
            },
            onConfirm = { name, iconKey, colorArgb, parentId ->
                if (editing == null) {
                    catalog.addCustomCategory(name, iconKey, colorArgb, parentId)
                        .onSuccess { created ->
                            showCreateDialog = false
                            createParentId = null
                            if (parentId != null) expandedParents = expandedParents + parentId
                            onCategoryCreated(created.id)
                        }
                } else {
                    val oldId = editing.id
                    val oldParentId = editing.parentId
                    // 先调层级、再改名：改名可能因重名失败，此时把层级滚回原样，
                    // 避免用户看到「名字没改，父分类却变了」。
                    if (parentId != oldParentId) {
                        val reparent = catalog.setCategoryParent(oldId, parentId)
                        if (reparent.isFailure) {
                            return@CategoryEditorDialog reparent
                        }
                    }
                    // The id is the immutable catalog key: a rename only
                    // changes `name`, so ledger rows, statistics and budgets
                    // keep pointing at the same identity. No transaction or
                    // budget rewrite is needed (or allowed) here.
                    val result = catalog.updateCustomCategory(oldId, name, iconKey, colorArgb)
                    result.onSuccess {
                        editorTarget = null
                        if (parentId != oldParentId) {
                            expandedParents = parentId?.let { expandedParents + it } ?: expandedParents
                        }
                    }.onFailure {
                        if (parentId != oldParentId) {
                            // 尽力回滚；回滚失败也不掩盖真正的重名错误。
                            catalog.setCategoryParent(oldId, oldParentId)
                        }
                    }
                    result
                }
            },
        )
    }

    operationError?.let { message ->
        AlertDialog(
            onDismissRequest = { operationError = null },
            title = { Text(tr("操作失败")) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { operationError = null }) { Text(tr("确定")) }
            },
        )
    }

    pendingDelete?.let { (cat, count) ->
        val candidates = activeCategories.filter { it.id != cat.id }
        // Hiding a built-in never moves its ledger rows, and in catalog mode
        // the server owns the reassignment of a custom category's rows.
        val needsReassignChoice = count > 0 && (!cat.isBuiltIn || !catalogSync)
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDelete = null },
            title = { Text(tr("删除「%s」？").format(tr(cat.name))) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (needsReassignChoice) {
                        Text(
                            text = tr("这个分类下还有 %d 笔旧账，删掉后要把它们归到哪个分类？").format(count),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            candidates.forEach { target ->
                                val selected = targetReassignId == target.id
                                Surface(
                                    onClick = { targetReassignId = target.id },
                                    shape = RoundedCornerShape(50),
                                    color = if (selected) QingPrimaryContainer else QingSurface,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) QingPrimary else QingOutline,
                                    ),
                                ) {
                                    Text(
                                        text = tr(target.name),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) QingPrimary else QingText,
                                    )
                                }
                            }
                        }
                        if (catalogSync && !cat.isBuiltIn) {
                            Text(
                                text = tr("删除会随下一次同步生效；在服务器确认前，账单仍显示原分类。"),
                                style = MaterialTheme.typography.labelSmall,
                                color = QingTextSecondary,
                            )
                        }
                    } else if (count > 0) {
                        Text(
                            text = tr(
                                "隐藏后，已有 %d 笔账单仍保留在「%s」，统计和预算不变；分类只会从选择器和分类管理中消失。"
                            ).format(count, tr(cat.name)),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            text = tr("这个分类下目前没有账单，删除后不会影响现有流水。"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                if (catalogSync) {
                                    // Tombstone + push: the server reassigns
                                    // its rows and the next pull applies the
                                    // remap here. No local ledger rewrite.
                                    catalog.deleteCategory(
                                        cat.id,
                                        targetReassignId,
                                        localOnly = false,
                                    ).getOrThrow()
                                } else {
                                    // Local-only device: no server will ever
                                    // remap these rows, so move them now.
                                    reassignCategory(cat.id, targetReassignId)
                                    catalog.deleteCategory(cat.id).getOrThrow()
                                    // Deleting the category also deletes its
                                    // budget, so a later category with the same
                                    // name cannot inherit an invisible amount.
                                    runCatching { budgetPreferences.removeCategory(cat.id) }
                                }
                                pendingDelete = null
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                pendingDelete = null
                                operationError = tr(e.message ?: "Failed to move transactions")
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(
                        text = when {
                            !catalogSync && count > 0 -> tr("转移并删除")
                            cat.isBuiltIn -> tr("隐藏分类")
                            catalogSync && count > 0 -> tr("提交删除")
                            else -> tr("确认删除")
                        },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pendingDelete = null }) {
                    Text(tr("取消"))
                }
            },
        )
    }
}

@Composable
private fun CategoryManagerRowItem(
    row: CategoryManagerRow,
    busy: Boolean,
    onToggleExpanded: () -> Unit,
    onAddChild: (() -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val cat = row.category
    val pendingDelete = cat.pending?.action == CategoryPendingChange.ACTION_DELETE
    // A placeholder is a server category this build does not know yet; a
    // pending delete is already on its way out. Neither may be renamed or
    // re-deleted from here.
    val canEdit = !cat.isBuiltIn && !cat.isLocked && !cat.isPlaceholder && !pendingDelete
    val canDelete = !cat.isLocked && !cat.isPlaceholder && !pendingDelete
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (row.depth > 0) 24.dp else 0.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (row.depth > 0) QingSurfaceVariant.copy(alpha = 0.35f) else QingSurface,
        border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (row.depth > 0) {
                Icon(
                    imageVector = Icons.Filled.SubdirectoryArrowRight,
                    contentDescription = null,
                    tint = QingTextSecondary.copy(alpha = 0.65f),
                    modifier = Modifier.size(16.dp),
                )
            }
            if (row.depth == 0 && row.childCount > 0) {
                IconButton(onClick = onToggleExpanded) {
                    Icon(
                        imageVector = if (row.expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (row.expanded) tr("收起子分类") else tr("展开子分类"),
                        tint = QingTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            CategoryIcon(categoryKey = cat.id, size = if (row.depth > 0) 30.dp else 36.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr(cat.name),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        pendingDelete -> tr("等待同步删除")
                        cat.isPlaceholder -> tr("服务器分类 · 目录确认前不可编辑")
                        cat.pending != null -> tr("修改待同步")
                        row.depth > 0 -> tr("子分类 · 归在「%s」下").format(
                            tr(row.parentName.orEmpty()),
                        )
                        cat.isLocked -> tr("系统保底 · 不可删除")
                        cat.isBuiltIn && row.childCount > 0 -> tr("系统分类 · %d 个子分类").format(row.childCount)
                        cat.isBuiltIn -> tr("系统分类")
                        row.childCount > 0 -> tr("自定义分类 · %d 个子分类").format(row.childCount)
                        else -> tr("自定义分类")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            if (pendingDelete) {
                SoftBadge(text = tr("待删除"), tone = StatusTone.WARNING)
            } else if (cat.isPlaceholder) {
                SoftBadge(text = tr("服务器"), tone = StatusTone.NEUTRAL)
            }
            if (cat.isLocked) {
                SoftBadge(text = tr("保底"), tone = StatusTone.NEUTRAL)
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = QingTextSecondary.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp),
                )
            }
            if (onAddChild != null && canEdit) {
                IconButton(onClick = onAddChild, enabled = !busy) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = tr("添加子分类"),
                        tint = QingPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            if (canEdit) {
                IconButton(onClick = onEdit, enabled = !busy) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = tr("编辑"),
                        tint = QingTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (canDelete) {
                IconButton(onClick = onDelete, enabled = !busy) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = tr("删除"),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyChildrenRow(onAdd: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 48.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = tr("还没有子分类"),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAdd) {
            Text(tr("添加子分类"))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryEditorDialog(
    initial: CategoryDefinition?,
    initialParentId: String?,
    parentOptions: List<CategoryDefinition>,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Long, String?) -> Result<CategoryDefinition>,
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var iconKey by remember(initial?.id) { mutableStateOf(initial?.iconKey ?: CategoryPresets.ICONS.first().key) }
    var colorArgb by remember(initial?.id) { mutableLongStateOf(initial?.colorArgb ?: CategoryPresets.COLORS.first()) }
    var parentId by remember(initial?.id, initialParentId) {
        mutableStateOf(initial?.parentId ?: initialParentId)
    }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) tr("新建分类") else tr("编辑分类")) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    label = { Text(tr("分类名称（最多 20 字）")) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { msg -> { Text(msg) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = tr("父分类"),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingTextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ParentChoiceChip(
                        label = tr("顶级分类"),
                        selected = parentId == null,
                        onClick = {
                            parentId = null
                            error = null
                        },
                    )
                    parentOptions.forEach { option ->
                        ParentChoiceChip(
                            label = tr(option.name),
                            selected = parentId == option.id,
                            onClick = {
                                parentId = option.id
                                error = null
                            },
                        )
                    }
                }
                Text(
                    text = tr("最多两级；已经有子分类的分类不能再移到别的分类下。"),
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                )
                Text(
                    text = tr("选择图标"),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingTextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CategoryPresets.ICONS.forEach { preset ->
                        val selected = iconKey == preset.key
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) Color(colorArgb).copy(alpha = 0.16f) else QingSurface,
                                )
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) Color(colorArgb) else QingOutline.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { iconKey = preset.key },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = CategoryIconCatalog.iconForKey(preset.key),
                                contentDescription = tr(preset.label),
                                tint = if (selected) Color(colorArgb) else QingTextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Text(
                    text = tr("选择颜色"),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingTextSecondary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CategoryPresets.COLORS.forEach { hex ->
                        val selected = colorArgb == hex
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(hex))
                                .border(
                                    width = if (selected) 2.5.dp else 0.dp,
                                    color = if (selected) QingText else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { colorArgb = hex },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(name, iconKey, colorArgb, parentId).onFailure { failure ->
                        // 数据层的中文校验信息在这里翻成当前语言；未知信息原样显示，
                        // 至少不会把真实原因吞掉。
                        error = tr(failure.message ?: tr("保存失败"))
                    }
                },
            ) {
                Text(tr("保存"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("取消"))
            }
        },
    )
}

@Composable
private fun ParentChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) QingPrimaryContainer else QingSurface,
        border = BorderStroke(1.dp, if (selected) QingPrimary else QingOutline),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) QingPrimary else QingText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
