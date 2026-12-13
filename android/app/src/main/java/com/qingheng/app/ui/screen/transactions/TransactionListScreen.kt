package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.ui.motion.JourneyFold

import androidx.compose.ui.geometry.Rect
import androidx.compose.material3.SnackbarResult

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.runtime.saveable.rememberSaveable
import com.qingheng.app.ui.navigation.qingLedgerContainer
import com.qingheng.app.ui.components.rememberQingTitleCollapseState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import com.qingheng.app.ui.theme.qingScrollToItem
import com.qingheng.app.ui.theme.rememberReduceMotion

import com.qingheng.app.ui.components.QingConfirmationSheet

import com.qingheng.app.ui.components.QingLargeTitle

import com.qingheng.app.ui.components.LocalQingChromeOverlap

import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.qingColors
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.budget.BudgetSettings
import com.qingheng.app.ui.theme.QingAmountIncome
import com.qingheng.app.ui.theme.QingAmountExpense
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.ledger.isLedgerTotalsCandidate
import com.qingheng.app.data.ledger.ledgerTotals
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.CalendarDateText
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CaptureConnectionState
import com.qingheng.app.notification.CaptureHealth
import com.qingheng.app.notification.CaptureReviewOpenRequest
import com.qingheng.app.notification.KeepAliveService
import com.qingheng.app.notification.NotificationListenerHelper
import com.qingheng.app.sync.SyncCredentialState
import com.qingheng.app.sync.SyncCredentialStore
import com.qingheng.app.sync.SyncResultCode
import com.qingheng.app.sync.TransactionSyncWorker
import com.qingheng.app.sync.readPendingCounts
import com.qingheng.app.ui.components.AutomationSetupPrompt
import com.qingheng.app.ui.components.CategoryFilterSheet
import com.qingheng.app.ui.components.CategoryFilterTotal
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.components.LedgerEmptyState
import com.qingheng.app.ui.components.LedgerFilterChip
import com.qingheng.app.ui.components.LedgerFilterRow
import com.qingheng.app.ui.components.MerchantAvatar
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.MonthlySummaryCard
import com.qingheng.app.ui.components.QuickEntryHintPrefs
import com.qingheng.app.ui.components.QuickEntryRule
import com.qingheng.app.ui.components.StatusChip
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.components.VoiceFab
import com.qingheng.app.capture.screenshot.ScreenshotImportActivity
import com.qingheng.app.ui.components.VoiceHintBubble
import com.qingheng.app.ui.components.AutoSizeAmountText
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.screen.capture.CaptureReviewCard
import com.qingheng.app.ui.screen.capture.CaptureReviewDialog
import com.qingheng.app.ui.screen.capture.captureBookingText
import com.qingheng.app.ui.screen.capture.CaptureReviewViewModel
import com.qingheng.app.ui.screen.stats.AccountNormalization
import com.qingheng.app.ui.screen.stats.StatsLedgerDrilldown
import com.qingheng.app.ui.screen.stats.StatsPeriod
import com.qingheng.app.ui.components.SiteUpdateBanner
import com.qingheng.app.ui.components.rememberUpdateInstallController
import com.qingheng.app.ui.theme.LocalQingSemanticColors
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.update.SiteUpdateCoordinator
import com.qingheng.app.update.SiteUpdatePolicy
import com.qingheng.app.update.asCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class LedgerStatus(
    val captureText: String,
    val captureTone: StatusTone,
    val captureIcon: ImageVector,
    val syncText: String,
    val syncTone: StatusTone,
    val syncIcon: ImageVector,
)

