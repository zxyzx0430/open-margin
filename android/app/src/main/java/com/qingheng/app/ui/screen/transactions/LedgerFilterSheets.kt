package com.qingheng.app.ui.screen.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.i18n.CalendarDateText
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import com.qingheng.app.ui.components.QingGestureSheet
import com.qingheng.app.ui.components.TagPickerSheet
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingTextSecondary

private enum class DateRangeEnd { START, END }

/**
 * Bottom sheet for the ledger date-range filter.
 *
 * Both ends are optional and are whole local days; picking a start later than
 * the existing end stores the range in chronological order instead of leaving
 * a reversed interval. Changes apply as soon as a day is picked, so the list
 * behind the sheet updates immediately.
 */
@Composable
internal fun LedgerDateRangeFilterSheet(
    range: LedgerDateRange?,
    onChange: (LedgerDateRange?) -> Unit,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<DateRangeEnd?>(null) }

    QingGestureSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = tr("日期区间"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = tr("按本地时区，包含起止当天；只设一端也可以。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            DateRangeRow(
                label = tr("开始日期"),
                day = range?.start,
                onClick = { editing = DateRangeEnd.START },
            )
            DateRangeRow(
                label = tr("结束日期"),
                day = range?.end,
                onClick = { editing = DateRangeEnd.END },
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (range != null) {
                    TextButton(onClick = { onChange(null) }) {
                        Text(tr("清除日期区间"))
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Button(onClick = onDismiss, shape = RoundedCornerShape(10.dp)) {
                    Text(tr("完成"))
                }
            }
        }
    }

    when (editing) {
        DateRangeEnd.START -> DayPicker(
            initialDay = range?.start,
            onDismiss = { editing = null },
            onPick = { day ->
                onChange((range ?: LedgerDateRange()).copy(start = day))
                editing = null
            },
        )
        DateRangeEnd.END -> DayPicker(
            initialDay = range?.end,
            onDismiss = { editing = null },
            onPick = { day ->
                onChange((range ?: LedgerDateRange()).copy(end = day))
                editing = null
            },
        )
        null -> Unit
    }
}

@Composable
private fun DayPicker(
    initialDay: LedgerDay?,
    onDismiss: () -> Unit,
    onPick: (LedgerDay) -> Unit,
) {
    LedgerDateTimePickerDialog(
        initialTimestampMs = initialDay?.let { LedgerDateRangePolicy.startOfDayMs(it) }
            ?: System.currentTimeMillis(),
        dateOnly = true,
        allowFuture = true,
        onDismiss = onDismiss,
        onConfirm = { timestampMs -> onPick(LedgerDateRangePolicy.dayOf(timestampMs)) },
    )
}

@Composable
private fun DateRangeRow(
    label: String,
    day: LedgerDay?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = day?.let { CalendarDateText.date(it.year, it.month, it.day) } ?: tr("不限"),
            style = MaterialTheme.typography.bodyMedium,
            color = if (day == null) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = Icons.Default.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Bottom sheet for the merchant filter: free text (contains match, the same
 * rule the search box uses) or a pick from recently used merchants. Choosing
 * "All merchants" clears this dimension without touching category or type.
 */
@Composable
internal fun LedgerMerchantFilterSheet(
    selected: String?,
    recentMerchants: List<String>,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(selected.orEmpty()) }
    val needle = draft.trim()
    val matches = remember(needle, recentMerchants) {
        recentMerchants
            .filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
            .take(40)
    }
    val exactMatch = remember(needle, recentMerchants) {
        needle.isNotEmpty() && recentMerchants.any { it.equals(needle, ignoreCase = true) }
    }
    val applyDraft: () -> Unit = {
        if (needle.isNotEmpty()) onSelect(needle)
    }

    QingGestureSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = tr("商户筛选"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = tr("输入商户名，按包含匹配；也可以从最近商户中选择。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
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
                trailingIcon = if (draft.isNotEmpty()) {
                    {
                        IconButton(onClick = { draft = "" }) {
                            Icon(
                                imageVector = Icons.Default.Close,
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
                        text = tr("商户名"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = QingTextSecondary,
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { applyDraft() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = QingSurface,
                    unfocusedContainerColor = QingSurface,
                    focusedBorderColor = QingPrimary,
                    unfocusedBorderColor = QingOutline,
                    cursorColor = QingPrimary,
                ),
            )
            Spacer(Modifier.height(8.dp))
            if (needle.isNotEmpty() && !exactMatch) {
                MerchantFilterRow(
                    label = tr("按「%s」筛选").replace("%s", needle),
                    subtitle = tr("包含匹配"),
                    selected = false,
                    onClick = applyDraft,
                )
            }
            MerchantFilterRow(
                label = tr("全部商户"),
                subtitle = tr("不限制商户"),
                selected = selected == null,
                onClick = { onSelect(null) },
            )
            Text(
                text = tr("最近商户"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            if (matches.isEmpty()) {
                Text(
                    text = tr("没有匹配的商户"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(matches, key = { it }) { merchant ->
                        MerchantFilterRow(
                            label = merchant,
                            subtitle = null,
                            selected = merchant.equals(selected, ignoreCase = true),
                            onClick = { onSelect(merchant) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Tag dimension. It stacks with the other filters; selecting several tags keeps
 * a row when it carries any one of them.
 */
@Composable
internal fun LedgerTagFilterSheet(
    selected: Set<String>,
    tags: List<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    TagPickerSheet(
        selected = selected,
        tags = tags,
        onToggle = onToggle,
        onClear = onClear,
        onDismiss = onDismiss,
        title = tr("标签筛选"),
    )
}

@Composable
private fun MerchantFilterRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
