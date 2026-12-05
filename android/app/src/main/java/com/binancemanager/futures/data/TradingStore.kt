package com.binancemanager.futures.data

import com.binancemanager.futures.account.Account
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.SymbolRules
import com.binancemanager.futures.binance.TimeSync
import com.binancemanager.futures.crypto.DecryptionException
import com.binancemanager.futures.domain.Balance
import com.binancemanager.futures.domain.BulkResult
import com.binancemanager.futures.domain.ClosePositionRequest
import com.binancemanager.futures.domain.FuturesService
import com.binancemanager.futures.domain.InMemoryPendingTpSlStore
import com.binancemanager.futures.crash.CrashReporter
import com.binancemanager.futures.domain.OpenOrder
import com.binancemanager.futures.domain.OrderRequest
import com.binancemanager.futures.domain.PendingTpSl
import com.binancemanager.futures.domain.PendingTpSlOutcome
import com.binancemanager.futures.domain.PendingTpSlStore
import com.binancemanager.futures.domain.PlaceOrderResult
import com.binancemanager.futures.domain.Position
import com.binancemanager.futures.domain.TpSlRequest
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.notify.AppVisibility
import com.binancemanager.futures.notify.FillNotifier
import com.binancemanager.futures.notify.NoticeAccount
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.settings.SettingsRepository
import com.binancemanager.futures.ws.AccountUpdate
import com.binancemanager.futures.ws.AlgoUpdate
import com.binancemanager.futures.ws.ConnState
import com.binancemanager.futures.ws.LeverageUpdate
import com.binancemanager.futures.ws.LiveFeed
import com.binancemanager.futures.ws.MarginCall
import com.binancemanager.futures.ws.OrderUpdate
import com.binancemanager.futures.ws.TERMINAL_ORDER_STATUSES
import com.binancemanager.futures.ws.UserEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.math.BigDecimal

/** The account currently used for trading; [service] is null when no enabled key exists (read-only market view). */
data class Session(val account: Account?, val env: Env, val service: FuturesService?, val client: BinanceClient?)

/**
 * Single source of truth for live trading state: balance, positions and open orders of the active account,
 * kept fresh by the user data stream and debounced REST refreshes.
 */
