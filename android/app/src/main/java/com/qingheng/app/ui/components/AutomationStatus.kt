package com.qingheng.app.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.BatteryOptimizationPolicy
import com.qingheng.app.notification.NotificationListenerHelper
import com.qingheng.app.notification.accessibility.AccessibilityCaptureHealth
import com.qingheng.app.notification.accessibility.AccessibilityConnectionState
import com.qingheng.app.notification.accessibility.PageRecognitionState
import com.qingheng.app.notification.accessibility.PageRecognitionStatusMonitor
import com.qingheng.app.notification.accessibility.PageRecognitionStatusPolicy

/** Single source of truth for the four capabilities required by auto-tracking. */
object AutomationStatus {
    fun areNotificationsGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Same read-and-parse as the page-recognition monitor, never a second
     * parser. A read failure falls back to the last state actually observed;
     * with no observation at all the answer is UNKNOWN, which displays as
     * "checking" and never as enabled.
     */
    fun pageRecognitionState(context: Context): PageRecognitionState =
        PageRecognitionStatusPolicy.resolveState(
            label = PageRecognitionStatusMonitor.readState(context),
            lastKnownState = PageRecognitionStatusMonitor.snapshot(context).state,
        )

    /**
     * Required-capability checks treat UNKNOWN as not missing — an unreadable
     * setting is no reason to send the user to fix something that may be fine.
     */
    fun pageRecognitionMissing(state: PageRecognitionState): Boolean =
        state == PageRecognitionState.DISABLED

    /** The required-capability list entry, or null when the state is not missing. */
    fun pageRecognitionMissingName(state: PageRecognitionState): String? =
        if (pageRecognitionMissing(state)) tr("页面识别服务") else null

    /**
     * The one mapping every surface uses to render the state. UNKNOWN renders
     * as "checking" on all of them; none may show "enabled".
     */
    fun pageRecognitionStatusText(
        state: PageRecognitionState,
        translate: (String) -> String,
    ): String = when (state) {
        PageRecognitionState.ENABLED -> translate("已开启")
        PageRecognitionState.DISABLED -> translate("未开启")
        PageRecognitionState.UNKNOWN -> translate("正在确认")
    }

    fun missingNames(context: Context): List<String> = buildList {
        if (!areNotificationsGranted(context)) add(tr("通知权限"))
        if (!NotificationListenerHelper.isEnabled(context)) add(tr("通知使用权"))
        pageRecognitionMissingName(pageRecognitionState(context))?.let(::add)
    }

    /**
     * Whether the system exempts this app from battery optimization.
     *
     * Returns true (treated as already exempt) whenever the answer cannot be
     * determined — no PowerManager, or the platform throws. Reporting "missing"
     * for an undeterminable state would leave the user with a warning they can
     * never clear.
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
            ?: return@runCatching true
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(true)

    /**
     * Battery allowlist is intentionally excluded from [missingNames]: that list
     * is the hard-required set used for the "everything ready" verdict, while the
     * allowlist is optional on some ROMs.
     */
    fun batteryOptimizationMissing(context: Context): Boolean =
        BatteryOptimizationPolicy.isMissing(isIgnoringBatteryOptimizations(context))

    fun requiredReady(context: Context): Boolean = missingNames(context).isEmpty()
}
