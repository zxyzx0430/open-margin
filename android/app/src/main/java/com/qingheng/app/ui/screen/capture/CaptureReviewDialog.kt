package com.qingheng.app.ui.screen.capture

import android.graphics.BitmapFactory
import android.os.SystemClock
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.QingReveal
import com.qingheng.app.ui.theme.qingScrollToItem
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.saveable.rememberSaveable
import com.qingheng.app.ui.components.LedgerDateTimePickerDialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CaptureReviewOpenRequest
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.LedgerFilterChip
import com.qingheng.app.ui.components.MerchantHistorySuggestions
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.screen.transactions.buildCategoryChoices
import com.qingheng.app.data.category.CategoryCatalog
import androidx.compose.ui.platform.LocalContext
import com.qingheng.app.ui.theme.QingErrorContainer
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.QingWarning
import com.qingheng.app.ui.theme.QingWarningContainer
import com.qingheng.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CaptureReviewDialog(
    onDismiss: () -> Unit,
    focusRequest: CaptureReviewOpenRequest? = null,
    viewModel: CaptureReviewViewModel = hiltViewModel(),
    onViewBooking: ((CaptureLedgerFeedback) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    val reduceMotion = rememberReduceMotion()
    val displayRows = remember(state.pending, state.departures, reduceMotion) {
        captureReviewRows(state.pending, if (reduceMotion) emptyList() else state.departures)
    }
    val activeIds = remember(state.pending) { state.pending.mapTo(hashSetOf()) { it.candidateId } }
    // 预览只记「当前打开哪张原图」，不再顺手把列表那张 1/4 缩小的位图传下去：
    // 传输略图等于把模糊放大，用户点开是要看清商户名的。
    var previewState by remember { mutableStateOf(CaptureImagePreviewState()) }
    var confirmIgnoreAll by remember { mutableStateOf(false) }
    val pendingListState = rememberLazyListState()
    var highlightedCandidateId by remember { mutableStateOf<String?>(null) }
    var handledFocusSequence by remember { mutableStateOf<Long?>(null) }
    // 从通知点进来时，列表可能很长：滚到那一笔并短暂高亮，别让用户自己找。
    LaunchedEffect(focusRequest, displayRows) {
        val request = focusRequest ?: return@LaunchedEffect
        if (handledFocusSequence == request.sequence || request.candidateId !in activeIds) return@LaunchedEffect
        val index = displayRows.indexOfFirst { it.candidateId == request.candidateId }
        // 已经记入/忽略的候选不在列表里：照常打开弹窗，只是没有可聚焦的卡。
        if (index < 0) return@LaunchedEffect
        handledFocusSequence = request.sequence
        pendingListState.qingScrollToItem(index, reduceMotion)
        highlightedCandidateId = request.candidateId
    }
    LaunchedEffect(highlightedCandidateId) {
        val id = highlightedCandidateId ?: return@LaunchedEffect
        delay(4_000L)
        if (highlightedCandidateId == id) highlightedCandidateId = null
    }

    var confirmClear by remember(state.showingIgnored, state.ignored.size) { mutableStateOf(false) }
    if (confirmClear && state.showingIgnored && state.ignored.isNotEmpty()) {
        QingConfirmationSheet(
            onDismissRequest = { confirmClear = false },
            title = { Text(tr("永久清空已忽略记录？")) },
            text = { Text(tr("清空后无法再恢复到待确认，已入账的账单不受影响。")) },
            confirmButton = {
                TextButton(
                    enabled = !state.restoring,
                    onClick = {
                        confirmClear = false
                        viewModel.clearAllIgnored()
                    },
                ) { Text(tr("清空"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(tr("取消")) }
            },
        )
    }

    if (confirmIgnoreAll) {
        QingConfirmationSheet(
            onDismissRequest = { confirmIgnoreAll = false },
            title = { Text(tr("忽略全部待确认记录")) },
            text = {
                Text(
                    tr("确认将当前 ${state.pending.size} 条待确认记录全部移入「已忽略」吗？之后仍可在「已忽略」列表中找回。"),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmIgnoreAll = false
                        viewModel.ignoreAllPending()
                    },
                ) {
                    Text(tr("全部忽略"))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmIgnoreAll = false }) {
                    Text(tr("取消"))
                }
            },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Row 1: unobstructed title + close button so "全部忽略" never crowds "待确认".
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (state.showingIgnored) tr("已忽略的截图") else tr("待确认"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = QingText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val activeCount = if (state.showingIgnored) state.ignored.size else state.pending.size
                    if (activeCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (state.showingIgnored) QingSurfaceVariant else QingWarningContainer,
                        ) {
                            Text(
                                text = tr("%d 笔").format(activeCount),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.showingIgnored) QingTextSecondary else QingWarning,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = tr("关闭"),
                            tint = QingTextSecondary,
                        )
                    }
                }
                // Row 2: clean segmented view switcher + right-aligned bulk action.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReviewTabChip(
                            label = if (state.pending.isEmpty()) tr("待确认") else tr("待确认 (%d)").format(state.pending.size),
                            selected = !state.showingIgnored,
                            onClick = { viewModel.showIgnored(false) },
                        )
                        ReviewTabChip(
                            label = if (state.ignored.isEmpty()) tr("已忽略") else tr("已忽略 (%d)").format(state.ignored.size),
                            selected = state.showingIgnored,
                            onClick = { viewModel.showIgnored(true) },
                        )
                    }
                    if (!state.showingIgnored && state.pending.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmIgnoreAll = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = tr("全部忽略"),
                                color = QingTextSecondary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else if (state.showingIgnored && state.ignored.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmClear = true },
                            enabled = !state.restoring,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = tr("清空"),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                HorizontalDivider(color = QingOutline)
                Text(
                    text = if (state.showingIgnored) {
                        tr("恢复后回到待确认，由你重新确认后才写入账本。")
                    } else {
                        tr("扫描只在本机保存结构化字段和截图，确认后才会写入账本。")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
                state.message?.let { message ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = QingPrimaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = QingPrimaryDeep,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                state.undo?.let { offer ->
                    CaptureUndoRow(
                        offer = offer,
                        restoring = state.restoring,
                        onUndo = { viewModel.undoIgnore() },
                        onExpired = { viewModel.expireUndo() },
                    )
                }
                if (state.busy || state.restoring) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) { CircularProgressIndicator() }
                }
                if (state.showingIgnored) {
                    if (state.ignored.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tr("没有被忽略的截图"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = QingTextSecondary,
                            )
                        }
                    } else {
                        Text(
                            text = tr("截图保留 7 天，过期或被清理后无法找回。"),
                            style = MaterialTheme.typography.labelSmall,
                            color = QingTextSecondary,
                        )
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(state.ignored, key = { "ignored:${it.candidateId}" }) { candidate ->
                                IgnoredCandidateRow(
                                    candidate = candidate,
                                    restoring = state.restoring,
                                    onRestore = { viewModel.restoreIgnored(candidate) },
                                    onDeleteConfirmed = { viewModel.deleteIgnored(candidate) },
                                    onOpenPreview = candidate.screenshotPath?.let { path ->
                                        {
                                            previewState = previewState.onThumbnailTapped(
                                                screenshotPath = path,
                                                hasThumbnail = true,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else if (displayRows.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tr("没有待确认扫描结果"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = QingTextSecondary,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        state = pendingListState,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 62.dp),
                    ) {
                        items(displayRows, key = { it.candidateId }) { candidate ->
                            val isActive = candidate.candidateId in activeIds
                            QingReveal(
                                visible = isActive,
                                reduceMotion = reduceMotion,
                                exitDurationMillis = CAPTURE_EXIT_MILLIS,
                                exitFadeMillis = CAPTURE_EXIT_MILLIS,
                            ) {
                            CaptureCandidateCard(
                                candidate = candidate,
                                busy = !isActive || state.busy || candidate.candidateId in state.busyIds,
                                approving = isActive && candidate.candidateId in state.approvingIds,
                                highlighted = candidate.candidateId == highlightedCandidateId,
                                onOpenPreview = {
                                    // 只记路径；位图由预览自己按这个路径读原图。
                                    if (isActive) previewState = previewState.onThumbnailTapped(
                                        screenshotPath = candidate.screenshotPath,
                                        hasThumbnail = true,
                                    )
                                },
                                onApprove = { merchant, category, direction, timeConfirmed, manualAmount, editingAmount, correctedTimeMs ->
                                    viewModel.approve(candidate, merchant, category, direction, timeConfirmed, manualAmount, editingAmount, correctedTimeMs)
                                },
                                onIgnore = { viewModel.ignore(candidate) },
                            )
                            }
                        }
                    }
                }
            }
            if (!state.showingIgnored && !confirmIgnoreAll && state.message == null) {
                state.ledgerFeedback?.let { feedback ->
                    Surface(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = QingPrimaryContainer,
                        shadowElevation = 2.dp,
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                captureBookingText(feedback.booking.kind),
                                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = QingPrimaryDeep,
                            )
                            if (feedback.booking.transactionId != null && onViewBooking != null) {
                                TextButton(onClick = { onViewBooking(feedback) }) { Text(tr("查看这笔")) }
                            }
                            IconButton(onClick = { viewModel.acknowledgeLedgerFeedback(feedback.sequence) }) {
                                Icon(Icons.Filled.Close, contentDescription = tr("关闭"))
                            }
                        }
                    }
                }
            }
            }
        }
    }
    // 用 openPath 而不是位图做显示条件：读盘失败时预览自己给降级页，不会拿旧图顶上。
    previewState.openPath?.let { path ->
        CaptureImagePreview(
            path = path,
            onDismiss = {
                previewState = previewState.onDismissed()
            },
        )
    }
}

@Composable
private fun CaptureCandidateCard(
    candidate: CaptureCandidate,
    busy: Boolean,
    highlighted: Boolean = false,
    approving: Boolean = false,
    onOpenPreview: () -> Unit,
    onApprove: (String, String, String?, Boolean, String, Boolean, Long?) -> Unit,
    onIgnore: () -> Unit,
) {
    var merchant by rememberSaveable(candidate.candidateId) {
        mutableStateOf(candidate.merchantCandidates.firstOrNull().orEmpty())
    }
    var timeConfirmed by rememberSaveable(candidate.candidateId) {
        mutableStateOf(!candidate.eventTimeNeedsConfirmation)
    }
    val editableCategory = CaptureReviewMapping.canChooseCategory(candidate)
    var categoryPicked by rememberSaveable(candidate.candidateId) { mutableStateOf(false) }
    var chosenCategory by rememberSaveable(candidate.candidateId) {
        mutableStateOf(CaptureReviewMapping.defaultCategoryKey(candidate))
    }
    // 下拉吃目录：自定义分类出现在审核卡里，删除后立即消失。
    val reviewContext = LocalContext.current
    val categoryCatalog = remember(reviewContext) { CategoryCatalog.get(reviewContext) }
    val catalogCategories by categoryCatalog.categories.collectAsState()
    val categoryChoices = remember(catalogCategories) { buildCategoryChoices(catalogCategories) }
    val categoryLabel: (String) -> String = { key ->
        val choice = categoryChoices.firstOrNull { it.key == key }
        when {
            choice == null -> tr(categoryDisplayName(key))
            choice.parentName == null -> tr(choice.name)
            else -> tr(choice.parentName) + " · " + tr(choice.name)
        }
    }
    // 方向未知的候选只能由用户点选支出/收入后才能记入；默认不选中。
    val needsDirection = CaptureReviewDirection.requiresSelection(candidate)
    var directionChoice by rememberSaveable(candidate.candidateId) { mutableStateOf<String?>(null) }
    var manualAmount by rememberSaveable(candidate.candidateId) { mutableStateOf("") }
    var editingAmount by rememberSaveable(candidate.candidateId) { mutableStateOf(false) }
    var correctedTimeMs by rememberSaveable(candidate.candidateId) { mutableStateOf<Long?>(null) }
    var pickingTime by remember(candidate.candidateId) { mutableStateOf(false) }
    val resolved = CaptureReviewMapping.resolveApproval(candidate, directionChoice, manualAmount, editingAmount, correctedTimeMs)
    val category = CaptureReviewMapping.transactionCategory(resolved, chosenCategory, reviewed = true)
    if (pickingTime) {
        LedgerDateTimePickerDialog(
            initialTimestampMs = CaptureReviewMapping.transactionTime(resolved),
            onDismiss = { pickingTime = false },
            onConfirm = {
                correctedTimeMs = it
                timeConfirmed = true
                pickingTime = false
            },
        )
    }
    val blockReason = CaptureReviewMapping.approvalBlockReason(resolved)
    val directionKnown = candidate.direction != CaptureCandidate.DIRECTION_UNKNOWN ||
        directionChoice != null
    val income = when {
        candidate.kind == CaptureCandidate.KIND_REFUND -> true
        candidate.direction == CaptureCandidate.DIRECTION_UNKNOWN ->
            directionChoice == CaptureCandidate.DIRECTION_INCOME
        else -> candidate.direction == CaptureCandidate.DIRECTION_INCOME
    }
    // 方向未知且未选时不给正负号，避免把待确认的交易显示成支出。
    val showSign = directionKnown || candidate.kind == CaptureCandidate.KIND_REFUND
    var categoryMenu by remember { mutableStateOf(false) }
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, candidate.screenshotPath) {
        value = candidate.screenshotPath?.let { path ->
            withContext(Dispatchers.IO) {
                val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                BitmapFactory.decodeFile(path, options)?.asImageBitmap()
            }
        }
    }

    val hasWarningNotice = likelyDuplicateNoticeText(candidate) != null ||
        CaptureReviewMapping.screenshotUnavailableNotice(candidate) != null ||
        candidate.eventTimeNeedsConfirmation ||
        !candidate.ledgerWriteAllowed

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) {
                QingPrimaryContainer.copy(alpha = 0.55f)
            } else {
                QingSurface
            },
        ),
        border = BorderStroke(
            width = if (highlighted) 2.dp else 1.dp,
            color = when {
                highlighted -> QingPrimary
                hasWarningNotice -> QingWarning.copy(alpha = 0.35f)
                else -> QingOutline
            },
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 「从哪来」放在卡片最顶部；来源只认相册截图/通知/手动导入，识别不了就不写来源。
            Text(
                text = PendingCaptureFacts.sourceLine(candidate),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
            // 「为什么在这」：只列实际读到的证据项，一项都没有就整行不显示。
            PendingCaptureFacts.evidenceLine(candidate)?.let { evidence ->
                Text(
                    text = evidence,
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val image = thumbnail
                if (image != null) {
                    // 有原图才显示 56dp 缩略图；点开由预览按同一路径读原图。
                    val previewable = canPreviewCaptureImage(
                        screenshotPath = candidate.screenshotPath,
                        hasThumbnail = true,
                    )
                    Box {
                        Image(
                            bitmap = image,
                            contentDescription = tr("扫描截图"),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = previewable) { onOpenPreview() },
                        )
                        if (previewable) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.88f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ZoomIn,
                                    contentDescription = tr("查看大图"),
                                    tint = Color.Black.copy(alpha = 0.78f),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = QingSurfaceVariant,
                        ) {
                            Text(
                                text = tr(
                                    when (candidate.confidenceTier) {
                                        CaptureCandidate.TIER_HIGH -> "高置信度"
                                        CaptureCandidate.TIER_LOW -> "低置信度"
                                        else -> "需要确认"
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = QingTextSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        if (candidate.eventTimeNeedsConfirmation && correctedTimeMs == null) {
                            Surface(
                                onClick = { timeConfirmed = !timeConfirmed },
                                shape = RoundedCornerShape(999.dp),
                                color = if (timeConfirmed) QingPrimaryContainer else QingWarningContainer,
                            ) {
                                Text(
                                    text = if (timeConfirmed) tr("时间已确认") else tr("时间待确认 · 点此确认"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (timeConfirmed) QingPrimary else QingWarning,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    val amountCents = resolved.amountCents
                    Text(
                        text = if (amountCents == null) {
                            tr("金额待补")
                        } else {
                            (when {
                                !showSign -> "¥"
                                income -> "+¥"
                                else -> "−¥"
                            }) + "%.2f".format(Locale.CHINA, amountCents / 100.0)
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            !showSign -> QingText
                            income -> QingIncome
                            else -> QingExpense
                        },
                    )
                    Text(
                        text = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                            .format(Date(CaptureReviewMapping.transactionTime(resolved))) +
                            (candidate.orderId?.let { " · " + tr("单号") + " " + it } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (image == null) {
                    // 没有原图（通知/导入失败）就不显示缩略图，用分类图标占位，布局不变。
                    CategoryIcon(categoryKey = category, size = 48.dp)
                }
            }
            // 跨通道弱证据命中的候选仍可记入账本，这里只说明为什么要他核对、和哪一笔像。
            LikelyDuplicateNotice(candidate)
            CaptureReviewMapping.screenshotUnavailableNotice(candidate)?.let { warning ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = QingErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (!candidate.ledgerWriteAllowed) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = QingErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = tr("仅预览，不能记入账本"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            } else if (candidate.completionStatus in ScreenshotCapturePolicy.NON_FINAL_STATUSES) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = QingErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = tr("该笔交易尚未完成（待确认/待收款），暂不可记入账本；可点「不记这笔」移除"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (needsDirection) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (directionChoice == null) QingWarningContainer else Color.Transparent)
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (directionChoice == null) {
                        Text(
                            text = tr(CaptureReviewMapping.CHOOSE_DIRECTION),
                            style = MaterialTheme.typography.labelMedium,
                            color = QingWarning,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    CaptureReviewDirection.directions.forEach { option ->
                        LedgerFilterChip(
                            label = if (option == CaptureCandidate.DIRECTION_INCOME) {
                                tr("收入")
                            } else {
                                tr("支出")
                            },
                            selected = directionChoice == option,
                            onClick = { directionChoice = option },
                        )
                    }
                }
            }
            val mayEdit = candidate.ledgerWriteAllowed &&
                candidate.completionStatus !in ScreenshotCapturePolicy.NON_FINAL_STATUSES
            if (mayEdit) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    candidate.amountCents?.let { original ->
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                editingAmount = !editingAmount
                                manualAmount = if (editingAmount) java.math.BigDecimal.valueOf(original, 2).toPlainString() else ""
                            },
                        ) { Text(if (editingAmount) tr("恢复原金额") else tr("更正金额")) }
                    }
                    TextButton(enabled = !busy, onClick = { pickingTime = true }) {
                        Text(tr("更正时间"))
                    }
                }
            }
            if (mayEdit && (candidate.amountCents == null || editingAmount)) {
                OutlinedTextField(
                    value = manualAmount,
                    onValueChange = { manualAmount = it },
                    label = { Text(if (editingAmount) tr("更正金额") else tr("补填金额")) },
                    supportingText = {
                        if (resolved.amountCents == null) Text(tr(CaptureReviewMapping.ENTER_AMOUNT))
                    },
                    isError = manualAmount.isNotBlank() && resolved.amountCents == null,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // 商户联想：历史记录优先、内置品牌补足；选中后只在用户尚未手选分类时建议
            // （用户可再改）。与输入框同包一个 Column，联想条收起时不占父级 spacedBy 的间距；
            // 位置在「来源说明」上方，不遮挡下面的采集事实与候选商户。
            Column {
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it },
                    label = { Text(tr("商户")) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                MerchantHistorySuggestions(
                    query = merchant,
                    onPick = { picked -> merchant = picked.name },
                    // 商户记忆现在按分类 key 保存，自定义分类也能被建议。
                    onCategorySuggested = { suggested -> if (editableCategory && !categoryPicked) chosenCategory = suggested },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // 只陈述采集事实：平台/通道已知就写出来，商户为空才说未识别；不猜商户。
            Text(
                text = PendingSourceLabel.label(
                    platform = candidate.paymentPlatform,
                    intakeMethod = candidate.intakeMethod,
                    merchantBlank = merchant.isBlank(),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (candidate.merchantCandidates.size > 1) {
                Text(
                    text = tr("候选：") + candidate.merchantCandidates.joinToString(" / "),
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                )
            }
            blockReason?.takeIf { it == CaptureReviewMapping.CHOOSE_DIRECTION || it == CaptureReviewMapping.ENTER_AMOUNT }?.let { reason ->
                Text(
                    text = tr(reason),
                    color = QingWarning,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = QingSurfaceVariant,
                        border = BorderStroke(1.dp, QingOutline),
                        modifier = Modifier.clickable(enabled = editableCategory && !busy) { categoryMenu = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CategoryIcon(categoryKey = category, size = 20.dp)
                            Text(
                                text = categoryLabel(category),
                                style = MaterialTheme.typography.labelLarge,
                                color = QingText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (editableCategory) Icon(
                                imageVector = Icons.Filled.ArrowDropDown,
                                contentDescription = null,
                                tint = QingTextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = categoryMenu,
                        onDismissRequest = { categoryMenu = false },
                        modifier = Modifier.heightIn(max = 320.dp),
                    ) {
                        categoryChoices.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(categoryLabel(option.key)) },
                                onClick = {
                                    chosenCategory = option.key
                                    categoryPicked = true
                                    categoryMenu = false
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = onIgnore, enabled = !busy) {
                    // “忽略”听起来像扔掉；这张卡片其实还能从“已忽略的截图”找回。
                    Text(tr("不记这笔"), color = QingTextSecondary)
                }
                Button(
                    onClick = { onApprove(merchant, category, directionChoice, timeConfirmed, manualAmount, editingAmount, correctedTimeMs) },
                    enabled = !busy && blockReason == null,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = QingPrimary),
                ) {
                    Text(if (approving) tr("正在保存…") else tr("记入账本"))
                }
            }
        }
    }
}

@Composable
internal fun captureBookingText(kind: CaptureBookingKind): String = when (kind) {
    CaptureBookingKind.INSERTED -> tr("已记入账本")
    CaptureBookingKind.HELD -> tr("已保存，疑似重复，暂未计入统计")
    CaptureBookingKind.MERGED -> tr("已并入原账单，未增加新账单")
    CaptureBookingKind.EXISTING -> tr("这笔记录已存在，已从待确认中移除")
}

@Composable
private fun ReviewTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) QingPrimaryContainer else QingSurfaceVariant,
        border = BorderStroke(1.dp, if (selected) QingPrimary else QingOutline),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) QingPrimaryDeep else QingTextSecondary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * 「疑似重复」提示，待确认弹窗与导入候选卡共用。
 *
 * 两种来源共用这个组件：账本里可能已有同额的一笔（跨通道弱证据），或同一张截图里
 * 出现了两条同额、同向、同商户的记录。后者没有账本记录号，文案单列。
 *
 * 只做展示：命中去重弱证据的候选仍保持 PENDING，用户依旧可以选择记入账本或不记这笔，
 * 这里只是把「为什么让你核对」「和哪一笔像」说出来。
 */
@Composable
internal fun LikelyDuplicateNotice(
    candidate: CaptureCandidate,
    modifier: Modifier = Modifier,
) {
    val text = likelyDuplicateNoticeText(candidate) ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.tertiary,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier,
    )
}

/**
 * 是否显示「疑似重复」提示以及文案怎么拼（纯函数，不依赖 Compose）。
 *
 * 只认两个明确原因常量，不做前缀/包含匹配：
 * - [CaptureCandidate.REASON_LIKELY_DUPLICATE]：账本里可能已有同额的一笔
 *   （跨通道弱证据）。[CaptureCandidate.matchedTransactionId] 仅在大于 0 时作为
 *   已有记录标识附在末尾。
 * - [CaptureCandidate.REASON_SAME_IMAGE_REPEAT]：同一张截图里出现了两条同额、
 *   同向、同商户的记录。这时没有账本记录可指，文案不能写「账本里已有一笔」。
 *
 * 金额、商户、方向、状态、置信度等其他字段不参与判断。
 */
internal fun likelyDuplicateNoticeText(candidate: CaptureCandidate): String? =
    when (candidate.reason) {
        CaptureCandidate.REASON_LIKELY_DUPLICATE -> {
            val existingId = candidate.matchedTransactionId?.takeIf { it > 0L }
            if (existingId != null) {
                tr("疑似与账本里已有的一笔重复，请核对后再决定（已有记录 #%d）").format(existingId)
            } else {
                tr("疑似与账本里已有的一笔重复，请核对后再决定")
            }
        }
        CaptureCandidate.REASON_SAME_IMAGE_REPEAT ->
            tr("同一张截图里有金额、商户相同的记录，请核对是否重复")
        else -> null
    }

/**
 * 忽略之后的限时撤销条。倒计时不能只靠组合重组：这里每 200ms 读一次时钟，
 * 归零后通知 ViewModel 收回入口，超时就真的没有“撤销”可点了。
 */
@Composable
private fun CaptureUndoRow(
    offer: CaptureIgnoreUndo.Offer,
    restoring: Boolean,
    onUndo: () -> Unit,
    onExpired: () -> Unit,
) {
    var remainingMs by remember(offer.candidate.candidateId, offer.ignoredAtMs) {
        mutableStateOf(offer.remainingMs(SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(offer.candidate.candidateId, offer.ignoredAtMs) {
        while (true) {
            remainingMs = offer.remainingMs(SystemClock.elapsedRealtime())
            if (remainingMs <= 0L) {
                onExpired()
                break
            }
            delay(200L)
        }
    }
    val seconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = tr("已忽略，%d 秒内可撤销").format(seconds),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUndo, enabled = !restoring) { Text(tr("撤销")) }
        }
    }
}

/** “已忽略的截图”里的一行：可恢复为待确认或彻底删除，不提供直接入账入口。 */
@Composable
internal fun IgnoredCandidateRow(
    candidate: CaptureCandidate,
    restoring: Boolean,
    onRestore: () -> Unit,
    onDeleteConfirmed: () -> Unit,
    onOpenPreview: (() -> Unit)? = null,
) {
    var confirmingDelete by remember(candidate, restoring) { mutableStateOf(false) }
    if (confirmingDelete && !restoring) {
        QingConfirmationSheet(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(tr("永久删除这条已忽略记录？")) },
            text = {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    .format(Date(CaptureReviewMapping.transactionTime(candidate)))
                Text(
                    captureAmountLabel(candidate) + " · " + time + "\n" +
                        tr("删除后无法恢复到待确认，已入账的账单不受影响。"),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (confirmingDelete && !restoring) {
                        confirmingDelete = false
                        onDeleteConfirmed()
                    }
                }) { Text(tr("永久删除"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text(tr("取消")) }
            },
        )
    }
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, candidate.screenshotPath) {
        value = candidate.screenshotPath?.let { path ->
            withContext(Dispatchers.IO) {
                val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeFile(path, options)?.asImageBitmap()
            }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val image = thumbnail
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = tr("扫描截图"),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (onOpenPreview != null) Modifier.clickable(onClick = onOpenPreview)
                                else Modifier,
                            ),
                    )
                } else {
                    CategoryIcon(
                        categoryKey = CaptureReviewMapping.defaultCategoryKey(candidate),
                        size = 48.dp,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = captureAmountLabel(candidate),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val merchant = candidate.merchantCandidates.firstOrNull().orEmpty()
                    if (merchant.isNotBlank()) {
                        Text(
                            text = merchant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                            .format(Date(CaptureReviewMapping.transactionTime(candidate))),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { confirmingDelete = true }, enabled = !restoring) {
                    Text(
                        text = tr("删除"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                TextButton(onClick = onRestore, enabled = !restoring) {
                    Text(tr("恢复为待确认"))
                }
            }
        }
    }
}

/** 方向未知时只显示 ¥：不把待确认的交易先写成支出。 */
private fun captureAmountLabel(candidate: CaptureCandidate): String {
    val cents = candidate.amountCents ?: return tr("金额待补")
    val unknown = candidate.direction == CaptureCandidate.DIRECTION_UNKNOWN &&
        candidate.kind != CaptureCandidate.KIND_REFUND
    val income = candidate.kind == CaptureCandidate.KIND_REFUND ||
        candidate.direction == CaptureCandidate.DIRECTION_INCOME
    val sign = when {
        unknown -> ""
        income -> "+"
        else -> "−"
    }
    val currency = candidate.transactionCurrency?.takeIf { it != "CNY" }?.let { "$it " } ?: "¥"
    return sign + currency + java.math.BigDecimal.valueOf(cents, 2).toPlainString()
}
