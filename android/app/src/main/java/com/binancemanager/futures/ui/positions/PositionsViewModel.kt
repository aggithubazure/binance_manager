package com.binancemanager.futures.ui.positions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.domain.ClosePositionRequest
import com.binancemanager.futures.domain.OpenOrder
import com.binancemanager.futures.domain.Position
import com.binancemanager.futures.domain.TpSlRequest
import kotlinx.coroutines.launch
import java.math.BigDecimal

class PositionsViewModel(val store: TradingStore) : ViewModel() {
    fun refresh() = viewModelScope.launch { store.refreshNow() }

    fun setTpSl(req: TpSlRequest) = viewModelScope.launch { store.setTpSl(req) }

    fun close(req: ClosePositionRequest) = viewModelScope.launch { store.closePosition(req) }

    fun closeAll() = viewModelScope.launch { store.closeAll() }

    fun adjustMargin(p: Position, amount: BigDecimal, add: Boolean) =
        viewModelScope.launch { store.adjustMargin(p.symbol, amount, add, p.positionSide) }

    fun amend(o: OpenOrder, quantity: BigDecimal, price: BigDecimal) = viewModelScope.launch { store.amendOrder(o, quantity, price) }

    fun cancel(o: OpenOrder) = viewModelScope.launch { store.cancelOrder(o) }

    fun cancelAll() = viewModelScope.launch { store.cancelAllOpenOrders() }
}
