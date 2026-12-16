package com.qingheng.app.ui.navigation

import com.qingheng.app.ui.components.QingReceiptGestureSheet
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.motion.LocalReceiptAnchor
import com.qingheng.app.ui.motion.LocalReceiptRowAnchors
import com.qingheng.app.ui.motion.ReceiptRowAnchors

import androidx.compose.ui.geometry.Rect
import com.qingheng.app.ui.motion.LocalJourneyAvatarOrigin

import com.qingheng.app.ui.theme.QingFade
import androidx.compose.foundation.layout.width
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.navigation.NavController
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.rememberReduceMotion
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.components.QingSheetGrabber
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import com.qingheng.app.ui.components.LocalQingChromeOverlap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import com.qingheng.app.ui.components.QingChromeSurface
import com.qingheng.app.ui.theme.qingColors

import androidx.compose.runtime.CompositionLocalProvider
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.qingheng.app.notification.CaptureNotificationOpenRequest
import com.qingheng.app.notification.CaptureReviewOpenRequest
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.onboarding.OnboardingViewModel
import com.qingheng.app.onboarding.OnboardingWelcome
import com.qingheng.app.onboarding.TourState
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.i18n.tr
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.ui.screen.billimport.BillImportExportSheet
import com.qingheng.app.ui.screen.billimport.BillImportViewModel
import com.qingheng.app.ui.screen.settings.BillExportSheet
import com.qingheng.app.ui.screen.settings.SettingsViewModel
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.qingheng.app.sync.PendingConflictsScreen
import com.qingheng.app.sync.SyncSettingsScreen
import com.qingheng.app.ui.screen.billimport.BillImportScreen
import com.qingheng.app.ui.screen.budget.BudgetScreen
import com.qingheng.app.ui.screen.calendar.CalendarScreen
import com.qingheng.app.ui.screen.diagnostics.TransactionDiagnosticsScreen
import com.qingheng.app.ui.screen.settings.MerchantIconsScreen
import com.qingheng.app.ui.screen.settings.MerchantRulesScreen
import com.qingheng.app.ui.screen.settings.SettingsScreen
import com.qingheng.app.ui.screen.stats.StatsScreen
import com.qingheng.app.ui.screen.stats.StatsLedgerDrilldown
import com.qingheng.app.ui.screen.subscriptions.SubscriptionsManageScreen
import com.qingheng.app.ui.screen.transactions.TransactionDetailScreen
import com.qingheng.app.ui.screen.transactions.TransactionListScreen
import com.qingheng.app.ui.screen.transactions.DrilldownLedgerScreen
import com.qingheng.app.ui.screen.transactions.TransactionViewModel
import com.qingheng.app.ui.screen.transactions.VoiceCapturePanel
import com.qingheng.app.ui.screen.transactions.VoiceEntryRequest

private const val DRILLDOWN_LEDGER = "drilldown_ledger"

