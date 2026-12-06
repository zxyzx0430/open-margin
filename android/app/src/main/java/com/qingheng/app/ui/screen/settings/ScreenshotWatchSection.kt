package com.qingheng.app.ui.screen.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.qingheng.app.capture.screenshot.ReceiptEvidenceSettings
import com.qingheng.app.capture.screenshot.ReceiptEvidenceStore
import com.qingheng.app.capture.screenshot.ScreenshotImportActivity
import com.qingheng.app.capture.screenshot.ScreenshotWatchController
import com.qingheng.app.capture.screenshot.ScreenshotWatchSettings
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.motion.JourneyFold
import java.util.Locale

/**
 * 自动识别新截图：可选区里的一行折叠入口，展开后是原来的四行设置。
 *
 * 这一项默认关、可选，所以折叠行的状态字里不给 ERROR——红字会和必选项混成一片，
 * 让人以为不开就抓不到账。四种状态的副标题与引导向导共用同一份文案。
 */

/** 五态副标题：设置页折叠行与引导向导用同一份，两处措辞不许漂。 */
internal fun screenshotWatchSubtitle(state: ScreenshotWatchController.State): String = when (state) {
    ScreenshotWatchController.State.UNSUPPORTED -> tr("此安装包不含相册监听，用分享或选图")
    ScreenshotWatchController.State.OFF -> tr("默认关闭，开启后只处理新截图")
    ScreenshotWatchController.State.PERMISSION_MISSING -> tr("相册权限已关闭，监听没有运行")
    ScreenshotWatchController.State.PERMISSION_PARTIAL -> tr("只授权了部分照片，监听无法运行")
    ScreenshotWatchController.State.REGISTRATION_FAILED -> tr("监听注册失败，打开应用时会补扫")
    ScreenshotWatchController.State.ACTIVE -> tr("正在监听新增截图，会自动识别")
}

/** 折叠行右侧的状态字与色调；ERROR 故意不用。 */
internal fun screenshotWatchStatus(state: ScreenshotWatchController.State): Pair<String, StatusTone> =
    when (state) {
        ScreenshotWatchController.State.ACTIVE -> tr("已开启") to StatusTone.POSITIVE
        ScreenshotWatchController.State.OFF -> tr("未开启") to StatusTone.NEUTRAL
        ScreenshotWatchController.State.PERMISSION_PARTIAL -> tr("部分授权") to StatusTone.WARNING
        ScreenshotWatchController.State.PERMISSION_MISSING -> tr("未授权") to StatusTone.NEUTRAL
        ScreenshotWatchController.State.REGISTRATION_FAILED -> tr("注册失败") to StatusTone.WARNING
        ScreenshotWatchController.State.UNSUPPORTED -> tr("不可用") to StatusTone.NEUTRAL
    }

/**
 * 这一行在该状态下给的动作名；OFF / ACTIVE 返回 null，表示右侧显示的是开关状态，
 * 点击即切换。设置页与引导向导都从这里取，避免两处各写一套。
 */
internal fun screenshotWatchActionLabel(state: ScreenshotWatchController.State): String? = when (state) {
    ScreenshotWatchController.State.PERMISSION_MISSING -> tr("打开系统设置")
    ScreenshotWatchController.State.PERMISSION_PARTIAL -> tr("授权全部照片")
    ScreenshotWatchController.State.REGISTRATION_FAILED -> tr("重试")
    ScreenshotWatchController.State.OFF,
    ScreenshotWatchController.State.ACTIVE,
    ScreenshotWatchController.State.UNSUPPORTED -> null
}

/**
 * 向导里那一行的动作名：一律是动词，说清点下去会发生什么。
 *
 * 设置页那一行右侧是开关状态（已开启 / 未开启），点下去才切换；向导里没有开关，
 * 如果也显示状态词，ACTIVE 时写着「已开启」而点一下实际是关掉——看起来像在确认
 * 状态，实际会静默关掉一个采集通道。所以这里 OFF 给「开启」、ACTIVE 给「关闭」。
 * 用「开启识别 / 关闭识别」而不是「开启 / 关闭」：后者在本项目里是图标按钮的
 * "Close"（关面板），拿来做切换会读错；向导这一行单独给 Turn on / Turn off。
 */
