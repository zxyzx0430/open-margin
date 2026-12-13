package com.qingheng.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.qingheng.app.capture.screenshot.ScreenshotWatchController
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CaptureNotificationOpenContract
import com.qingheng.app.notification.CaptureNotificationOpenRequest
import com.qingheng.app.notification.CaptureReviewOpenContract
import com.qingheng.app.notification.CaptureReviewOpenRequest
import com.qingheng.app.notification.KeepAliveService
import com.qingheng.app.notification.accessibility.PageRecognitionStatusEvent
import com.qingheng.app.notification.accessibility.PageRecognitionStatusMonitor
import com.qingheng.app.ui.navigation.RootNavigation
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

// @AndroidEntryPoint = 让 Hilt 能给这个 Activity 及其下属 Composable 注入依赖
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var settings: SettingsPreferences

    // The sequence distinguishes repeated taps on the same transaction notification.
    private val pendingTransactionId = MutableStateFlow<CaptureNotificationOpenRequest?>(null)
    private var transactionOpenSequence = 0L

    // Same pattern for a pending-review notification: which candidate plus a sequence.
    private val pendingReviewCandidate = MutableStateFlow<CaptureReviewOpenRequest?>(null)
    private var reviewOpenSequence = 0L

    // Android 13+ 必须运行时申请 POST_NOTIFICATIONS，否则前台服务的常驻通知不可见
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 结果不需要处理：拒绝就只是看不到常驻通知，不影响其他功能 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updatePendingTransactionId(intent)
        updatePendingReviewCandidate(intent)
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val transparent = Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = if (dark) {
                SystemBarStyle.dark(transparent)
            } else {
                SystemBarStyle.light(transparent, transparent)
            },
            navigationBarStyle = if (dark) {
                SystemBarStyle.dark(transparent)
            } else {
                SystemBarStyle.light(transparent, transparent)
            },
        )

        // Preserve edge-to-edge navigation; avoid the OS contrast scrim turning
        // the gesture area into a separate gray pedestal.
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false

        val showNotificationPermissionIntro = shouldShowNotificationPermissionIntro()

        // 如果用户开了「常驻通知保活」就启动前台服务。
        // Android 12+ 限制后台启动前台服务，这里在 Activity onCreate 是合法时机。
        if (settings.keepAliveEnabledBlocking()) {
            KeepAliveService.start(this)
        }

        setContent {
            val notificationTransactionOpen by pendingTransactionId.collectAsState()
            val notificationReviewOpen by pendingReviewCandidate.collectAsState()
            BookkeepingAppTheme {
                var showPermissionIntro by remember {
                    mutableStateOf(showNotificationPermissionIntro)
                }
                var onboardingResolved by remember { mutableStateOf(false) }
                var onboardingVisible by remember { mutableStateOf(true) }
                var ledgerIdle by remember { mutableStateOf(false) }
                var pageRecognitionChecked by rememberSaveable { mutableStateOf(false) }
                var showPageRecognitionPrompt by rememberSaveable { mutableStateOf(false) }
                var pageRecognitionPromptIsUpdate by rememberSaveable { mutableStateOf(false) }
                RootNavigation(
                    onLedgerIdleChanged = { ledgerIdle = it },
                    onOnboardingVisibilityChanged = { visible ->
                        onboardingResolved = true
                        onboardingVisible = visible
                        if (visible) showPermissionIntro = false
                    },
                    notificationTransactionOpen = notificationTransactionOpen,
                    onNotificationTransactionOpenConsumed = ::consumeNotificationTransactionOpen,
                    notificationReviewOpen = notificationReviewOpen,
                    onNotificationReviewOpenConsumed = ::consumeNotificationReviewOpen,
                )
                // The worker checks every 15 min, but a force-stopped process never
                // runs it. One check per app start closes that gap; the marker is
                // shared with the worker so only one surface alerts per episode.
                // Never leave an activity-level dialog behind a receipt, editor, or stats sheet.
                // If navigation wins the race with the settings read, retry on the next idle ledger.
                val canPrompt = ledgerIdle && onboardingResolved && !onboardingVisible && !showPermissionIntro
                LaunchedEffect(canPrompt) {
                    if (!canPrompt || pageRecognitionChecked) return@LaunchedEffect
                    val observation = withContext(Dispatchers.IO) {
                        PageRecognitionStatusMonitor.observe(applicationContext)
                    }
                    pageRecognitionChecked = true
                    if (observation.shouldPrompt) {
                        pageRecognitionPromptIsUpdate =
                            observation.event == PageRecognitionStatusEvent.UPDATED_AND_OFF
                        showPageRecognitionPrompt = true
                    }
                }
                if (canPrompt && showPageRecognitionPrompt) {
                    LaunchedEffect(Unit) { PageRecognitionStatusMonitor.markAlerted(applicationContext) }
                    val isUpdate = pageRecognitionPromptIsUpdate
                    AlertDialog(
                        onDismissRequest = { showPageRecognitionPrompt = false },
                        title = {
                            Text(
                                tr(
                                    if (isUpdate) {
                                        "页面识别需要重新开启"
                                    } else {
                                        "页面识别已关闭"
                                    }
                                )
                            )
                        },
                        text = {
                            Text(
                                tr(
                                    if (isUpdate) {
                                        "应用已更新，页面识别当前是关闭的。请先在应用信息里允许「受限制的设置」，再重新打开页面识别。"
                                    } else {
                                        "可能会有支付记不上。"
                                    }
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showPageRecognitionPrompt = false
                                runCatching {
                                    if (isUpdate) {
                                        startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:$packageName"),
                                            )
                                        )
                                    } else {
                                        startActivity(
                                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        )
                                    }
                                }
                            }) {
                                Text(tr(if (isUpdate) "去应用信息" else "去无障碍设置（开启）"))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPageRecognitionPrompt = false }) {
                                Text(tr("以后再说"))
                            }
                        },
                    )
                }
                if (onboardingResolved && showPermissionIntro) {
                    AlertDialog(
                        onDismissRequest = { showPermissionIntro = false },
                        title = { Text(tr("通知权限说明")) },
                        text = {
                            Text(
                                tr(
                                    "通知权限用于显示自动记账服务状态；清衡通过通知使用权读取付款通知并自动记账。"
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showPermissionIntro = false
                                notificationPermissionLauncher.launch(
                                    Manifest.permission.POST_NOTIFICATIONS
                                )
                            }) {
                                Text(tr("继续"))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPermissionIntro = false }) {
                                Text(tr("暂不"))
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        updatePendingTransactionId(intent)
        updatePendingReviewCandidate(intent)
    }

    private fun updatePendingTransactionId(intent: Intent) {
        val transactionId = CaptureNotificationOpenContract.transactionIdFromExtra(
            hasExtra = intent.hasExtra(CaptureNotificationOpenContract.EXTRA_TRANSACTION_ID),
            getLongExtra = {
                intent.getLongExtra(CaptureNotificationOpenContract.EXTRA_TRANSACTION_ID, 0L)
            },
        )
        if (transactionId == null) {
            pendingTransactionId.value = null
            return
        }
        transactionOpenSequence += 1L
        pendingTransactionId.value = CaptureNotificationOpenRequest(
            transactionId = transactionId,
            sequence = transactionOpenSequence,
        )
    }

    private fun consumeNotificationTransactionOpen(sequence: Long) {
        val pending = pendingTransactionId.value ?: return
        if (pending.sequence != sequence) return

        pendingTransactionId.value = null
        // Prevent Activity recreation from replaying an already-consumed launch intent.
        intent?.removeExtra(CaptureNotificationOpenContract.EXTRA_TRANSACTION_ID)
    }

    private fun updatePendingReviewCandidate(intent: Intent) {
        val candidateId = CaptureReviewOpenContract.candidateIdFromExtra(
            hasExtra = intent.hasExtra(CaptureReviewOpenContract.EXTRA_CANDIDATE_ID),
            getStringExtra = {
                intent.getStringExtra(CaptureReviewOpenContract.EXTRA_CANDIDATE_ID)
            },
        )?.takeIf { it.isNotBlank() }
        if (candidateId == null) {
            pendingReviewCandidate.value = null
            return
        }
        reviewOpenSequence += 1L
        pendingReviewCandidate.value = CaptureReviewOpenRequest(
            candidateId = candidateId,
            sequence = reviewOpenSequence,
        )
    }

    private fun consumeNotificationReviewOpen(sequence: Long) {
        val pending = pendingReviewCandidate.value ?: return
        if (pending.sequence != sequence) return

        pendingReviewCandidate.value = null
        // Prevent Activity recreation from replaying an already-consumed launch intent.
        intent?.removeExtra(CaptureReviewOpenContract.EXTRA_CANDIDATE_ID)
    }

    override fun onStart() {
        super.onStart()
        ServiceHealthLog.record(
            context = this,
            channel = ServiceHealthLog.CHANNEL_APP,
            event = ServiceHealthLog.EVENT_FOREGROUND,
            summary = "应用回到前台",
        )
        // 回到前台是一次可靠的补偿点：观察者可能在后台被系统静默丢掉回调，
        // 这里按 MediaStore 的 _ID 水位补扫一次（首轮只记基线，不回溯旧图）。
        runCatching { ScreenshotWatchController.catchUp(this) }
    }

    private fun shouldShowNotificationPermissionIntro(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        val preferences = getSharedPreferences(PERMISSION_PREFS, MODE_PRIVATE)
        val alreadyExplained = preferences.getBoolean(KEY_NOTIFICATION_INTRO_SEEN, false)
        if (granted || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            preferences.edit().putBoolean(KEY_NOTIFICATION_INTRO_SEEN, true).apply()
            return false
        }
        if (alreadyExplained) return false

        // Set the flag before displaying the explanation, so dismissing it or
        // denying the system prompt never causes the explanation to repeat.
        preferences.edit().putBoolean(KEY_NOTIFICATION_INTRO_SEEN, true).apply()
        return true
    }

    private companion object {
        const val PERMISSION_PREFS = "open_margin_permission_prompts"
        const val KEY_NOTIFICATION_INTRO_SEEN = "notification_permission_intro_seen"
    }
}
