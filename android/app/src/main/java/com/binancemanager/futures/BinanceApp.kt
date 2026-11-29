package com.binancemanager.futures

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.binancemanager.futures.crash.CrashReporter
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.di.appModule
import com.binancemanager.futures.notify.AppVisibility
import com.binancemanager.futures.notify.FillMonitorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class BinanceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.init(this)
        try {
            setUp()
        } catch (e: Exception) {
            // Keep the process alive so MainActivity can show the report instead of silently closing.
            CrashReporter.startupFailed(e)
        }
    }

    private fun setUp() {
        val koin = startKoin {
            androidContext(this@BinanceApp)
            modules(appModule)
        }.koin
        val store = koin.get<TradingStore>()
        // The user stream only lives while the app is visible, unless "background fill notifications" keeps the
        // monitor service running. Returning to the foreground resyncs state either way.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    AppVisibility.foreground = true
                    guarded {
                        store.onForeground()
                        if (store.settings.value.backgroundNotify) FillMonitorService.start(this@BinanceApp)
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    AppVisibility.foreground = false
                    guarded { store.onBackground() }
                }
            },
        )
        // Toggling the option on (from the settings screen) starts the service; toggling it off stops itself.
        koin.get<CoroutineScope>().launch {
            store.settings.map { it.backgroundNotify }.distinctUntilChanged().collect { enabled ->
                if (enabled && AppVisibility.foreground) guarded { FillMonitorService.start(this@BinanceApp) }
            }
        }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            CrashReporter.nonFatal(e)
        }
    }
}