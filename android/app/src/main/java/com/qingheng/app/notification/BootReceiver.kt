package com.qingheng.app.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.qingheng.app.data.settings.SettingsPreferences
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatching {
                    val settings = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        BootEntryPoint::class.java,
                    ).settingsPreferences()
                    if (!settings.keepAliveEnabledBlocking()) return@runCatching
                    // The start helper records a system refusal in CaptureHealth
                    // and the diagnostics log; swallowing it here hid the fact
                    // that the persistent notification never started.
                    KeepAliveService.start(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BootEntryPoint {
    fun settingsPreferences(): SettingsPreferences
}
