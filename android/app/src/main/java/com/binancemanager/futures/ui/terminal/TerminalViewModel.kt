package com.binancemanager.futures.ui.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.domain.parseCandles
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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

class TerminalViewModel(val store: TradingStore, private val settingsRepo: SettingsRepository) : ViewModel() {
    private val _state = MutableStateFlow(TerminalState())
    val state: StateFlow<TerminalState> = _state.asStateFlow()

    private var chartJob: Job? = null
    private var streamJob: Job? = null
    private var streaming = false

    init {
        viewModelScope.launch {
            val s = settingsRepo.settings.first()
            _state.update { it.copy(symbol = s.lastSymbol, interval = s.interval) }
            loadChart()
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

    private fun loadChart() {
        chartJob?.cancel()
        chartJob = viewModelScope.launch {
            val st = _state.value
            try {
                val rows = store.publicClient().klines(st.symbol, st.interval, 300)
                _state.update { if (it.symbol == st.symbol && it.interval == st.interval) it.copy(candles = parseCandles(rows)) else it }
            } catch (e: BinanceException) {
                store.ui.error(e.userMessage)
            }
            if (streaming) startStream()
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

    /** Called when the screen is visible: opens the kline socket (closed again in the background). */
    fun startStream() {
        streaming = true
        streamJob?.cancel()
        val st = _state.value
        streamJob = store.feed.openKlineStream(store.session.value.env, st.symbol, st.interval) { tick ->
            _state.update { cur ->
                if (cur.symbol != tick.symbol || cur.interval != tick.interval || cur.candles.isEmpty()) return@update cur
                val last = cur.candles.last()
                val list = when {
                    tick.candle.time == last.time -> cur.candles.dropLast(1) + tick.candle
                    tick.candle.time > last.time -> (cur.candles + tick.candle).takeLast(400)
                    else -> cur.candles
                }
                cur.copy(candles = list)
            }
        }
    }

    fun stopStream() {
        streaming = false
        streamJob?.cancel()
        streamJob = null
    }

    fun refreshAll() {
        loadChart()
        refreshConfig()
        store.scheduleRefresh(0)
    }

    override fun onCleared() {
        stopStream()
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
