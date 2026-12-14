package com.qingheng.app.ui.screen.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import com.qingheng.app.capture.screenshot.ScreenshotWatchSettings
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.NotificationListenerHelper
import com.qingheng.app.notification.accessibility.PageRecognitionState
import com.qingheng.app.rom.DeviceRomDetector
import com.qingheng.app.rom.DeviceRomProfile
import com.qingheng.app.rom.RomSettingsKind
import com.qingheng.app.rom.RomSettingsLauncher
import com.qingheng.app.rom.RomFamily

/**
 * 设置页里每个权限对应的弹窗。
 *
 * 用一个枚举而不是一堆 String key，是为了让「哪些权限有引导」在两处
 * （列表行的点击、弹窗内容的分发）保持一致——少写一个 when 分支编译期就会报错。
 */
internal enum class PermissionGuide {
    SYSTEM_NOTIFICATIONS,
    NOTIFICATION_ACCESS,
    PAGE_RECOGNITION,
    ACCESSIBILITY_FALLBACK,
    SMS,
    BACKGROUND_RUNNING,
    BATTERY_ALLOWLIST,
}

/**
 * 判定「必选」的那几项现在全部就绪没有。
 *
 * 可选项（无障碍兜底、短信）刻意不算进来：它们没开的时候卡片仍显示「已就绪」。
 * 理由是红字的价值来自稀少——如果所有人一打开设置就是红的，
 * 用户会学会无视它，真正坏掉的时候也就看不见了。
 */
internal fun requiredPermissionsReady(
    notificationEnabled: Boolean,
    pageRecognitionEnabled: Boolean,
    postNotificationsGranted: Boolean,
    batteryOptimizationMissing: Boolean,
): Boolean = notificationEnabled &&
    pageRecognitionEnabled &&
    postNotificationsGranted &&
    !batteryOptimizationMissing

