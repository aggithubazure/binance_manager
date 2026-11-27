package com.binancemanager.futures

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.di.appModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class BinanceApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val koin = startKoin {
            androidContext(this@BinanceApp)
            modules(appModule)
        }.koin
        val store = koin.get<TradingStore>()
        // Sockets only live while the app is visible; returning to the foreground resyncs state.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = store.onForeground()
                override fun onStop(owner: LifecycleOwner) = store.onBackground()
            },
        )
    }
}