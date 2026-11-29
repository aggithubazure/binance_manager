package com.binancemanager.futures.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.binancemanager.futures.MainActivity
import com.binancemanager.futures.R
import com.binancemanager.futures.data.UiBus
import com.binancemanager.futures.domain.PendingTpSlOutcome
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.ws.AlgoUpdate
import com.binancemanager.futures.ws.MarginCall
import com.binancemanager.futures.ws.OrderUpdate
import com.binancemanager.futures.ws.UserEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Process-wide hints shared by the UI store and the background monitor. */
object AppVisibility {
    @Volatile var foreground = false
    @Volatile var activeAccountId: String? = null
}

/**
 * Turns user-data-stream events into notifications. In the foreground it shows a snackbar + sound (no system
 * notification, so nothing is duplicated); in the background it posts a system notification. The same occurrence
 * delivered twice (foreground feed + background monitor) is shown once.
 */
class FillNotifier(
    private val context: Context,
    private val settings: () -> AppSettings,
    private val ui: UiBus,
    private val isForeground: () -> Boolean = { AppVisibility.foreground },
    private val deduper: NoticeDeduper = NoticeDeduper(),
    private val hints: AlgoHints = AlgoHints(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val hintWaitMs: Long = 1500,
) {
    init {
        ensureChannels(context)
    }

    fun onUserEvent(account: NoticeAccount, event: UserEvent) {
        when (event) {
            is OrderUpdate -> onOrderUpdate(event, account)
            is AlgoUpdate -> {
                hints.record(account.id, event)
                noticeFor(event, account)?.let(::deliver)
            }
            is MarginCall -> deliver(marginCallNotice(event, account))
            else -> Unit
        }
    }

    private fun onOrderUpdate(event: OrderUpdate, account: NoticeAccount) {
        val hint = hints.get(account.id, event.order.orderId)
        val kind = classifyOrderUpdate(event, hint)
        if (kind == FillKind.CLOSE && hint == null) {
            // A triggered TP/SL may reach us before the ALGO_UPDATE naming its type: wait briefly once, then re-check.
            scope.launch {
                delay(hintWaitMs)
                noticeFor(event, account, hints.get(account.id, event.order.orderId))?.let(::deliver)
            }
        } else if (kind != null) {
            deliver(buildFillNotice(event, kind, account))
        }
    }

    fun deliver(notice: FillNotice) {
        if (!settings().allows(notice.kind.category)) return
        if (!deduper.firstTime(notice.key)) return
        if (isForeground()) {
            // Cancels are almost always the user's own action in the visible app.
            if (notice.kind == FillKind.CANCELED) return
            if (notice.kind.urgent) ui.error(notice.oneLine) else ui.info(notice.oneLine)
            playSound(notice.kind.category)
        } else {
            post(notice)
        }
    }

    /** Result of placing a deferred TP/SL after the entry order filled. */
    fun onPendingTpSl(account: NoticeAccount, r: PendingTpSlOutcome) {
        val text = if (r.applied) "Đã đặt TP/SL cho ${r.symbol} sau khi lệnh khớp." else "Lệnh ${r.symbol} đã khớp nhưng đặt TP/SL thất bại: ${r.error}"
        if (isForeground()) {
            if (r.applied) ui.info(text) else ui.error(text)
            return
        }
        postPlain(account, "TP/SL ${r.symbol}", text, "pending|${account.id}|${r.symbol}|${r.orderId}")
    }

    fun onMonitorError(accountName: String, message: String) {
        if (isForeground()) return
        postPlain(null, "Không theo dõi được $accountName", message, "mon|$accountName")
    }

    /** Sample notification so the user can hear/see each type without waiting for a fill. */
    fun sendTest(category: NotifyCategory) {
        val account = NoticeAccount("test", "Tài khoản thử", com.binancemanager.futures.account.Env.TESTNET)
        val kind = when (category) {
            NotifyCategory.ENTRY -> FillKind.ENTRY
            NotifyCategory.TP -> FillKind.TAKE_PROFIT
            NotifyCategory.SL -> FillKind.STOP_LOSS
            NotifyCategory.OTHER -> FillKind.LIQUIDATION
        }
        val notice = FillNotice(
            kind, false, account, "BTCUSDT", "BUY", "BOTH", 65000.5, 0.01, 0.01,
            if (kind.showsPnl) -12.34 else 0.0, 1, "test|${System.nanoTime()}",
        )
        post(notice)
        playSound(category)
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_TAB, "POSITIONS")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun post(n: FillNotice) {
        val builder = base(channelFor(n.kind.category), n.title, n.body)
        if (n.kind.urgent) builder.setPriority(NotificationCompat.PRIORITY_MAX)
        notify((n.account.id + n.orderId).hashCode() and 0x7fffffff, builder)
    }

    private fun postPlain(account: NoticeAccount?, title: String, text: String, key: String) {
        val body = if (account != null) "$text\nTài khoản: ${account.name} (${account.env.label})" else text
        notify(key.hashCode() and 0x7fffffff, base(channelFor(NotifyCategory.OTHER), title, body))
    }

    private fun base(channel: String, title: String, text: String) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setColor(Color.parseColor("#F0B90B"))
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

    @SuppressLint("MissingPermission")
    private fun notify(id: Int, builder: NotificationCompat.Builder) {
        val granted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) return
        runCatching { NotificationManagerCompat.from(context).notify(id, builder.build()) }
    }

    private fun playSound(category: NotifyCategory) {
        runCatching {
            RingtoneManager.getRingtone(context, soundUri(context, category))?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                play()
            }
        }
    }

    companion object {
        const val EXTRA_TAB = "open_tab"
        const val CHANNEL_MONITOR = "monitor_v1"

        fun channelFor(c: NotifyCategory) = "fill_${c.name.lowercase()}_v1"

        fun soundUri(context: Context, c: NotifyCategory): Uri {
            val res = when (c) {
                NotifyCategory.ENTRY -> R.raw.snd_entry
                NotifyCategory.TP -> R.raw.snd_tp
                NotifyCategory.SL -> R.raw.snd_sl
                NotifyCategory.OTHER -> R.raw.snd_other
            }
            return Uri.parse("android.resource://${context.packageName}/$res")
        }

        /** Sound/vibration of a channel can only be changed by the user afterwards (system limitation). */
        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            fun fillChannel(c: NotifyCategory, name: String, importance: Int, vibration: LongArray) {
                val ch = NotificationChannel(channelFor(c), name, importance).apply {
                    description = "Thông báo $name khi app ở nền"
                    setSound(soundUri(context, c), attrs)
                    enableVibration(true)
                    vibrationPattern = vibration
                }
                nm.createNotificationChannel(ch)
            }
            fillChannel(NotifyCategory.ENTRY, "Entry khớp", NotificationManager.IMPORTANCE_HIGH, longArrayOf(0, 120))
            fillChannel(NotifyCategory.TP, "TP khớp", NotificationManager.IMPORTANCE_HIGH, longArrayOf(0, 100, 80, 100, 80, 200))
            fillChannel(NotifyCategory.SL, "SL khớp", NotificationManager.IMPORTANCE_HIGH, longArrayOf(0, 400, 150, 400))
            fillChannel(NotifyCategory.OTHER, "Khác (thanh lý, hủy, lỗi...)", NotificationManager.IMPORTANCE_HIGH, longArrayOf(0, 150, 100, 150))
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_MONITOR, "Theo dõi khớp lệnh nền", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Thông báo thường trực khi bật theo dõi khớp lệnh ở nền"
                    setShowBadge(false)
                },
            )
        }
    }
}
