package com.qingheng.app.ui.screen.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.BuildConfig
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.QingSheetGrabber
import com.qingheng.app.ui.components.QingSwitch
import com.qingheng.app.ui.screen.diagnostics.DiagnosticChannelFilter
import com.qingheng.app.ui.screen.diagnostics.DiagnosticFeedbackUploader
import com.qingheng.app.ui.screen.diagnostics.DiagnosticOutcomeFilter
import com.qingheng.app.ui.screen.diagnostics.FeedbackUploadResult
import com.qingheng.app.ui.screen.diagnostics.TransactionDiagnosticsViewModel
import com.qingheng.app.ui.screen.diagnostics.prepareExport
import com.qingheng.app.ui.screen.diagnostics.sharePreparedExport
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.qingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Draft survives closing the drawer; nothing here is written to disk. */
internal data class HelpDraft(
    val description: String = "",
    val contact: String = "",
    val attachLogs: Boolean = true,
    val includeRawText: Boolean = true,
    /** Drawer default is the whole 7-day window, unlike the diagnostics page. */
    val exportAll: Boolean = true,
)

/** save() is a pure function; build the same list here so it can be tested on the JVM. */
internal fun helpDraftToSaveable(draft: HelpDraft): List<Any> =
    listOf(draft.description, draft.contact, draft.attachLogs, draft.includeRawText, draft.exportAll)

internal fun helpDraftFromSaveable(values: List<Any>): HelpDraft = HelpDraft(
    description = values[0] as String,
    contact = values[1] as String,
    attachLogs = values[2] as Boolean,
    includeRawText = values[3] as Boolean,
    exportAll = values[4] as Boolean,
)

internal val HelpDraftSaver = listSaver<HelpDraft, Any>(
    save = { helpDraftToSaveable(it) },
    restore = { helpDraftFromSaveable(it) },
)

private enum class HelpSegment(val label: String) {
    FAQ("常见问题"),
    FEEDBACK("反馈"),
    DIAGNOSTICS("诊断"),
}

/**
 * The one line that says exactly what an action carries.
 *
 * Send never includes screenshots (the upload endpoint is text only); local
 * share always exports the bundle and may carry screenshots. Both derive from
 * the same draft, so the summary and the payload cannot disagree.
 */
