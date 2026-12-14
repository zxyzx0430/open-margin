package com.qingheng.app.ui.screen.settings

import com.qingheng.app.ui.motion.JourneyFold

import com.qingheng.app.R
import com.qingheng.app.onboarding.SupportedScenariosSheet
import com.qingheng.app.ui.components.rememberQingTitleCollapseState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.qingScrollToItem
import com.qingheng.app.ui.theme.rememberReduceMotion
import com.qingheng.app.ui.theme.qingColors
import com.qingheng.app.ui.components.QingSheetGrabber
import com.qingheng.app.ui.components.QingConfirmationSheet

import com.qingheng.app.ui.components.QingLargeTitle

import com.qingheng.app.ui.components.LocalQingChromeOverlap

import androidx.compose.ui.unit.sp
import com.qingheng.app.ui.theme.LocalQingAppearance
import com.qingheng.app.ui.theme.rememberQingAppearancePreferences
import com.qingheng.app.ui.theme.setQingRedIncome
import com.qingheng.app.i18n.tr
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import com.qingheng.app.ui.components.QingSwitch
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.qingheng.app.ui.components.rememberUpdateInstallController
import com.qingheng.app.backup.webdav.WebDavPrefs
import com.qingheng.app.backup.webdav.WebDavSettingsSnapshot
import com.qingheng.app.ui.screen.billimport.BillImportExportSheet
import com.qingheng.app.ui.screen.billimport.WebDavBackupSheet
import com.qingheng.app.ui.screen.billimport.BillImportViewModel
import com.qingheng.app.notification.accessibility.AccessibilityCaptureService
import com.qingheng.app.notification.accessibility.AccessibilityCaptureHealth
import com.qingheng.app.notification.accessibility.AccessibilityConnectionState
import com.qingheng.app.notification.accessibility.PageRecognitionState
import com.qingheng.app.notification.accessibility.PageRecognitionStatusMonitor
import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import java.text.DateFormat
import java.util.Date
import com.qingheng.app.BuildConfig
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.update.GitHubReleaseUpdateChecker
import com.qingheng.app.update.SiteUpdateChecker
import com.qingheng.app.update.SiteUpdateCoordinator
import com.qingheng.app.update.SiteUpdatePolicy
import com.qingheng.app.update.SiteUpdatePrefs
import com.qingheng.app.update.UpdateComponentScope
import com.qingheng.app.update.UpdateInstallFlow
import com.qingheng.app.update.UpdatePresentation
import com.qingheng.app.update.UpdateVersionPolicy
import com.qingheng.app.update.asCheckResult
import com.qingheng.app.sync.SyncCredentialState
import com.qingheng.app.sync.SyncCredentialStore
import com.qingheng.app.sync.SyncState
import com.qingheng.app.sync.SyncStateKind
import com.qingheng.app.sync.endpointHost
import com.qingheng.app.sync.readPendingCounts
import com.qingheng.app.sync.relativeSyncTime
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Store
import com.qingheng.app.data.category.CategoryCatalog
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.qingheng.app.notification.NotificationListenerHelper
import com.qingheng.app.notification.BatteryOptimizationPolicy
import com.qingheng.app.rom.DeviceRomDetector
import com.qingheng.app.rom.RomSettingsKind
import com.qingheng.app.rom.RomSettingsLauncher
import com.qingheng.app.notification.SmsPermissionHelper
import com.qingheng.app.sync.SyncResultCode
import com.qingheng.app.sync.TransactionSyncWorker
import com.qingheng.app.ui.components.AutomationStatus
import com.qingheng.app.ui.components.SectionHeader
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.QingWarning

/**
 * WebDAV 行的副标题。失败优先于「上次备份时间」和「已配置」：自动备份第一次
 * 就失败时 lastBackupMs 仍是 0，旧代码因此只显示「已配置」，看起来一切正常。
 */
