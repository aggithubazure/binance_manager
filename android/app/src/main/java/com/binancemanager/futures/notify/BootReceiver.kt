package com.binancemanager.futures.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/** Restarts the background fill monitor after a reboot / app update when the user enabled both options. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val repo = GlobalContext.getOrNull()?.get<SettingsRepository>() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val s = repo.settings.first()
                if (s.backgroundNotify && s.bootStart) FillMonitorService.start(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