internal fun screenshotWatchGuideActionLabel(state: ScreenshotWatchController.State): String? = when (state) {
    ScreenshotWatchController.State.OFF -> tr("开启识别")
    ScreenshotWatchController.State.ACTIVE -> tr("关闭识别")
    ScreenshotWatchController.State.PERMISSION_MISSING -> tr("打开系统设置")
    ScreenshotWatchController.State.PERMISSION_PARTIAL -> tr("授权全部照片")
    ScreenshotWatchController.State.REGISTRATION_FAILED -> tr("重试识别")
    ScreenshotWatchController.State.UNSUPPORTED -> null
}

/** 回到前台重新读状态：用户可能刚在系统设置里改过相册权限。 */
@Composable
internal fun rememberScreenshotWatchState(): MutableState<ScreenshotWatchController.State> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(ScreenshotWatchController.state(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val next = ScreenshotWatchController.state(context)
                // 进程启动时没权限，start() 已经直接退出；用户去系统设置补授权回来后
                // 要补一次注册，否则卡片写着「正在监听」而实际没有监听。
                if (next != state.value && next == ScreenshotWatchController.State.ACTIVE) {
                    ScreenshotWatchController.refresh(context)
                }
                state.value = next
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return state
}

/** 这一行在该状态下点下去做的事；设置页与引导向导共用。 */
@Composable
internal fun rememberScreenshotWatchAction(
    state: MutableState<ScreenshotWatchController.State>,
): (ScreenshotWatchController.State) -> Unit {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // 只有拿到完整相册权限才真的打开监听；否则把意图写回关闭，
        // 不让「开关显示关、偏好里还留着待开启」这种半开状态留下来。
        if (granted) {
            ScreenshotWatchSettings.setEnabled(context, true)
            ScreenshotWatchController.refresh(context)
        } else {
            ScreenshotWatchSettings.setEnabled(context, false)
            ScreenshotWatchController.stop(context)
        }
        state.value = ScreenshotWatchController.state(context)
    }
    return { current ->
        when (current) {
            ScreenshotWatchController.State.PERMISSION_MISSING -> openPhotoAccessSettings(context)
            ScreenshotWatchController.State.PERMISSION_PARTIAL,
            ScreenshotWatchController.State.OFF -> permissionLauncher.launch(photoPermission())
            ScreenshotWatchController.State.REGISTRATION_FAILED -> {
                // 注册失败不是权限问题：重新注册一次，成功则回到 ACTIVE。
                ScreenshotWatchController.refresh(context)
                state.value = ScreenshotWatchController.state(context)
            }
            ScreenshotWatchController.State.ACTIVE -> {
                ScreenshotWatchSettings.setEnabled(context, false)
                ScreenshotWatchController.stop(context)
                state.value = ScreenshotWatchController.state(context)
            }
            ScreenshotWatchController.State.UNSUPPORTED -> Unit
        }
    }
}

/**
 * 可选区里的整块入口：折叠行 + 展开后的四行。
 *
 * Play 版（SCREENSHOT_WATCHER_AVAILABLE=false）整块不渲染，连它前面的分隔线一起——
 * 分隔线留在外面会留一道没有内容的空线。调用方不必自己包 if。
 */
@Composable
internal fun ScreenshotWatchSection() {
    if (!ScreenshotWatchSettings.isAvailable()) return
    val state = rememberScreenshotWatchState()
    val onAction = rememberScreenshotWatchAction(state)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val (statusText, tone) = screenshotWatchStatus(state.value)
    SettingsRowDivider()
    SettingsStatusRow(
        icon = Icons.Filled.PhotoCamera,
        title = tr("自动识别新截图"),
        subtitle = screenshotWatchSubtitle(state.value),
        statusText = statusText,
        tone = tone,
        onClick = { expanded = !expanded },
    )
    JourneyFold(expanded) {
        Column {
            SettingsRowDivider()
            ScreenshotCaptureRows(state = state.value, onAction = { onAction(state.value) })
        }
    }
}

/**
 * 展开后的四行，顺序与原来一致：开关 / 从相册选图 / 扫描原图保留 / 清理缓存。
 * 文案与动作保持原样，这一版只是换了入口位置。
 */