@Composable
internal fun PermissionGuideSheet(
    guide: PermissionGuide,
    context: Context,
    notificationEnabled: Boolean,
    pageRecognitionState: PageRecognitionState,
    postNotificationsGranted: Boolean,
    smsGranted: Boolean,
    accessibilityConnected: Boolean,
    accessibilityAuthorized: Boolean,
    batteryOptimizationMissing: Boolean,
    onDismiss: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onRequestBatteryAllowlist: () -> Unit,
) {
    when (guide) {
        PermissionGuide.SYSTEM_NOTIFICATIONS -> PermissionGuideDialog(
            title = tr("系统通知"),
            statusText = if (postNotificationsGranted) tr("当前状态：已允许") else tr("当前状态：未允许"),
            statusOk = postNotificationsGranted,
            onDismiss = onDismiss,
        ) {
            PermissionGuideAction(
                text = if (postNotificationsGranted) tr("打开通知设置") else tr("允许通知"),
                onClick = {
                    if (postNotificationsGranted) {
                        openAppNotificationSettings(context)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        onRequestRuntimePermissions()
                    } else {
                        openAppNotificationSettings(context)
                    }
                },
            )
            if (!postNotificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionGuideAction(
                    text = tr("打开通知设置"),
                    onClick = { openAppNotificationSettings(context) },
                    emphasized = false,
                )
            }
            PermissionGuidePath(
                tr("通用路径：设置 → 通知 → 应用通知 → 找到清衡 → 允许通知。"),
            )
            PermissionGuideWhy {
                Text(
                    text = tr("清衡靠一条常驻通知保活。系统把通知关掉后，后台进程更容易被回收，支付通知就可能来不及被抓到——不是必然漏，但会变成运气问题。不开也能手动记账，只是自动采集会不稳。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PermissionGuideTrouble {
                Text(
                    text = tr("如果通知权限开着但看不到常驻通知：到「应用信息 → 通知」检查「清衡采集服务」这个通知渠道有没有被单独关掉——安卓允许关掉单个渠道，总开关看着还是开的。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        PermissionGuide.NOTIFICATION_ACCESS -> PermissionGuideDialog(
            title = tr("通知使用权"),
            statusText = if (notificationEnabled) tr("当前状态：已授权") else tr("当前状态：未授权"),
            statusOk = notificationEnabled,
            onDismiss = onDismiss,
        ) {
            PermissionGuideAction(
                text = if (notificationEnabled) tr("打开通知使用权设置") else tr("去授权"),
                onClick = { NotificationListenerHelper.openSettings(context) },
            )
            PermissionGuidePath(tr("通用路径：设置 → 通知 → 通知使用权（部分系统叫「通知读取权限」）→ 找到清衡 → 打开。"))
            PermissionGuideWhy {
                Text(
                    text = tr("这是清衡最主要的采集方式：支付类 app 弹出通知的那一刻，清衡读通知内容拿到商户和金额，比截图识别更准也更快。不开这一项，自动采集基本等于关着。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PermissionGuideTrouble {
                Text(
                    text = tr("授权后仍抓不到：到「应用信息 → 电池 → 不受限制」确认清衡没被限制后台；部分系统还要在最近任务里给清衡加锁，否则滑动清理时会被一起杀掉。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        PermissionGuide.PAGE_RECOGNITION -> PermissionGuideDialog(
            title = tr("页面识别"),
            statusText = when (pageRecognitionState) {
                PageRecognitionState.ENABLED -> tr("当前状态：已开启")
                PageRecognitionState.DISABLED -> tr("当前状态：未开启")
                PageRecognitionState.UNKNOWN -> tr("正在确认")
            },
            statusOk = pageRecognitionState == PageRecognitionState.ENABLED,
            onDismiss = onDismiss,
        ) {
            PermissionGuideAction(
                text = if (pageRecognitionState == PageRecognitionState.DISABLED) {
                    tr("去开启")
                } else {
                    tr("打开无障碍设置")
                },
                onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
            )
            // 同一条可选入口：判据、文案、目标页与设置页完全一致，不在这里另起一套。
            if (ScreenshotWatchSettings.isAvailable()) {
                val watchState = rememberScreenshotWatchState()
                val onWatchAction = rememberScreenshotWatchAction(watchState)
                SettingsActionRow(
                    icon = Icons.Filled.PhotoCamera,
                    title = tr("自动识别新截图"),
                    subtitle = screenshotWatchSubtitle(watchState.value),
                    // 向导里没有开关，右侧一律用动词；点下去就执行那个动作。
                    // 显示的动词与实际行为来自同一张表，避免「写着已开启、点下去是关掉」。
                    trailing = screenshotWatchGuideActionLabel(watchState.value)
                        ?: screenshotWatchStatus(watchState.value).first,
                    onClick = { onWatchAction(watchState.value) },
                )
            }
            PermissionGuidePath(tr("通用路径：设置 → 无障碍 → 已下载的应用（部分品牌叫「已安装的服务」）→ 找到清衡页面识别 → 打开。"))
            PermissionGuideWhy {
                Text(
                    text = tr("通知里只有商户和金额，看不到收款人、订单号、备注这些细节。页面识别直接读付款、转账、红包、账单页面上显示的内容，补齐通知拿不到的部分，也让重复扣款、错记商户这些问题更容易发现。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionGuideTrouble {
                    Text(
                        text = tr("从官网装的包，无障碍开关可能是灰的点不动：先确认安装包来源可信，再到「应用信息 → 右上角菜单 → 允许受限制的设置」，然后重新进无障碍页开启。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        PermissionGuide.ACCESSIBILITY_FALLBACK -> PermissionGuideDialog(
            title = tr("无障碍兜底"),
            statusText = when {
                accessibilityConnected -> tr("当前状态：已连接")
                accessibilityAuthorized -> tr("当前状态：已授权 · 未连接")
                else -> tr("当前状态：未开启（可选）")
            },
            statusOk = accessibilityConnected || accessibilityAuthorized,
            onDismiss = onDismiss,
        ) {
            PermissionGuideAction(
                text = tr("打开无障碍设置"),
                onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
                emphasized = false,
            )
            PermissionGuidePath(tr("通用路径：设置 → 无障碍 → 已下载的应用 → 找到清衡无障碍兜底 → 打开。"))
            PermissionGuideWhy {
                Text(
                    text = tr("这是转账和红包的补充采集通道。有些系统会屏蔽部分支付页面的无障碍事件，页面识别读不到的时候，这一路还能把内容拿到。已经用页面识别抓得很顺的话，不开也可以。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        PermissionGuide.SMS -> PermissionGuideDialog(
            title = tr("短信权限"),
            statusText = if (smsGranted) tr("当前状态：已授权") else tr("当前状态：未开启（可选）"),
            statusOk = smsGranted,
            onDismiss = onDismiss,
        ) {
            if (!smsGranted) {
                PermissionGuideAction(
                    text = tr("允许读取和接收短信"),
                    onClick = onRequestRuntimePermissions,
                )
            }
            PermissionGuideAction(
                text = tr("打开应用权限设置"),
                onClick = { openAppDetailsSettings(context) },
                emphasized = false,
            )
            PermissionGuidePath(tr("通用路径：设置 → 应用管理 → 找到清衡 → 权限 → 短信 → 允许。"))
            PermissionGuideWhy {
                Text(
                    text = tr("此权限允许清衡读取和接收短信，用于识别银行扣款。不用短信记账就不必开启。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        PermissionGuide.BACKGROUND_RUNNING -> {
            val profile = rememberRomProfile()
            PermissionGuideDialog(
                title = tr("后台运行设置"),
                statusText = tr("当前系统：") + profile.family.name + " · " + profile.version,
                statusOk = true,
                onDismiss = onDismiss,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PermissionGuideAction(
                        text = tr("打开自启动管理"),
                        onClick = { RomSettingsLauncher.open(context, RomSettingsKind.AUTOSTART) },
                    )
                    PermissionGuideAction(
                        text = tr("打开后台耗电设置"),
                        onClick = { RomSettingsLauncher.open(context, RomSettingsKind.BATTERY) },
                        emphasized = false,
                    )
                }
                PermissionGuidePath(
                    tr("两项都要开。只开自启动不开耗电管理，系统仍会在息屏后回收进程——这是最常见的漏记原因。"),
                )
                PermissionGuideHeading(tr("按机型找路径"))
                RomPathSection(backgroundRomPaths())
                PermissionGuideWhy {
                    Text(
                        text = tr("国产 ROM 默认会激进省电，把不常用的 app 进程彻底杀掉。支付通知到达时清衡没法被系统拉起，账单就漏了。需要同时进「自启动」和「允许后台运行」两份白名单，只开其中一项通常不够。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PermissionGuideTrouble {
                    Text(
                        text = tr("开关都开了还是漏记：先确认页面识别现在是否仍然开启——部分机型上它开着也会过一段时间变成关闭。如果已经关了，重新打开；仍然开着却还漏记，再检查自启动和耗电管理是否都仍然允许。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        PermissionGuide.BATTERY_ALLOWLIST -> PermissionGuideDialog(
            title = tr("电池优化白名单"),
            statusText = if (batteryOptimizationMissing) {
                tr("当前状态：未加入白名单")
            } else {
                tr("当前状态：已加入白名单")
            },
            statusOk = !batteryOptimizationMissing,
            onDismiss = onDismiss,
        ) {
            PermissionGuideAction(
                text = if (batteryOptimizationMissing) tr("加入白名单") else tr("打开电池优化设置"),
                onClick = {
                    if (batteryOptimizationMissing) {
                        onRequestBatteryAllowlist()
                    } else {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                                ),
                            )
                        }
                    }
                },
            )
            PermissionGuidePath(
                tr("通用路径：设置 → 电池 → 电池优化 → 找到清衡 → 选「不优化」。有些系统会直接弹「是否允许忽略电池优化」，选「允许」即可。"),
            )
            PermissionGuideWhy {
                Text(
                    text = tr("系统为了省电会冻结后台应用。加入白名单之后，清衡才能在息屏时继续等通知。这一项和「后台运行」是两套机制：白名单管系统级的省电冻结，自启动管品牌自己的启动限制，缺一个都可能漏。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (profileUsesVendorBatteryPolicy()) {
                PermissionGuideTrouble {
                    Text(
                        text = tr("国产 ROM 上，加进系统白名单之后品牌自己的耗电管理还会再拦一层。白名单加完，回上一个弹窗把自启动和后台耗电也开掉。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 六家机型的后台运行路径。
 *
 * families 用的是 DeviceRomDetector 已有的分类，所以本机那一段能被精确挑出来。
 * 三星和 Pixel 都落到 AOSP 上——它们没有额外的自启动白名单，路径就是系统电池优化。
 */
private fun backgroundRomPaths(): List<RomPathEntry> = listOf(
    RomPathEntry(
        brand = tr("小米 / Redmi"),
        path = tr("设置 → 应用设置 → 应用管理 → 找到清衡 → 「自启动」打开 +「省电策略」选「无限制」"),
        families = setOf(RomFamily.XIAOMI),
    ),
    RomPathEntry(
        brand = tr("华为 / 荣耀"),
        path = tr("设置 → 应用 → 应用启动管理 → 找到清衡 → 关闭「自动管理」→ 手动管理三项全开"),
        families = setOf(RomFamily.HUAWEI, RomFamily.HONOR),
    ),
    RomPathEntry(
        brand = tr("OPPO / 一加 / realme"),
        path = tr("设置 → 电池 → 应用耗电管理 → 找到清衡 → 允许后台运行（部分版本叫「允许完全后台行为」）+ 允许关联启动；再到「设置 → 应用 → 应用启动管理」允许自启动（部分版本在：手机管家 → 权限隐私 → 自启动管理）"),
        families = setOf(RomFamily.COLOR_OS),
    ),
    RomPathEntry(
        brand = "vivo / iQOO",
        path = tr("设置 → 电池 → 后台耗电管理（部分版本叫「后台应用管理」）→ 找到清衡 → 允许后台运行 / 允许后台高耗电；再到 i管家 → 应用管理 → 权限管理 → 自启动 → 允许自启动"),
        families = setOf(RomFamily.VIVO),
    ),
    RomPathEntry(
        brand = tr("三星"),
        path = tr("设置 → 设备维护 → 电池 → 未受监视应用 → 添加清衡"),
        families = setOf(RomFamily.AOSP),
    ),
    RomPathEntry(
        brand = tr("原生 Android (Pixel)"),
        path = tr("一般不用动。如有问题：设置 → 电池 → 电池优化 → 清衡 → 不优化"),
        families = setOf(RomFamily.AOSP),
    ),
)

@Composable
private fun rememberRomProfile(): DeviceRomProfile = remember {
        runCatching { DeviceRomDetector.current() }
            .getOrDefault(DeviceRomProfile(RomFamily.AOSP, "", "", ""))
    }

@Composable
private fun profileUsesVendorBatteryPolicy(): Boolean =
    rememberRomProfile().usesVendorBatteryPolicy