class TradingStore(
    private val scope: CoroutineScope,
    private val accounts: AccountRepository,
    settingsRepo: SettingsRepository,
    val exchange: ExchangeInfoRepository,
    private val http: OkHttpClient,
    private val audit: AuditSink,
    val feed: LiveFeed,
    private val timeSync: TimeSync,
    val ui: UiBus,
    private val authenticator: Authenticator,
    private val pendingTpSl: PendingTpSlStore = InMemoryPendingTpSlStore(),
    private val notifier: FillNotifier? = null,
) {
    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    private val _session = MutableStateFlow(Session(null, Env.MAINNET, null, null))
    val session: StateFlow<Session> = _session.asStateFlow()

    private val _balance = MutableStateFlow<Balance?>(null)
    val balance: StateFlow<Balance?> = _balance.asStateFlow()
    private val _positions = MutableStateFlow<List<Position>>(emptyList())
    val positions: StateFlow<List<Position>> = _positions.asStateFlow()
    private val _orders = MutableStateFlow<List<OpenOrder>>(emptyList())
    val orders: StateFlow<List<OpenOrder>> = _orders.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _symbols = MutableStateFlow<List<SymbolRules>>(emptyList())
    val symbols: StateFlow<List<SymbolRules>> = _symbols.asStateFlow()

    val marks get() = feed.marks
    val connState: StateFlow<ConnState> get() = feed.state

    @Volatile private var foreground = false
    private var refreshJob: Job? = null
    private var rulesJob: Job? = null
    private val synced = HashSet<Env>()

    init {
        scope.launch {
            combine(accounts.accounts, settingsRepo.settings) { list, s ->
                val enabled = list.filter { it.enabled }
                enabled.firstOrNull { it.id == s.activeAccountId } ?: enabled.firstOrNull()
            }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.enabled == b?.enabled && a?.env == b?.env }
                .collect { rebuild(it) }
        }
        scope.launch { feed.events.collect(::onEvent) }
        scope.launch { feed.resync.collect { refreshNow() } }
        scope.launch { feed.errors.collect { ui.error(it) } }
    }

    // --- lifecycle -----------------------------------------------------------------------------

    fun onForeground() {
        foreground = true
        startFeed()
        loadRules(_session.value.env)
        scheduleRefresh(0)
    }

    /** Sockets are closed in the background unless the monitor service keeps the user stream; state is resynced on return. */
    fun onBackground() {
        foreground = false
        // The monitor service shares the account's listenKey, so it must not be deleted while the service relies on it.
        feed.stop(releaseListenKey = !settings.value.backgroundNotify)
    }

    private fun rebuild(account: Account?) {
        AppVisibility.activeAccountId = account?.id
        val env = account?.env ?: Env.MAINNET
        var service: FuturesService? = null
        var client: BinanceClient? = null
        if (account != null) {
            try {
                val creds = accounts.credentials(account.id)
                if (creds != null) {
                    client = BinanceClient(http, env.restUrl, creds, timeSync)
                    service = FuturesService(account.id, account.name, env, client, exchange, audit, pending = pendingTpSl)
                }
            } catch (e: DecryptionException) {
                ui.error("Không giải mã được key '${account.name}'. Hãy xóa và thêm lại key.")
            }
        }
        _session.value = Session(account, env, service, client)
        _balance.value = null
        _positions.value = emptyList()
        _orders.value = emptyList()
        loadRules(env)
        if (foreground) startFeed()
        scheduleRefresh(0)
    }

    private fun startFeed() {
        val s = _session.value
        feed.start(s.env, s.client)
    }

    private fun loadRules(env: Env) {
        rulesJob?.cancel()
        rulesJob = scope.launch {
            try {
                if (exchange.loadCache(env)) publishSymbols(env)
                val age = System.currentTimeMillis() - (exchange.loadedAt(env) ?: 0L)
                if (!exchange.loadCache(env) || age > RULES_TTL_MS) {
                    try {
                        runCatching { timeSync.sync(BinanceClient(http, env.restUrl, null, timeSync)) }
                        exchange.refresh(env)
                        publishSymbols(env)
                    } catch (e: BinanceException) {
                        ui.error("Không tải được quy tắc giao dịch: ${e.userMessage}")
                    }
                }
            } catch (e: Exception) {
                unexpected(e, "Không tải được quy tắc giao dịch.")
            }
        }
    }

    private fun publishSymbols(env: Env) {
        _symbols.value = exchange.symbols(env).filter { it.isTradingUsdtPerp }.sortedBy { it.symbol }
    }

    fun rulesFor(symbol: String): SymbolRules? = _symbols.value.firstOrNull { it.symbol == symbol }

    // --- refresh -------------------------------------------------------------------------------

    fun scheduleRefresh(delayMs: Long = 400) {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(delayMs)
            refreshNow()
        }
    }

    suspend fun refreshNow() {
        val service = _session.value.service ?: return
        _loading.value = true
        try {
            coroutineScope {
                val orders = async { service.openOrders() }
                val balance = async { service.balance() }
                val o = orders.await()
                val p = async { service.positions(null, o) }
                _orders.value = o
                _positions.value = p.await()
                _balance.value = balance.await()
                reconcilePending(service, o)
            }
        } catch (e: BinanceException) {
            ui.error(e.userMessage)
        } catch (e: Exception) {
            unexpected(e, "Không làm mới được dữ liệu tài khoản.")
        } finally {
            _loading.value = false
        }
    }

    /** A non-Binance failure (parse error, storage...) is logged locally and shown as a message instead of crashing. */
    private fun unexpected(e: Exception, message: String) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        CrashReporter.nonFatal(e)
        ui.error("$message (${e.javaClass.simpleName})")
    }

    private val _pendingRev = MutableStateFlow(0)
    /** Bumped whenever the locally stored pending TP/SL may have changed. */
    val pendingRev: StateFlow<Int> = _pendingRev
    private fun bumpPending() = _pendingRev.update { it + 1 }

    private suspend fun reconcilePending(service: FuturesService, open: List<OpenOrder>) {
        try {
            service.reconcilePendingTpSl(open).forEach(::reportPending)
        } catch (e: BinanceException) {
            ui.error(e.userMessage)
        }
        bumpPending()
    }

    private fun reportPending(r: PendingTpSlOutcome) {
        if (r.applied) ui.info("Đã đặt TP/SL cho ${r.symbol} sau khi lệnh khớp.")
        else ui.error("Lệnh ${r.symbol} đã khớp nhưng đặt TP/SL thất bại: ${r.error}")
    }

    private fun onEvent(event: UserEvent) {
        when (event) {
            is OrderUpdate -> {
                val o = event.order
                _session.value.service?.let { service ->
                    scope.launch {
                        service.applyPendingTpSl(o.symbol, o.orderId, o.status)?.let(::reportPending)
                        bumpPending()
                        scheduleRefresh()
                    }
                }
                _orders.update { list ->
                    val rest = list.filterNot { !it.isAlgo && it.orderId == o.orderId }
                    when {
                        o.status in TERMINAL_ORDER_STATUSES -> rest
                        o.status == "NEW" || o.status == "PARTIALLY_FILLED" -> (rest + o).sortedByDescending { it.updateTime }
                        else -> list
                    }
                }
                _session.value.account?.let { acc -> notifier?.onUserEvent(NoticeAccount(acc.id, acc.name, acc.env), event) }
            }
            is AlgoUpdate -> {
                val o = event.order
                _session.value.service?.let { service ->
                    scope.launch {
                        service.applyPendingTpSl(o.symbol, o.orderId, o.status)?.let(::reportPending)
                        bumpPending()
                    }
                }
                _orders.update { list ->
                    val rest = list.filterNot { it.isAlgo && it.orderId == o.orderId }
                    if (o.status == "NEW") (rest + o).sortedByDescending { it.updateTime } else rest
                }
                _session.value.account?.let { acc -> notifier?.onUserEvent(NoticeAccount(acc.id, acc.name, acc.env), event) }
            }
            is LeverageUpdate -> _positions.update { l -> l.map { if (it.symbol == event.symbol) it.copy(leverage = event.leverage) else it } }
            is MarginCall -> {
                _session.value.account?.let { acc -> notifier?.onUserEvent(NoticeAccount(acc.id, acc.name, acc.env), event) }
                    ?: ui.error("MARGIN CALL: ${event.symbols.joinToString()} sắp bị thanh lý!")
            }
            is AccountUpdate -> Unit
        }
        scheduleRefresh()
    }

    // --- actions -------------------------------------------------------------------------------

    private suspend fun <T> act(auth: Boolean, success: ((T) -> String?)? = null, block: suspend (FuturesService) -> T): T? {
        val service = _session.value.service ?: run {
            ui.error("Chưa có API Key nào đang bật. Hãy thêm key ở tab Key.")
            return null
        }
        if (auth && settings.value.authBeforeOrder && authenticator.isAvailable() &&
            !authenticator.authenticate("Xác thực để thực hiện giao dịch")
        ) {
            ui.error("Đã hủy xác thực, giao dịch chưa được thực hiện.")
            return null
        }
        return try {
            block(service).also { r ->
                success?.invoke(r)?.let(ui::info)
                scheduleRefresh()
            }
        } catch (e: BinanceException) {
            ui.error(e.userMessage)
            scheduleRefresh()
            null
        } catch (e: IllegalArgumentException) {
            ui.error(e.message ?: "Dữ liệu không hợp lệ.")
            null
        }
    }

    /** Read-only call whose failure is reported as a Snackbar and returned as null. */
    suspend fun <T> read(block: suspend (FuturesService) -> T): T? {
        val service = _session.value.service ?: return null
        return try {
            block(service)
        } catch (e: BinanceException) {
            ui.error(e.userMessage)
            null
        }
    }

    /** Public kline data works without a key. */
    suspend fun publicClient(): BinanceClient = _session.value.client ?: BinanceClient(http, _session.value.env.restUrl, null, timeSync)

    suspend fun placeOrder(req: OrderRequest): PlaceOrderResult? = act(true, { r ->
        buildString {
            append("Đã đặt lệnh ${req.type} ${req.side} ${req.symbol}")
            r.takeProfitError?.let { append(". Lỗi TP: $it") }
            r.stopLossError?.let { append(". Lỗi SL: $it") }
            if (r.tpSlDeferred) append(". TP/SL đã lưu và sẽ tự đặt khi lệnh khớp")
        }
    }) { it.placeOrder(req) }

    suspend fun pendingTpSl(): List<PendingTpSl> = read { it.pendingTpSl() } ?: emptyList()

    suspend fun setOrderTpSl(o: OpenOrder, tp: TpSlSpec?, sl: TpSlSpec?) =
        act(true, { if (tp == null && sl == null) "Đã xóa TP/SL chờ của lệnh #${o.orderId}" else "Đã lưu TP/SL, sẽ đặt khi lệnh #${o.orderId} khớp" }) {
            it.setOrderTpSl(o, tp, sl)
        }.also { bumpPending() }

    suspend fun amendOrder(o: OpenOrder, quantity: BigDecimal, price: BigDecimal) =
        act(true, { "Đã sửa lệnh #${o.orderId}" }) { it.amendOrder(o.symbol, o.orderId, o.side, quantity, price) }

    /** Algo orders cannot be modified in place: cancel + re-place (see [FuturesService.amendAlgoOrder]). */
    suspend fun amendAlgoOrder(o: OpenOrder, trigger: BigDecimal, quantity: BigDecimal?) =
        act(true, { "Đã sửa lệnh điều kiện ${o.symbol} (hủy và đặt lại)" }) { it.amendAlgoOrder(o, trigger, quantity) }

    suspend fun cancelOrder(o: OpenOrder) = act(true, { "Đã hủy lệnh #${o.orderId}" }) { it.cancelOrder(o.symbol, o.orderId, o.isAlgo) }

    suspend fun cancelAllOrders(symbol: String) = act(true, { "Đã hủy tất cả lệnh $symbol" }) { it.cancelAllOrders(symbol) }

    suspend fun cancelAllOpenOrders(): BulkResult? = act(true, { bulkMessage("Hủy lệnh", it) }) { it.cancelAllOpenOrders() }

    suspend fun setTpSl(req: TpSlRequest) = act(true, { "Đã cập nhật TP/SL ${req.symbol}" }) { it.setPositionTpSl(req) }

    suspend fun closePosition(req: ClosePositionRequest) =
        act(true, { "Đã gửi lệnh đóng ${req.symbol} (${req.quantity?.let { it.stripTrailingZeros().toPlainString() + " coin" } ?: (req.percent.stripTrailingZeros().toPlainString() + "%")})" }) { it.closePosition(req) }

    suspend fun closeAll(): BulkResult? = act(true, { bulkMessage("Đóng vị thế", it) }) { it.closeAllPositions() }

    suspend fun setLeverage(symbol: String, leverage: Int) = act(true, { "Đã đổi đòn bẩy $symbol x$leverage" }) { it.setLeverage(symbol, leverage) }

    suspend fun setMarginType(symbol: String, type: String): Boolean? =
        act(true, { if (it) "Đã đổi sang ${if (type == "ISOLATED") "Isolated" else "Cross"} ($symbol)" else "Ký quỹ đã ở chế độ này." }) {
            it.setMarginType(symbol, type)
        }

    suspend fun setPositionMode(dual: Boolean): Boolean? =
        act(true, { if (it) "Đã chuyển sang ${if (dual) "Hedge" else "One-Way"} mode" else "Chế độ vị thế không thay đổi." }) { it.setPositionMode(dual) }

    suspend fun adjustMargin(symbol: String, amount: BigDecimal, add: Boolean, positionSide: String?) =
        act(true, { "Đã ${if (add) "nạp" else "rút"} margin $symbol" }) { it.adjustPositionMargin(symbol, amount, add, positionSide) }

    private fun bulkMessage(label: String, r: BulkResult): String {
        if (r.total == 0) return "Không có gì để xử lý."
        val base = "$label: ${r.succeeded}/${r.total} thành công"
        return if (r.errors.isEmpty()) base else "$base. Lỗi: ${r.errors.joinToString("; ")}"
    }

    companion object {
        const val RULES_TTL_MS = 6 * 3_600_000L
    }
}
