package com.binancemanager.futures.crash

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

class CrashLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(): Pair<CrashLog, File> {
        val f = File(tmp.root, "crash.log")
        return CrashLog(f) { "app=1.0 android=34" } to f
    }

    @Test fun `fatal crash is written and reported on the next launch then cleared`() {
        val (log, file) = log()
        log.record("main", IllegalStateException("boom"), fatal = true)
        val report = log.pendingReport()!!
        assertTrue(report.startsWith("FATAL "))
        assertTrue(report.contains("IllegalStateException: boom"))
        assertTrue(report.contains("app=1.0"))
        log.clear()
        assertNull(log.pendingReport())
        assertFalse(file.exists())
    }

    @Test fun `non fatal entries are kept but not announced`() {
        val (log, file) = log()
        log.record("DefaultDispatcher-worker-1", RuntimeException("net"), fatal = false)
        assertNull(log.pendingReport())
        assertTrue(file.readText().startsWith("NONFATAL "))
    }

    @Test fun `cancellation is never logged`() {
        val (log, file) = log()
        log.record("main", CancellationException("x"), fatal = true)
        assertFalse(file.exists())
    }

    @Test fun `secrets and long tokens are scrubbed`() {
        val (log, _) = log()
        val key = "A".repeat(64)
        log.record("main", RuntimeException("failed url=/x?signature=abcdef0123456789abcdef&listenKey=ZZZZZZZZZZZZZZZZ apiKey: $key"), fatal = true)
        val report = log.pendingReport()!!
        assertFalse(report.contains("abcdef0123456789abcdef"))
        assertFalse(report.contains("ZZZZZZZZZZZZZZZZ"))
        assertFalse(report.contains(key))
        assertTrue(report.contains("signature=***"))
    }

    @Test fun `file is capped`() {
        val (log, file) = log()
        repeat(200) { log.record("main", RuntimeException("e$it " + "x".repeat(200)), fatal = true) }
        assertTrue(file.readText().length <= 20_000)
    }

    @Test fun `worker threads and coroutine escapes survive but a main thread crash does not`() {
        val plain = Thread.currentThread().stackTrace
        assertTrue(CrashLog.isSurvivable("DefaultDispatcher-worker-2", plain))
        assertTrue(CrashLog.isSurvivable("OkHttp wss://x", plain))
        assertFalse(CrashLog.isSurvivable("main", plain))
        val viaCoroutine = arrayOf(StackTraceElement("kotlinx.coroutines.CoroutineExceptionHandlerImplKt", "handleCoroutineExceptionImpl", "f.kt", 1))
        assertTrue(CrashLog.isSurvivable("main", viaCoroutine))
    }
}