internal fun webDavBackupSubtitle(
    snapshot: WebDavSettingsSnapshot,
    formatLastBackupTime: (Long) -> String,
): String = when {
    snapshot.passwordDecryptFailed -> tr("已保存的密码无法读取，点击重新填写")
    snapshot.lastBackupFailed -> tr("上次自动备份失败：%s").format(snapshot.lastBackupStatus)
    snapshot.lastBackupMs > 0L -> tr("上次备份：%s").format(formatLastBackupTime(snapshot.lastBackupMs))
    snapshot.isConfigured -> tr("已配置 · 点击管理备份与恢复")
    else -> tr("支持坚果云、群晖 NAS、Alist 自动防丢")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    onOpenMerchantRules: () -> Unit = {},
    onOpenMerchantIcons: () -> Unit = {},
    onOpenSyncSettings: () -> Unit = {},
    onOpenPendingConflicts: () -> Unit = {},
    onOpenTransactionDiagnostics: () -> Unit = {},
    onReplayOnboarding: () -> Unit = {},
    openAutomationSetup: Boolean = false,
    onAutomationOpened: () -> Unit = {},
    // 账单页横幅的「查看」：滚到最后的「关于与更新」卡片。
    focusUpdateCard: Boolean = false,
    onUpdateCardFocused: () -> Unit = {},
) {
    val keepAlive by viewModel.keepAliveEnabled.collectAsState()
    val successNotifications by viewModel.successNotificationsEnabled.collectAsState()
    val merchantRules by viewModel.merchantRules.collectAsState()
    val merchantRulesCorrupt by viewModel.merchantRulesCorrupt.collectAsState()
    val tags by viewModel.tags.collectAsState()
    val context = LocalContext.current
    val importViewModel: BillImportViewModel = hiltViewModel()
    val lifecycleOwner = LocalLifecycleOwner.current
    val syncPrefs = remember {
        context.getSharedPreferences(TransactionSyncWorker.PREFS, android.content.Context.MODE_PRIVATE)
    }
    val syncCredentials = remember(context) { SyncCredentialStore(context) }

    var accessibilityHealth by remember {
        mutableStateOf(AccessibilityCaptureHealth.snapshot(context))
    }
    var pageRecognitionStatus by remember {
        mutableStateOf(PageRecognitionStatusMonitor.snapshot(context))
    }
    var notificationEnabled by remember {
        mutableStateOf(NotificationListenerHelper.isEnabled(context))
    }
    var smsGranted by remember { mutableStateOf(SmsPermissionHelper.isGranted(context)) }
    var postNotificationsGranted by remember {
        mutableStateOf(areNotificationsGranted(context))
    }
    var pageRecognitionState by remember {
        mutableStateOf(AutomationStatus.pageRecognitionState(context))
    }
    var lastSyncMs by remember { mutableStateOf(syncPrefs.getLong("last_success_ms", 0L)) }
    var lastSyncCode by remember {
        mutableStateOf(syncPrefs.getString(TransactionSyncWorker.LAST_RESULT_CODE, null))
    }
    // 两个数字分开读：待上传是正常现象，冲突才需要警告色。
    var pendingUploads by remember {
        mutableStateOf(readPendingCounts(syncPrefs).uploads)
    }
    var pendingConflicts by remember {
        mutableStateOf(readPendingCounts(syncPrefs).conflicts)
    }
    var syncEnabled by remember { mutableStateOf(syncPrefs.getBoolean("enabled", false)) }
    val initialSyncCredential = remember { syncCredentials.read() }
    var syncConfigured by remember {
        mutableStateOf(
            initialSyncCredential is SyncCredentialState.Available &&
                SyncState.isConfigured(
                    syncPrefs.getString("url", ""),
                    initialSyncCredential.token,
                ),
        )
    }
    var syncNeedsReauth by remember {
        mutableStateOf(initialSyncCredential is SyncCredentialState.NeedsReauth)
    }
    var syncCredentialMessage by remember {
        mutableStateOf(
            (initialSyncCredential as? SyncCredentialState.NeedsReauth)?.message.orEmpty(),
        )
    }
    // 列表里只放主机名；完整地址留在同步设置页，避免 URL 从中间断行。
    var syncHost by remember {
        mutableStateOf(endpointHost(syncPrefs.getString("url", "")))
    }
    var detailDialog by rememberSaveable { mutableStateOf<String?>(null) }
    // 所有权限引导统一走 permission:<枚举>，弹窗内容按枚举分发，
    // 这样列表行只需要知道「哪一项」，不必各自记一个字符串 key。
    val openGuide: (PermissionGuide) -> Unit = { guide ->
        detailDialog = "permission:" + guide.name
    }
    var showExportGuide by remember { mutableStateOf(false) }
    var showImportExportSheet by remember { mutableStateOf(false) }
    var showExportSheet by rememberSaveable { mutableStateOf(false) }
    var preferBackup by rememberSaveable { mutableStateOf(false) }
    var showCategoryManager by remember { mutableStateOf(false) }
    var showTagManager by remember { mutableStateOf(false) }
    var showSupportedScenarios by remember { mutableStateOf(false) }
    var showWebDavBackup by remember { mutableStateOf(false) }
    // Draft lives at screen level so closing the drawer keeps what the user typed.
    var showHelpDrawer by rememberSaveable { mutableStateOf(false) }
    var helpDraft by rememberSaveable(stateSaver = HelpDraftSaver) { mutableStateOf(HelpDraft()) }
    var webDavSnap by remember { mutableStateOf(WebDavPrefs(context).read()) }
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val allCatalogCategories by categoryCatalog.categories.collectAsState()
    val activeCategoryCount = remember(allCatalogCategories) { allCatalogCategories.count { !it.isDeleted } }
    var permissionRefreshKey by remember { mutableStateOf(0) }
    var permissionsExpanded by rememberSaveable { mutableStateOf(false) }
    var batteryOptimizationMissing by remember {
        mutableStateOf(AutomationStatus.batteryOptimizationMissing(context))
    }
    val settingsListState = rememberLazyListState()
    val reduceMotion = rememberReduceMotion()
    val titleCollapse = rememberQingTitleCollapseState(settingsListState)

    LaunchedEffect(focusUpdateCard) {
        if (focusUpdateCard) {
            // 关于与更新卡片是列表最后一项，分组重排也不会影响目标位置。
            delay(200)
            var total = settingsListState.layoutInfo.totalItemsCount
            var attempts = 0
            while (total < 3 && attempts < 10) {
                delay(50)
                total = settingsListState.layoutInfo.totalItemsCount
                attempts++
            }
            val target = (total - 1).coerceAtLeast(0)
            runCatching { settingsListState.qingScrollToItem(target, reduceMotion) }
            onUpdateCardFocused()
        }
    }

    LaunchedEffect(openAutomationSetup) {
        if (openAutomationSetup) {
            detailDialog = "automation"
            onAutomationOpened()
        }
    }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        postNotificationsGranted = areNotificationsGranted(context)
        smsGranted = SmsPermissionHelper.isGranted(context)
        permissionRefreshKey++
    }

    fun requestGuidePermission(guide: PermissionGuide) {
        val permissions = permissionsForGuide(guide, Build.VERSION.SDK_INT)
        if (permissions.isNotEmpty()) {
            runtimePermissionLauncher.launch(permissions)
        } else if (guide == PermissionGuide.SYSTEM_NOTIFICATIONS) {
            // Below Android 13 the app notification switch only exists in Settings.
            openAppNotificationSettings(context)
        }
    }

    fun dismissImportExportSheet() {
        if (!importViewModel.state.value.importing) {
            showImportExportSheet = false
        preferBackup = false
            importViewModel.reset()
        }
    }

    LaunchedEffect(lifecycleOwner, permissionRefreshKey) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withContext(Dispatchers.IO) {
                    accessibilityHealth = AccessibilityCaptureHealth.snapshot(context)
                    pageRecognitionStatus = PageRecognitionStatusMonitor.snapshot(context)
                    notificationEnabled = NotificationListenerHelper.isEnabled(context)
                    smsGranted = SmsPermissionHelper.isGranted(context)
                    postNotificationsGranted = areNotificationsGranted(context)
                    pageRecognitionState =
                        AutomationStatus.pageRecognitionState(context)
                    lastSyncMs = syncPrefs.getLong("last_success_ms", 0L)
                    lastSyncCode = syncPrefs.getString(TransactionSyncWorker.LAST_RESULT_CODE, null)
                    pendingUploads = readPendingCounts(syncPrefs).uploads
                    pendingConflicts = readPendingCounts(syncPrefs).conflicts
                    syncEnabled = syncPrefs.getBoolean("enabled", false)
                    val credential = syncCredentials.read()
                    syncNeedsReauth = credential is SyncCredentialState.NeedsReauth
                    syncCredentialMessage =
                        (credential as? SyncCredentialState.NeedsReauth)?.message.orEmpty()
                    syncConfigured = credential is SyncCredentialState.Available &&
                        SyncState.isConfigured(
                            syncPrefs.getString("url", ""),
                            credential.token,
                        )
                    syncHost = endpointHost(syncPrefs.getString("url", ""))
                    batteryOptimizationMissing =
                        AutomationStatus.batteryOptimizationMissing(context)
                }
                delay(5_000L)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRefreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // UNKNOWN is not a reason to nag: capability checks treat it as satisfied.
    val pageRecognitionReady = pageRecognitionState != PageRecognitionState.DISABLED

    Scaffold(
        modifier = Modifier.nestedScroll(titleCollapse.connection),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { QingLargeTitle(tr("设置"), titleCollapse) },
    ) { innerPadding ->
        LazyColumn(
            state = settingsListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + LocalQingChromeOverlap.current),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "status_overview") {
                // 必选四项全绿才报「已就绪」。可选项（无障碍兜底、短信）不算，
                // 否则装完就是红的，红字就不值钱了。
                val requiredReady = requiredPermissionsReady(
                    notificationEnabled = notificationEnabled,
                    pageRecognitionEnabled = pageRecognitionReady,
                    postNotificationsGranted = postNotificationsGranted,
                    batteryOptimizationMissing = batteryOptimizationMissing,
                )
                val checking = pageRecognitionState == PageRecognitionState.UNKNOWN
                val needsAttention = !requiredReady || pendingConflicts > 0
                val overviewSubtitle = when {
                    pendingConflicts > 0 -> tr("%d 笔同步冲突待处理").format(pendingConflicts)
                    !notificationEnabled -> tr("未开启通知使用权，无法从付款通知记账")
                    !postNotificationsGranted -> tr("通知采集已授权，系统提醒未开启")
                    pageRecognitionState == PageRecognitionState.DISABLED ->
                        tr("页面识别未开启，账单细节读不到")
                    pageRecognitionState == PageRecognitionState.UNKNOWN -> tr("正在确认")
                    batteryOptimizationMissing -> tr("后台运行未配置，息屏后可能漏记")
                    else -> tr("权限已配置。下次付款后，请核对账单或待确认记录。")
                }
                SettingsGroupCard {
                    SettingsStatusRow(
                        icon = if (needsAttention) Icons.Filled.Warning else Icons.Filled.Notifications,
                        title = tr("采集与同步状态"),
                        subtitle = overviewSubtitle,
                        statusText = when {
                            needsAttention -> tr("待处理")
                            checking -> tr("正在确认")
                            else -> tr("已授权")
                        },
                        tone = when {
                            needsAttention -> StatusTone.WARNING
                            checking -> StatusTone.NEUTRAL
                            else -> StatusTone.POSITIVE
                        },
                        onClick = { permissionsExpanded = !permissionsExpanded },
                    )
                    if (pendingConflicts > 0) {
                        SettingsRowDivider()
                        SettingsStatusRow(
                            icon = Icons.Filled.Warning,
                            title = tr("同步冲突"),
                            subtitle = tr("逐笔核对后继续同步"),
                            statusText = tr("%d 笔").format(pendingConflicts),
                            tone = StatusTone.WARNING,
                            onClick = onOpenPendingConflicts,
                        )
                    }
                    JourneyFold(permissionsExpanded) {
                        Column {
                            SettingsRowDivider()
                            PermissionStatusGroup(
                                postNotificationsGranted = postNotificationsGranted,
                                notificationEnabled = notificationEnabled,
                                pageRecognitionState = pageRecognitionState,
                                smsGranted = smsGranted,
                                accessibilityHealth = accessibilityHealth,
                                batteryOptimizationMissing = batteryOptimizationMissing,
                                onOpenPermissionGuide = { guide -> openGuide(guide) },
                            )
                        }
                    }
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Notifications,
                        title = tr("自动记账向导"),
                        subtitle = if (requiredReady) tr("查看授权状态和验证方法")
                            else tr("继续配置通知、页面识别和后台运行，已完成的步骤会保留"),
                        onClick = { detailDialog = "automation" },
                    )
                }
            }

            item(key = "help_feedback_entry") {
                // One entry card, whole card clickable; the drawer owns every
                // FAQ, feedback and export action so the list stays scannable.
                SettingsGroupCard(onClick = { showHelpDrawer = true }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            SettingsRowTitle(tr("帮助与反馈"))
                            SettingsRowSubtitle(tr("查看常见问题、给我们反馈"))
                        }
                        Icon(
                            Icons.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            item { SettingsAppearanceSectionHeader(tr("记账与采集")) }
            item {
                SettingsGroupCard {
                    SettingsActionRow(
                        icon = Icons.Filled.Category,
                        title = tr("分类管理"),
                        subtitle = tr("已启用 %d 个分类 · 可自定义或删除").format(activeCategoryCount),
                        onClick = { showCategoryManager = true },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Label,
                        title = tr("标签管理"),
                        subtitle = tr("已创建 %d 个标签 · 新建、改名或删除").format(tags.size),
                        onClick = { showTagManager = true },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Store,
                        title = tr("商户图标管理"),
                        subtitle = tr("自定义图标与一键刷新老账本"),
                        onClick = onOpenMerchantIcons,
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Store,
                        title = tr("商户分类记忆"),
                        subtitle = when {
                            merchantRulesCorrupt -> tr("分类规则读取失败，请重新设置")
                            merchantRules.isEmpty() -> tr("修改分类即记住")
                            else -> merchantRules.size.toString() + " " + tr("个商户")
                        },
                        onClick = onOpenMerchantRules,
                    )
                }
            }
            item { SettingsAppearanceSectionHeader(tr("数据与同步")) }
            item {
                SyncOverviewGroup(
                    enabled = syncEnabled,
                    configured = syncConfigured,
                    needsReauth = syncNeedsReauth,
                    credentialMessage = syncCredentialMessage,
                    uploads = pendingUploads,
                    conflicts = pendingConflicts,
                    lastSuccessMs = lastSyncMs,
                    lastResultCode = lastSyncCode,
                    onOpenSyncStatus = onOpenSyncSettings,
                    onOpenPendingConflicts = onOpenPendingConflicts,
                )
            }
            item {
                SettingsGroupCard {
                    SettingsActionRow(
                        icon = Icons.Filled.Cloud,
                        title = tr("WebDAV 网盘自动备份"),
                        subtitle = webDavBackupSubtitle(webDavSnap) { ms ->
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(ms))
                        },
                        onClick = { showWebDavBackup = true },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.FileUpload,
                        title = tr("导入 / 导出账单"),
                        subtitle = tr("导入 CSV、按范围导出 CSV / Excel"),
                        onClick = {
                            showImportExportSheet = true
                        },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.HelpOutline,
                        title = tr("微信 / 支付宝导出账单教程"),
                        subtitle = tr("两分钟导出 CSV"),
                        onClick = { showExportGuide = true },
                    )
                }
            }

            item { SettingsAppearanceSectionHeader(tr("偏好设置")) }
            item {
                SettingsGroupCard {
                    SettingsSwitchRow(
                        icon = Icons.Filled.Notifications,
                        title = tr("常驻运行状态"),
                        subtitle = tr("通知栏显示采集状态"),
                        checked = keepAlive,
                        onCheckedChange = viewModel::setKeepAlive,
                    )
                    SettingsRowDivider()
                    SettingsSwitchRow(
                        icon = Icons.Filled.Notifications,
                        title = tr("自动记账成功提醒"),
                        subtitle = tr("入账后弹出提醒"),
                        checked = successNotifications,
                        onCheckedChange = viewModel::setSuccessNotifications,
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Cloud,
                        title = tr("常驻状态详情"),
                        subtitle = tr("连接状态与通知排查"),
                        onClick = { detailDialog = "keepAlive" },
                    )
                }
            }
            item { LanguageCard() }
            item { SettingsAppearanceSectionHeader(tr("外观")) }
            item { AppearancePreferencesCard() }

            item { SettingsAppearanceSectionHeader(tr("诊断与关于")) }
            item {
                SettingsGroupCard {
                    SettingsActionRow(
                        icon = Icons.Filled.BugReport,
                        title = tr("账单诊断日志"),
                        subtitle = tr("本机保存 7 天"),
                        onClick = onOpenTransactionDiagnostics,
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Security,
                        title = tr("诊断日志上传说明"),
                        subtitle = tr("上传内容、用途与保存期限"),
                        onClick = { detailDialog = "diagnosticsUploadPolicy" },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.Info,
                        title = tr("支持场景与能力说明"),
                        subtitle = tr("查看支持的记账方式、能力边界与隐私承诺"),
                        onClick = { showSupportedScenarios = true },
                    )
                    SettingsRowDivider()
                    SettingsActionRow(
                        icon = Icons.Filled.HelpOutline,
                        title = tr("重看引导"),
                        subtitle = tr("再次查看清衡的主要功能"),
                        onClick = onReplayOnboarding,
                    )
                }
            }
            item(key = "about_update") {
                AboutUpdateCard(
                    onOpenAbout = { detailDialog = "about" },
                    onOpenFeedback = { detailDialog = "feedback" },
                )
            }

        }

        if (showWebDavBackup) {
            WebDavBackupSheet(
                onDismiss = {
                    showWebDavBackup = false
                    webDavSnap = WebDavPrefs(context).read()
                },
            )
        }

        if (showCategoryManager) {
            CategoryManagerSheet(
                onDismiss = { showCategoryManager = false },
                countByCategory = viewModel::countByCategory,
                reassignCategory = viewModel::reassignCategory,
            )
        }

        if (showTagManager) {
            TagManagerSheet(
                tags = tags,
                onDismiss = { showTagManager = false },
                onCreate = viewModel::createTag,
                onRename = viewModel::renameTag,
                onDelete = viewModel::deleteTag,
                onUsageCount = viewModel::tagUsageCount,
            )
        }

        if (showSupportedScenarios) {
            SupportedScenariosSheet(onDismiss = { showSupportedScenarios = false })
        }

        if (showHelpDrawer) {
            HelpFeedbackDrawer(
                draft = helpDraft,
                onDraftChange = { helpDraft = it },
                onSendSuccess = { sentDescription, sentContact ->
                    // Clear only the fields the request actually carried; text
                    // typed while it was in flight stays.
                    helpDraft = helpDraft.copy(
                        description = if (helpDraft.description == sentDescription) "" else helpDraft.description,
                        contact = if (helpDraft.contact == sentContact) "" else helpDraft.contact,
                    )
                },
                onDismiss = { showHelpDrawer = false },
            )
        }

        if (showImportExportSheet) {
            val importSheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = true,
                confirmValueChange = { !importViewModel.state.value.importing },
            )
            ModalBottomSheet(
                containerColor = qingColors.surfaceSheet,
                shape = RoundedCornerShape(topStart = QingRadiusTokens.radiusHero, topEnd = QingRadiusTokens.radiusHero),
                dragHandle = { QingSheetGrabber() },
                onDismissRequest = { dismissImportExportSheet() },
                sheetState = importSheetState,
            ) {
                BillImportExportSheet(
                    onClose = { dismissImportExportSheet() },
                    onExportBills = {
                        // 导出有自己的范围/格式面板，先把导入面板关掉再打开，
                        // 避免两层 ModalBottomSheet 叠在一起。
                        dismissImportExportSheet()
                        showExportSheet = true
                    },
                    viewModel = importViewModel,
                    preferBackup = preferBackup,
                )
            }
        }

        if (showExportSheet) {
            BillExportSheet(
                viewModel = viewModel,
                onDismiss = { showExportSheet = false },
                onOpenBackup = {
                    showExportSheet = false
                    preferBackup = true
                    showImportExportSheet = true
                },
            )
        }

        detailDialog?.let { key ->
            when (key) {
                "automation" -> SettingsDetailDialog(
                    tr("自动记账设置"),
                    { detailDialog = null },
                ) {
                    AutomationSetupPanel(
                        notificationEnabled = notificationEnabled,
                        pageRecognitionReady = pageRecognitionReady,
                        checkingPageRecognition = pageRecognitionState == PageRecognitionState.UNKNOWN,
                        postNotificationsGranted = postNotificationsGranted,
                        onRequestReminder = { requestGuidePermission(PermissionGuide.SYSTEM_NOTIFICATIONS) },
                        onOpenNotificationSettings = {
                            NotificationListenerHelper.openSettings(context)
                        },
                        onOpenAccessibilitySettings = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                        onOpenReminderSettings = { openAppNotificationSettings(context) },
                        onRefresh = { permissionRefreshKey++ },
                        batteryOptimizationMissing = batteryOptimizationMissing,
                        onOpenRomGuide = { detailDialog = "romFromAutomation" },
                        onRequestBatteryAllowlist = {
                            requestBatteryOptimizationAllowlist(context)
                            permissionRefreshKey++
                        },
                        onFinish = { detailDialog = null },
                        // 跳过不等于放弃：关掉弹窗即可，进度由向导自己按真实权限状态重算，
                        // 下次进来自动落到第一个没做完的必选项上。
                        onSkipWizard = {
                            permissionsExpanded = true
                            detailDialog = null
                        },
                    )
                }
                "romFromAutomation" -> SettingsDetailDialog(
                    tr("后台运行设置"),
                    { detailDialog = "automation" },
                ) { RomGuideCard() }
                "accessibility" -> SettingsDetailDialog(tr("无障碍诊断"), { detailDialog = null }) {
                    AccessibilityCard(
                        health = accessibilityHealth,
                        pageRecognitionStatus = pageRecognitionStatus,
                        onRefresh = {
                            accessibilityHealth = AccessibilityCaptureHealth.snapshot(context)
                            pageRecognitionStatus = PageRecognitionStatusMonitor.snapshot(context)
                        },
                        onOpen = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                    )
                }
                "keepAlive" -> SettingsDetailDialog(tr("常驻运行状态"), { detailDialog = null }) {
                    KeepAlivePanel(
                        enabled = keepAlive,
                        onToggle = viewModel::setKeepAlive,
                        onOpenNotificationSettings = { openAppNotificationSettings(context) },
                    )
                }
                "feedback" -> FeedbackDialog(onDismiss = { detailDialog = null })
                "about" -> AboutDialog(onDismiss = { detailDialog = null })
                "diagnosticsUploadPolicy" ->
                    DiagnosticsUploadPolicyDialog(onDismiss = { detailDialog = null })
                else -> if (key.startsWith("permission:")) {
                    val guide = runCatching {
                        PermissionGuide.valueOf(key.removePrefix("permission:"))
                    }.getOrNull()
                    if (guide == null) {
                        detailDialog = null
                    } else {
                        PermissionGuideSheet(
                            guide = guide,
                            context = context,
                            notificationEnabled = notificationEnabled,
                            pageRecognitionState = pageRecognitionState,
                            postNotificationsGranted = postNotificationsGranted,
                            smsGranted = smsGranted,
                            accessibilityConnected =
                                accessibilityHealth.state == AccessibilityConnectionState.CONNECTED,
                            accessibilityAuthorized = accessibilityHealth.authorized,
                            batteryOptimizationMissing = batteryOptimizationMissing,
                            onDismiss = { detailDialog = null },
                            onRequestRuntimePermissions = { requestGuidePermission(guide) },
                            onRequestBatteryAllowlist = {
                                requestBatteryOptimizationAllowlist(context)
                                permissionRefreshKey++
                            },
                        )
                    }
                }
            }
        }
    }

    if (showExportGuide) {
        SettingsDetailDialog(
            title = tr("导出微信 / 支付宝账单"),
            onDismiss = { showExportGuide = false },
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = tr("微信"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = tr("我 → 服务 → 钱包 → 账单 → 右上角「…」→「下载账单」→「用于个人对账」→ 选时间范围 → 接收方式选「微信」，文件直接发到微信支付服务号，无需邮箱、无需解压；也可以选邮箱。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = tr("支付宝"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = tr("我的 → 账单 → 右上角「…」→「开具交易流水证明」→「用于个人对账」→ 选时间范围与交易类型 → 接收方式选「支付宝」，文件直接发到支付宝消息；也可以选邮箱。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Text(
                text = tr("导入时选择下载到的账单文件（CSV / XLSX）即可。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { showExportGuide = false },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = tr("知道了"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun openAppDetailsSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ),
        )
    }
}

/**
 * 尝试打开一个系统设置页，返回是否真的打开了。
 *
 * 判据是 `startActivity` 有没有抛异常，而不是 `resolveActivity`：Android 11+ 的包可见性
 * 会把部分可用的系统设置页误报成「不可解析」，拿它当门禁会让这台机器永远进不去。
 * 真没有这一档设置页时，`startActivity` 会抛 `ActivityNotFoundException`，交给下一档。
 */
private fun tryLaunchSettings(context: Context, intent: Intent): Boolean =
    runCatching { context.startActivity(intent) }.isSuccess

/**
 * 只在用户主动点击电池白名单入口时调用，启动时不申请。
 *
 * 逐级退让，任何一步失败都不影响下一步，也不崩：
 * 1. 系统原生「忽略电池优化」申请框（manifest 里有 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）；
 * 2. 「电池优化」列表页，用户自己在里面找到本应用；
 * 3. 应用信息页，至少让用户能改省电策略。
 */
private fun requestBatteryOptimizationAllowlist(context: Context) {
    val requestIntent = Intent(
        BatteryOptimizationPolicy.requestIntentAction(),
        Uri.parse(BatteryOptimizationPolicy.dataUri(context.packageName)),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (tryLaunchSettings(context, requestIntent)) return

    val listIntent = Intent(BatteryOptimizationPolicy.fallbackIntentAction())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (tryLaunchSettings(context, listIntent)) return

    openAppDetailsSettings(context)
}

@Composable
private fun SyncOverviewGroup(
    enabled: Boolean,
    configured: Boolean,
    needsReauth: Boolean,
    credentialMessage: String,
    uploads: Int,
    conflicts: Int,
    lastSuccessMs: Long,
    lastResultCode: String?,
    onOpenSyncStatus: () -> Unit,
    onOpenPendingConflicts: () -> Unit,
) {
    val kind = SyncState.of(
        enabled = enabled,
        configured = configured,
        code = SyncResultCode.from(lastResultCode),
        lastSuccessMs = lastSuccessMs,
        needsReauth = needsReauth,
    )
    val syncTone = when (kind) {
        SyncStateKind.OK -> StatusTone.POSITIVE
        SyncStateKind.RETRY, SyncStateKind.BLOCKED, SyncStateKind.AUTH,
        SyncStateKind.REAUTH -> StatusTone.ERROR
        SyncStateKind.NOT_ENABLED, SyncStateKind.NOT_CONFIGURED, SyncStateKind.NEVER_RUN ->
            StatusTone.NEUTRAL
    }
    // 标题就是「最近同步」，副标题只给相对时间，不再复述状态词。
    // 凭据解不开时副标题改为原因，避免用户在设置页只看到一个红点。
    val lastSyncSubtitle = if (needsReauth && credentialMessage.isNotBlank()) {
        tr(credentialMessage)
    } else if (lastSuccessMs > 0L) {
        relativeSyncTime(lastSuccessMs)
    } else {
        tr("尚未同步")
    }
    // 待上传是正常现象（中性），只有真冲突才是警告。
    val pendingBadge = when {
        conflicts > 0 -> String.format(Locale.getDefault(), tr("%d 笔冲突"), conflicts)
        uploads > 0 -> String.format(Locale.getDefault(), tr("%d 笔待上传"), uploads)
        else -> tr("无待上传")
    }
    val pendingSubtitle = when {
        conflicts > 0 && uploads > 0 ->
            String.format(Locale.getDefault(), tr("%d 笔修改待上传"), uploads)
        conflicts > 0 -> tr("逐笔核对后才能继续同步")
        uploads > 0 -> String.format(Locale.getDefault(), tr("%d 笔修改待上传"), uploads)
        else -> tr("没有待上传的修改")
    }
    SettingsGroupCard {
        SettingsStatusRow(
            icon = Icons.Filled.Cloud,
            title = tr("同步状态"),
            subtitle = lastSyncSubtitle,
            statusText = tr(kind.label),
            tone = syncTone,
            onClick = onOpenSyncStatus,
        )
        SettingsRowDivider()
        SettingsStatusRow(
            icon = Icons.Filled.Warning,
            title = tr("待处理"),
            subtitle = pendingSubtitle,
            statusText = pendingBadge,
            tone = if (conflicts > 0) StatusTone.WARNING else StatusTone.NEUTRAL,
            onClick = onOpenPendingConflicts,
        )
    }
}

/**
 * 「必选」和「可选」之间的分界线。
 *
 * 一行小字加一条细线，比在每行副标题里写「可选」更省——副标题里写，
 * 用户得逐行读才拼得出整张图的规则；这里一句话就把下半区定性了。
 */
@Composable
private fun OptionalPermissionsDivider() {
    SettingsRowDivider()
    Text(
        text = tr("以下为可选，不开也能记账"),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 46.dp, top = 10.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PermissionStatusGroup(
    postNotificationsGranted: Boolean,
    notificationEnabled: Boolean,
    pageRecognitionState: PageRecognitionState,
    smsGranted: Boolean,
    accessibilityHealth: AccessibilityCaptureHealth.Snapshot,
    batteryOptimizationMissing: Boolean,
    onOpenPermissionGuide: (PermissionGuide) -> Unit,
) {
    val accessibilityStatus = when (accessibilityHealth.state) {
        AccessibilityConnectionState.CONNECTED -> tr("已连接")
        AccessibilityConnectionState.AUTHORIZED_NOT_CONNECTED -> tr("已授权 · 未连接")
        AccessibilityConnectionState.PERMISSION_OFF ->
            if (pageRecognitionState == PageRecognitionState.ENABLED) {
                tr("已被页面识别接管")
            } else {
                tr("可选（推荐开启页面识别）")
            }
    }
    val accessibilityTone = when (accessibilityHealth.state) {
        AccessibilityConnectionState.CONNECTED -> StatusTone.POSITIVE
        AccessibilityConnectionState.AUTHORIZED_NOT_CONNECTED -> StatusTone.WARNING
        AccessibilityConnectionState.PERMISSION_OFF -> StatusTone.NEUTRAL
    }
    // 副标题只写功能，不再追加「上次断开（原因）」：那是诊断信息，详情在无障碍诊断页。
    val accessibilitySubtitle = tr("转账与红包入账")
    Column {
        // 顺序按「必须 / 可选」分组，必选的在前。
        // 以前可选项（无障碍兜底、短信）夹在必选项中间，读下来分不清哪个不开就抓不到账，
        // 用户会以为「都差不多能不开」，结果漏记了才发现。现在中间有一条明确的界。
        SettingsStatusRow(
            icon = Icons.Filled.Notifications,
            title = tr("系统通知"),
            subtitle = tr("常驻状态与提醒"),
            statusText = if (postNotificationsGranted) tr("已允许") else tr("未允许"),
            tone = if (postNotificationsGranted) StatusTone.POSITIVE else StatusTone.ERROR,
            onClick = { onOpenPermissionGuide(PermissionGuide.SYSTEM_NOTIFICATIONS) },
        )
        SettingsRowDivider()
        SettingsStatusRow(
            icon = Icons.Filled.Notifications,
            title = tr("通知使用权"),
            subtitle = tr("抓取支付通知") + " · " + tr("必选"),
            statusText = if (notificationEnabled) tr("已授权") else tr("未授权"),
            tone = if (notificationEnabled) StatusTone.POSITIVE else StatusTone.ERROR,
            onClick = { onOpenPermissionGuide(PermissionGuide.NOTIFICATION_ACCESS) },
        )
        SettingsRowDivider()
        SettingsStatusRow(
            icon = Icons.Filled.Visibility,
            title = tr("页面识别"),
            subtitle = tr("识别付款、转账、红包、账单") + " · " + tr("必选"),
            statusText = AutomationStatus.pageRecognitionStatusText(pageRecognitionState) { tr(it) },
            tone = when (pageRecognitionState) {
                PageRecognitionState.ENABLED -> StatusTone.POSITIVE
                PageRecognitionState.DISABLED -> StatusTone.ERROR
                PageRecognitionState.UNKNOWN -> StatusTone.NEUTRAL
            },
            onClick = { onOpenPermissionGuide(PermissionGuide.PAGE_RECOGNITION) },
        )
        SettingsRowDivider()
        // 后台运行与电池白名单同样必选：它们决定采集能不能一直跑。
        BackgroundConfigurationRows(
            batteryOptimizationMissing = batteryOptimizationMissing,
            onOpenBackgroundGuide = { onOpenPermissionGuide(PermissionGuide.BACKGROUND_RUNNING) },
            onOpenBatteryGuide = { onOpenPermissionGuide(PermissionGuide.BATTERY_ALLOWLIST) },
        )

        OptionalPermissionsDivider()

        // 可选区第一项。Play 版整块（含它前面的分隔线）不渲染，由区块自己判断。
        ScreenshotWatchSection()

        if (accessibilityHealth.state != AccessibilityConnectionState.PERMISSION_OFF) {
            SettingsStatusRow(
                icon = Icons.Filled.AccessibilityNew,
                title = tr("无障碍兜底"),
                subtitle = accessibilitySubtitle + " · " + tr("可选"),
                statusText = accessibilityStatus,
                tone = accessibilityTone,
                onClick = { onOpenPermissionGuide(PermissionGuide.ACCESSIBILITY_FALLBACK) },
            )
            SettingsRowDivider()
        }
        SettingsStatusRow(
            icon = Icons.Filled.Sms,
            title = tr("短信权限"),
            subtitle = tr("银行短信") + " · " + tr("可选"),
            statusText = if (smsGranted) tr("已授权") else tr("未开启"),
            tone = if (smsGranted) StatusTone.POSITIVE else StatusTone.NEUTRAL,
            onClick = { onOpenPermissionGuide(PermissionGuide.SMS) },
        )
    }

}


private fun areNotificationsGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return false
    }
    return NotificationManagerCompat.from(context).areNotificationsEnabled()
}

// 跟着 AutomationWizardStep 的项数走：加了一步却忘了改这个数，
// 进度会显示成「4/4」而实际还有下一屏，用户以为完了。
private val AUTOMATION_WIZARD_STEPS = AutomationWizardStep.entries.size

// Never show a bank SMS prompt after the user chose only app notifications.
internal fun permissionsForGuide(guide: PermissionGuide, sdk: Int): Array<String> = when (guide) {
    PermissionGuide.SYSTEM_NOTIFICATIONS ->
        if (sdk >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        else emptyArray()
    PermissionGuide.SMS -> SmsPermissionHelper.REQUIRED_PERMISSIONS.copyOf()
    else -> emptyArray()
}

internal enum class AutomationWizardStep {
    RUNTIME_PERMISSIONS,
    NOTIFICATION_ACCESS,
    PAGE_RECOGNITION,
    // 后台运行与白名单也是必选：前面三项都开了，系统省电照样能把进程收走，
    // 用户会以为「向导走完了怎么还漏记」。所以必须在向导里走一遭。
    BACKGROUND_CONFIG,
    ROM_GUIDANCE,
}

/**
 * 从第一个没完成的必选项开始，而不是永远从第一步重来。
 *
 * 用户跳过向导后下次再进来，如果又要从「允许通知」看一遍，他会直接关掉——
 * 已经做过的事不该再问一次。所以按当前真实状态算出该从哪一步接上。
 */
internal fun initialWizardStep(
    notificationListenerEnabled: Boolean,
    pageRecognitionReady: Boolean,
    postNotificationsGranted: Boolean,
    batteryOptimizationMissing: Boolean,
): AutomationWizardStep = when {
    !postNotificationsGranted -> AutomationWizardStep.RUNTIME_PERMISSIONS
    !notificationListenerEnabled -> AutomationWizardStep.NOTIFICATION_ACCESS
    !pageRecognitionReady -> AutomationWizardStep.PAGE_RECOGNITION
    batteryOptimizationMissing -> AutomationWizardStep.BACKGROUND_CONFIG
    else -> AutomationWizardStep.ROM_GUIDANCE
}

// Advancing in a session never skips the background guide. On a new
// visit initialWizardStep instead resumes at the first missing permission.
internal fun nextWizardStep(step: AutomationWizardStep): AutomationWizardStep =
    AutomationWizardStep.entries.getOrNull(step.ordinal + 1) ?: step

// A deferred reminder does not imply consent. Visit the remaining capture steps
// and background guidance, but keep the missing reminder in the final summary.
internal fun afterReminderStep(listenerEnabled: Boolean, recognitionReady: Boolean): AutomationWizardStep =
    when {
        !listenerEnabled -> AutomationWizardStep.NOTIFICATION_ACCESS
        !recognitionReady -> AutomationWizardStep.PAGE_RECOGNITION
        else -> AutomationWizardStep.BACKGROUND_CONFIG
    }

private fun wizardProgress(step: AutomationWizardStep): String =
    String.format(Locale.getDefault(), "%d/%d", step.ordinal + 1, AUTOMATION_WIZARD_STEPS)

@Composable
private fun AutomationSetupPanel(
    notificationEnabled: Boolean,
    pageRecognitionReady: Boolean,
    checkingPageRecognition: Boolean,
    postNotificationsGranted: Boolean,
    onRequestReminder: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenReminderSettings: () -> Unit,
    onRefresh: () -> Unit,
    batteryOptimizationMissing: Boolean,
    onOpenRomGuide: () -> Unit,
    onRequestBatteryAllowlist: () -> Unit,
    onFinish: () -> Unit,
    onSkipWizard: () -> Unit,
) {
    // 进度不存盘也算「保留状态」：每次进来按真实权限重新算起点，
    // 已经开过的项本来就不会再问。存一份写死的 step 反而会跟权限状态打架
    // ——用户在外面手动开好了，回来还停在那一步，比不存更让人困惑。
    val resumeStep = initialWizardStep(
        notificationListenerEnabled = notificationEnabled,
        pageRecognitionReady = pageRecognitionReady,
        postNotificationsGranted = postNotificationsGranted,
        batteryOptimizationMissing = batteryOptimizationMissing,
    )
    var step by rememberSaveable { mutableStateOf(resumeStep) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val requiredReady = resumeStep == AutomationWizardStep.ROM_GUIDANCE

    when (val displayedStep = step) {
        AutomationWizardStep.RUNTIME_PERMISSIONS -> {
            val useSettings = attempted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
            val continueSetup: () -> Unit = {
                step = afterReminderStep(notificationEnabled, pageRecognitionReady)
                attempted = false
            }
            AutomationStepCard(
                stepLabel = wizardProgress(step),
                stepIndex = step.ordinal + 1,
                title = tr("接收清衡的记账提醒"),
                body = tr("这一步只允许清衡发提醒。读取付款通知需要单独开启「通知使用权」。"),
                status = when {
                    postNotificationsGranted -> tr("已允许")
                    attempted -> tr("提醒未开启，你仍可继续配置。")
                    else -> null
                },
                statusIsError = false,
                primaryLabel = when {
                    postNotificationsGranted -> tr("下一步")
                    useSettings -> tr("打开通知设置")
                    else -> tr("允许通知")
                },
                onPrimary = {
                    when {
                        postNotificationsGranted -> continueSetup()
                        useSettings -> onOpenReminderSettings()
                        else -> {
                            attempted = true
                            onRequestReminder()
                        }
                    }
                },
                secondaryLabel = if (!postNotificationsGranted) tr("先不开提醒，继续配置") else null,
                onSecondary = continueSetup,
                skipLabel = tr("退出向导，稍后继续"),
                onSkip = onSkipWizard,
            )
        }
        AutomationWizardStep.NOTIFICATION_ACCESS -> {
            AutomationStepCard(
            stepLabel = wizardProgress(step),
            stepIndex = step.ordinal + 1,
            title = tr("开启通知使用权"),
                body = tr("这项权限让清衡读取通知，用于识别付款，与发提醒不同。") +
                    "\n" + numberedPermissionSteps(notificationAccessSteps()),
            status = if (attempted && !notificationEnabled) {
                tr("尚未检测到，请确认已开启后重试。")
            } else null,
            statusIsError = attempted && !notificationEnabled,
            primaryLabel = if (notificationEnabled) tr("下一步") else tr("去通知使用权设置"),
            onPrimary = {
                if (notificationEnabled) {
                    step = nextWizardStep(displayedStep)
                    attempted = false
                } else {
                    attempted = true
                    onOpenNotificationSettings()
                }
            },
            secondaryLabel = if (attempted && !notificationEnabled) tr("重新检查") else null,
            onSecondary = onRefresh,
            skipLabel = tr("退出向导，稍后继续"),
            onSkip = onSkipWizard,
        )
            RestrictedSettingsHint()
        }
        AutomationWizardStep.PAGE_RECOGNITION -> {
            AutomationStepCard(
            stepLabel = wizardProgress(step),
            stepIndex = step.ordinal + 1,
            title = tr("开启页面识别"),
            body = numberedPermissionSteps(pageRecognitionSteps()),
            status = if (attempted && !pageRecognitionReady) {
                tr("尚未检测到，请确认已开启后重试。")
            } else null,
            statusIsError = attempted && !pageRecognitionReady,
            primaryLabel = if (pageRecognitionReady) tr("下一步") else tr("去无障碍设置"),
            onPrimary = {
                if (pageRecognitionReady) {
                    step = nextWizardStep(displayedStep)
                    attempted = false
                } else {
                    attempted = true
                    onOpenAccessibilitySettings()
                }
            },
            secondaryLabel = if (attempted && !pageRecognitionReady) tr("重新检查") else null,
            onSecondary = onRefresh,
            skipLabel = tr("退出向导，稍后继续"),
            onSkip = onSkipWizard,
        )
            RestrictedSettingsHint()
        }
        AutomationWizardStep.BACKGROUND_CONFIG -> AutomationStepCard(
            stepLabel = wizardProgress(step),
            stepIndex = step.ordinal + 1,
            title = tr("让它在后台活下来"),
            body = tr("前面几项都开了，系统省电仍可能在息屏后回收进程，导致漏记。") +
                tr("这一步有两件事：把清衡加进电池优化白名单，再到机型设置里允许自启动和后台运行。"),
            status = if (batteryOptimizationMissing) {
                tr("电池优化白名单还没加，点下面第一项。")
            } else {
                tr("白名单已加。自启动无法自动检测，确认开过就继续。")
            },
            statusIsError = batteryOptimizationMissing,
            primaryLabel = if (batteryOptimizationMissing) tr("加入电池白名单") else tr("下一步"),
            onPrimary = {
                if (batteryOptimizationMissing) {
                    onRequestBatteryAllowlist()
                } else {
                    step = nextWizardStep(displayedStep)
                }
            },
            secondaryLabel = tr("看机型设置路径"),
            onSecondary = onOpenRomGuide,
            skipLabel = tr("退出向导，稍后继续"),
            onSkip = onSkipWizard,
        )
        AutomationWizardStep.ROM_GUIDANCE -> {
            if (requiredReady) {
                AutomationStepCard(
                    stepLabel = wizardProgress(step),
                    stepIndex = step.ordinal + 1,
                    title = if (checkingPageRecognition) tr("正在确认页面识别") else tr("权限已配置"),
                    body = tr("授权不代表已记账。下次付款后，回到账单核对金额和时间，再查看待确认记录。两处都没有时，请在设置中检查采集与同步状态。"),
                    status = null,
                    statusIsError = false,
                    primaryLabel = tr("完成"),
                    onPrimary = onFinish,
                )
            } else {
                val missingNames = buildList {
                    if (!postNotificationsGranted) add(tr("系统通知"))
                    if (!notificationEnabled) add(tr("通知使用权"))
                    if (!pageRecognitionReady) add(tr("页面识别"))
                    if (batteryOptimizationMissing) add(tr("电池优化白名单"))
                }
                AutomationStepCard(
                    stepLabel = wizardProgress(step),
                    stepIndex = step.ordinal + 1,
                    title = String.format(
                        Locale.getDefault(),
                        tr("还缺 %d 项"),
                        missingNames.size,
                    ),
                    body = tr("缺少：") + missingNames.joinToString(" / "),
                    status = if (!postNotificationsGranted) tr("提醒未开启，你仍可保留其他设置。") else null,
                    statusIsError = false,
                    primaryLabel = tr("继续配置"),
                    onPrimary = {
                        step = resumeStep
                        attempted = false
                    },
                    secondaryLabel = tr("暂不配置，返回设置"),
                    onSecondary = onSkipWizard,
                )
            }
            Text(
                text = tr("手机的自启动和后台运行限制无法自动检测，请按机型指南核对。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsGroupCard {
                BackgroundConfigurationRows(
                    batteryOptimizationMissing = batteryOptimizationMissing,
                    onOpenBackgroundGuide = onOpenRomGuide,
                    onOpenBatteryGuide = onRequestBatteryAllowlist,
                )
            }
        }
    }
}

/**
 * Android 13+ sideloaded official builds may have a disabled toggle until
 * the user explicitly opts in from App info. We never bypass that approval.
 */
@Composable
private fun RestrictedSettingsHint() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(tr("权限开关灰显或提示受限制？"), style = MaterialTheme.typography.titleSmall)
            Text(tr("① 打开本应用信息，点右上角菜单。"),
                style = MaterialTheme.typography.bodySmall)
            Text(tr("② 选择「允许受限制的设置」，返回重新开启通知使用权或页面识别。"),
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { RomSettingsLauncher.openAppDetails(context) }) {
                Text(tr("打开本应用信息"))
            }
        }
    }
}

@Composable
private fun AutomationStepCard(
    stepLabel: String,
    stepIndex: Int = 0,
    title: String,
    body: String,
    status: String?,
    statusIsError: Boolean,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    // 「跳过」不占主按钮位：跳过是个允许但不想鼓励的动作，
    // 跟主按钮并列会让人以为两条路一样好。放成一行弱化文字，需要的人找得到。
    skipLabel: String? = null,
    onSkip: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Text(
                    text = stepLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            LinearProgressIndicator(
                progress = { (stepIndex / AUTOMATION_WIZARD_STEPS.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (status != null) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusIsError) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Button(
            onClick = onPrimary,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val secondaryAction = onSecondary
        if (secondaryLabel != null && secondaryAction != null) {
            TextButton(
                onClick = secondaryAction,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(secondaryLabel)
            }
        }
        val skipAction = onSkip
        if (skipLabel != null && skipAction != null) {
            TextButton(
                onClick = skipAction,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = skipLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun SettingsDetailDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    com.qingheng.app.ui.components.QingGestureSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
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
            content()
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

internal fun openAppNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@Composable
private fun SuccessNotificationCard(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("自动记账成功提醒"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (enabled) tr("已开启：保存后显示金额、商户和时间")
                               else tr("已关闭：不显示成功通知"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                QingSwitch(checked = enabled, onCheckedChange = onToggle)
            }
            HorizontalDivider()
            Text(
                text = tr("使用低优先级、静音通知，不打断正在进行的支付。只有实际保存成功后才提示；") +
                       tr("采集失败、权限异常等重要告警不受此开关影响。待确认重复提示也不受此开关影响。若系统通知权限未开启，此开关不会生效。"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    desc: String,
    buttonText: String,
    onClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            FilledTonalButton(onClick = onClick) {
                Text(buttonText)
            }
        }
    }
}

@Composable
private fun AccessibilityCard(
    health: AccessibilityCaptureHealth.Snapshot,
    pageRecognitionStatus: PageRecognitionStatusMonitor.Snapshot,
    onRefresh: () -> Unit,
    onOpen: () -> Unit,
) {
    val enabled = health.authorized
    val statusTone = when (health.state) {
        AccessibilityConnectionState.CONNECTED -> StatusTone.POSITIVE
        AccessibilityConnectionState.PERMISSION_OFF -> StatusTone.ERROR
        else -> StatusTone.WARNING
    }
    val statusColor = when (statusTone) {
        StatusTone.POSITIVE -> QingIncome
        StatusTone.ERROR -> MaterialTheme.colorScheme.error
        StatusTone.WARNING -> QingWarning
        StatusTone.NEUTRAL -> QingTextSecondary
    }
    val statusText = when (health.state) {
        AccessibilityConnectionState.PERMISSION_OFF -> tr("未授权：无法采集")
        AccessibilityConnectionState.AUTHORIZED_NOT_CONNECTED -> tr("已授权 · 未连接")
        AccessibilityConnectionState.CONNECTED -> tr("已连接（不代表已抓取支付记录）")
    }
    val badgeText = when (health.state) {
        AccessibilityConnectionState.PERMISSION_OFF -> tr("未授权")
        AccessibilityConnectionState.AUTHORIZED_NOT_CONNECTED -> tr("已授权 · 未连接")
        AccessibilityConnectionState.CONNECTED -> tr("已连接")
    }
    val description = when (health.state) {
        AccessibilityConnectionState.PERMISSION_OFF ->
            tr("通知里不含金额的微信转账/红包、支付宝转账，需要无障碍服务兜底。")
        AccessibilityConnectionState.AUTHORIZED_NOT_CONNECTED ->
            tr("已授权，但服务当前未连接；连接恢复后才能处理没有通知的场景。")
        AccessibilityConnectionState.CONNECTED ->
            tr("微信转账/红包、支付宝转账入账等没有通知的场景会自动抓取。")
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr("无障碍兜底"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SoftBadge(
                    text = badgeText,
                    tone = statusTone,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = tr("实际运行状态"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = statusColor,
            )
            Text(
                "${tr("上次连接")}：${formatHealthTime(health.connectedAtMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
            Text(
                "${tr("上次页面事件")}：${formatHealthTime(health.eventAtMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
            if (health.disconnectedAtMs > 0L) {
                val reason = health.disconnectedReason.takeIf { it.isNotBlank() }
                Text(
                    "${tr("上次断开")}：${formatHealthTime(health.disconnectedAtMs)}" +
                        (reason?.let { "（$it）" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            if (health.errorAtMs > 0L) {
                Text(
                    "${tr("上次异常")}：${formatHealthTime(health.errorAtMs)}，" +
                        "${tr("阶段")} ${health.errorStage}，${tr("类型")} ${health.errorKind}" +
                        "（${tr("累计")} ${health.errorCount} ${tr("次")}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = tr("页面识别状态变化"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
            )
            val lastOffAtMs = pageRecognitionStatus.lastOffAtMs
            if (lastOffAtMs > 0L) {
                Text(
                    text = tr("最近一次关闭：%s · 当时：%s").format(
                        formatHealthTime(lastOffAtMs),
                        tr(
                            pageRecognitionStatus.lastOffLabel
                                .ifBlank { ServiceSettingLabel.UNREADABLE },
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            } else {
                Text(
                    text = tr("暂无记录"),
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            OutlinedButton(onClick = onRefresh) {
                Text(tr("刷新实际运行状态"))
            }
            Text(
                tr("仅在本机保存连接时间、事件时间和异常类名；不会在诊断信息中保存聊天内容、商户或金额。"),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = tr("隐私说明"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = tr("无障碍权限会让本应用看到微信、支付宝两个 app 内的所有窗口内容。") +
                    tr("我们已通过 packageNames 限定仅监听这两个包名（不会读取你打开的其他 app），") +
                    tr("金额与商户信息默认只存在本机；若您主动开启 VPS 同步，则会上传结构化交易字段。"),
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )

            Button(
                onClick = onOpen,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (enabled) tr("去无障碍设置（管理/关闭）") else tr("去无障碍设置（开启）"))
            }
        }
    }
}

private fun formatHealthTime(timestampMs: Long): String =
    if (timestampMs <= 0L) tr("尚无记录")
    else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(timestampMs))

/** Shared optional settings in the top configuration group and the wizard. */
@Composable
private fun BackgroundConfigurationRows(
    batteryOptimizationMissing: Boolean,
    onOpenBackgroundGuide: () -> Unit,
    onOpenBatteryGuide: () -> Unit,
) {
    // 后台运行是必选：没开就标红，副标题也不写「可选」。
    // 小字说明全部搬进各自的弹窗——列表里留一段解释，用户仍然不知道点进去会看到什么，
    // 而且它把行高撑起来，一屏看不到几项。
    SettingsStatusRow(
        icon = Icons.Filled.Notifications,
        title = tr("后台运行设置"),
        subtitle = tr("自启动与省电策略"),
        statusText = if (batteryOptimizationMissing) tr("未开启") else tr("已开启"),
        // 自启动无法可靠探测，所以这里只在白名单缺失时标红：
        // 用一个读不到的值去报警，用户会陷入「我明明开了还是红的」。
        tone = if (batteryOptimizationMissing) StatusTone.WARNING else StatusTone.POSITIVE,
        onClick = onOpenBackgroundGuide,
    )
    SettingsRowDivider()
    SettingsStatusRow(
        icon = Icons.Filled.Notifications,
        title = tr("电池优化白名单"),
        subtitle = if (batteryOptimizationMissing) tr("申请忽略电池优化") else tr("已加入白名单"),
        statusText = if (batteryOptimizationMissing) tr("未允许") else tr("已允许"),
        tone = if (batteryOptimizationMissing) StatusTone.ERROR else StatusTone.POSITIVE,
        onClick = onOpenBatteryGuide,
    )
}

@Composable
private fun RomGuideCard() {
    val context = LocalContext.current
    val profile = remember { DeviceRomDetector.current() }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = tr("当前系统：") + profile.family.name + " · " + profile.version,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { RomSettingsLauncher.open(context, RomSettingsKind.AUTOSTART) },
        ) { Text(tr("打开自启动管理")) }
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { RomSettingsLauncher.open(context, RomSettingsKind.BATTERY) },
        ) { Text(tr("打开后台耗电设置")) }
        Text(
            text = tr("所有机型都建议开启页面识别。若系统屏蔽部分支付页面事件，请同时开启通知使用权和新截图自动识别补偿。"),
            style = MaterialTheme.typography.bodySmall,
        )
        RestrictedSettingsHint()
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = tr("为什么需要？"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = tr("小米、华为、OPPO、vivo 等国产 ROM 默认会激进省电，把不常用的 app 进程彻底杀掉，") +
                           tr("导致支付通知到达时本应用没法被系统拉起，漏抓账单。") +
                           tr("需要手动把本应用同时加进各家的「自启动」和「允许后台运行」两份白名单——只开其中一项通常不够。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = tr("部分机型上，页面识别开着也可能过一段时间变成关闭。发现漏记时，先回来看它是否仍然开启；如果已经关了，重新打开，并确认自启动和耗电管理都仍然允许。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        RomEntry(
            brand = tr("小米 / Redmi"),
            path = tr("设置 → 应用设置 → 应用管理 → 找到本应用 → 「自启动」打开 +「省电策略」选「无限制」"),
        )
        RomEntry(
            brand = tr("华为 / 荣耀"),
            path = tr("设置 → 应用 → 应用启动管理 → 找到本应用 → 关闭「自动管理」→ 手动管理三项全开"),
        )
        RomEntry(
            brand = tr("OPPO / 一加 / realme"),
            path = tr("设置 → 电池 → 应用耗电管理 → 找到本应用 → 允许后台运行（部分版本叫「允许完全后台行为」）+ 允许关联启动（本页若有「自启动」一并打开）；再到「设置 → 应用 → 应用启动管理」允许自启动（部分版本在：手机管家 → 权限隐私 → 自启动管理）"),
        )
        RomEntry(
            brand = "vivo / iQOO",
            path = tr("设置 → 电池 → 后台耗电管理（部分版本叫「后台应用管理」）→ 找到本应用 → 允许后台运行 / 允许后台高耗电；再到 i管家 → 应用管理 → 权限管理 → 自启动 → 允许自启动"),
        )
        RomEntry(
            brand = tr("三星"),
            path = tr("设置 → 设备维护 → 电池 → 未受监视应用 → 添加本应用"),
        )
        RomEntry(
            brand = tr("原生 Android (Pixel)"),
            path = tr("一般不用动。如有问题：设置 → 电池 → 电池优化 → 本应用 → 不优化"),
        )
    }
}

@Composable
private fun pageRecognitionSteps(): List<String> = listOf(
    tr("路径：设置 → 无障碍 → 已下载的应用（部分品牌叫「已安装的服务」）。"),
    tr("找到「%s」，打开「使用服务」，在系统弹窗中确认。").format(
        stringResource(R.string.page_recognition_service_label),
    ),
    tr("不用开启「%s」。开启后返回清衡，确认显示「已开启」。").format(
        stringResource(R.string.accessibility_fallback_service_label),
    ),
)


@Composable
private fun notificationAccessSteps(): List<String> {
    val context = LocalContext.current
    val appLabel = remember(context) { context.applicationInfo.loadLabel(context.packageManager).toString() }
    return listOf(
        tr("在「通知使用权」或「设备和应用通知」里找到「%s」。").format(appLabel),
        tr("打开「允许通知使用权」，在系统弹窗中确认，然后返回清衡。"),
    )
}

private fun numberedPermissionSteps(steps: List<String>): String =
    steps.mapIndexed { index, line -> "${index + 1}. $line" }.joinToString("\n")


@Composable
private fun RomEntry(brand: String, path: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = brand,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Switch only presentation locale; no sync settings or transaction data change. */
@Composable
private fun LanguageCard() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppLanguage.read(context)) }
    var error by remember { mutableStateOf(false) }
    SettingsGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsIconBubble(Icons.Filled.Language, StatusTone.NEUTRAL)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(tr("界面语言"), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr("只切换界面文案，不改动账本数据"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SettingsRowDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    AppLanguage.CHINESE to "简体中文",
                    AppLanguage.ENGLISH to "English"
                ).forEach { (code, label) ->
                    FilterChip(
                        selected = current == code,
                        onClick = {
                            if (code != current) {
                                if (AppLanguage.set(context, code)) {
                                    current = code
                                } else error = true
                            }
                        },
                        label = {
                            Text(
                                text = label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (error) Text(tr("语言设置保存失败"),
                color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Stable-release check that downloads the APK and hands it to the system installer. */
@Composable
private fun AboutUpdateCard(
    onOpenAbout: () -> Unit,
    onOpenFeedback: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember {
        mutableStateOf<GitHubReleaseUpdateChecker.CheckResult?>(null)
    }
    val updateInstall = rememberUpdateInstallController()

    // The site manifest is the primary channel; the GitHub check remains the
    // fallback when zxyzx.me is unreachable.
    val packageName = context.packageName
    val officialBuild = SiteUpdatePolicy.canAutoDownload(packageName)
    val testBuild = SiteUpdatePolicy.isTestPackage(packageName)
    val sitePrefs = remember { SiteUpdatePrefs(context) }
    var autoDownload by remember { mutableStateOf(sitePrefs.autoDownloadEnabled()) }
    var bannerEnabled by remember { mutableStateOf(sitePrefs.bannerEnabled()) }
    var previewBanner by remember { mutableStateOf(sitePrefs.previewBannerEnabled()) }
    var siteUpdate by remember {
        mutableStateOf<SiteUpdatePolicy.SiteUpdateManifest?>(null)
    }

    LaunchedEffect(officialBuild) {
        if (!officialBuild) return@LaunchedEffect
        siteUpdate = withContext(Dispatchers.IO) {
            SiteUpdateCoordinator.refreshIfDue(context)
        }
    }

    SettingsGroupCard {
        SettingsActionRow(
            icon = Icons.Filled.Info,
            title = tr("关于清衡"),
            subtitle = "Open Margin · " + BuildConfig.VERSION_NAME,
            onClick = onOpenAbout,
        )
        SettingsRowDivider()
        SettingsActionRow(
            icon = Icons.Filled.Info,
            title = tr("反馈问题"),
            subtitle = tr("邮件或 GitHub Issue"),
            onClick = onOpenFeedback,
        )
        if (officialBuild) {
            SettingsRowDivider()
            SettingsSwitchRow(
                icon = Icons.Filled.Notifications,
                title = tr("新版本提醒"),
                subtitle = tr("账单页显示新版本横幅"),
                checked = bannerEnabled,
                onCheckedChange = { enabled ->
                    bannerEnabled = enabled
                    sitePrefs.setBannerEnabled(enabled)
                },
            )
            SettingsRowDivider()
            SettingsSwitchRow(
                icon = Icons.Filled.Sync,
                title = tr("自动下载并安装新版本"),
                subtitle = tr("后台下载并校验签名，安装仍需确认"),
                checked = autoDownload,
                onCheckedChange = { enabled ->
                    autoDownload = enabled
                    sitePrefs.setAutoDownloadEnabled(enabled)
                    if (enabled) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                SiteUpdateCoordinator.onAutoDownloadEnabled(context)
                            }
                            siteUpdate = SiteUpdateCoordinator.cachedManifest(context)
                        }
                    }
                },
            )
        }
        if (officialBuild) {
            siteUpdate?.let { update ->
                SettingsRowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = tr("发现新版本") + " v" + update.versionName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        UpdatePresentation.formatSize(update.size)?.let { size ->
                            Text(
                                text = size,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    TextButton(
                        enabled = !checking,
                        onClick = { updateInstall.open(update.asCheckResult()) },
                    ) {
                        Text(tr("下载"), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        SettingsRowDivider()
        Column(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                enabled = !checking,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    checking = true
                    result = null
                    updateInstall.close()
                    scope.launch {
                        var siteFound: SiteUpdatePolicy.SiteUpdateManifest? = null
                        val checked: GitHubReleaseUpdateChecker.CheckResult? =
                            withContext(Dispatchers.IO) {
                                if (!officialBuild) {
                                    // Test build: site-first check still runs so the
                                    // manifest path can be inspected, but the
                                    // download button stays disabled below.
                                    return@withContext when (val site = SiteUpdateChecker.check()) {
                                        is SiteUpdateChecker.Result.Available ->
                                            site.manifest.asCheckResult()
                                        SiteUpdateChecker.Result.UpToDate ->
                                            GitHubReleaseUpdateChecker.CheckResult.UpToDate
                                        SiteUpdateChecker.Result.Unavailable ->
                                            GitHubReleaseUpdateChecker.checkStable()
                                    }
                                }
                                when (val site = SiteUpdateChecker.check()) {
                                    is SiteUpdateChecker.Result.Available -> {
                                        SiteUpdateCoordinator.rememberFoundManifest(
                                            context,
                                            site.manifest,
                                            site.rawJson,
                                        )
                                        siteFound = site.manifest
                                        null
                                    }
                                    SiteUpdateChecker.Result.UpToDate ->
                                        GitHubReleaseUpdateChecker.CheckResult.UpToDate
                                    SiteUpdateChecker.Result.Unavailable ->
                                        GitHubReleaseUpdateChecker.checkStable()
                                }
                            }
                        result = checked
                        siteFound?.let { siteUpdate = it }
                        checking = false
                        if (checked is GitHubReleaseUpdateChecker.CheckResult.UpdateAvailable &&
                            checked.apkUrl != null
                        ) {
                            if (officialBuild) {
                                updateInstall.open(checked)
                            }
                        } else if (siteFound != null && officialBuild) {
                            val found = siteFound ?: return@launch
                            updateInstall.open(found.asCheckResult())
                        }
                    }
                },
            ) {
                Text(
                    text = if (checking) tr("正在检查更新…") else tr("检查更新"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (val state = result) {
                null -> Unit
                GitHubReleaseUpdateChecker.CheckResult.UpToDate ->
                    Text(
                        tr("已是最新版本"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                is GitHubReleaseUpdateChecker.CheckResult.Unavailable -> {
                    val kind = state.kind
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            when (kind) {
                                GitHubReleaseUpdateChecker.FailureKind.NO_NETWORK ->
                                    tr("连不上 GitHub，请先开启代理")
                                GitHubReleaseUpdateChecker.FailureKind.TIMEOUT ->
                                    tr("连接 GitHub 超时，请检查代理")
                                GitHubReleaseUpdateChecker.FailureKind.HTTP ->
                                    if (state.httpCode == 403) {
                                        tr("GitHub 拒绝了请求（403），请稍后再试")
                                    } else {
                                        tr("GitHub 返回错误") + " " + state.httpCode
                                    }
                                GitHubReleaseUpdateChecker.FailureKind.PARSE ->
                                    tr("GitHub 返回内容无法解析")
                                GitHubReleaseUpdateChecker.FailureKind.UNKNOWN ->
                                    tr("检查更新失败，请稍后重试")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (kind == GitHubReleaseUpdateChecker.FailureKind.NO_NETWORK ||
                            kind == GitHubReleaseUpdateChecker.FailureKind.TIMEOUT
                        ) {
                            Text(
                                tr("更新检查直接访问 GitHub，中国大陆网络需要开启代理"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                is GitHubReleaseUpdateChecker.CheckResult.UpdateAvailable -> {
                    val apkTag = state.apkTag
                    if (state.apkUrl == null || apkTag == null) {
                        if (state.componentScope == UpdateComponentScope.SERVER_ONLY) {
                            Text(
                                tr("仅 Windows / VPS 更新"),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            Text(
                                tr("没有可下载的正式版 APK"),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = tr("发现新版本") + " " + apkTag,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                enabled = officialBuild && !checking,
                                onClick = { updateInstall.open(state) },
                            ) {
                                Text(
                                    text = tr("下载"),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!officialBuild) {
                                Text(
                                    text = tr("测试包仅预览，不下载安装"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    updateInstall.Dialog()
}

@Composable
private fun AppearancePreferencesCard() {
    val preferences = rememberQingAppearancePreferences()
    val appearance = LocalQingAppearance.current
    SettingsGroupCard {
        SettingsActionRow(
            icon = Icons.Filled.Visibility,
            title = tr("收支配色习惯"),
            subtitle = if (appearance.redIncome) tr("红收绿支") else tr("绿收红支"),
            onClick = { setQingRedIncome(preferences, !appearance.redIncome) },
        )
    }
}

@Composable
private fun SettingsAppearanceSectionHeader(text: String) {
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp))
}