@Composable
private fun ScreenshotCaptureRows(
    state: ScreenshotWatchController.State,
    onAction: () -> Unit,
) {
    val context = LocalContext.current
    when (state) {
        ScreenshotWatchController.State.UNSUPPORTED -> Unit

        ScreenshotWatchController.State.PERMISSION_MISSING -> SettingsActionRow(
            icon = Icons.Filled.PhotoCamera,
            title = tr("自动识别新截图"),
            subtitle = screenshotWatchSubtitle(state),
            trailing = tr("打开系统设置"),
            onClick = onAction,
        )

        ScreenshotWatchController.State.PERMISSION_PARTIAL -> SettingsActionRow(
            icon = Icons.Filled.PhotoCamera,
            title = tr("自动识别新截图"),
            subtitle = screenshotWatchSubtitle(state),
            trailing = tr("授权全部照片"),
            onClick = onAction,
        )

        ScreenshotWatchController.State.REGISTRATION_FAILED -> SettingsActionRow(
            icon = Icons.Filled.PhotoCamera,
            title = tr("自动识别新截图"),
            subtitle = screenshotWatchSubtitle(state),
            trailing = tr("重试"),
            onClick = onAction,
        )

        ScreenshotWatchController.State.OFF,
        ScreenshotWatchController.State.ACTIVE -> SettingsSwitchRow(
            icon = Icons.Filled.PhotoCamera,
            title = tr("自动识别新截图"),
            subtitle = screenshotWatchSubtitle(state),
            checked = state == ScreenshotWatchController.State.ACTIVE,
            onCheckedChange = { onAction() },
        )
    }
    SettingsRowDivider()
    SettingsActionRow(
        icon = Icons.Filled.PhotoLibrary,
        title = tr("从相册选截图"),
        subtitle = tr("支持批量导入微信 / 支付宝交易截图，单次最多 10 张"),
        onClick = {
            runCatching { context.startActivity(ScreenshotImportActivity.intent(context)) }
        },
    )
    var retentionMode by remember {
        mutableStateOf(ReceiptEvidenceSettings.retentionMode(context))
    }
    SettingsRowDivider()
    SettingsActionRow(
        icon = Icons.Filled.Folder,
        title = tr("扫描原图保留"),
        subtitle = if (retentionMode == ReceiptEvidenceSettings.RetentionMode.FOREVER) {
            tr("永久保留")
        } else {
            tr("90 天（上限 100MB）")
        },
        trailing = tr("切换"),
        onClick = {
            val next = if (retentionMode == ReceiptEvidenceSettings.RetentionMode.FOREVER) {
                ReceiptEvidenceSettings.RetentionMode.NINETY_DAYS
            } else {
                ReceiptEvidenceSettings.RetentionMode.FOREVER
            }
            ReceiptEvidenceSettings.setRetentionMode(context, next)
            retentionMode = next
        },
    )
    var evidenceBytes by remember {
        mutableLongStateOf(ReceiptEvidenceStore(context).totalSizeBytes())
    }
    var confirmingClearEvidence by remember { mutableStateOf(false) }
    SettingsRowDivider()
    SettingsActionRow(
        icon = Icons.Filled.Delete,
        title = tr("清理扫描原图缓存"),
        subtitle = if (evidenceBytes > 0L) {
            tr("当前约 %s · 仅清理本地归档原图，不影响账单记录")
                .format(formatEvidenceBytes(evidenceBytes))
        } else {
            tr("当前暂无本地原图缓存")
        },
        onClick = {
            if (evidenceBytes > 0L) {
                confirmingClearEvidence = true
            } else {
                Toast.makeText(
                    context,
                    tr("当前暂无本地原图缓存"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    )
    if (confirmingClearEvidence) {
        QingConfirmationSheet(
            onDismissRequest = { confirmingClearEvidence = false },
            title = { Text(tr("清理扫描原图缓存？")) },
            text = { Text(tr("将删除本地归档的扫描原图（约 %s），已记入的账单记录不会受影响。").format(formatEvidenceBytes(evidenceBytes))) },
            confirmButton = {
                TextButton(onClick = {
                    val removed = ReceiptEvidenceStore(context).clearAll()
                    evidenceBytes = ReceiptEvidenceStore(context).totalSizeBytes()
                    confirmingClearEvidence = false
                    Toast.makeText(
                        context,
                        tr("已清理 %d 张本地原图").format(removed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }) {
                    Text(tr("确认清理"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClearEvidence = false }) {
                    Text(tr("取消"))
                }
            },
        )
    }
}

private fun formatEvidenceBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(Locale.CHINA, bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%d KB".format(Locale.CHINA, (bytes + 1023L) / 1024L)
    else -> "$bytes B"
}

/** 相册读取权限：Android 13 起是 READ_MEDIA_IMAGES，更早是存储读取。 */
private fun photoPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

/** 权限被系统拒绝后只能去应用详情页重新打开，弹窗不一定会再出现。 */
private fun openPhotoAccessSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ),
        )
    }
}
