package com.binancemanager.futures.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.domain.PnlHistory
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.TimeZone

enum class HistoryKind(val label: String) { ORDERS("Lệnh"), TRADES("Giao dịch"), FUNDING("Funding") }

class DashboardViewModel(val store: TradingStore) : ViewModel() {
    private val _days = MutableStateFlow(30)
    val days: StateFlow<Int> = _days.asStateFlow()
    private val _pnl = MutableStateFlow<PnlHistory?>(null)
    val pnl: StateFlow<PnlHistory?> = _pnl.asStateFlow()
    private val _pnlLoading = MutableStateFlow(false)
    val pnlLoading: StateFlow<Boolean> = _pnlLoading.asStateFlow()

    private val _kind = MutableStateFlow(HistoryKind.ORDERS)
    val kind: StateFlow<HistoryKind> = _kind.asStateFlow()
    private val _symbol = MutableStateFlow("BTCUSDT")
    val symbol: StateFlow<String> = _symbol.asStateFlow()
    private val _rows = MutableStateFlow<List<JsonObject>>(emptyList())
    val rows: StateFlow<List<JsonObject>> = _rows.asStateFlow()
    private val _historyLoading = MutableStateFlow(false)
    val historyLoading: StateFlow<Boolean> = _historyLoading.asStateFlow()

    private var pnlJob: Job? = null
    private var historyJob: Job? = null

    init {
        viewModelScope.launch {
            _symbol.value = store.settings.value.lastSymbol
        }
        viewModelScope.launch {
            store.session.map { it.account?.id to it.env }.distinctUntilChanged().collect {
                _pnl.value = null
                _rows.value = emptyList()
                loadPnl()
            }
        }
    }

    fun setDays(d: Int) {
        _days.value = d
        loadPnl()
    }

    fun loadPnl() {
        pnlJob?.cancel()
        pnlJob = viewModelScope.launch {
            _pnlLoading.value = true
            val tz = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
            _pnl.value = store.read { it.pnlHistory(_days.value, tz) } ?: _pnl.value
            _pnlLoading.value = false
        }
    }

    fun setKind(k: HistoryKind) {
        _kind.value = k
        loadHistory()
    }

    fun setSymbol(s: String) {
        _symbol.value = s.trim().uppercase()
    }

    fun loadHistory() {
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            _historyLoading.value = true
            val sym = _symbol.value
            val result = when (_kind.value) {
                HistoryKind.ORDERS -> store.read { it.historyOrders(sym) }
                HistoryKind.TRADES -> store.read { it.historyTrades(sym) }
                HistoryKind.FUNDING -> store.read { it.historyFunding() }
            }
            if (result != null) _rows.value = result
            _historyLoading.value = false
        }
    }

    fun refreshAll() {
        store.scheduleRefresh(0)
        loadPnl()
    }
}
