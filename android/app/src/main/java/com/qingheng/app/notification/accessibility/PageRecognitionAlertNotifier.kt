package com.qingheng.app.notification.accessibility

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.qingheng.app.R
import com.qingheng.app.i18n.AppLanguage

/**
 * One reminder when page recognition is off. Deliberately a plain notification,
 * not a channel for recovery: the settings card and the startup dialog show the
 * same fact from the same store.
 */
internal object PageRecognitionAlertNotifier {
    private const val CHANNEL_ID = "page_recognition_alert_channel"
    private const val NOTIFICATION_ID = 2100

    /**
     * @param updateConfirmation true when the app package changed while the
     * switch was off; Android 13+ may need "Allow restricted settings" first.
     * @return whether the notification was accepted by the system.
     */
    fun notifyOff(context: Context, updateConfirmation: Boolean): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        ensureChannel(context)

        val title = AppLanguage.tr(
            context,
            if (updateConfirmation) "页面识别需要重新开启" else "页面识别已关闭",
        )
        val body = AppLanguage.tr(
            context,
            if (updateConfirmation) {
                "应用已更新，页面识别当前是关闭的。点这里去应用信息允许受限制的设置。"
            } else {
                "可能会有支付记不上。点这里重新打开。"
            },
        )
        val secondLine = AppLanguage.tr(
            context,
            if (updateConfirmation) {
                "允许「受限制的设置」后，回到无障碍设置重新打开页面识别。"
            } else {
                "如果经常被关，检查「自启动」和「耗电管理」是否都仍然允许。"
            },
        )

        val target = if (updateConfirmation) {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
        } else {
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$body\n$secondLine"))
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }.isSuccess
    }

    internal fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            AppLanguage.tr(context, "页面识别提醒"),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = AppLanguage.tr(context, "页面识别被关闭时提醒你重新打开")
        }
        manager.createNotificationChannel(channel)
    }
}
