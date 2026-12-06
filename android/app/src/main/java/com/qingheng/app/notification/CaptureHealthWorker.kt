package com.qingheng.app.notification

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.notification.accessibility.PageRecognitionAlertNotifier
import com.qingheng.app.notification.accessibility.PageRecognitionStatusEvent
import com.qingheng.app.notification.accessibility.PageRecognitionStatusMonitor
import kotlinx.coroutines.runBlocking

/**
 * Periodic best-effort recovery for ROMs that kill the foreground service or
 * unbind the notification listener. WorkManager's minimum interval is 15 min;
 * this never blocks the UI.
 *
 * Page recognition is checked on every run, even when keep-alive is off: the
 * reminder is about the accessibility switch, not about the foreground service.
 */
class CaptureHealthWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val context = applicationContext
        runCatching { remindIfPageRecognitionIsOff(context) }

        val settings = SettingsPreferences(context)
        if (runBlocking { settings.keepAliveEnabledBlocking() }) {
            if (!KeepAliveService.isRunning) {
                // 失败由 start() 写入 CaptureHealth / 诊断日志，不再只吞在
                // runCatching 里。
                KeepAliveService.start(context)
            }
            NotificationListenerHelper.requestRebind(context)
        }
        return Result.success()
    }

    private fun remindIfPageRecognitionIsOff(context: Context) {
        val observation = PageRecognitionStatusMonitor.observe(context)
        if (!observation.shouldNotify) return
        val posted = PageRecognitionAlertNotifier.notifyOff(
            context = context,
            updateConfirmation = observation.event == PageRecognitionStatusEvent.UPDATED_AND_OFF,
        )
        // The marker is shared with the startup prompt: only record it once the
        // notification actually reached the shade, otherwise the next app open
        // still gets one chance to tell the user.
        if (posted) PageRecognitionStatusMonitor.markAlerted(context)
    }
}
