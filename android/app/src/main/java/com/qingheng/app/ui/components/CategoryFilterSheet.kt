package com.qingheng.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.i18n.tr

data class CategoryFilterTotal(
    val count: Int,
    val amountCents: Long,
)

/**
 * Category dimension for the ledger filter.
 *
 * Two levels are offered without forcing a child: tapping a parent selects
 * the whole branch (its own rows plus children), the chevron only reveals the
 * children so one of them can be selected explicitly. Totals for a parent
 * therefore already include its children; a child row shows only its own rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryFilterSheet(
    selected: String?,
    categories: List<CategoryDefinition>,
    totals: Map<String, CategoryFilterTotal>,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val topLevel = remember(categories) { CategoryHierarchy.topLevel(categories) }
    // 打开时把已选子分类的父分类展开，用户能立刻看到当前选择在树里的位置。
    var expanded by remember(categories) {
        mutableStateOf(
            selected?.let { key ->
                categories.firstOrNull { it.id == key }?.parentId
            }?.let(::setOf).orEmpty(),
        )
    }
    QingGestureSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                text = tr("分类"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = tr("按当前时间范围查看分类汇总；选父分类会包含它的子分类"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            LazyColumn(modifier = Modifier.heightIn(max = 460.dp)) {
                item(key = "all") {
                    CategoryFilterRow(
                        label = tr("全部分类"),
                        icon = {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        subtitle = tr("不限制分类"),
                        selected = selected == null,
                        onClick = { onSelect(null) },
                    )
                }
                if (topLevel.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = tr("暂无分类"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
                items(topLevel, key = { it.id }) { parent ->
                    val children = CategoryHierarchy.childrenOf(categories, parent.id)
                    val expandedHere = parent.id in expanded
                    CategoryFilterRow(
                        label = tr(parent.name),
                        icon = { CategoryIcon(categoryKey = parent.id, size = 30.dp) },
                        subtitle = categoryTotalText(
                            total = totals[parent.id],
                            childCount = children.size,
                        ),
                        selected = selected == parent.id,
                        onClick = { onSelect(parent.id) },
                        expandable = children.isNotEmpty(),
                        expanded = expandedHere,
                        onToggleExpanded = {
                            expanded = if (expandedHere) expanded - parent.id else expanded + parent.id
                        },
                    )
                    if (expandedHere) {
                        children.forEach { child ->
                            CategoryFilterRow(
                                label = tr(child.name),
                                icon = { CategoryIcon(categoryKey = child.id, size = 26.dp) },
                                subtitle = categoryTotalText(totals[child.id], childCount = 0),
                                selected = selected == child.id,
                                onClick = { onSelect(child.id) },
                                indented = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun categoryTotalText(total: CategoryFilterTotal?, childCount: Int): String {
    val base = if (total == null || total.count == 0) {
        tr("暂无记录")
    } else {
        "${total.count} ${tr("笔")} · ${formatCny(total.amountCents)}"
    }
    return if (childCount > 0) {
        "$base · ${tr("含 %d 个子分类").format(childCount)}"
    } else {
        base
    }
}

@Composable
private fun CategoryFilterRow(
    label: String,
    icon: @Composable () -> Unit,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    indented: Boolean = false,
    expandable: Boolean = false,
    expanded: Boolean = false,
    onToggleExpanded: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indented) 26.dp else 0.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon()
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (expandable) {
            IconButton(onClick = { onToggleExpanded?.invoke() }) {
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) tr("收起子分类") else tr("展开子分类"),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