@Composable
fun TransactionListScreen(
    viewModel: TransactionViewModel = hiltViewModel(),
    captureReviewViewModel: CaptureReviewViewModel = hiltViewModel(),
    onOpenBillImport: () -> Unit = {},
    // 待确认通知点开后要聚焦的那一笔；消费后由外层置空。
    reviewFocusRequest: CaptureReviewOpenRequest? = null,
    onReviewFocusConsumed: () -> Unit = {},
    onOpenDetail: (Long) -> Unit = {},
    onLedgerDetail: ((Long, Rect?) -> Unit)? = null,
    returnedLedgerDetail: Pair<Long, Int>? = null,
    // 账单页「发现新版本」横幅的「查看」：跳到设置页关于与更新卡片。
    onOpenUpdateSettings: () -> Unit = {},
    // 长按 FAB 达到录音阈值的落点由外部注入：RootNavigation 立刻打开录音面板并开始录音。
    // 账单页本身不碰麦克风、不写库；点按 + 打开手动新建面板。
    onVoiceEntry: () -> Unit = {},
    // 开录后按住时滑走取消：面板和引擎都在 RootNavigation 那层。
    onVoiceCancelled: () -> Unit = {},
    // 录音会话进行中：把 FAB 按住动作禁用，避免同一时刻开两个会话。
    voiceBusy: Boolean = false,
    // 语音面板确认交付的文本。非 null 就打开新建表单并预填。
    voiceRequest: VoiceEntryRequest? = null,
    onVoiceRequestConsumed: () -> Unit = {},
    openManualEntry: Boolean = false,
    onManualEntryConsumed: () -> Unit = {},
    onContentIdleChanged: (Boolean) -> Unit = {},
) {
    val ui by viewModel.ledgerUiState.collectAsStateWithLifecycle()
    val filters by viewModel.ledgerFilterUiState.collectAsStateWithLifecycle()
    val ledgerRows = ui.rows
    val transactions = ledgerRows.transactions
    val ledgerLoadState = ui.load
    val allTransactions = ui.allTransactions
    val captureReview by captureReviewViewModel.state.collectAsStateWithLifecycle()
    val periodExpense = ui.expense
    val periodIncome = ui.income
    val searchQuery = filters.query
    val typeFilter = filters.type
    val categoryFilter = filters.category
    val accountFilter = filters.account
    val merchantFilter = filters.merchant
    val tagFilters = filters.tags
    val activeTagNames by viewModel.activeTagNames.collectAsStateWithLifecycle()
    val activeTags by viewModel.activeTags.collectAsStateWithLifecycle()
    val dateRangeFilter = filters.dateRange
    val timeFilter = filters.time
    val budgetMonth = filters.month
    val budgetContext = LocalContext.current.applicationContext
    val heroMonth = if (timeFilter == LedgerTimeFilter.ALL) BudgetMonth.currentKey() else budgetMonth
    val budgetFlow = remember(budgetContext, heroMonth) { BudgetPreferences(budgetContext).observe(heroMonth) }
    val monthlyBudget by budgetFlow.collectAsStateWithLifecycle(initialValue = BudgetSettings())
    val periodTransactions = ui.periodTransactions
    val hasAnyTransactions = ui.allTransactions.isNotEmpty()
    val duplicateCandidates = ui.reviews

    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    // 新建表单顶部「一句话记账」的预填：语音 Final 或空（点 FAB 手填）。
    var addDialogQuickEntry by rememberSaveable { mutableStateOf("") }
    var addDialogDiagnosticAttemptId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCaptureReview by remember { mutableStateOf(false) }
    // 通知带来的聚焦请求留在本地：外层消费后会把参数置空，弹窗仍要记得聚焦哪一笔。
    var dialogReviewFocus by remember { mutableStateOf<CaptureReviewOpenRequest?>(null) }
    LaunchedEffect(reviewFocusRequest) {
        val request = reviewFocusRequest ?: return@LaunchedEffect
        captureReviewViewModel.refresh()
        captureReviewViewModel.showIgnored(false)
        dialogReviewFocus = request
        showCaptureReview = true
        onReviewFocusConsumed()
    }
    var showCategorySheet by remember { mutableStateOf(false) }
    var showDateRangeSheet by remember { mutableStateOf(false) }
    var showMerchantSheet by remember { mutableStateOf(false) }
    var showTagSheet by remember { mutableStateOf(false) }
    var recentMerchants by remember { mutableStateOf<List<String>>(emptyList()) }
    var showVoiceHint by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TransactionEntity?>(null) }
    var duplicateListExpanded by remember { mutableStateOf(false) }
    var statusRefresh by remember { mutableIntStateOf(0) }
    var statusExpanded by rememberSaveable { mutableStateOf(false) }
    var saveRequestSequence by remember { mutableIntStateOf(0) }
    var latestFeedbackSaveSequence by remember { mutableIntStateOf(0) }
    var scrollTargetTransactionId by remember { mutableStateOf<Long?>(null) }
    var highlightedTransactionId by remember { mutableStateOf<Long?>(null) }
    var siteUpdateBanner by remember {
        mutableStateOf<SiteUpdatePolicy.BannerState?>(null)
    }
    var updateBannerRefresh by remember { mutableIntStateOf(0) }
    val updateInstall = rememberUpdateInstallController()
    val listState = rememberLazyListState()
    var highestObservedId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(allTransactions, ledgerLoadState) {
        if (ledgerLoadState != LedgerLoadState.READY) return@LaunchedEffect
        val newest = allTransactions.maxByOrNull { it.id }
        val previous = highestObservedId
        highestObservedId = maxOf(previous ?: 0L, newest?.id ?: 0L)
        if (newest != null && previous != null && newest.id > previous &&
            newest.source in setOf("ALIPAY", "WECHAT", "BANK_SMS") &&
            !newest.syncDeleted && newest.duplicateOfId == null &&
            System.currentTimeMillis() - (newest.captureObservedAtMs ?: newest.timestamp) in 0L..120_000L &&
            scrollTargetTransactionId == null && highlightedTransactionId == null
        ) {
            // Let the new snapshot lay out before checking whether the row is on screen.
            delay(48)
            if (listState.layoutInfo.visibleItemsInfo.any { it.key == "transaction:${newest.id}" }) {
                highlightedTransactionId = newest.id
                delay(1_400)
                if (highlightedTransactionId == newest.id) highlightedTransactionId = null
            }
        }
    }
    val titleCollapse = rememberQingTitleCollapseState(listState)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val contentIdle = ledgerLoadState == LedgerLoadState.READY &&
        !showAddDialog && !showCaptureReview && !showCategorySheet && !showDateRangeSheet &&
        !showMerchantSheet && !showTagSheet && pendingDelete == null &&
        searchQuery.isBlank() && !listState.isScrollInProgress
    DisposableEffect(contentIdle) {
        onContentIdleChanged(contentIdle)
        onDispose { onContentIdleChanged(false) }
    }

    val captureHandoff = captureReview.ledgerFeedback
    val captureHandoffText = captureHandoff?.let { captureBookingText(it.booking.kind) }
    val captureViewLabel = tr("查看这笔")
    LaunchedEffect(showCaptureReview, captureHandoff?.sequence, ledgerLoadState) {
        val feedback = captureHandoff ?: return@LaunchedEffect
        val message = captureHandoffText ?: return@LaunchedEffect
        if (showCaptureReview || ledgerLoadState != LedgerLoadState.READY) return@LaunchedEffect
        val id = feedback.booking.transactionId
        // Give Room and the lazy list time to observe the committed row. Never
        // scroll or mutate a user's filters merely because review was closed.
        delay(50)
        val onScreen = id != null && listState.layoutInfo.visibleItemsInfo.any { it.key == "transaction:$id" }
        if (onScreen) highlightedTransactionId = id
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val outcome = snackbarHostState.showSnackbar(
                message,
                actionLabel = captureViewLabel.takeIf { id != null },
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (outcome == SnackbarResult.ActionPerformed && id != null) onOpenDetail(id)
        }
        captureReviewViewModel.acknowledgeLedgerFeedback(feedback.sequence)
    }

    LaunchedEffect(duplicateCandidates.isEmpty()) {
        if (duplicateCandidates.isEmpty()) duplicateListExpanded = false
    }
    LaunchedEffect(openManualEntry) {
        if (!openManualEntry) return@LaunchedEffect
        addDialogQuickEntry = ""
        addDialogDiagnosticAttemptId = null
        showAddDialog = true
        onManualEntryConsumed()
    }
    // 语音面板交回 Final 文本：打开新建表单并预填。文本为 null（没听清）也开表单，
    // 只是不预填——比让用户重来一次长按更快。
    LaunchedEffect(voiceRequest) {
        val request = voiceRequest ?: return@LaunchedEffect
        addDialogQuickEntry = request.text.orEmpty()
        addDialogDiagnosticAttemptId = request.diagnosticAttemptId
        showAddDialog = true
        onVoiceRequestConsumed()
    }
    // The merchant sheet reads history only while it is open; a failed read
    // leaves the free-text field usable instead of blocking the filter.
    LaunchedEffect(showMerchantSheet) {
        if (showMerchantSheet) {
            recentMerchants = runCatching { viewModel.recentMerchants() }.getOrDefault(emptyList())
        }
    }

    val context = LocalContext.current
    // 首次进账单页的「长按 + 开始说话」气泡：看过一次就写 seen，之后不再出现。
    val dismissVoiceHint: () -> Unit = {
        if (showVoiceHint) {
            showVoiceHint = false
            QuickEntryHintPrefs.markVoiceHintSeen(context)
        }
    }
    LaunchedEffect(Unit) {
        if (!QuickEntryHintPrefs.shouldShowVoiceHint(context)) return@LaunchedEffect
        showVoiceHint = true
        delay(QuickEntryRule.HINT_VISIBLE_MS)
        if (showVoiceHint) {
            showVoiceHint = false
            QuickEntryHintPrefs.markVoiceHintSeen(context)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationListenerEnabled by remember {
        mutableStateOf(NotificationListenerHelper.isEnabled(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationListenerEnabled = NotificationListenerHelper.isEnabled(context)
                statusRefresh++
                updateBannerRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 冷启动或切回前台时静默检查更新：5 分钟短防抖，不转圈、不阻塞 UI。
    // 测试包不联网，只按「预览更新提醒」开关渲染样例横幅。
    LaunchedEffect(updateBannerRefresh, context) {
        val packageName = context.packageName
        if (!SiteUpdatePolicy.canShowBanner(packageName)) {
            siteUpdateBanner = null
            return@LaunchedEffect
        }
        if (SiteUpdatePolicy.isOfficialPackage(packageName)) {
            withContext(Dispatchers.IO) {
                SiteUpdateCoordinator.refreshIfDue(context)
                val cached = SiteUpdateCoordinator.cachedManifest(context)
                com.qingheng.app.update.UpdateInstallFlow.cleanupObsoleteApks(
                    context,
                    keepFileName = cached?.let { com.qingheng.app.update.UpdateUrlPolicy.fileNameOf(it.apkUrl) },
                )
            }
        }
        siteUpdateBanner = withContext(Dispatchers.IO) {
            SiteUpdateCoordinator.bannerFor(context)
        }
        if (SiteUpdatePolicy.isOfficialPackage(packageName) && updateInstall.dialogState == null) {
            val readyManifest = withContext(Dispatchers.IO) {
                val manifest = SiteUpdateCoordinator.cachedManifest(context)
                if (manifest != null &&
                    SiteUpdateCoordinator.shouldAutoPromptReady(manifest.versionCode) &&
                    com.qingheng.app.update.UpdateInstallFlow.verifiedDownload(
                        context,
                        manifest.asCheckResult(),
                    ) != null
                ) {
                    manifest
                } else {
                    null
                }
            }
            if (readyManifest != null) {
                SiteUpdateCoordinator.markAutoPromptedReady(readyManifest.versionCode)
                updateInstall.open(readyManifest.asCheckResult())
            }
        }
    }

    val status by produceState(
        initialValue = readLedgerStatus(context),
        context,
        statusRefresh,
    ) {
        while (true) {
            value = readLedgerStatus(context)
            captureReviewViewModel.refresh()
            delay(30_000)
        }
    }

    val noChips = searchQuery.isBlank() &&
        typeFilter == null &&
        categoryFilter == null &&
        accountFilter == null &&
        merchantFilter == null &&
        tagFilters.isEmpty() &&
        dateRangeFilter == null &&
        timeFilter == LedgerTimeFilter.ALL
    val filterActive = !noChips
    // Category filter sheet is two-level: parent totals include their children,
    // exactly like the stats donut and a parent selection in the ledger.
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val allCatalogCategories by categoryCatalog.categories.collectAsState()
    val activeCatalogCategories = remember(allCatalogCategories) {
        allCatalogCategories.filter { !it.isDeleted }
    }
    // Category keys are not limited to the local catalog: a transaction synced
    // from another device may reference a custom category this device has not
    // imported yet. CategoryHierarchy.filterKeysFor intentionally matches such
    // keys exactly, so never clear a selection just because it is not in the
    // active catalog — that would silently widen the ledger. A deleted local
    // category also stays selectable so its historical rows remain reachable.
    val categoryTotals = if (showCategorySheet) remember(periodTransactions, typeFilter, activeCatalogCategories) {
        val ownTotals = periodTransactions
            .filter { transaction ->
                transaction.isLedgerTotalsCandidate() &&
                    (typeFilter == null || transaction.type == typeFilter!!.name) &&
                    (typeFilter != TransactionType.EXPENSE || transaction.category != "TRANSFER")
            }
            .groupBy { it.category }
            .mapValues { (_, list) ->
                CategoryFilterTotal(
                    count = list.size,
                    amountCents = list.sumOf { it.amountCents },
                )
            }
        ownTotals + CategoryHierarchy.topLevel(activeCatalogCategories).associate { parent ->
            val children = CategoryHierarchy.childrenOf(activeCatalogCategories, parent.id)
            val own = ownTotals[parent.id]
            val childTotals = children.mapNotNull { ownTotals[it.id] }
            parent.id to CategoryFilterTotal(
                count = (own?.count ?: 0) + childTotals.sumOf { it.count },
                amountCents = (own?.amountCents ?: 0L) + childTotals.sumOf { it.amountCents },
            )
        }
    } else emptyMap()
    val visibleDayGroups = ledgerRows.groups
    val defaultMonthHero = timeFilter == LedgerTimeFilter.ALL && dateRangeFilter == null
    val currentMonthTotals by androidx.compose.runtime.key(heroMonth) {
        produceState<Pair<Long, Long>?>(null, allTransactions, heroMonth) {
            value = withContext(Dispatchers.Default) {
                val (start, end) = BudgetMonth.range(heroMonth)
                val items = allTransactions.filter { !it.syncDeleted && it.timestamp >= start && it.timestamp < end }
                items.ledgerTotals().let { it.expenseCents to it.incomeCents }
            }
        }
    }
    val hasCaptureReviewSection = captureReview.pending.isNotEmpty() ||
                (captureReview.ignored.isNotEmpty() && !captureReview.ignoredBannerDismissed) ||
                captureReview.storageWarningKinds.isNotEmpty() ||
                captureReview.intakeFailureNotice != null
    val headerLayout = ledgerHeaderLayout(
        showStatusRow = status.captureTone != StatusTone.POSITIVE ||
            status.syncTone != StatusTone.POSITIVE,
        hasSiteUpdateBanner = siteUpdateBanner != null,
        hasCaptureReviewSection = hasCaptureReviewSection,
    )
    val duplicatesIndex = headerLayout.duplicatesIndex
    val dayGroupsStartIndex = headerLayout.dayGroupsStartIndex(duplicateCandidates.isNotEmpty())
    val reduceMotion = rememberReduceMotion()

    LaunchedEffect(scrollTargetTransactionId, visibleDayGroups, ledgerLoadState, dayGroupsStartIndex) {
        val targetId = scrollTargetTransactionId ?: return@LaunchedEffect
        if (ledgerLoadState != LedgerLoadState.READY) return@LaunchedEffect
        val targetIndex = ledgerLazyRowIndex(visibleDayGroups.map { it.value.map { row -> row.id } }, targetId, dayGroupsStartIndex)
        if (targetIndex != null) {
            // A far-away record should not animate through dozens of days.
            if (kotlin.math.abs(listState.firstVisibleItemIndex - targetIndex) > 20) {
                listState.scrollToItem(targetIndex)
            } else {
                listState.qingScrollToItem(targetIndex, reduceMotion)
            }
        }
    }

    // pointerInput 只会创建一次：用 rememberUpdatedState 保证按下时调用最新的收起逻辑。
    val latestDismissVoiceHint by rememberUpdatedState(dismissVoiceHint)

    Scaffold(
        // 气泡不用遮罩，但任何一次按下都收起它：Initial 阶段只观察、不消费，
        // 这一下点击照样落到下面的列表和 FAB 上。
        modifier = Modifier.nestedScroll(titleCollapse.connection).pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                latestDismissVoiceHint()
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            QingLargeTitle(title = tr("清衡"), state = titleCollapse, actionWidth = 96, actions = {
                    IconButton(onClick = {
                        when {
                            duplicateCandidates.isNotEmpty() -> {
                                scope.launch { listState.qingScrollToItem(duplicatesIndex, reduceMotion) }
                            }
                            captureReview.pending.isNotEmpty() -> {
                                captureReviewViewModel.refresh()
                                captureReviewViewModel.showIgnored(false)
                                showCaptureReview = true
                            }
                            captureReview.ignored.isNotEmpty() -> {
                                captureReviewViewModel.refresh()
                                captureReviewViewModel.showIgnored(true)
                                showCaptureReview = true
                            }
                            else -> openAppNotificationSettings(context)
                        }
                    }) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsNone,
                            contentDescription = when {
                                duplicateCandidates.isNotEmpty() || captureReview.pending.isNotEmpty() -> tr("待确认提醒")
                                captureReview.ignored.isNotEmpty() -> tr("已忽略的截图")
                                else -> tr("通知设置")
                            },
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = onOpenBillImport) {
                        Icon(
                            imageVector = Icons.Outlined.FileDownload,
                            contentDescription = tr("导入账单"),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
            })
        },
        floatingActionButton = {
            // 气泡压在 FAB 上方，但不能把 FAB 顶走：FAB 始终贴右，气泡往左上展开。
            Layout(
                modifier = Modifier.padding(bottom = LocalQingChromeOverlap.current),
                content = {
                    VoiceFab(
                        onTap = {
                            addDialogQuickEntry = ""
                            addDialogDiagnosticAttemptId = null
                            showAddDialog = true
                        },
                        onDoubleTap = {
                            dismissVoiceHint()
                            runCatching {
                                context.startActivity(ScreenshotImportActivity.intent(context))
                            }.onFailure {
                                android.widget.Toast.makeText(
                                    context, tr("无法打开截图导入"), android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        // 达到长按阈值：立刻打开面板并开始录音（不等松手）。
                        onLongPressStart = {
                            dismissVoiceHint()
                            onVoiceEntry()
                        },
                        // 开录后仍按住时滑走：取消本次并关面板，不填表。
                        // 面板已经打开后，手指事件会被底部面板窗口接管；
                        // 此时不能再把「事件中断」当滑出取消，否则一开录就被取消。
                        onAbort = { if (!voiceBusy) onVoiceCancelled() },
                        // 录音会话进行中（面板开着）禁用新的按压：不能开第二个会话。
                        enabled = !voiceBusy,
                    )
                    if (showVoiceHint) {
                        VoiceHintBubble(
                            text = tr("点一下记一笔 · 双击导截图 · 长按说话记账"),
                            onDismiss = dismissVoiceHint,
                        )
                    }
                },
            ) { measurables, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val fab = measurables.first().measure(loose)
                val bubble = measurables.getOrNull(1)?.measure(loose)
                val gap = 8.dp.roundToPx()
                val width = maxOf(fab.width, bubble?.width ?: 0)
                val height = fab.height + (bubble?.let { it.height + gap } ?: 0)
                layout(width, height) {
                    fab.placeRelative(width - fab.width, height - fab.height)
                    bubble?.placeRelative(width - bubble.width, 0)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.padding(bottom = LocalQingChromeOverlap.current)) },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp + LocalQingChromeOverlap.current),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            // One source for "what renders" and "where the day groups start":
            // the loop below walks exactly the keys the scroll indices counted.
            val headerContents: Map<String, @Composable LazyItemScope.() -> Unit> = mapOf(
                "period" to {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tr("全部账单"),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                    }
                },
                "summary" to {
                    if (ledgerLoadState == LedgerLoadState.READY && (!defaultMonthHero || currentMonthTotals != null)) {
                        MonthlySummaryCard(
                            expenseCents = if (defaultMonthHero) (currentMonthTotals?.first ?: 0L) else periodExpense,
                            incomeCents = if (defaultMonthHero) (currentMonthTotals?.second ?: 0L) else periodIncome,
                            monthly = defaultMonthHero ||
                                (timeFilter == LedgerTimeFilter.MONTH && dateRangeFilter == null),
                            budgetCents = monthlyBudget.monthlyTotalCents,
                            animateExpense = searchQuery.isBlank(),
                            expenseContext = listOf(
                                timeFilter,
                                budgetMonth,
                                typeFilter,
                                categoryFilter,
                                accountFilter,
                                merchantFilter,
                                dateRangeFilter,
                            ),
                        )
                    } else {
                        LoadingMonthlySummaryCard()
                    }
                },
                "status" to {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().clickable { statusExpanded = !statusExpanded }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tr("采集与同步状态"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(status.captureText, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(if (statusExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                contentDescription = if (statusExpanded) tr("收起") else tr("展开"),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        JourneyFold(statusExpanded) { Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier.clickable {
                                if (!notificationListenerEnabled) {
                                    NotificationListenerHelper.openSettings(context)
                                } else {
                                    NotificationListenerHelper.requestRebind(context)
                                    statusRefresh++
                                }
                            },
                        ) {
                            StatusChip(
                                text = status.captureText,
                                tone = status.captureTone,
                                icon = status.captureIcon,
                            )
                        }
                        StatusChip(
                            text = status.syncText,
                            tone = status.syncTone,
                            icon = status.syncIcon,
                        )
                        if (duplicateCandidates.isNotEmpty()) {
                            Box(
                                modifier = Modifier.clickable {
                                    scope.launch { listState.qingScrollToItem(duplicatesIndex, reduceMotion) }
                                },
                            ) {
                                StatusChip(
                                    text = tr("待确认重复 ") + duplicateCandidates.size,
                                    tone = StatusTone.WARNING,
                                    icon = Icons.Outlined.ErrorOutline,
                                )
                            }
                        }
                    } }
                    }
                },
                "site_update_banner" to {
                    val banner = siteUpdateBanner
                    if (banner != null) {
                        SiteUpdateBanner(
                            versionName = banner.versionName,
                            summaryNote = banner.summaryNote,
                            onUpdateNow = {
                                if (banner.isPreview || !SiteUpdatePolicy.canAutoDownload(context.packageName)) {
                                    onOpenUpdateSettings()
                                } else {
                                    scope.launch {
                                        val manifest = withContext(Dispatchers.IO) {
                                            SiteUpdateCoordinator.cachedManifest(context)
                                        }
                                        if (manifest != null) {
                                            updateInstall.open(manifest.asCheckResult())
                                        } else {
                                            onOpenUpdateSettings()
                                        }
                                    }
                                }
                            },
                            onRemindLater = {
                                SiteUpdateCoordinator.remindLater(banner.versionCode)
                                siteUpdateBanner = null
                            },
                            onDismissForever = {
                                SiteUpdateCoordinator.dismissBanner(context, banner.versionCode)
                                siteUpdateBanner = null
                            },
                        )
                    }
                },
                "capture_review" to {
                    CaptureReviewCard(
                        count = captureReview.pending.size,
                        ignoredCount = captureReview.ignored.size,
                        storageWarningKinds = captureReview.storageWarningKinds,
                        intakeFailureNotice = captureReview.intakeFailureNotice,
                        onOpen = {
                            captureReviewViewModel.refresh()
                            captureReviewViewModel.showIgnored(captureReview.pending.isEmpty() && captureReview.ignored.isNotEmpty())
                            showCaptureReview = true
                        },
                        onDismissIgnored = captureReviewViewModel::dismissIgnoredBanner,
                        onAcknowledgeStorageWarning = captureReviewViewModel::acknowledgeStorageWarning,
                        onAcknowledgeIntakeFailure = captureReviewViewModel::acknowledgeIntakeFailureNotice,
                    )
                },
                "search" to {
                    TransactionSearchBar(
                        query = searchQuery,
                        onQueryChange = viewModel::setSearchQuery,
                    )
                },
                "filters" to {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 单行筛选：全部 / 支出 / 收入 / 商户 / 分类 / 标签，随后是
                        // 已有的账户、日期筛选。任何屏宽都不换行，放不下就横向滚动。
                        LedgerFilterRow(modifier = Modifier.fillMaxWidth()) {
                            LedgerFilterChip(
                                label = tr("全部"),
                                selected = typeFilter == null,
                                onClick = { viewModel.setTypeFilter(null) },
                            )
                            LedgerFilterChip(
                                label = tr("支出"),
                                selected = typeFilter == TransactionType.EXPENSE,
                                onClick = {
                                    viewModel.setTypeFilter(
                                        if (typeFilter == TransactionType.EXPENSE) null
                                        else TransactionType.EXPENSE
                                    )
                                },
                            )
                            LedgerFilterChip(
                                label = tr("收入"),
                                selected = typeFilter == TransactionType.INCOME,
                                onClick = {
                                    viewModel.setTypeFilter(
                                        if (typeFilter == TransactionType.INCOME) null
                                        else TransactionType.INCOME
                                    )
                                },
                            )
                            // Date range and merchant are their own dimensions: they
                            // stack with category/type/account instead of replacing them.
                            // Tapping an active chip reopens its sheet, where the same
                            // dimension can be cleared without touching the others.
                            LedgerFilterChip(
                                label = merchantFilter ?: tr("商户"),
                                selected = merchantFilter != null,
                                onClick = { showMerchantSheet = true },
                            )
                            LedgerFilterChip(
                                label = categoryFilter?.let { tr(categoryDisplayName(it)) } ?: tr("分类"),
                                selected = categoryFilter != null,
                                onClick = { showCategorySheet = true },
                            )
                            LedgerFilterChip(
                                label = when (tagFilters.size) {
                                    0 -> tr("标签")
                                    1 -> "#" + tagFilters.first()
                                    else -> tr("标签 · %d").format(tagFilters.size)
                                },
                                selected = tagFilters.isNotEmpty(),
                                onClick = { showTagSheet = true },
                            )
                            accountFilter?.let { activeAccount ->
                                LedgerFilterChip(
                                    label = accountFilterLabel(activeAccount),
                                    selected = true,
                                    leadingIcon = Icons.Default.Close,
                                    onClick = {
                                        viewModel.setAccountFilter(null)
                                    },
                                )
                            }
                            LedgerFilterChip(
                                label = dateRangeFilter?.let(::dateRangeChipLabel) ?: tr("日期"),
                                selected = dateRangeFilter != null,
                                onClick = { showDateRangeSheet = true },
                            )
                            if (filterActive) {
                                LedgerFilterChip(
                                    label = tr("清空"),
                                    selected = false,
                                    onClick = {
                                        viewModel.clearFilters()
                                    },
                                )
                            }
                        }
                    }
                },
            )
            headerLayout.keys.forEach { key ->
                ledgerSectionItem(key = key) {
                    headerContents.getValue(key).invoke(this)
                }
            }

            if (duplicateCandidates.isNotEmpty()) {
                ledgerSectionItem(key = "duplicates") {
                    DuplicateReviewCard(
                        candidates = duplicateCandidates,
                        expanded = duplicateListExpanded,
                        onToggleExpanded = { duplicateListExpanded = !duplicateListExpanded },
                        onMerge = viewModel::mergeDuplicate,
                        onKeepBoth = viewModel::keepBoth,
                        onDeleteNew = { pendingDelete = it },
                    )
                }
            }

            if (ledgerLoadState != LedgerLoadState.READY) {
                ledgerSectionItem(key = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            } else if (transactions.isEmpty()) {
                ledgerSectionItem(key = "empty") {
                    LedgerEmptyState(
                        filterActive = filterActive,
                        hasAnyTransactions = hasAnyTransactions,
                        onClearFilters = {
                            viewModel.clearFilters()
                        },
                        onShowAll = {
                            viewModel.showAll()
                        },
                    )
                }
            } else {
                visibleDayGroups.forEach { (dayKey, dayItems) ->
                    item(key = dayKey, contentType = "dayHeader") {
                        Column {
                        val valid = remember(dayItems) { dayItems.filter {
                            it.currency == "CNY" &&
                                it.duplicateOfId == null &&
                                it.remoteReviewStatus !in ReviewStatus.NOT_COUNTED_IN_BUDGET
                        } }
                        val (expense, income) = remember(valid) {
                            valid.filter { it.type == "EXPENSE" && it.category != "TRANSFER" }.sumOf { it.amountCents } to
                                valid.filter { it.type == "INCOME" }.sumOf { it.amountCents }
                        }
                        val foreignOnly = remember(valid, dayItems) { valid.isEmpty() && dayItems.any { it.currency != "CNY" } }
                        TransactionDayHeader(
                            label = dayLabel(dayKey),
                            count = valid.size,
                            expenseCents = expense,
                            incomeCents = income,
                            hasForeignOnly = foreignOnly,
                            excludedCount = dayItems.size - valid.size,
                        )
                            Spacer(Modifier.height(2.dp))
                        }
                    }
                    items(dayItems.size, key = { index -> "transaction:"+dayItems[index].id },
                        contentType = { "transaction" }) { index ->
                        val transaction = dayItems[index]
                        val model = ledgerRows.presentations[transaction.id] ?: remember(transaction) {
                            LedgerRowUiModel.from(transaction, timeOnlyFormat.format(Date(transaction.timestamp)))
                        }
                        LedgerDayCardRow(
                            model = model,
                            first = index == 0,
                            last = index == dayItems.lastIndex,
                            scrollTargetTransactionId = scrollTargetTransactionId,
                            highlightedTransactionId = highlightedTransactionId,
                            onScrollTargetReached = { id ->
                                if (scrollTargetTransactionId == id) {
                                    scrollTargetTransactionId = null
                                    highlightedTransactionId = id
                                }
                            },
                            onHighlightFinished = { id ->
                                if (highlightedTransactionId == id) highlightedTransactionId = null
                            },
                            returnPulse = returnedLedgerDetail?.takeIf { it.first == transaction.id }?.second ?: 0,
                            onAvatarPosition = onLedgerDetail?.let { open -> { bounds -> open(transaction.id, bounds) } },
                            onClick = { if (onLedgerDetail == null) onOpenDetail(transaction.id) },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        QingConfirmationSheet(
            onDismissRequest = { pendingDelete = null },
            title = { Text(tr("删除这笔交易？")) },
            text = {
                Text(
                    tr("删除将在电脑或 VPS 在线后双向同步；其他设备也会删除该笔交易。若只是误识别或退款，建议在网站标记为不计入或退款。")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(entry) { message ->
                        scope.launch { snackbarHostState.showSnackbar(tr(message)) }
                    }
                    pendingDelete = null
                }) {
                    Text(tr("确认删除"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(tr("取消")) }
            },
        )
    }

    updateInstall.Dialog()

    if (showCaptureReview) {
        CaptureReviewDialog(
            onDismiss = {
                showCaptureReview = false
                // 本次通知的聚焦只对这次打开有效，别在下次从横幅进入时重放。
                dialogReviewFocus = null
            },
            focusRequest = dialogReviewFocus,
            viewModel = captureReviewViewModel,
            onViewBooking = { feedback ->
                feedback.booking.transactionId?.let { id ->
                    captureReviewViewModel.acknowledgeLedgerFeedback(feedback.sequence)
                    showCaptureReview = false
                    dialogReviewFocus = null
                    onOpenDetail(id)
                }
            },
        )
    }

    if (showAddDialog) {
        AddTransactionDialog(
            onDismiss = {
                showAddDialog = false
                addDialogQuickEntry = ""
                addDialogDiagnosticAttemptId = null
            },
            initialQuickEntry = addDialogQuickEntry,
            initialDiagnosticAttemptId = addDialogDiagnosticAttemptId,
            availableTags = activeTags,
            onDeleteTag = { id -> viewModel.deleteTag(id) },
            onCreateTag = { name -> viewModel.createTag(name) },
            onRenameTag = viewModel::renameTag,
            onTagUsageCount = viewModel::tagUsageCount,
            // 手动新建和语音预填共用这一条保存路径：先查疑似重复，再入账。
            // 方向/币种/时间精度都一起传下去：不同方向的同金额、不同币种的同数字金额
            // 不是同一笔；时间精度决定同商户窗口（1 小时 / 12 小时）。
            checkDuplicate = { transaction, diagnosticInput, precision ->
                viewModel.findPossibleDuplicate(
                    transaction = transaction,
                    diagnosticInput = diagnosticInput,
                    precision = precision,
                )
            },
            onDiagnostic = { input, stage, result, details ->
                viewModel.recordDiagnostic(input, stage, result, details)
            },
            countByCategory = viewModel::countByCategory,
            reassignCategory = viewModel::reassignCategory,
            onConfirm = { amount, type, categoryKey, merchant, note, timestampMs, account, diagnosticInput, tags ->
                viewModel.addTransactionWithKey(
                    amountCents = amount,
                    type = type,
                    categoryKey = categoryKey,
                    merchant = merchant,
                    note = note,
                    timestampMs = timestampMs,
                    account = account,
                    diagnosticInput = diagnosticInput,
                    tags = tags,
                )
            },
            onSaved = { saved ->
                saveRequestSequence += 1
                val requestSequence = saveRequestSequence
                scope.launch {
                    if (requestSequence < latestFeedbackSaveSequence) return@launch
                    latestFeedbackSaveSequence = requestSequence
                    scrollTargetTransactionId = null
                    highlightedTransactionId = null
                    val visible = viewModel.isVisibleWithCurrentFilters(saved)
                    if (visible) scrollTargetTransactionId = saved.id
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val feedback = if (visible) snackbarHostState.showSnackbar(tr("已记录"))
                        else snackbarHostState.showSnackbar(
                            tr("已记入账本，不在当前筛选中"),
                            actionLabel = tr("查看这笔"),
                            withDismissAction = true,
                            duration = SnackbarDuration.Long,
                        )
                    if (!visible && feedback == SnackbarResult.ActionPerformed) onOpenDetail(saved.id)
                }
            },
        )
    }

    if (showCategorySheet) {
        CategoryFilterSheet(
            selected = categoryFilter,
            categories = activeCatalogCategories,
            totals = categoryTotals,
            onSelect = { category ->
                viewModel.setCategoryFilter(category)
                showCategorySheet = false
            },
            onDismiss = { showCategorySheet = false },
        )
    }

    if (showDateRangeSheet) {
        LedgerDateRangeFilterSheet(
            range = dateRangeFilter,
            onChange = viewModel::setDateRangeFilter,
            onDismiss = { showDateRangeSheet = false },
        )
    }

    if (showTagSheet) {
        LedgerTagFilterSheet(
            selected = tagFilters,
            tags = activeTagNames,
            onToggle = viewModel::toggleTagFilter,
            onClear = viewModel::clearTagFilters,
            onDismiss = { showTagSheet = false },
        )
    }

    if (showMerchantSheet) {
        LedgerMerchantFilterSheet(
            selected = merchantFilter,
            recentMerchants = recentMerchants,
            onSelect = { merchant ->
                viewModel.setMerchantFilter(merchant)
                showMerchantSheet = false
            },
            onDismiss = { showMerchantSheet = false },
        )
    }
}

/** A scoped, live ledger. Only this screen owns its search and scroll position. */
@Composable
internal fun DrilldownLedgerScreen(
    request: StatsLedgerDrilldown,
    viewModel: TransactionViewModel,
    onBack: () -> Unit,
    onLedgerDetail: (Long, Rect?) -> Unit,
    returnedLedgerDetail: Pair<Long, Int>?,
) {
    var query by rememberSaveable(request) { mutableStateOf("") }
    val flow = remember(viewModel, request, query) { viewModel.drilldownRows(request, query) }
    val result by flow.collectAsStateWithLifecycle<LedgerRows?>(initialValue = null)
    val listState = rememberLazyListState()
    val collapse = rememberQingTitleCollapseState(listState)
    val expense = request.type == TransactionType.EXPENSE
    Column(Modifier.fillMaxSize().nestedScroll(collapse.connection)) {
        QingLargeTitle(
            title = tr("账单"),
            state = collapse,
            hasLeading = true,
            leading = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("返回"))
                }
            },
        )
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(drilldownPeriodLabel(request), style = MaterialTheme.typography.titleMedium)
            val total = remember(result) { result?.transactions?.sumOf { it.amountCents } }
            Text(
                (if (expense) tr("支出") else tr("收入")) + " · " + (total?.let { formatCny(it) } ?: "…"),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            TransactionSearchBar(query = query, onQueryChange = { query = it })
        }
        val rows = result
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (rows == null) {
                item { CircularProgressIndicator() }
            } else if (rows.transactions.isEmpty()) {
                item { Text(tr("暂无记录"), modifier = Modifier.padding(vertical = 16.dp)) }
            } else {
                rows.groups.forEach { (day, entries) ->
                    item(key = day, contentType = "dayHeader") {
                        val subtotal = remember(entries) { entries.sumOf { it.amountCents } }
                        TransactionDayHeader(
                            label = dayLabel(day), count = entries.size,
                            expenseCents = if (expense) subtotal else 0L,
                            incomeCents = if (expense) 0L else subtotal,
                            hasForeignOnly = false, excludedCount = 0,
                        )
                    }
                    items(entries.size, key = { "transaction:" + entries[it].id }, contentType = { "transaction" }) { index ->
                        val id = entries[index].id
                        LedgerDayCardRow(
                            model = rows.presentations.getValue(id),
                            first = index == 0, last = index == entries.lastIndex,
                            scrollTargetTransactionId = null, highlightedTransactionId = null,
                            onScrollTargetReached = {}, onHighlightFinished = {},
                            onAvatarPosition = { bounds -> onLedgerDetail(id, bounds) },
                            returnPulse = returnedLedgerDetail?.takeIf { it.first == id }?.second ?: 0,
                            onClick = {},
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransactionSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = QingTextSecondary,
            )
        },
        trailingIcon = if (query.isNotBlank()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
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
                text = if (AppLanguage.current() == AppLanguage.ENGLISH) {
                    tr("商户、备注或精确金额")
                } else {
                    tr("搜索商户、备注或精确金额")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = QingTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = QingSurface,
            unfocusedContainerColor = QingSurface,
            focusedBorderColor = QingPrimary,
            unfocusedBorderColor = QingOutline,
            cursorColor = QingPrimary,
        ),
    )
}

@Composable
private fun TransactionDayHeader(
    label: String,
    count: Int,
    expenseCents: Long,
    incomeCents: Long,
    hasForeignOnly: Boolean,
    excludedCount: Int,
) {
    val semantic = LocalQingSemanticColors.current
    val countUnit = if (AppLanguage.current() == AppLanguage.ENGLISH) tr("条") else tr("笔")
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "$label · $count $countUnit",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (expenseCents > 0L) {
                    DayTotalRow(
                        label = tr("支出"),
                        amountCents = expenseCents,
                        color = QingAmountExpense,
                    )
                }
                if (incomeCents > 0L) {
                    DayTotalRow(
                        label = tr("收入"),
                        amountCents = incomeCents,
                        color = QingAmountIncome,
                    )
                }
                if (expenseCents <= 0L && incomeCents <= 0L) {
                    Text(
                        text = if (hasForeignOnly) tr("仅外币 · 未换算") else tr("—"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DayTotalRow(
    label: String,
    amountCents: Long,
    color: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AutoSizeAmountText(
            text = formatCny(amountCents),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.widthIn(min = 64.dp),
            color = color,
            textAlign = TextAlign.End,
        )
    }
}

/** One lazy item per transaction; adjacent surfaces still form one day card. */
private fun LazyListScope.ledgerSectionItem(key: String, content: @Composable LazyItemScope.() -> Unit) {
    item(key = key) {
        val lazyScope = this
        Column {
            content(lazyScope)
            Spacer(Modifier.height(10.dp))
        }
    }
}

internal fun ledgerLazyRowIndex(groups: List<List<Long>>, id: Long, start: Int): Int? {
    var offset = start
    for (group in groups) {
        val index = group.indexOf(id)
        if (index >= 0) return offset + 1 + index
        offset += 1 + group.size
    }
    return null
}

@Composable
private fun LedgerDayCardRow(
    model: LedgerRowUiModel,
    first: Boolean,
    last: Boolean,
    scrollTargetTransactionId: Long?,
    highlightedTransactionId: Long?,
    onScrollTargetReached: (Long) -> Unit,
    onHighlightFinished: (Long) -> Unit,
    onAvatarPosition: ((Rect?) -> Unit)? = null,
    returnPulse: Int = 0,
    onClick: () -> Unit,
) {
    val radius = QingRadiusTokens.radiusCard
    val shape = RoundedCornerShape(topStart = if (first) radius else 0.dp,
        topEnd = if (first) radius else 0.dp, bottomStart = if (last) radius else 0.dp,
        bottomEnd = if (last) radius else 0.dp)
    val colors = qingColors
    val dark = com.qingheng.app.ui.theme.LocalQingDark.current
    Column {
        Column(Modifier.fillMaxWidth().qingLedgerContainer(model.id)
            .then(if (first || last) Modifier.clip(shape) else Modifier).background(colors.surfaceCard, shape)
            .padding(horizontal = 16.dp).padding(top = if (first) 2.dp else 0.dp, bottom = if (last) 2.dp else 0.dp)) {
            LedgerTransactionRow(
                model = model,
                scrollTargetTransactionId = scrollTargetTransactionId,
                highlightedTransactionId = highlightedTransactionId,
                onScrollTargetReached = onScrollTargetReached,
                onHighlightFinished = onHighlightFinished,
                onAvatarPosition = onAvatarPosition,
                returnPulse = returnPulse,
                onClick = onClick,
            )
            if (!last) HorizontalDivider(Modifier.padding(start = 56.dp), thickness = 0.5.dp,
                color = colors.strokeHairline)
        }
        if (last) Spacer(Modifier.height(10.dp))
    }
}

/**
 * 账单列表行：整行点击进详情页，行内不再有展开箭头和动作栏。
 *
 * 排序：商户 → 金额；副行「[扫描]/[导入] 分类 · 来源 · 时间」。
 * 审核状态只显示已确认/不计入/转账/退款这类非默认值，默认状态不占字。
 */
// LedgerTransactionRow 及配套状态/来源标注已抽离至 LedgerTransactionRow.kt，供主页与截图导入结果页共用。

@Composable
private fun DuplicateReviewCard(
    candidates: List<TransactionViewModel.DuplicateCandidate>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onMerge: (TransactionEntity, TransactionEntity) -> Unit,
    onKeepBoth: (TransactionEntity) -> Unit,
    onDeleteNew: (TransactionEntity) -> Unit,
) {
    val semantic = LocalQingSemanticColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, semantic.warningText.copy(alpha = 0.28f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = semantic.warningContainer,
                ) {
                    Text(
                        text = "${tr("待确认重复")} · ${candidates.size}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = semantic.warningText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = tr("这些记录金额和时间相近，但没有足够证据自动合并。请确认每笔是否真实；确认前不计入本机统计。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            candidates.take(if (expanded) candidates.size else 3).forEach { item ->
                val row = item.candidate
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = (if (item.original != null) tr("新记录：") else tr("待确认记录：")) +
                                    transactionSummary(row),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = item.original?.let {
                                    tr("疑似原记录：") + transactionSummary(it)
                                } ?: tr("原记录不可用（可能来自服务器）"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val original = item.original
                        if (original != null) {
                            Surface(
                                onClick = { onMerge(original, row) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = tr("合并为一笔"),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onKeepBoth(row) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp),
                            ) {
                                Text(
                                    text = if (item.original != null) tr("保留两笔") else tr("确认不是重复"),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }
                            Surface(
                                onClick = { onDeleteNew(row) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (item.original != null) tr("删除新记录") else tr("删除此记录"),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (candidates.size > 3) {
                TextButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (expanded) tr("收起")
                        else tr("展开全部") + " ${candidates.size} " + tr("条")
                    )
                }
            }
        }
    }
}

private fun transactionSummary(row: TransactionEntity): String {
    val merchant = row.merchant.ifBlank { row.source }
    val amount = "%.2f".format(Locale.CHINA, row.amountCents / 100.0)
    return row.currency + " " + amount + " · " + merchant + " · " +
        timeOnlyFormat.format(Date(row.timestamp))
}

@Composable
private fun LoadingMonthlySummaryCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listOf(tr("支出"), tr("收入"), tr("结余")).forEach { label ->
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                        maxLines = 1,
                    )
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Start,
                    )
                }
            }
        }
    }
}

private fun drilldownPeriodLabel(request: StatsLedgerDrilldown): String {
    val english = AppLanguage.current() == AppLanguage.ENGLISH
    val locale = if (english) Locale.ENGLISH else Locale.CHINA
    val range = when {
        request.day != null -> {
            val date = Calendar.getInstance().apply {
                clear()
                set(request.year, request.month - 1, request.day, 12, 0, 0)
            }
            val pattern = if (english) "MMM d, yyyy" else "yyyy年M月d日"
            SimpleDateFormat(pattern, locale).format(date.time)
        }
        request.period == StatsPeriod.YEAR -> if (english) {
            request.year.toString()
        } else {
            "${request.year}年"
        }
        else -> {
            val date = Calendar.getInstance().apply {
                clear()
                set(request.year, request.month - 1, 1, 12, 0, 0)
            }
            val pattern = if (english) "MMM yyyy" else "yyyy年M月"
            SimpleDateFormat(pattern, locale).format(date.time)
        }
    }
    val category = request.category?.let {
        val label = tr(categoryDisplayName(it))
        " · " + if (request.directOnly) tr("「%s」未细分").format(label) else label
    } ?: ""
    val account = request.account?.let { " · " + accountFilterLabel(it) } ?: ""
    val recordsLabel = (if (english) " " else "") + tr("账单")
    return range + category + account + recordsLabel
}

private fun accountFilterLabel(account: String): String {
    val normalized = AccountNormalization.normalize(account)
    if (AppLanguage.current() != AppLanguage.ENGLISH) return normalized
    return when (normalized) {
        AccountNormalization.UNASSIGNED_ACCOUNT_KEY -> "Uncategorized Account"
        "微信" -> "WeChat"
        "支付宝" -> "Alipay"
        "现金" -> "Cash"
        "银行卡" -> "Bank Card"
        else -> normalized
    }
}

/** Chip label for the active date range; whole local days, end day included. */
private fun dateRangeChipLabel(range: LedgerDateRange): String {
    val start = range.start
    val end = range.end
    return when {
        start != null && end != null -> {
            if (start.year == end.year && start.month == end.month) {
                CalendarDateText.sameMonthRange(start.year, start.month, start.day, end.day)
            } else {
                CalendarDateText.crossMonthRange(
                    startYear = start.year,
                    startMonth = start.month,
                    startDay = start.day,
                    endYear = end.year,
                    endMonth = end.month,
                    endDay = end.day,
                )
            }
        }
        start != null -> tr("%s起").replace(
            "%s",
            CalendarDateText.day(start.year, start.month, start.day),
        )
        end != null -> tr("至%s").replace(
            "%s",
            CalendarDateText.day(end.year, end.month, end.day),
        )
        else -> tr("日期")
    }
}

private fun readLedgerStatus(context: Context): LedgerStatus {
    val health = CaptureHealth.snapshot(context, KeepAliveService.startedAtMs)
    val captureText: String
    val captureTone: StatusTone
    val captureIcon: ImageVector
    when (health.state) {
        CaptureConnectionState.CONNECTED -> {
            captureText = tr("采集中")
            captureTone = StatusTone.POSITIVE
            captureIcon = Icons.Outlined.Bolt
        }
        CaptureConnectionState.PERMISSION_OFF -> {
            captureText = tr("采集未授权")
            captureTone = StatusTone.ERROR
            captureIcon = Icons.Outlined.ErrorOutline
        }
        CaptureConnectionState.DISCONNECTED -> {
            captureText = tr("采集断开")
            captureTone = StatusTone.ERROR
            captureIcon = Icons.Outlined.ErrorOutline
        }
        CaptureConnectionState.UNKNOWN -> {
            captureText = tr("采集确认中")
            captureTone = StatusTone.NEUTRAL
            captureIcon = Icons.Outlined.Sync
        }
    }

    val prefs = context.getSharedPreferences(TransactionSyncWorker.PREFS, Context.MODE_PRIVATE)
    val syncEnabled = prefs.getBoolean("enabled", false)
    // 设备密钥只能经 store 读取：解密失败要显示「需要重新认证」，不能当成未配置。
    val syncCredentialNeedsReauth =
        SyncCredentialStore(context).read() is SyncCredentialState.NeedsReauth
    // 待上传是正常现象，冲突才需要警告：两个数字分开读，不能混成一个。
    val pendingCounts = readPendingCounts(prefs)
    val conflicts = pendingCounts.conflicts
    val uploads = pendingCounts.uploads
    val lastSuccess = prefs.getLong("last_success_ms", 0L)
    val lastResult = prefs.getString("last_result", "").orEmpty()
    // Structured code wins; older installs without it fall back to keyword matching.
    val resultCode = SyncResultCode.from(prefs.getString("last_result_code", null))
    val legacyFailed = lastResult.contains("失败") ||
        lastResult.contains("异常") ||
        lastResult.contains("不可用") ||
        lastResult.contains("401") ||
        lastResult.contains("403")
    val syncFailed = when (resultCode) {
        SyncResultCode.OK -> false
        null -> legacyFailed
        else -> true
    }

    val syncText: String
    val syncTone: StatusTone
    val syncIcon: ImageVector
    when {
        !syncEnabled -> {
            syncText = tr("同步未开启")
            syncTone = StatusTone.NEUTRAL
            syncIcon = Icons.Outlined.Sync
        }
        syncCredentialNeedsReauth -> {
            syncText = tr("需要重新认证")
            syncTone = StatusTone.ERROR
            syncIcon = Icons.Outlined.ErrorOutline
        }
        conflicts > 0 -> {
            syncText = tr("同步待处理 ") + conflicts
            syncTone = StatusTone.WARNING
            syncIcon = Icons.Outlined.ErrorOutline
        }
        resultCode == SyncResultCode.BLOCKED -> {
            syncText = tr("同步已阻断")
            syncTone = StatusTone.ERROR
            syncIcon = Icons.Outlined.ErrorOutline
        }
        resultCode == SyncResultCode.AUTH -> {
            syncText = tr("授权失败")
            syncTone = StatusTone.ERROR
            syncIcon = Icons.Outlined.ErrorOutline
        }
        resultCode == SyncResultCode.CONFIG -> {
            syncText = tr("未配置")
            syncTone = StatusTone.NEUTRAL
            syncIcon = Icons.Outlined.Sync
        }
        resultCode == SyncResultCode.RETRY -> {
            syncText = tr("同步异常")
            syncTone = StatusTone.WARNING
            syncIcon = Icons.Outlined.ErrorOutline
        }
        uploads > 0 -> {
            // 还没推上去的本地修改：正常现象，不报红。
            syncText = tr("待上传 ") + uploads
            syncTone = StatusTone.NEUTRAL
            syncIcon = Icons.Outlined.Sync
        }
        resultCode == SyncResultCode.OK -> {
            syncText = tr("同步正常")
            syncTone = StatusTone.POSITIVE
            syncIcon = Icons.Outlined.CheckCircle
        }
        lastSuccess > 0L && !syncFailed -> {
            syncText = tr("同步正常")
            syncTone = StatusTone.POSITIVE
            syncIcon = Icons.Outlined.CheckCircle
        }
        else -> {
            syncText = tr("同步异常")
            syncTone = StatusTone.WARNING
            syncIcon = Icons.Outlined.ErrorOutline
        }
    }

    return LedgerStatus(
        captureText = captureText,
        captureTone = captureTone,
        captureIcon = captureIcon,
        syncText = syncText,
        syncTone = syncTone,
        syncIcon = syncIcon,
    )
}

internal data class LedgerHeaderLayout(val keys: List<String>) {
    /** Index of the duplicate-review card: one past the rendered headers. */
    val duplicatesIndex: Int get() = keys.size

    /** First day group; the duplicate card sits between headers and days. */
    fun dayGroupsStartIndex(hasDuplicates: Boolean): Int =
        keys.size + if (hasDuplicates) 1 else 0
}

/**
 * The header items the list actually renders, in order. Both scroll indices are
 * derived from this same list, so a conditional header can never reserve a slot
 * without also being rendered.
 */
internal fun ledgerHeaderLayout(
    showStatusRow: Boolean,
    hasSiteUpdateBanner: Boolean,
    hasCaptureReviewSection: Boolean,
): LedgerHeaderLayout = LedgerHeaderLayout(
    buildList {
        add("period")
        add("summary")
        if (showStatusRow) add("status")
        if (hasSiteUpdateBanner) add("site_update_banner")
        if (hasCaptureReviewSection) add("capture_review")
        add("search")
        add("filters")
    },
)

private fun openAppNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

// === 时间分组辅助 ===

private val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
private val timeOnlyFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
private val monthDayFormat = SimpleDateFormat("MM月dd日", Locale.CHINA)
private val englishMonthDayFormat = SimpleDateFormat("MMM d", Locale.ENGLISH)

private fun dayLabel(dayKey: String): String {
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val todayKey = dayKeyFormat.format(today.time)
    val yesterdayKey = dayKeyFormat.format(Date(today.timeInMillis - 86_400_000L))
    return when (dayKey) {
        todayKey -> tr("今天")
        yesterdayKey -> tr("昨天")
        else -> {
            runCatching {
                val date = dayKeyFormat.parse(dayKey)!!
                if (AppLanguage.current() == AppLanguage.ENGLISH) {
                    englishMonthDayFormat.format(date)
                } else {
                    monthDayFormat.format(date)
                }
            }.getOrDefault(dayKey)
        }
    }
}