// 根 NavHost：底部 tab 切换
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun RootNavigation(
    onOnboardingVisibilityChanged: (Boolean) -> Unit = {},
    notificationTransactionOpen: CaptureNotificationOpenRequest? = null,
    onNotificationTransactionOpenConsumed: (Long) -> Unit = {},
    notificationReviewOpen: CaptureReviewOpenRequest? = null,
    onNotificationReviewOpenConsumed: (Long) -> Unit = {},
    onLedgerIdleChanged: (Boolean) -> Unit = {},
) {
    val navController = rememberNavController()
    var ledgerScope by rememberSaveable { mutableStateOf<StatsLedgerDrilldown?>(null) }
    fun openScopedLedger(request: StatsLedgerDrilldown) {
        ledgerScope = request
        navController.navigate(DRILLDOWN_LEDGER) { launchSingleTop = true }
    }
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    // A destination listener is synchronous with navigate/pop. The Compose
    // back-stack snapshot alone can lag an incoming detail frame.
    var liveRoute by remember(navController) { mutableStateOf(navController.currentDestination?.route) }
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            liveRoute = destination.route
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    val visibleEntries by navController.visibleEntries.collectAsState()
    val visibleRoutes = visibleEntries.mapNotNull { it.destination.route }
    val reducedMotion = rememberReduceMotion()
    val context = LocalContext.current
    val onboarding: OnboardingViewModel = hiltViewModel()
    val transactionViewModel: TransactionViewModel = hiltViewModel()
    // 账单写入（删除、标签、状态、时间、编辑保存）失败时的统一可见提示。
    val writeFailure by transactionViewModel.writeFailure.collectAsState()
    val tour by onboarding.state.collectAsState()
    var focusUpdateSettings by remember { mutableStateOf(false) }
    var openManualEntry by rememberSaveable { mutableStateOf(false) }
    var openAutomationSettings by rememberSaveable { mutableStateOf(false) }

    fun finishOnboarding(skipped: Boolean) {
        onboarding.complete(skipped)
        if (currentDestination != null && currentDestination.route != BottomNavItem.Transactions.route) {
            navController.navigate(BottomNavItem.Transactions.route) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    LaunchedEffect(tour) {
        if (tour != TourState.Loading) onOnboardingVisibilityChanged(tour == TourState.Showing)
    }
    // Resolve the static tab list once at the top of composition. Reading it
    // lazily from inside hierarchy.any could observe a nested data object
    // before its class initializer had assigned INSTANCE (null route crash).
    var transitionEntry by remember { mutableStateOf<TransactionEntity?>(null) }
    var ledgerSharedOrigin by remember { mutableStateOf(false) }
    LaunchedEffect(currentDestination?.route) {
        val route = currentDestination?.route
        if (route != BottomNavItem.Transactions.route && route != AppRoutes.TRANSACTION_DETAIL) transitionEntry = null
    }
    val navItems = BottomNavItem.ALL
    val activeRoute = liveRoute ?: currentDestination?.route
    val tabRoutes = remember(navItems) { navItems.map { it.route }.toSet() }
    val isTabDestination = activeRoute in tabRoutes
    val detailInFlight = activeRoute == AppRoutes.TRANSACTION_DETAIL ||
        AppRoutes.TRANSACTION_DETAIL in visibleRoutes
    val showBottomBar = shouldShowMainChrome(activeRoute, visibleRoutes, tabRoutes)
    val receiptRows = remember { ReceiptRowAnchors() }
    var activeDetailId by rememberSaveable { mutableStateOf<Long?>(null) }
    var detailAvatarOrigin by remember { mutableStateOf<Rect?>(null) }
    var ledgerOriginId by remember { mutableStateOf<Long?>(null) }
    var returnedLedgerDetail by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    fun openTransaction(id: Long) {
        detailAvatarOrigin = null
        ledgerOriginId = null
        activeDetailId = id
    }
    fun closeTransaction(returnToRow: Boolean = true) {
        val origin = ledgerOriginId
        if (returnToRow && origin != null && receiptRows.visibleBounds(origin) != null) {
            returnedLedgerDetail = origin to ((returnedLedgerDetail?.second ?: 0) + 1)
        }
        detailAvatarOrigin = null
        ledgerOriginId = null
        activeDetailId = null
    }
    LaunchedEffect(notificationTransactionOpen, tour) {
        val request = notificationTransactionOpen ?: return@LaunchedEffect
        if (tour == TourState.Loading) return@LaunchedEffect

        // Drop notification opens during onboarding; do not replay them after the tour.
        if (tour != TourState.Showing) openTransaction(request.transactionId)
        onNotificationTransactionOpenConsumed(request.sequence)
    }
    // A pending-review notification lands on the ledger tab with its own card focused.
    var reviewFocusRequest by remember { mutableStateOf<CaptureReviewOpenRequest?>(null) }
    LaunchedEffect(notificationReviewOpen, tour) {
        val request = notificationReviewOpen ?: return@LaunchedEffect
        if (tour == TourState.Loading) return@LaunchedEffect

        if (tour != TourState.Showing) {
            // The review dialog lives on the ledger tab; close any detail sheet over it.
            activeDetailId = null
            if (navController.currentDestination?.route != BottomNavItem.Transactions.route) {
                navController.navigate(BottomNavItem.Transactions.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            reviewFocusRequest = request
        }
        onNotificationReviewOpenConsumed(request.sequence)
    }
    // 长按 FAB 达到录音阈值就打开面板；开着的时候禁掉 FAB 的新按压。
    var voiceSheetOpen by remember { mutableStateOf(false) }
    // 面板交回的文本。账单页消费后置回 null。
    var voiceRequest by remember { mutableStateOf<VoiceEntryRequest?>(null) }
    // 账单页与设置页共用同一个导入 / 导出底部面板
    var showBillImportSheet by remember { mutableStateOf(false) }
    var showBillExportSheet by rememberSaveable { mutableStateOf(false) }
    var preferBillBackup by rememberSaveable { mutableStateOf(false) }
    val billImportViewModel: BillImportViewModel = hiltViewModel()
    val billSettingsViewModel: SettingsViewModel = hiltViewModel()

    // Only the ordinary, settled ledger may host a startup reminder. During a tab
    // transition the old ledger can remain composed even after navigation changed.
    var ledgerContentIdle by remember { mutableStateOf(false) }
    val ledgerIdle = ledgerContentIdle && activeRoute == BottomNavItem.Transactions.route &&
        visibleRoutes.all { it == BottomNavItem.Transactions.route } &&
        activeDetailId == null && !showBillImportSheet && !showBillExportSheet &&
        !voiceSheetOpen && voiceRequest == null && !openManualEntry && reviewFocusRequest == null &&
        notificationTransactionOpen == null && notificationReviewOpen == null
    LaunchedEffect(ledgerIdle) { onLedgerIdleChanged(ledgerIdle) }

    // Full-height page canvas behind floating chrome, independent of blur tier.
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Keep the underlying tab layout stable throughout the detail transition.
    val chromeOverlap = if (isTabDestination || detailInFlight) 68.dp + navInset else 0.dp
    val canvasColor = qingColors.surfaceCanvas
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
        ) { innerPadding ->
            Box(Modifier.fillMaxSize()) {
            val direction = LocalLayoutDirection.current
            val bodyPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(direction), end = innerPadding.calculateEndPadding(direction),
                top = innerPadding.calculateTopPadding(),
                bottom = if (isTabDestination || detailInFlight) 0.dp else innerPadding.calculateBottomPadding(),
            )
            CompositionLocalProvider(LocalQingChromeOverlap provides chromeOverlap) {
            SharedTransitionLayout {
            val sharedScope = this
            val tabOrder = remember(navItems) { navItems.mapIndexed { idx, item -> item.route to idx }.toMap() }
            NavHost(
                navController = navController,
                startDestination = BottomNavItem.Transactions.route,
                modifier = Modifier.fillMaxSize().padding(bodyPadding).consumeWindowInsets(innerPadding)
                    .background(canvasColor),
                // Every transition path (tab switch / push into detail / pop back) reads
                // from QingMotionTokens; there is no inline duration, easing or offset here.
                enterTransition = {
                    val fromRoute = initialState.destination.route
                    val toRoute = targetState.destination.route
                    when {
                        reducedMotion -> EnterTransition.None
                        fromRoute in tabRoutes && toRoute in tabRoutes -> {
                            val dir = if ((tabOrder[toRoute] ?: 0) >= (tabOrder[fromRoute] ?: 0)) 1 else -1
                            QingMotionTokens.navTabEnter(dir, reduceMotion = false)
                        }
                        toRoute in tabRoutes -> EnterTransition.None
                        else -> QingMotionTokens.navPushEnter(reduceMotion = false)
                    }
                },
                exitTransition = {
                    val fromRoute = initialState.destination.route
                    val toRoute = targetState.destination.route
                    when {
                        reducedMotion -> ExitTransition.None
                        fromRoute in tabRoutes && toRoute in tabRoutes -> {
                            val dir = if ((tabOrder[toRoute] ?: 0) >= (tabOrder[fromRoute] ?: 0)) 1 else -1
                            QingMotionTokens.navTabExit(dir, reduceMotion = false)
                        }
                        toRoute in tabRoutes -> ExitTransition.None
                        else -> QingMotionTokens.navPushExit(reduceMotion = false)
                    }
                },
                popEnterTransition = {
                    val fromRoute = initialState.destination.route
                    val toRoute = targetState.destination.route
                    when {
                        reducedMotion -> EnterTransition.None
                        fromRoute in tabRoutes && toRoute in tabRoutes -> {
                            val dir = if ((tabOrder[toRoute] ?: 0) >= (tabOrder[fromRoute] ?: 0)) 1 else -1
                            QingMotionTokens.navTabEnter(dir, reduceMotion = false)
                        }
                        fromRoute in tabRoutes -> EnterTransition.None
                        else -> QingMotionTokens.navPopEnter(reduceMotion = false)
                    }
                },
                popExitTransition = {
                    val fromRoute = initialState.destination.route
                    val toRoute = targetState.destination.route
                    when {
                        reducedMotion -> ExitTransition.None
                        fromRoute in tabRoutes && toRoute in tabRoutes -> {
                            val dir = if ((tabOrder[toRoute] ?: 0) >= (tabOrder[fromRoute] ?: 0)) 1 else -1
                            QingMotionTokens.navTabExit(dir, reduceMotion = false)
                        }
                        fromRoute in tabRoutes -> ExitTransition.None
                        else -> QingMotionTokens.navPopExit(reduceMotion = false)
                    }
                },
            ) {
                // No crossfade between top-level tabs. Detail alone has a
                // hierarchical transition and non-nested shared content.
                composable(
                    route = BottomNavItem.Transactions.route,
                ) {
                    val visibility = this
                    CompositionLocalProvider(
                        LocalReceiptRowAnchors provides receiptRows,
                        LocalQingLedgerTransition provides transitionEntry?.takeIf { ledgerSharedOrigin }?.let {
                            QingLedgerTransition(sharedScope, visibility, it.id)
                        },
                    ) {
                    TransactionListScreen(
                        viewModel = transactionViewModel,
                        onOpenBillImport = { showBillImportSheet = true },
                        onOpenDetail = ::openTransaction,
                        onLedgerDetail = { id, bounds ->
                            ledgerOriginId = id
                            detailAvatarOrigin = bounds
                            activeDetailId = id
                        },
                        returnedLedgerDetail = returnedLedgerDetail,
                        reviewFocusRequest = reviewFocusRequest,
                        onReviewFocusConsumed = { reviewFocusRequest = null },
                        onOpenUpdateSettings = {
                            focusUpdateSettings = true
                            navController.navigate(BottomNavItem.Settings.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        // 长按达到阈值：立刻打开录音面板并开始录音。面板已经开着就不再开第二个会话。
                        onVoiceEntry = {
                            if (!voiceSheetOpen) voiceSheetOpen = true
                        },
                        // 开录后手指仍按住时滑走：取消本次并关面板，不填表。
                        onVoiceCancelled = {
                            voiceSheetOpen = false
                        },
                        voiceBusy = voiceSheetOpen,
                        openManualEntry = openManualEntry && tour == TourState.Hidden,
                        onManualEntryConsumed = { openManualEntry = false },
                        onContentIdleChanged = { ledgerContentIdle = it },
                        voiceRequest = voiceRequest,
                        onVoiceRequestConsumed = { voiceRequest = null },
                    )
                    }
                }
                // Push, don't switch tabs: the caller and the ordinary ledger keep their own scroll/filter state.
                composable(route = DRILLDOWN_LEDGER) {
                    val request = ledgerScope
                    if (request == null) {
                        LaunchedEffect(Unit) { navController.popBackStack() }
                    } else {
                        CompositionLocalProvider(LocalReceiptRowAnchors provides receiptRows) {
                            DrilldownLedgerScreen(
                                request = request,
                                viewModel = transactionViewModel,
                                onBack = { navController.popBackStack() },
                                onLedgerDetail = { id, bounds ->
                                    ledgerOriginId = id
                                    detailAvatarOrigin = bounds
                                    activeDetailId = id
                                },
                                returnedLedgerDetail = returnedLedgerDetail,
                            )
                        }
                    }
                }
                composable(
                    route = BottomNavItem.Calendar.route,
                ) {
                    Box(Modifier.fillMaxSize().background(canvasColor).padding(bottom = chromeOverlap)) {
                        CalendarScreen(
                            onOpenDetail = ::openTransaction,
                            onOpenSubscriptions = { pendingCancel ->
                                navController.navigate(AppRoutes.subscriptions(pendingCancel))
                            },
                        )
                    }
                }
                composable(
                    route = BottomNavItem.Stats.route,
                ) {
                    StatsScreen(
                        onOpenLedger = ::openScopedLedger,
                        onOpenTransaction = ::openTransaction,
                        onOpenOtherCleanup = { navController.navigate(AppRoutes.MERCHANT_RULES_CLEANUP) },
                        onOpenSubscriptions = { pendingCancel ->
                            navController.navigate(AppRoutes.subscriptions(pendingCancel))
                        },
                    )
                }
                // 账单页仍可打开独立导入页；设置页入口在本页弹出导入 / 导出面板。
                composable(
                    route = AppRoutes.BILL_IMPORT,
                ) {
                    BillImportScreen(
                    onClose = { navController.popBackStack() },
                    onOpenBackup = {
                        navController.popBackStack()
                        preferBillBackup = true
                        showBillImportSheet = true
                    },
                )
                }
                composable(
                    route = AppRoutes.PENDING_CONFLICTS,
                ) {
                    PendingConflictsScreen(onBack = { navController.popBackStack() })
                }
                composable(
                    route = AppRoutes.TRANSACTION_DIAGNOSTICS,
                ) {
                    TransactionDiagnosticsScreen(
                        onBack = { navController.popBackStack() },
                        onOpenTransaction = { id ->
                            navController.navigate(AppRoutes.transactionDetail(id))
                        },
                    )
                }
                composable(
                    route = AppRoutes.SYNC_SETTINGS,
                ) {
                    SyncSettingsScreen(onBack = { navController.popBackStack() })
                }
                composable(
                    route = AppRoutes.TRANSACTION_DETAIL,
                    arguments = listOf(
                        navArgument(AppRoutes.TRANSACTION_ID) { type = NavType.LongType },
                    ),
                ) { entry ->
                    val snapshot = transitionEntry?.takeIf { it.id == entry.arguments?.getLong(AppRoutes.TRANSACTION_ID) }
                    val visibility = this
                    val shared = snapshot?.takeIf { ledgerSharedOrigin }
                    CompositionLocalProvider(LocalQingChromeOverlap provides 0.dp,
                        LocalQingLedgerTransition provides shared?.let {
                            QingLedgerTransition(sharedScope, visibility, it.id)
                        }) {
                        val surface = Modifier.fillMaxSize().let { base ->
                            if (shared != null) base.qingLedgerContainer(shared.id) else base
                        }
                        Box(surface.background(canvasColor).padding(bottom = navInset)) {
                            TransactionDetailScreen(
                                initialEntry = snapshot,
                                transactionViewModel = transactionViewModel,
                                onBack = { navController.popBackStack() },
                                onDeleted = { navController.popBackStack() },
                            )
                        }
                    }
                }
                composable(
                    route = BottomNavItem.Budget.route,
                ) {
                    BudgetScreen(
                        onOpenLedger = ::openScopedLedger,
                        onOpenSubscriptions = { pendingCancel ->
                            navController.navigate(AppRoutes.subscriptions(pendingCancel))
                        },
                    )
                }
                composable(
                    route = AppRoutes.SUBSCRIPTIONS_ROUTE,
                    arguments = listOf(
                        navArgument(AppRoutes.SUBSCRIPTIONS_PENDING_CANCEL_ARG) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { backStackEntry ->
                    val filterPendingCancel = backStackEntry.arguments
                        ?.getBoolean(AppRoutes.SUBSCRIPTIONS_PENDING_CANCEL_ARG) == true
                    SubscriptionsManageScreen(
                        initialFilterPendingCancel = filterPendingCancel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = AppRoutes.MERCHANT_RULES_ROUTE,
                    arguments = listOf(
                        navArgument(AppRoutes.MERCHANT_RULES_CLEANUP_ARG) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { backStackEntry ->
                    val openCleanup = backStackEntry.arguments
                        ?.getBoolean(AppRoutes.MERCHANT_RULES_CLEANUP_ARG) == true
                    MerchantRulesScreen(
                        onBack = { navController.popBackStack() },
                        initialOpenCleanup = openCleanup,
                    )
                }
                composable(
                    route = AppRoutes.MERCHANT_ICONS,
                ) {
                    MerchantIconsScreen(
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = BottomNavItem.Settings.route,
                ) {
                    SettingsScreen(
                        onOpenMerchantRules = { navController.navigate(AppRoutes.MERCHANT_RULES) },
                        onOpenMerchantIcons = { navController.navigate(AppRoutes.MERCHANT_ICONS) },
                        onOpenSyncSettings = { navController.navigate(AppRoutes.SYNC_SETTINGS) },
                        onOpenPendingConflicts = { navController.navigate(AppRoutes.PENDING_CONFLICTS) },
                        onOpenTransactionDiagnostics = {
                            navController.navigate(AppRoutes.TRANSACTION_DIAGNOSTICS)
                        },
                        onReplayOnboarding = onboarding::restart,
                        openAutomationSetup = openAutomationSettings,
                        onAutomationOpened = { openAutomationSettings = false },
                        focusUpdateCard = focusUpdateSettings,
                        onUpdateCardFocused = { focusUpdateSettings = false },
                    )
                }
            }
            }
            }
            }
        }

        if (showBottomBar) Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                .drawWithContent {
                    // Last-line guard against a stale draw during a destination change.
                    if (navController.currentDestination?.route in tabRoutes) drawContent()
                }
        ) {
            QingChromeSurface(
                modifier = Modifier.fillMaxWidth().height(60.dp),
            ) {
                Row(Modifier.fillMaxWidth().height(60.dp).selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically) {
                    navItems.forEach { item ->
                        val selected = activeRoute == item.route
                        val tint = if (selected) qingColors.accentPrimary else qingColors.textSecondary.copy(alpha = 0.72f)
                        Box(
                            Modifier.weight(1f).height(60.dp)
                                .selectable(selected = selected, interactionSource = null, indication = null,
                                    role = Role.Tab, onClick = {
                                        if (navController.currentDestination?.route in tabRoutes &&
                                            navController.currentDestination?.route != item.route) {
                                            navController.navigate(item.route) {
                                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                    }),
                            contentAlignment = Alignment.Center,
                        ) {
                            // Option A: color alone marks selection. Center the
                            // complete icon/label group, with no reserved indicator space.
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                            ) {
                                Icon(item.outlineIcon, null,
                                    modifier = Modifier.size(23.dp), tint = tint)
                                Text(tr(item.label), fontSize = 11.sp, lineHeight = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 1.dp))
                            }
                        }
                    }
                }
            }
        }

        if (showBillImportSheet) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                containerColor = qingColors.surfaceSheet,
                shape = RoundedCornerShape(topStart = QingRadiusTokens.radiusHero, topEnd = QingRadiusTokens.radiusHero),
                dragHandle = { QingSheetGrabber() },
                onDismissRequest = {
                    if (!billImportViewModel.state.value.importing) {
                        showBillImportSheet = false
                        preferBillBackup = false
                        billImportViewModel.reset()
                    }
                },
                sheetState = sheetState,
            ) {
                BillImportExportSheet(
                    onClose = {
                        if (!billImportViewModel.state.value.importing) {
                            showBillImportSheet = false
                            preferBillBackup = false
                            billImportViewModel.reset()
                        }
                    },
                    onExportBills = {
                        if (!billImportViewModel.state.value.importing) {
                            showBillImportSheet = false
                            preferBillBackup = false
                            billImportViewModel.reset()
                            showBillExportSheet = true
                        }
                    },
                    viewModel = billImportViewModel,
                    preferBackup = preferBillBackup,
                )
            }
        }

        if (showBillExportSheet) {
            BillExportSheet(
                viewModel = billSettingsViewModel,
                onDismiss = { showBillExportSheet = false },
                onOpenBackup = {
                    showBillExportSheet = false
                    preferBillBackup = true
                    showBillImportSheet = true
                },
            )
        }

        // 录音面板是和 FAB 同一个窗口的覆盖层（不是 Dialog）：达到长按阈值后仍允许
        // 按住时滑出取消；点面板「停止」才结束录音。
        // 面板只铺在 Scaffold 之上，录音期间底下的 tab / FAB 都点不到。
        activeDetailId?.let { detailId ->
        val allTransactions by transactionViewModel.allTransactions.collectAsState()
        val detailEntry = allTransactions.firstOrNull { it.id == detailId }
        val tagNamesByTransaction by transactionViewModel.tagNamesByTransaction.collectAsState()
        val availableTags by transactionViewModel.activeTagNames.collectAsState()
        val availableTagEntities by transactionViewModel.activeTags.collectAsState()
        var detailEditing by remember(detailId) { mutableStateOf(false) }
        val anchor = remember(detailId, detailAvatarOrigin, ledgerOriginId, receiptRows) {
            if (detailAvatarOrigin != null && ledgerOriginId == detailId) {
                { receiptRows.visibleBounds(detailId) }
            } else null
        }
        QingReceiptGestureSheet(
            onDismissRequest = { if (!detailEditing) closeTransaction() },
            canDismiss = !detailEditing,
            trackAvatar = anchor != null && !detailEditing,
        ) { requestClose ->
            CompositionLocalProvider(
                LocalJourneyAvatarOrigin provides detailAvatarOrigin,
                LocalReceiptAnchor provides anchor,
            ) {
                com.qingheng.app.ui.screen.transactions.TransactionDetailScreenContent(
                    entry = detailEntry,
                    onBack = requestClose,
                    onDeleted = { closeTransaction(returnToRow = false) },
                    historyProvider = transactionViewModel::freshRuleHistory,
                    animateReceipt = false,
                    loadingEntry = false,
                    inBottomSheet = true,
                    onEditingChanged = {
                        detailEditing = it
                        if (it) detailAvatarOrigin = null
                    },
                    onSaveMerchantRuleWithHistory = { merchant, category, update ->
                        transactionViewModel.saveMerchantRule(merchant, category, update)
                    },
                    onSave = { current, fields, tags, onResult ->
                        transactionViewModel.saveTransaction(current, fields, tags, onResult)
                    },
                    onSaveTags = { current, tags -> transactionViewModel.updateTags(current, tags) },
                    initialTags = tagNamesByTransaction[detailId]?.toList().orEmpty(),
                    availableTags = availableTags,
                    availableTagEntities = availableTagEntities,
                    onDeleteTag = { id -> transactionViewModel.deleteTag(id) },
                    onCreateTag = transactionViewModel::createTag,
                    onRenameTag = transactionViewModel::renameTag,
                    onTagUsageCount = transactionViewModel::tagUsageCount,
                    onToggleExclude = { current ->
                        transactionViewModel.setReviewStatus(
                            current,
                            if (current.remoteReviewStatus == ReviewStatus.EXCLUDED) {
                                ReviewStatus.UNVERIFIED
                            } else {
                                ReviewStatus.EXCLUDED
                            },
                        )
                    },
                    onSaveMerchantRule = { merchant, category ->
                        transactionViewModel.saveMerchantRule(merchant, category)
                    },
                    onDelete = { current -> transactionViewModel.delete(current) },
                    onConfirmEventTime = { current -> transactionViewModel.confirmEventTime(current) },
                    onUpdateEventTime = { current, pickedMs ->
                        transactionViewModel.updateEventTime(current, pickedMs)
                    },
                    onApplyMerchantIcon = { current, iconKey, iconPath, applyAll ->
                        transactionViewModel.applyMerchantIcon(
                            transactionId = current.id,
                            merchant = current.merchant,
                            iconKey = iconKey,
                            iconPath = iconPath,
                            applyToAllHistory = applyAll,
                        )
                    },
                )
            }
        }
    }

    // 写库失败的可见提示：详情页可能已经关掉，不能让用户以为操作成功。
    writeFailure?.let { message ->
        QingConfirmationSheet(
            onDismissRequest = { transactionViewModel.clearWriteFailure() },
            text = { Text(tr(message)) },
            confirmButton = {
                TextButton(onClick = { transactionViewModel.clearWriteFailure() }) {
                    Text(tr("知道了"))
                }
            },
        )
    }

    if (voiceSheetOpen) {
            VoiceCapturePanel(
                onCancel = {
                    voiceSheetOpen = false
                },
                onSubmit = { text, attemptId ->
                    voiceSheetOpen = false
                    voiceRequest = VoiceEntryRequest(text, attemptId)
                },
                onDiagnostic = { attemptId, result, details ->
                    transactionViewModel.recordDiagnostic(
                        input = TransactionDiagnosticInput(attemptId = attemptId),
                        stage = TransactionDiagnostics.STAGE_CAPTURE,
                        result = result,
                        details = details,
                    )
                },
            )
        }
        QingFade(
            visible = tour == TourState.Showing,
            reduceMotion = reducedMotion,
            enterDurationMillis = QingMotionTokens.durationOverlayIn,
            exitDurationMillis = QingMotionTokens.durationOverlayOut,
        ) {
            BackHandler { finishOnboarding(skipped = true) }
            OnboardingWelcome(
                onStart = { finishOnboarding(skipped = false) },
                onSkip = { finishOnboarding(skipped = true) },
                onManualEntry = {
                    finishOnboarding(skipped = false)
                    openManualEntry = true
                },
                onImportScreenshot = {
                    runCatching {
                        context.startActivity(com.qingheng.app.capture.screenshot.ScreenshotImportActivity.intent(context))
                    }.onSuccess {
                        finishOnboarding(skipped = false)
                    }.onFailure {
                        android.widget.Toast.makeText(
                            context, tr("无法打开截图导入"), android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onOpenAutomationGuide = {
                    // Keep the entire authorization flow in Settings. Opening it does
                    // not request any system permissions until the user selects a step.
                    onboarding.complete(skipped = false)
                    openAutomationSettings = true
                    navController.navigate(BottomNavItem.Settings.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onImportBills = {
                    finishOnboarding(skipped = false)
                    showBillImportSheet = true
                },
            )
        }
    }
}

internal sealed class BottomNavItem(val route: String, val label: String, val icon: ImageVector, val outlineIcon: ImageVector) {
    data object Transactions : BottomNavItem("transactions", "账单", Icons.AutoMirrored.Filled.List, Icons.AutoMirrored.Outlined.List)
    data object Calendar : BottomNavItem("calendar", "日历", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth)
    data object Stats : BottomNavItem("stats", "统计", Icons.Filled.PieChart, Icons.Outlined.PieChart)
    data object Budget : BottomNavItem("budget", "预算", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet)
    data object Settings : BottomNavItem("settings", "设置", Icons.Filled.Settings, Icons.Outlined.Settings)

    companion object {
        val ALL = listOf(Transactions, Calendar, Stats, Budget, Settings)
    }
}

internal const val DETAIL_TRANSITION_MS = 220
internal const val IOS_PUSH_TRANSITION_MS = 320

/** Chrome belongs exclusively to the tab surface, including transition frames. */
internal fun shouldShowMainChrome(route: String?, visibleRoutes: List<String>, tabs: Set<String>): Boolean =
    route in tabs && visibleRoutes.all { it in tabs }
