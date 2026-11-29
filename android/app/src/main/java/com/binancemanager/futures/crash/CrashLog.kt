package com.binancemanager.futures.crash

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * Local crash diagnostics: uncaught exceptions are appended to a file in app storage (never uploaded) so the next
 * launch can show what went wrong. Anything that looks like a secret is scrubbed before writing.
 */
class CrashLog(private val file: File, private val meta: () -> String = { "" }) {
    @Synchronized
    fun record(thread: String, error: Throwable, fatal: Boolean) {
        if (error is CancellationException) return
        runCatching {
            val entry = buildString {
                append(if (fatal) "FATAL " else "NONFATAL ")
                append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                append(" thread=").append(thread).append('\n')
                meta().takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
                append(scrub(stackTrace(error))).append("\n\n")
            }
            val previous = if (file.exists()) file.readText() else ""
            file.writeText((previous + entry).takeLast(MAX_CHARS))
        }
    }

    /** The recorded report when it contains a fatal crash; non-fatal entries stay silent. */
    @Synchronized
    fun pendingReport(): String? {
        val text = runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
        return text.takeIf { t -> t.lineSequence().any { it.startsWith("FATAL ") } }
    }

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
    }

    /** Installs the process-wide handler: background failures are logged and survived, main-thread ones are logged then passed on. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val survivable = isSurvivable(thread.name, Thread.currentThread().stackTrace)
            record(thread.name, error, fatal = !survivable)
            if (!survivable) previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        const val FILE_NAME = "crash.log"
        private const val MAX_CHARS = 20_000

        private val SECRET = Regex("""(?i)(signature|secret|apikey|api_key|listenKey|X-MBX-APIKEY)(["'=:\s]+)[A-Za-z0-9+/_\-]{8,}""")
        private val LONG_TOKEN = Regex("""\b[A-Za-z0-9]{40,}\b""")

        fun scrub(text: String): String =
            text.replace(SECRET) { "${it.groupValues[1]}${it.groupValues[2]}***" }.replace(LONG_TOKEN, "***")

        /**
         * Exceptions escaping a coroutine are handed to the thread handler directly (the thread keeps running), and
         * exceptions on worker threads (OkHttp, dispatchers) must not take the whole app down.
         */
        fun isSurvivable(threadName: String, callerStack: Array<StackTraceElement>): Boolean {
            if (callerStack.any { it.methodName == "handleCoroutineExceptionImpl" }) return true
            return threadName != "main"
        }

        private fun stackTrace(error: Throwable): String {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            return sw.toString()
        }
    }
}
