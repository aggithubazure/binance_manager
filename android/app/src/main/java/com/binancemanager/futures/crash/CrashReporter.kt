package com.binancemanager.futures.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.binancemanager.futures.BuildConfig
import java.io.File

/** Process-wide access to the crash log that does not depend on Koin, so it works even when startup failed. */
object CrashReporter {
    @Volatile private var log: CrashLog? = null

    /** Set when Application startup failed; the activity then shows the report instead of the normal UI. */
    @Volatile var startupFailure: String? = null
        private set

    fun init(context: Context): CrashLog {
        val l = CrashLog(File(context.filesDir, CrashLog.FILE_NAME)) {
            "app=${BuildConfig.VERSION_NAME} android=${android.os.Build.VERSION.SDK_INT} device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        }
        log = l
        l.install()
        return l
    }

    fun pendingReport(): String? = startupFailure ?: log?.pendingReport()

    fun clear() {
        log?.clear()
        startupFailure = null
    }

    fun nonFatal(error: Throwable) {
        log?.record(Thread.currentThread().name, error, fatal = false)
    }

    fun startupFailed(error: Throwable) {
        log?.record(Thread.currentThread().name, error, fatal = true)
        startupFailure = log?.pendingReport() ?: error.stackTraceToString().take(4000)
    }

    fun copyToClipboard(context: Context, text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("crash.log", text))
        }
    }
}
