package com.qingheng.app.ui.screen.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import kotlinx.coroutines.launch

/**
 * Tag manager beside category management. Tag names are the sync identity, so
 * rename is in-place and deletion is a tombstone + unlink; ledger rows are kept.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagManagerSheet(
    tags: List<TagUsageRow>,
    onDismiss: () -> Unit,
    onCreate: suspend (String) -> Unit,
    onRename: suspend (Long, String) -> Unit,
    onDelete: suspend (Long) -> Unit,
    onUsageCount: suspend (Long) -> Int,
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var editorTarget by remember { mutableStateOf<TagUsageRow?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TagUsageRow?>(null) }
    var pendingUsage by remember { mutableStateOf(0) }
    var countingUsage by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var operationError by remember { mutableStateOf<String?>(null) }

    val needle = query.trim()
    val visibleTags = remember(needle, tags) {
        tags.filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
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
                        text = tr("标签管理"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = tr("标签可多选；改名会更新所有使用它的账目，删除只移除标签，不会删除账目。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = tr("关闭"))
                }
            }

            Button(
                onClick = { showCreateDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = QingPrimary),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("新建标签"), fontWeight = FontWeight.SemiBold)
            }

            if (tags.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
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
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = tr("清空搜索"),
                                    tint = QingTextSecondary,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    placeholder = { Text(tr("搜索标签"), color = QingTextSecondary) },
                )
            }

            when {
                tags.isEmpty() -> Text(
                    text = tr("还没有标签，先新建一个吧。"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                visibleTags.isEmpty() -> Text(
                    text = tr("没有匹配的标签"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleTags, key = { it.id }) { tag ->
                        TagManagerRow(
                            tag = tag,
                            onEdit = { editorTarget = tag },
                            onDelete = {
                                pendingDelete = tag
                                pendingUsage = tag.usageCount
                                countingUsage = true
                                scope.launch {
                                    pendingUsage = runCatching { onUsageCount(tag.id) }
                                        .getOrDefault(tag.usageCount)
                                    countingUsage = false
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog || editorTarget != null) {
        val editing = editorTarget
        TagNameDialog(
            title = if (editing == null) tr("新建标签") else tr("重命名标签"),
            initialName = editing?.name.orEmpty(),
            confirmLabel = if (editing == null) tr("新建") else tr("保存"),
            onDismiss = {
                showCreateDialog = false
                editorTarget = null
            },
            onSubmit = { name ->
                if (editing == null) onCreate(name) else onRename(editing.id, name)
            },
        )
    }

    pendingDelete?.let { tag ->
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            title = { Text(tr("删除标签「%s」？").format(tag.name)) },
            text = {
                Text(
                    if (countingUsage) {
                        tr("正在统计使用该标签的账目…")
                    } else if (pendingUsage > 0) {
                        tr("删除后，这 %d 笔账目仍然保留，只是不再带这个标签；金额和分类统计不受影响。")
                            .format(pendingUsage)
                    } else {
                        tr("没有账目使用这个标签，删除不会影响现有流水。")
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting && !countingUsage,
                    onClick = {
                        deleting = true
                        scope.launch {
                            try {
                                onDelete(tag.id)
                                pendingDelete = null
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                pendingDelete = null
                                operationError = e.message ?: "Failed to delete tag"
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

    operationError?.let { message ->
        AlertDialog(
            onDismissRequest = { operationError = null },
            title = { Text(tr("操作失败")) },
            text = { Text(tr(message)) },
            confirmButton = {
                TextButton(onClick = { operationError = null }) { Text(tr("确定")) }
            },
        )
    }
}

@Composable
private fun TagManagerRow(
    tag: TagUsageRow,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = QingSurface,
        border = BorderStroke(1.dp, QingOutline.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "#${tag.name}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = QingText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (tag.usageCount == 0) {
                        tr("尚未用于账目")
                    } else {
                        tr("%d 笔账目").format(tag.usageCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = tr("重命名标签"),
                    tint = QingTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = tr("删除标签"),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * Small create/rename dialog. Repository errors are shown in place so the
 * dialog stays open with the user's text intact after a duplicate name.
 */
@Composable
private fun TagNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onSubmit: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(initialName) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text(tr("标签名称（最多 24 字）")) },
                    isError = error != null,
                    supportingText = error?.let { message ->
                        { Text(tr(message), color = MaterialTheme.colorScheme.error) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            TagNames.normalizeName(draft)
                            onSubmit(draft)
                            onDismiss()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Failed to save tag"
                        } finally {
                            saving = false
                        }
                    }
                },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text(tr("取消"))
            }
        },
    )
}
