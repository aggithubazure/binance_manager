package com.binancemanager.futures.notify

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.binancemanager.futures.MainActivity
import com.binancemanager.futures.R
import com.binancemanager.futures.crash.CrashReporter
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Foreground service that keeps [BackgroundMonitor] alive so fills are notified while the app is in the background. */
class FillMonitorService : Service() {
    private val monitor: BackgroundMonitor by inject()
    private val settings: SettingsRepository by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService() obliges us to call startForeground quickly, before anything that might fail.
        FillNotifier.ensureChannels(this)
        if (!enterForeground(0)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            monitor.start()
        } catch (e: Exception) {
            CrashReporter.nonFatal(e)
        }
        if (!watching) {
            watching = true
            scope.launch {
                settings.settings.map { it.backgroundNotify }.distinctUntilChanged().collect { enabled ->
                    if (!enabled) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
            scope.launch { monitor.monitored.collect { enterForeground(it) } }
        }
        return START_STICKY
    }

    private fun enterForeground(accounts: Int): Boolean {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(accounts), type)
            true
        } catch (e: Exception) {
            // Not allowed to run as foreground right now (e.g. background start restrictions): give up, but log why.
            CrashReporter.nonFatal(e)
            false
        }
    }

    private fun buildNotification(accounts: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (accounts > 0) "Đang theo dõi khớp lệnh • $accounts tài khoản" else "Đang chờ tài khoản/key để theo dõi"
        return NotificationCompat.Builder(this, FillNotifier.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("Binance Futures")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        monitor.stop()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 7001

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, FillMonitorService::class.java))
            } catch (_: Exception) {
                // e.g. started from the background without an exemption; it will be retried when the app opens.
            }
        }
    }
}
