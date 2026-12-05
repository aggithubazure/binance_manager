package com.binancemanager.futures.ui.positions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.domain.ClosePositionRequest
import com.binancemanager.futures.domain.OpenOrder
import com.binancemanager.futures.domain.PendingTpSl
import com.binancemanager.futures.domain.Position
import com.binancemanager.futures.domain.TpSlRequest
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.launch
import java.math.BigDecimal

class PositionsViewModel(val store: TradingStore, private val settingsRepo: SettingsRepository) : ViewModel() {
    fun setCloseCoinUnit(v: Boolean) = viewModelScope.launch { settingsRepo.setCloseCoinUnit(v) }

    fun refresh() = viewModelScope.launch { store.refreshNow() }

    fun setTpSl(req: TpSlRequest) = viewModelScope.launch { store.setTpSl(req) }

    fun close(req: ClosePositionRequest) = viewModelScope.launch { store.closePosition(req) }

    fun closeAll() = viewModelScope.launch { store.closeAll() }

    fun adjustMargin(p: Position, amount: BigDecimal, add: Boolean) =
        viewModelScope.launch { store.adjustMargin(p.symbol, amount, add, p.positionSide) }

    fun amend(o: OpenOrder, quantity: BigDecimal, price: BigDecimal) = viewModelScope.launch { store.amendOrder(o, quantity, price) }

    fun amendAlgo(o: OpenOrder, trigger: BigDecimal, quantity: BigDecimal?) = viewModelScope.launch { store.amendAlgoOrder(o, trigger, quantity) }

    suspend fun pendingFor(o: OpenOrder): PendingTpSl? =
        store.pendingTpSl().firstOrNull { it.symbol == o.symbol && it.orderId == o.orderId }

    suspend fun leverageOf(symbol: String): Int = store.read { it.symbolConfig(symbol) }?.leverage ?: 1

    /** Amends price/quantity (when [amendLimit]) and then saves/clears the TP/SL that waits for the order to fill. */
    fun saveOrder(o: OpenOrder, amendLimit: Boolean, quantity: BigDecimal?, price: BigDecimal?, tpSlChanged: Boolean, tp: TpSlSpec?, sl: TpSlSpec?) =
        viewModelScope.launch {
            var target = o
            if (amendLimit && price != null && (quantity != null || o.isAlgo)) {
                if (o.isAlgo) {
                    val placed = store.amendAlgoOrder(o, price, quantity) ?: return@launch
                    target = o.copy(orderId = placed.lng("orderId"), stopPrice = price.toDouble())
                } else {
                    store.amendOrder(o, quantity!!, price) ?: return@launch
                    target = o.copy(price = price.toDouble())
                }
            }
            if (tpSlChanged) store.setOrderTpSl(target, tp, sl)
        }

    fun cancel(o: OpenOrder) = viewModelScope.launch { store.cancelOrder(o) }

    fun cancelAll() = viewModelScope.launch { store.cancelAllOpenOrders() }
}
