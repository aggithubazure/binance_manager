package com.binancemanager.futures.di

import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.AccountStorage
import com.binancemanager.futures.account.FileRulesStore
import com.binancemanager.futures.account.PrefsAccountStorage
import com.binancemanager.futures.audit.AuditDatabase
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.audit.RoomAuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.RulesStore
import com.binancemanager.futures.binance.TimeSync
import com.binancemanager.futures.binance.defaultOkHttp
import com.binancemanager.futures.crypto.KeystoreKeys
import com.binancemanager.futures.crypto.SecretCipher
import com.binancemanager.futures.data.Authenticator
import com.binancemanager.futures.data.FilePendingTpSlStore
import com.binancemanager.futures.data.KeyManager
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.data.SymbolNav
import com.binancemanager.futures.data.UiBus
import com.binancemanager.futures.domain.PendingTpSlStore
import com.binancemanager.futures.notify.BackgroundMonitor
import com.binancemanager.futures.notify.FillNotifier
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.settings.SettingsRepository
import com.binancemanager.futures.ui.dashboard.DashboardViewModel
import com.binancemanager.futures.ui.keys.KeysViewModel
import com.binancemanager.futures.ui.positions.PositionsViewModel
import com.binancemanager.futures.ui.settings.SettingsViewModel
import com.binancemanager.futures.ui.terminal.TerminalViewModel
import com.binancemanager.futures.ws.LiveFeed
import com.binancemanager.futures.ws.OkHttpSocketConnector
import com.binancemanager.futures.ws.SocketConnector
import com.binancemanager.futures.crash.CrashReporter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** Logs an exception that escaped a coroutine instead of letting it crash the app. */
fun safeHandler() = CoroutineExceptionHandler { _, e -> CrashReporter.nonFatal(e) }

val appModule = module {
    single<CoroutineScope> { CoroutineScope(SupervisorJob() + Dispatchers.Default + safeHandler()) }
    single<OkHttpClient> { defaultOkHttp() }
    single { TimeSync() }
    single<SecretCipher> { KeystoreKeys.cipher("binance_manager_accounts_v1") }
    single<AccountStorage> { PrefsAccountStorage(androidContext()) }
    single { AccountRepository(get(), get()) }
    single { SettingsRepository(androidContext()) }
    single { UiBus() }
    single { SymbolNav() }
    single { Authenticator(androidContext()) }

    single { AuditDatabase.build(androidContext()) }
    single { get<AuditDatabase>().dao() }
    single<AuditSink> { RoomAuditSink(get()) }

    single<RulesStore> { FileRulesStore(androidContext().filesDir) }
    single {
        val http = get<OkHttpClient>()
        val sync = get<TimeSync>()
        ExchangeInfoRepository({ env -> BinanceClient(http, env.restUrl, null, sync) }, get())
    }
    single<SocketConnector> { OkHttpSocketConnector(get()) }
    single { LiveFeed(get(), get()) }
    single { KeyManager(get(), get(), get(), get(), get()) }
    single<PendingTpSlStore> { FilePendingTpSlStore(androidContext().filesDir) }
    single<StateFlow<AppSettings>>(named("settingsState")) {
        get<SettingsRepository>().settings.stateIn(get<CoroutineScope>(), SharingStarted.Eagerly, AppSettings())
    }
    single {
        val state = get<StateFlow<AppSettings>>(named("settingsState"))
        FillNotifier(androidContext(), { state.value }, get())
    }
    single { BackgroundMonitor(get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { TradingStore(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }

    viewModel { TerminalViewModel(get(), get(), get()) }
    viewModel { PositionsViewModel(get(), get()) }
    viewModel { DashboardViewModel(get()) }
    viewModel { KeysViewModel(get(), get(), get()) }
    viewModel { SettingsViewModel(get(), get(), get(), get(), get()) }
}
