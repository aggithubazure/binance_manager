package com.binancemanager.futures.ui.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.crash.CrashReporter
import com.binancemanager.futures.data.SymbolNav
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.domain.applyCandleTick
import com.binancemanager.futures.domain.mergeCandles
import com.binancemanager.futures.domain.parseCandles
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

val INTERVALS = listOf("1m", "5m", "15m", "1h", "4h", "1d")

fun intervalLabel(i: String) = when (i) {
    "1h" -> "1H"
    "4h" -> "4H"
    "1d" -> "1D"
    else -> i
}

data class TerminalState(
    val symbol: String = "BTCUSDT",
    val interval: String = "15m",
    val candles: List<Candle> = emptyList(),
    val leverage: Int? = null,
    val marginType: String? = null,
    val dualSide: Boolean = false,
)

class TerminalViewModel(val store: TradingStore, private val settingsRepo: SettingsRepository, private val nav: SymbolNav) : ViewModel() {
    private val _state = MutableStateFlow(TerminalState())
    val state: StateFlow<TerminalState> = _state.asStateFlow()

    private var chartJob: Job? = null
    private var streamJob: Job? = null
    private var pollJob: Job? = null
    private var streaming = false
    @Volatile private var lastTickAt = 0L
    private var loadingOlder = false
    private var exhausted = false

    init {
        viewModelScope.launch {
            val s = settingsRepo.settings.first()
            _state.update { it.copy(symbol = s.lastSymbol, interval = s.interval) }
            loadChart()
            // Requests from other tabs (tap on a symbol in Vị thế / Lệnh mở); handled after the saved symbol is restored.
            nav.pending.filterNotNull().collect {
                selectSymbol(it)
                nav.consume(it)
            }
        }
        viewModelScope.launch {
            store.session.map { it.account?.id to it.env }.distinctUntilChanged().collect {
                loadChart()
                refreshConfig()
            }
        }
        // Leverage / margin type change when the position list changes (WS-driven refresh).
        viewModelScope.launch { store.positions.collect { refreshConfig() } }
    }

    fun selectSymbol(symbol: String) {
        viewModelScope.launch { settingsRepo.addRecentSymbol(symbol) }
        if (symbol == _state.value.symbol) return
        _state.update { it.copy(symbol = symbol, candles = emptyList(), leverage = null, marginType = null) }
        viewModelScope.launch { settingsRepo.setLastSymbol(symbol) }
        loadChart()
        refreshConfig()
    }

    fun selectInterval(interval: String) {
        if (interval == _state.value.interval) return
        _state.update { it.copy(interval = interval, candles = emptyList()) }
        viewModelScope.launch { settingsRepo.setInterval(interval) }
        loadChart()
    }

    private fun unexpected(e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        CrashReporter.nonFatal(e)
        store.ui.error("Không tải được biểu đồ (${e.javaClass.simpleName}).")
    }

    private fun loadChart() {
        chartJob?.cancel()
        exhausted = false
        chartJob = viewModelScope.launch {
            val st = _state.value
            try {
                val rows = store.publicClient().klines(st.symbol, st.interval, 500)
                _state.update { if (it.symbol == st.symbol && it.interval == st.interval) it.copy(candles = parseCandles(rows)) else it }
            } catch (e: BinanceException) {
                store.ui.error(e.userMessage)
            } catch (e: Exception) {
                unexpected(e)
            }
            if (streaming) startStream()
        }
    }

    /** Older candles when the user pans past the first one. */
    fun loadOlder() {
        val st = _state.value
        val first = st.candles.firstOrNull() ?: return
        if (loadingOlder || exhausted) return
        loadingOlder = true
        viewModelScope.launch {
            try {
                val older = parseCandles(store.publicClient().klines(st.symbol, st.interval, 500, endTime = first.time - 1))
                if (older.isEmpty()) exhausted = true
                _state.update { if (it.symbol == st.symbol && it.interval == st.interval) it.copy(candles = mergeCandles(it.candles, older)) else it }
            } catch (e: BinanceException) {
                store.ui.error(e.userMessage)
            } catch (e: Exception) {
                unexpected(e)
            } finally {
                loadingOlder = false
            }
        }
    }

    fun refreshConfig() {
        viewModelScope.launch {
            val symbol = _state.value.symbol
            val cfg = store.read { it.symbolConfig(symbol) }
            val dual = store.read { it.dualSidePosition() }
            _state.update {
                it.copy(
                    leverage = cfg?.leverage ?: it.leverage,
                    marginType = cfg?.marginType ?: it.marginType,
                    dualSide = dual ?: it.dualSide,
                )
            }
        }
    }

    /**
     * Called when the screen is visible: opens the kline socket (closed again in the background).
     * While the socket is silent for [STALE_MS] the last candles are polled over REST every [POLL_MS].
     */
    fun startStream() {
        streaming = true
        streamJob?.cancel()
        pollJob?.cancel()
        val st = _state.value
        lastTickAt = System.currentTimeMillis()
        streamJob = store.feed.openKlineStream(store.session.value.env, st.symbol, st.interval) { tick ->
            lastTickAt = System.currentTimeMillis()
            _state.update { cur ->
                if (cur.symbol != tick.symbol || cur.interval != tick.interval) cur
                else cur.copy(candles = applyCandleTick(cur.candles, tick.candle))
            }
        }
        pollJob = viewModelScope.launch {
            while (true) {
                delay(POLL_MS)
                if (System.currentTimeMillis() - lastTickAt >= STALE_MS) pollLatest()
            }
        }
    }

    private suspend fun pollLatest() {
        val cur = _state.value
        try {
            val fresh = parseCandles(store.publicClient().klines(cur.symbol, cur.interval, 5))
            _state.update { if (it.symbol == cur.symbol && it.interval == cur.interval) it.copy(candles = mergeCandles(it.candles, fresh)) else it }
        } catch (_: BinanceException) {
            // transient: the next poll retries; the socket keeps reconnecting in the background
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            CrashReporter.nonFatal(e)
        }
    }

    fun stopStream() {
        streaming = false
        streamJob?.cancel()
        streamJob = null
        pollJob?.cancel()
        pollJob = null
    }

    fun refreshAll() {
        loadChart()
        refreshConfig()
        store.scheduleRefresh(0)
    }

    override fun onCleared() {
        stopStream()
    }

    companion object {
        const val POLL_MS = 2_000L
        const val STALE_MS = 3_000L
    }

    // --- account settings ----------------------------------------------------------------------

    fun setLeverage(leverage: Int) = viewModelScope.launch {
        store.setLeverage(_state.value.symbol, leverage)
        refreshConfig()
    }

    fun setMarginType(type: String) = viewModelScope.launch {
        store.setMarginType(_state.value.symbol, type)
        refreshConfig()
    }

    fun setPositionMode(dual: Boolean) = viewModelScope.launch {
        store.setPositionMode(dual)
        refreshConfig()
    }
}
