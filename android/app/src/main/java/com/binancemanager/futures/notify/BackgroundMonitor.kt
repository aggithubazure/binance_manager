package com.binancemanager.futures.notify

import com.binancemanager.futures.account.Account
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.TimeSync
import com.binancemanager.futures.crypto.DecryptionException
import com.binancemanager.futures.domain.FuturesService
import com.binancemanager.futures.domain.PendingTpSlStore
import com.binancemanager.futures.ws.AlgoUpdate
import com.binancemanager.futures.ws.OrderUpdate
import com.binancemanager.futures.ws.SocketConnector
import com.binancemanager.futures.ws.UserStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Keeps one user data stream (listenKey + 30 min keepalive + backoff reconnect, via [UserStream]) per enabled
 * account while the foreground service runs, so fills are notified even when the app is closed. Deferred TP/SL
 * of filled entry orders is also placed from here for accounts the visible UI is not already handling.
 */
class BackgroundMonitor(
    private val scope: CoroutineScope,
    private val accounts: AccountRepository,
    private val http: OkHttpClient,
    private val timeSync: TimeSync,
    private val connector: SocketConnector,
    private val exchange: ExchangeInfoRepository,
    private val audit: AuditSink,
    private val pending: PendingTpSlStore,
    private val notifier: FillNotifier,
) {
    private var job: Job? = null
    private val _monitored = MutableStateFlow(0)
    val monitored: StateFlow<Int> = _monitored.asStateFlow()

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            accounts.accounts
                .map { list -> list.filter { it.enabled }.map { Triple(it.id, it.env, it.name) } }
                .distinctUntilChanged()
                .collectLatest { ids -> monitor(ids.mapNotNull { accounts.get(it.first) }) }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _monitored.value = 0
    }

    private suspend fun monitor(list: List<Account>): Unit = coroutineScope {
        var count = 0
        for (acc in list) {
            val creds = try {
                accounts.credentials(acc.id)
            } catch (e: DecryptionException) {
                notifier.onMonitorError(acc.name, "Không giải mã được key. Hãy xóa và thêm lại key.")
                null
            } ?: continue
            count++
            launch { runAccount(acc, BinanceClient(http, acc.env.restUrl, creds, timeSync)) }
        }
        _monitored.value = count
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            _monitored.value = 0
        }
    }

    private suspend fun runAccount(acc: Account, client: BinanceClient) {
        val service = FuturesService(acc.id, acc.name, acc.env, client, exchange, audit, pending = pending)
        val who = NoticeAccount(acc.id, acc.name, acc.env)
        val stream = UserStream(
            urlFor = acc.env::userStreamUrl,
            client = client,
            onEvent = { ev ->
                scope.launch {
                    notifier.onUserEvent(who, ev)
                    if (!handledByForeground(acc.id)) {
                        val target = (ev as? OrderUpdate)?.order ?: (ev as? AlgoUpdate)?.order
                        if (target != null) {
                            runCatching { service.applyPendingTpSl(target.symbol, target.orderId, target.status) }
                                .getOrNull()?.let { notifier.onPendingTpSl(who, it) }
                        }
                    }
                }
            },
            onResyncNeeded = { catchUp(service, who) },
            onFatalError = { notifier.onMonitorError(acc.name, it) },
            connector = connector,
        )
        scope.launch { catchUp(service, who) }
        try {
            stream.run()
        } finally {
            // The visible app shares the listenKey; it re-creates it by itself if this DELETE ends its socket.
            withContext(NonCancellable) { if (!AppVisibility.foreground) stream.closeListenKey() }
        }
    }

    /** Fills missed while the socket was down: place TP/SL that is still waiting for an entry that has filled. */
    private suspend fun catchUp(service: FuturesService, who: NoticeAccount) {
        if (handledByForeground(who.id)) return
        try {
            if (pending.all(who.id).isEmpty()) return
            service.reconcilePendingTpSl(service.openOrders()).forEach { notifier.onPendingTpSl(who, it) }
        } catch (_: BinanceException) {
        }
    }

    private fun handledByForeground(accountId: String) = AppVisibility.foreground && AppVisibility.activeAccountId == accountId
}
