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
     * parser. An unreadable setting falls back to the last state actually
     * observed; with no observation at all it answers "enabled", so an
     * unreadable setting cannot raise a warning the user can never clear.
     */
    fun isPageRecognitionEnabled(context: Context): Boolean =
        PageRecognitionStatusPolicy.resolvedEnabled(
            label = PageRecognitionStatusMonitor.readState(context),
            lastKnownState = PageRecognitionStatusMonitor.snapshot(context).state,
        )

    fun missingNames(context: Context): List<String> = buildList {
        if (!areNotificationsGranted(context)) add(tr("通知权限"))
        if (!NotificationListenerHelper.isEnabled(context)) add(tr("通知使用权"))
        if (!isPageRecognitionEnabled(context)) add(tr("页面识别服务"))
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
