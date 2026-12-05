package com.qingheng.app.ui.screen.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.qingheng.app.ui.theme.QingReveal
import com.qingheng.app.ui.theme.rememberReduceMotion
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.BuildConfig
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.QingSegmentedControl
import com.qingheng.app.ui.components.QingSheetGrabber
import com.qingheng.app.ui.components.QingSwitch
import com.qingheng.app.ui.screen.diagnostics.DiagnosticChannelFilter
import com.qingheng.app.ui.screen.diagnostics.DiagnosticFeedbackUploader
import com.qingheng.app.ui.screen.diagnostics.DiagnosticOutcomeFilter
import com.qingheng.app.ui.screen.diagnostics.FeedbackAttachment
import com.qingheng.app.ui.screen.diagnostics.FeedbackAttachmentCollector
import com.qingheng.app.ui.screen.diagnostics.FeedbackUploadResult
import com.qingheng.app.ui.screen.diagnostics.TransactionDiagnosticsViewModel
import com.qingheng.app.ui.screen.diagnostics.prepareExport
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.qingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Draft survives closing the drawer; nothing here is written to disk. */
internal data class HelpDraft(
    val description: String = "",
    val contact: String = "",
    val attachLogs: Boolean = true,
    val includeRawText: Boolean = true,
    /**
     * Kept for the saver: the drawer no longer offers a range picker, so a
     * send always covers the whole 7-day window.
     */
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

/** Order matches the QingSegmentedControl labels below. */
private enum class HelpSegment {
    FAQ,
    FEEDBACK,
}

/**
 * The one line that says exactly what the send button carries. It derives from
 * the same draft as the payload, so the summary and the upload cannot disagree.
 *
 * [attachmentCount] is the number of screenshots that will actually be sent,
 * [availableCount] how many exist in the window; when fewer are sent the line
 * says so instead of silently shipping a different package.
 */
internal fun helpSummaryLine(
    attachLogs: Boolean,
    includeRawText: Boolean,
    attachmentCount: Int = 0,
    attachmentBytes: Long = 0L,
    availableCount: Int = attachmentCount,
): String {
    val base = when {
        !attachLogs -> tr("只发送你写的文字和机型信息")
        includeRawText -> tr("发送：诊断日志 + 原始文本（未脱敏）")
        else -> tr("发送：诊断日志（处理步骤与结论，含金额与商户名）")
    }
    if (!attachLogs) return base
    val screenshots = when {
        attachmentCount > 0 -> format(
            tr("附带 7 天内 %d 张截图（约 %s MB）"),
            attachmentCount,
            formatMegabytes(attachmentBytes),
        )
        availableCount > 0 -> tr("本次不带截图")
        else -> return base
    }
    val truncated = if (attachmentCount in 1 until availableCount) {
        "\n" + format(tr("已按最近 %d 张发送"), attachmentCount)
    } else {
        ""
    }
    return "$base\n$screenshots$truncated"
}

private fun format(template: String, vararg args: Any): String =
    String.format(Locale.ROOT, template, *args)

/** Two decimals below 10 MB keeps the shown size within 5% of the real bytes. */
private fun formatMegabytes(bytes: Long): String {
    val megabytes = bytes.coerceAtLeast(0L) / 1048576.0
    return if (megabytes < 10.0) format("%.2f", megabytes) else format("%.1f", megabytes)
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
    // Restored instance state may still name the removed DIAGNOSTICS tab; fall
    // back instead of throwing on upgrade.
    val segment = HelpSegment.entries.firstOrNull { it.name == segmentName } ?: HelpSegment.FAQ

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<FeedbackUploadResult?>(null) }
    // Screenshots are gathered from the app's own stores when the drawer opens,
    // so the count and size the user reads are the ones that get packed.
    var attachments by remember { mutableStateOf<List<FeedbackAttachment>>(emptyList()) }
    var availableShots by remember { mutableIntStateOf(0) }
    var shotsLoading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        val nowMs = System.currentTimeMillis()
        val loaded = withContext(Dispatchers.IO) {
            val available = runCatching {
                FeedbackAttachmentCollector.availableCount(context, nowMs)
            }.getOrDefault(0)
            val collected = runCatching {
                FeedbackAttachmentCollector.collect(
                    context = context,
                    nowMs = nowMs,
                    reservedBytes = DiagnosticFeedbackUploader.MAX_LOG_UTF8_BYTES.toLong(),
                )
            }.getOrDefault(emptyList())
            available to collected
        }
        availableShots = loaded.first
        attachments = loaded.second
        shotsLoading = false
    }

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
                            // The drawer no longer offers a range picker: every
                            // send covers the whole 7-day window.
                            exportAll = true,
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
                        DiagnosticFeedbackUploader.uploadWithAttachments(
                            payloadJson = DiagnosticFeedbackUploader.buildPayloadJson(
                                logText = prepared?.text.orEmpty(),
                                description = draft.description,
                                contact = draft.contact,
                                appVersion = BuildConfig.VERSION_NAME,
                                versionCode = BuildConfig.VERSION_CODE,
                                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                                androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                                fileName = prepared?.fileName.orEmpty(),
                            ),
                            // Nothing leaves the phone unless the user keeps the
                            // diagnostic switch on; removal only affects this send.
                            attachments = if (attachLogs) attachments else emptyList(),
                        )
                    }
                    if (result.ok) {
                        receipt = result
                        // The screen decides what to clear: text typed while the
                        // request was in flight must survive.
                        onSendSuccess(sentDescription, sentContact)
                    } else {
                        // 413 comes from nginx or the receiver, so the limit that
                        // refused this send is theirs, not the 7.5 MiB the client
                        // plans to — naming a number here would be wrong whenever
                        // the two drift (1.49.2 QA: 4m nginx, message said 8 MB).
                        actionError = if (result.errorCode == DiagnosticFeedbackUploader.ERROR_PAYLOAD_TOO_LARGE) {
                            tr("反馈包超过上传上限，已中止发送，可以移除几张后重试")
                        } else {
                            tr("发送失败，请检查网络；也可在「账单诊断日志」里导出后自行发送")
                        }
                    }
                } catch (_: Exception) {
                    actionError = tr("发送失败，请检查网络；也可在「账单诊断日志」里导出后自行发送")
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
            QingSegmentedControl(
                labels = listOf(tr("常见问题"), tr("反馈")),
                selectedIndex = segment.ordinal,
                onSelect = { segmentName = HelpSegment.entries[it].name },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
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
                    attachments = attachments,
                    availableShots = availableShots,
                    shotsLoading = shotsLoading,
                    onRemoveAttachment = { removed ->
                        attachments = attachments.filterNot { it.attemptId == removed.attemptId }
                    },
                    onSend = { send(draft.attachLogs) },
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
                unfocusedContainerColor = qingColors.surfaceElevated,
                focusedBorderColor = QingPrimary,
                unfocusedBorderColor = QingOutline.copy(alpha = 0.65f),
                cursorColor = QingPrimary,
            ),
            shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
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
    val reduceMotion = rememberReduceMotion()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(QingRadiusTokens.radiusCard),
        // The drawer sits on surfaceSheet, and surfaceCard matches it in light
        // mode and reads recessed in dark mode; the elevated tone stays a step
        // above the sheet in both.
        color = qingColors.surfaceElevated,
        onClick = onToggle,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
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
            QingReveal(visible = expanded, reduceMotion = reduceMotion) {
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
    attachments: List<FeedbackAttachment>,
    availableShots: Int,
    shotsLoading: Boolean,
    onRemoveAttachment: (FeedbackAttachment) -> Unit,
    onSend: () -> Unit,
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
            label = { Text(tr("说说遇到了什么")) },
            placeholder = { Text(tr("例如：微信支付后出现两笔待确认")) },
            supportingText = { Text(tr("可以留空")) },
            minLines = 2,
            maxLines = 4,
            enabled = !sending,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
            shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
        )
        OutlinedTextField(
            value = draft.contact,
            onValueChange = { onDraftChange(draft.copy(contact = it.take(200))) },
            label = { Text(tr("怎么联系你")) },
            supportingText = { Text(tr("留邮箱或微信，方便我们回复")) },
            singleLine = true,
            enabled = !sending,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
        )
        HelpSwitchRow(
            title = tr("同时发送诊断日志"),
            subtitle = tr("帮助定位问题；只在你点发送时才上传"),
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
            HelpAttachmentSection(
                attachments = attachments,
                shotsLoading = shotsLoading,
                enabled = !sending,
                onRemove = onRemoveAttachment,
            )
        }
        Text(
            text = helpSummaryLine(
                attachLogs = draft.attachLogs,
                includeRawText = draft.includeRawText,
                attachmentCount = attachments.size,
                attachmentBytes = attachments.sumOf { it.bytes },
                availableCount = availableShots,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
        receipt?.let {
            FeedbackReceiptCard(receipt = it, onDismiss = onDismissReceipt)
        }
        Button(
            enabled = !sending,
            shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            onClick = onSend,
        ) {
            Text(
                text = if (sending) tr("发送中…") else tr("发送给开发者"),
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
    }
}

@Composable
private fun HelpAttachmentSection(
    attachments: List<FeedbackAttachment>,
    shotsLoading: Boolean,
    enabled: Boolean,
    onRemove: (FeedbackAttachment) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = if (shotsLoading) tr("正在整理近 7 天截图…") else tr("近 7 天截图（可逐张移除）"),
            style = MaterialTheme.typography.labelLarge,
            color = QingTextSecondary,
        )
        if (!shotsLoading) {
            // Every screenshot is listed: the sheet scrolls, nothing is capped.
            attachments.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { attachment ->
                        FeedbackAttachmentThumb(
                            attachment = attachment,
                            enabled = enabled,
                            onRemove = { onRemove(attachment) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackAttachmentThumb(
    attachment: FeedbackAttachment,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, attachment.file.absolutePath) {
        value = withContext(Dispatchers.IO) { loadThumbnail(attachment.file) }
    }
    Box(modifier = Modifier.size(96.dp)) {
        bitmap?.let { frame ->
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = tr("反馈截图"),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusCard)),
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = qingColors.surfaceElevated,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp),
        ) {
            IconButton(
                onClick = onRemove,
                enabled = enabled,
                modifier = Modifier.size(22.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = tr("移除这张截图"),
                    tint = QingText,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private fun loadThumbnail(file: File): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 240 || bounds.outHeight / sample > 240) {
        sample *= 2
    }
    BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )
}.getOrNull()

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
        // Only meaningful while the switch is on: off already means the export
        // leaves raw text out, so "you can turn it off" would be false.
        if (includeRawText) {
            Text(
                text = tr(RawTextPolicy.LINE),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
        }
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
        // Same reason as FaqEntry: the sheet background and surfaceCard collapse
        // into one flat block, so this row uses the elevated tone.
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 48.dp),
        shape = RoundedCornerShape(QingRadiusTokens.radiusCard),
        color = qingColors.surfaceElevated,
        // Disabled while a send is in flight: no click target then, and the
        // switch itself is the only toggle.
        enabled = enabled,
        onClick = { onCheckedChange(!checked) },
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
        shape = RoundedCornerShape(QingRadiusTokens.radiusCard),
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