internal fun helpSummaryLine(
    attachLogs: Boolean,
    includeRawText: Boolean,
    forShare: Boolean = false,
): String = when {
    !attachLogs && !forShare -> tr("不附带诊断日志")
    forShare && includeRawText -> tr("含原始文本（未脱敏）；含截图（如有）")
    forShare -> tr("不含原始文本（只发处理步骤与结论）；含截图（如有）")
    includeRawText -> tr("含原始文本（未脱敏）；不含截图")
    else -> tr("不含原始文本（只发处理步骤与结论）；不含截图")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HelpFeedbackDrawer(
    draft: HelpDraft,
    onDraftChange: (HelpDraft) -> Unit,
    onSendSuccess: (sentDescription: String, sentContact: String) -> Unit,
    onDismiss: () -> Unit,
    viewModel: TransactionDiagnosticsViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var segmentName by rememberSaveable { mutableStateOf(HelpSegment.FAQ.name) }
    var focusSignal by remember { mutableIntStateOf(0) }
    val segment = HelpSegment.valueOf(segmentName)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<FeedbackUploadResult?>(null) }

    val send: (Boolean) -> Unit = { attachLogs ->
        if (!sending) {
            sending = true
            actionError = null
            val sentDescription = draft.description
            val sentContact = draft.contact
            scope.launch {
                try {
                    val prepared = if (attachLogs) {
                        prepareExport(
                            context = context,
                            viewModel = viewModel,
                            exportAll = draft.exportAll,
                            channelFilter = DiagnosticChannelFilter.ALL,
                            outcomeFilter = DiagnosticOutcomeFilter.ALL,
                            query = "",
                            includeRawText = draft.includeRawText,
                            // The upload endpoint carries text only, so no shots.
                            includeScreenshot = false,
                        )
                    } else {
                        null
                    }
                    val result = withContext(Dispatchers.IO) {
                        DiagnosticFeedbackUploader.upload(
                            logText = prepared?.text.orEmpty(),
                            description = draft.description,
                            contact = draft.contact,
                            appVersion = BuildConfig.VERSION_NAME,
                            versionCode = BuildConfig.VERSION_CODE,
                            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                            fileName = prepared?.fileName.orEmpty(),
                        )
                    }
                    if (result.ok) {
                        receipt = result
                        // The screen decides what to clear: text typed while the
                        // request was in flight must survive.
                        onSendSuccess(sentDescription, sentContact)
                    } else {
                        actionError = tr("发送失败，请检查网络或改用本地分享")
                    }
                } catch (_: Exception) {
                    actionError = tr("发送失败，请检查网络或改用本地分享")
                } finally {
                    sending = false
                }
            }
        }
    }

    val share: () -> Unit = {
        if (!sending) {
            sending = true
            actionError = null
            scope.launch {
                try {
                    val prepared = prepareExport(
                        context = context,
                        viewModel = viewModel,
                        exportAll = draft.exportAll,
                        channelFilter = DiagnosticChannelFilter.ALL,
                        outcomeFilter = DiagnosticOutcomeFilter.ALL,
                        query = "",
                        includeRawText = draft.includeRawText,
                        includeScreenshot = true,
                    )
                    val shared = sharePreparedExport(context, prepared, tr("分享诊断日志"))
                    if (!shared) actionError = tr("导出失败，请重试")
                } catch (_: Exception) {
                    actionError = tr("导出失败，请重试")
                } finally {
                    sending = false
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = QingRadiusTokens.radiusHero, topEnd = QingRadiusTokens.radiusHero),
        containerColor = qingColors.surfaceSheet,
        dragHandle = { QingSheetGrabber() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = tr("帮助与反馈"),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = tr("关闭"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HelpSegmentedControl(
                selected = segment,
                onSelect = { segmentName = it.name },
            )
            when (segment) {
                HelpSegment.FAQ -> HelpFaqSegment(
                    onWriteFeedback = {
                        segmentName = HelpSegment.FEEDBACK.name
                        focusSignal++
                    },
                )
                HelpSegment.FEEDBACK -> HelpFeedbackSegment(
                    draft = draft,
                    onDraftChange = onDraftChange,
                    focusSignal = focusSignal,
                    sending = sending,
                    actionError = actionError,
                    receipt = receipt,
                    onDismissReceipt = { receipt = null },
                    onSend = { send(draft.attachLogs) },
                    onShare = share,
                )
                HelpSegment.DIAGNOSTICS -> HelpDiagnosticsSegment(
                    draft = draft,
                    onDraftChange = onDraftChange,
                    sending = sending,
                    actionError = actionError,
                    receipt = receipt,
                    onDismissReceipt = { receipt = null },
                    onSend = { send(true) },
                    onShare = share,
                )
            }
        }
    }
}

@Composable
private fun HelpSegmentedControl(
    selected: HelpSegment,
    onSelect: (HelpSegment) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .background(
                color = QingSurfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        HelpSegment.entries.forEach { item ->
            val active = item == selected
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Tab) { onSelect(item) },
                shape = RoundedCornerShape(10.dp),
                color = if (active) qingColors.surfaceCard else Color.Transparent,
                shadowElevation = if (active) 1.dp else 0.dp,
            ) {
                Text(
                    text = tr(item.label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) QingText else QingTextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                )
            }
        }
    }
}

private sealed interface FaqRow {
    data class Header(val category: String) : FaqRow
    data class Item(val item: HelpFaqItem) : FaqRow
}

private fun defaultFaqRows(): List<FaqRow> {
    // HelpFaqData owns the ordering (top-3, then category groups); this only
    // inserts the group headers where the category changes.
    val pinnedIds = HelpFaqData.top3.toSet()
    return buildList {
        var lastCategory: String? = null
        for (item in HelpFaqData.orderedForDefault()) {
            if (item.id !in pinnedIds && item.category != lastCategory) {
                add(FaqRow.Header(item.category))
                lastCategory = item.category
            }
            add(FaqRow.Item(item))
        }
    }
}

@Composable
private fun HelpFaqSegment(onWriteFeedback: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = remember(query) {
        if (query.isBlank()) {
            defaultFaqRows()
        } else {
            HelpFaqData.search(query).map { FaqRow.Item(it) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Filled.Close, contentDescription = tr("清空搜索"))
                    }
                }
            },
            label = { Text(tr("搜索问题"), maxLines = 1) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = QingSurface,
                unfocusedContainerColor = QingSurfaceVariant.copy(alpha = 0.45f),
                focusedBorderColor = QingPrimary,
                unfocusedBorderColor = QingOutline.copy(alpha = 0.65f),
                cursorColor = QingPrimary,
            ),
            shape = RoundedCornerShape(14.dp),
        )
        if (rows.isEmpty()) {
            Text(
                text = tr("没有匹配的问题"),
                style = MaterialTheme.typography.bodyMedium,
                color = QingTextSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = rows,
                    key = { row ->
                        when (row) {
                            is FaqRow.Header -> "header-${row.category}"
                            is FaqRow.Item -> row.item.id
                        }
                    },
                ) { row ->
                    when (row) {
                        is FaqRow.Header -> Text(
                            text = tr(row.category),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = QingTextSecondary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                        is FaqRow.Item -> FaqEntry(
                            item = row.item,
                            expanded = expandedId == row.item.id,
                            onToggle = {
                                expandedId = if (expandedId == row.item.id) null else row.item.id
                            },
                            onWriteFeedback = onWriteFeedback,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FaqEntry(
    item: HelpFaqItem,
    expanded: Boolean,
    onToggle: () -> Unit,
    onWriteFeedback: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = QingSurfaceVariant.copy(alpha = 0.45f),
        onClick = onToggle,
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr(item.title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = QingText,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = QingTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = tr(item.short),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
                modifier = Modifier.padding(top = 4.dp),
            )
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = QingOutline.copy(alpha = 0.55f),
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Text(
                        text = tr(item.full),
                        style = MaterialTheme.typography.bodySmall,
                        color = QingText,
                    )
                    TextButton(
                        onClick = onWriteFeedback,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(tr("没解决？写反馈"))
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpFeedbackSegment(
    draft: HelpDraft,
    onDraftChange: (HelpDraft) -> Unit,
    focusSignal: Int,
    sending: Boolean,
    actionError: String?,
    receipt: FeedbackUploadResult?,
    onDismissReceipt: () -> Unit,
    onSend: () -> Unit,
    onShare: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(focusSignal) {
        if (focusSignal > 0) focusRequester.requestFocus()
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = draft.description,
            onValueChange = { onDraftChange(draft.copy(description = it.take(2000))) },
            label = { Text(tr("问题描述（可选）")) },
            placeholder = { Text(tr("例如：微信支付后出现两笔待确认")) },
            minLines = 2,
            maxLines = 4,
            enabled = !sending,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
            shape = RoundedCornerShape(14.dp),
        )
        OutlinedTextField(
            value = draft.contact,
            onValueChange = { onDraftChange(draft.copy(contact = it.take(200))) },
            label = { Text(tr("称呼或联系方式（可选）")) },
            singleLine = true,
            enabled = !sending,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        )
        HelpSwitchRow(
            title = tr("附带诊断日志"),
            subtitle = tr("默认开启；诊断日志只在本机生成，发送时才上传"),
            checked = draft.attachLogs,
            enabled = !sending,
            onCheckedChange = { onDraftChange(draft.copy(attachLogs = it)) },
        )
        if (draft.attachLogs) {
            HelpRawTextSection(
                includeRawText = draft.includeRawText,
                enabled = !sending,
                onChange = { onDraftChange(draft.copy(includeRawText = it)) },
            )
        }
        Text(
            text = helpSummaryLine(
                attachLogs = draft.attachLogs,
                includeRawText = draft.includeRawText,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
        receipt?.let {
            FeedbackReceiptCard(receipt = it, onDismiss = onDismissReceipt)
        }
        Button(
            enabled = !sending,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            onClick = onSend,
        ) {
            Text(
                text = if (sending) tr("发送中…") else tr("发送反馈"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        actionError?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(
            enabled = !sending,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            onClick = onShare,
        ) {
            Text(tr("本地分享"), maxLines = 1, softWrap = false)
        }
        Text(
            text = helpSummaryLine(
                attachLogs = true,
                includeRawText = draft.includeRawText,
                forShare = true,
            ) + "\n" + tr("本地分享会把日志文件（含截图）交给你自己的邮件或 GitHub，不经过我们的服务器。"),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
        HorizontalDivider(color = QingOutline.copy(alpha = 0.55f))
        val context = LocalContext.current
        TextButton(
            onClick = { openEmail(context, draft) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(tr("发邮件到 zxyzx0430@outlook.com"), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(
            onClick = { openGitHubIssue(context, draft) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(tr("在 GitHub 提 Issue"), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HelpDiagnosticsSegment(
    draft: HelpDraft,
    onDraftChange: (HelpDraft) -> Unit,
    sending: Boolean,
    actionError: String?,
    receipt: FeedbackUploadResult?,
    onDismissReceipt: () -> Unit,
    onSend: () -> Unit,
    onShare: () -> Unit,
) {
    var showOptions by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = tr("导出范围：") + if (draft.exportAll) tr("全部 7 天") else tr("仅导出当前筛选范围"),
                style = MaterialTheme.typography.bodyMedium,
                color = QingText,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showOptions = !showOptions }, enabled = !sending) {
                Text(if (showOptions) tr("收起") else tr("更改"))
            }
        }
        AnimatedVisibility(visible = showOptions) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = !draft.exportAll,
                        onClick = { if (!sending) onDraftChange(draft.copy(exportAll = false)) },
                        label = { Text(tr("仅导出当前筛选范围"), maxLines = 1, softWrap = false) },
                    )
                    FilterChip(
                        selected = draft.exportAll,
                        onClick = { if (!sending) onDraftChange(draft.copy(exportAll = true)) },
                        label = { Text(tr("导出全部 7 天"), maxLines = 1, softWrap = false) },
                    )
                }
                HelpRawTextSection(
                    includeRawText = draft.includeRawText,
                    enabled = !sending,
                    onChange = { onDraftChange(draft.copy(includeRawText = it)) },
                )
            }
        }
        Text(
            text = helpSummaryLine(attachLogs = true, includeRawText = draft.includeRawText),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
        receipt?.let {
            FeedbackReceiptCard(receipt = it, onDismiss = onDismissReceipt)
        }
        Button(
            enabled = !sending,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            onClick = onSend,
        ) {
            Text(
                text = if (sending) tr("发送中…") else tr("发送反馈"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        actionError?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(
            enabled = !sending,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            onClick = onShare,
        ) {
            Text(tr("本地分享"), maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun HelpRawTextSection(
    includeRawText: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HelpSwitchRow(
            title = tr(RawTextPolicy.SWITCH_LABEL),
            subtitle = tr(RawTextPolicy.SWITCH_SUBTITLE),
            checked = includeRawText,
            enabled = enabled,
            onCheckedChange = onChange,
        )
        Text(
            text = tr(RawTextPolicy.LINE),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
    }
}

@Composable
private fun HelpSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = QingSurfaceVariant.copy(alpha = 0.45f),
        onClick = { if (enabled) onCheckedChange(!checked) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = QingText,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            QingSwitch(
                checked = checked,
                onCheckedChange = if (enabled) onCheckedChange else null,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun FeedbackReceiptCard(
    receipt: FeedbackUploadResult,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = QingPrimaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = tr("反馈发送成功"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = QingPrimary,
            )
            receipt.feedbackId?.let { id ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${tr("反馈编号")}：$id",
                        style = MaterialTheme.typography.bodySmall,
                        color = QingText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { clipboard.setText(AnnotatedString(id)) }) {
                        Text(tr("复制编号"))
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(tr("完成"))
            }
        }
    }
}

private fun feedbackDraftBody(draft: HelpDraft): String = buildString {
    append(draft.description.trim().ifBlank { tr("（请描述遇到的问题）") })
    append("\n\n---\n")
    append(tr("反馈只带版本与机型，不含账本内容。"))
}

private fun openEmail(context: android.content.Context, draft: HelpDraft) {
    val subject = "${tr("清衡反馈")} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    runCatching {
        context.startActivity(
            android.content.Intent(
                android.content.Intent.ACTION_SENDTO,
                android.net.Uri.parse(FeedbackReport.mailtoUri(subject, feedbackDraftBody(draft))),
            ),
        )
    }
}

private fun openGitHubIssue(context: android.content.Context, draft: HelpDraft) {
    val subject = "${tr("清衡反馈")} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    runCatching {
        context.startActivity(
            android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(FeedbackReport.issueUrl(subject, feedbackDraftBody(draft))),
            ),
        )
    }
}
