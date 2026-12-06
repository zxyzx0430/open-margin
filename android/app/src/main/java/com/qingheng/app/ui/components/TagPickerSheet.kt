package com.qingheng.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.tag.TagCreatePlan
import com.qingheng.app.data.tag.TagCreatePolicy
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary

/** Compact selected-tag strip used by the add/edit forms; wraps like the picker chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagSelectionField(
    selected: List<String>,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = tr("标签"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onAdd, enabled = enabled) {
                Text(
                    text = if (selected.isEmpty()) tr("添加标签（可选）") else tr("编辑标签"),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        if (selected.isEmpty()) {
            Text(
                text = tr("还没有添加标签"),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selected.forEach { name ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(1.dp, QingPrimary.copy(alpha = 0.25f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "#$name",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                            )
                            IconButton(
                                onClick = { onRemove(name) },
                                enabled = enabled,
                                modifier = Modifier.size(22.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = tr("移除标签"),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Searchable multi-select tag picker. The caller owns the selection so the same
 * sheet works for a new entry, the full edit form, and the detail shortcut.
 *
 * Layout mirrors the category manager sheet: title block, full-width primary
 * "new tag" button, fixed search field, wrapping chips as the only scrollable
 * region, and the summary actions pinned at the bottom. When [onCreateTag] is
 * null (for example the ledger tag filter) the create affordance is omitted.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagPickerSheet(
    selected: Set<String>,
    tags: List<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    title: String = tr("选择标签"),
    maxSelection: Int = TagNames.MAX_TAGS_PER_TRANSACTION,
    onCreateTag: (suspend (String) -> String)? = null,
) {
    var draftQuery by remember { mutableStateOf("") }
    var showCreateDialog by remember { mutableStateOf(false) }
    val needle = draftQuery.trim()
    val matches = remember(needle, tags) {
        tags.filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }
    val atLimit = selected.size >= maxSelection
    val createTag = onCreateTag

    QingGestureSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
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
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = tr("可多选；选中多个标签时匹配其中任意一个。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = tr("关闭"))
                }
            }

            if (createTag != null) {
                Button(
                    onClick = { showCreateDialog = true },
                    enabled = !atLimit,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = QingPrimary),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("新建标签"), fontWeight = FontWeight.SemiBold)
                }
                if (atLimit) {
                    Text(
                        text = tr("最多选择 %d 个标签").format(maxSelection),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            OutlinedTextField(
                value = draftQuery,
                onValueChange = { draftQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = QingTextSecondary,
                    )
                },
                trailingIcon = if (draftQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { draftQuery = "" }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = tr("清空搜索"),
                                tint = QingTextSecondary,
                            )
                        }
                    }
                } else {
                    null
                },
                placeholder = {
                    Text(
                        text = tr("搜索标签"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = QingTextSecondary,
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { draftQuery = draftQuery.trim() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = QingSurface,
                    unfocusedContainerColor = QingSurface,
                    focusedBorderColor = QingPrimary,
                    unfocusedBorderColor = QingOutline,
                    cursorColor = QingPrimary,
                ),
            )

            if (tags.isEmpty()) {
                Text(
                    text = tr("还没有标签"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else if (matches.isEmpty()) {
                Text(
                    text = tr("没有匹配的标签"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                // The chip block is the only scrollable region: it takes the
                // space left by the fixed header/search/bottom bar (at most
                // 340dp), so the IME shrinks the list instead of pushing the
                // search field or the create button off screen.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        matches.forEach { name ->
                            val isSelected = selected.any { it.equals(name, ignoreCase = true) }
                            TagPickerChip(
                                name = name,
                                selected = isSelected,
                                enabled = !atLimit || isSelected,
                                onClick = { onToggle(name) },
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selected.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text(tr("清空标签"))
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = tr("已选 %d 个").format(selected.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingTextSecondary,
                )
                Button(onClick = onDismiss, shape = RoundedCornerShape(14.dp)) {
                    Text(tr("完成"))
                }
            }
        }
    }

    if (showCreateDialog && createTag != null) {
        TagNameDialog(
            title = tr("新建标签"),
            initialName = "",
            confirmLabel = tr("新建"),
            onDismiss = { showCreateDialog = false },
            onSubmit = { rawName ->
                // Same repository path as Settings → Manage tags. Existing
                // names are only selected; a new one is created and selected
                // in place. The button is disabled at the cap, so the AtLimit
                // branch is defensive only.
                when (val plan = TagCreatePolicy.plan(rawName, tags, selected, maxSelection)) {
                    is TagCreatePlan.Create -> {
                        val created = createTag(plan.name)
                        if (selected.none { it.equals(created, ignoreCase = true) }) onToggle(created)
                    }
                    is TagCreatePlan.Select -> onToggle(plan.name)
                    TagCreatePlan.AlreadySelected -> Unit
                    TagCreatePlan.AtLimit -> Unit
                }
                draftQuery = ""
                showCreateDialog = false
            },
        )
    }
}

/**
 * Wrapping tag chip with the same selected/unselected interaction as the
 * category subdivision chips in the add form.
 */
@Composable
private fun TagPickerChip(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val container = when {
        selected -> QingPrimaryContainer
        enabled -> QingSurfaceVariant.copy(alpha = 0.45f)
        else -> QingSurfaceVariant.copy(alpha = 0.22f)
    }
    val border = when {
        selected -> BorderStroke(1.2.dp, QingPrimary)
        enabled -> BorderStroke(1.dp, QingOutline.copy(alpha = 0.5f))
        else -> BorderStroke(1.dp, QingOutline.copy(alpha = 0.3f))
    }
    val contentColor = when {
        selected -> QingPrimary
        enabled -> QingText
        else -> QingTextSecondary.copy(alpha = 0.5f)
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        color = container,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = "#$name",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
