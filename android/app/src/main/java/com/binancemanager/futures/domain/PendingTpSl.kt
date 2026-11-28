package com.binancemanager.futures.domain

import kotlinx.serialization.Serializable
import java.math.BigDecimal

/**
 * TP/SL waiting for an entry order to fill. Binance Futures has no native "order with attached TP/SL":
 * closePosition conditional orders need an open position, so for unfilled orders the app keeps the request
 * locally and places the TP/SL as soon as the entry order is filled.
 */
@Serializable
data class PendingTpSl(
    val accountId: String,
    val symbol: String,
    val orderId: Long,
    /** LONG / SHORT in hedge mode, null in one-way mode. */
    val positionSide: String?,
    val takeProfit: String?,
    val stopLoss: String?,
    val workingType: String,
    val createdAt: Long,
) {
    fun tpSpec() = takeProfit?.let { TpSlSpec(BigDecimal(it), workingType) }
    fun slSpec() = stopLoss?.let { TpSlSpec(BigDecimal(it), workingType) }
}

interface PendingTpSlStore {
    suspend fun all(accountId: String): List<PendingTpSl>
    suspend fun put(item: PendingTpSl)
    suspend fun remove(accountId: String, symbol: String, orderId: Long)
}

class InMemoryPendingTpSlStore : PendingTpSlStore {
    private val items = ArrayList<PendingTpSl>()

    override suspend fun all(accountId: String) = synchronized(items) { items.filter { it.accountId == accountId } }

    override suspend fun put(item: PendingTpSl) {
        synchronized(items) {
            items.removeAll { it.accountId == item.accountId && it.symbol == item.symbol && it.orderId == item.orderId }
            items += item
        }
    }

    override suspend fun remove(accountId: String, symbol: String, orderId: Long) {
        synchronized(items) { items.removeAll { it.accountId == accountId && it.symbol == symbol && it.orderId == orderId } }
    }
}

/** True when the order opens/increases a position (TP/SL only make sense for those). */
fun isOpeningOrder(side: String, positionSide: String, reduceOnly: Boolean, closePosition: Boolean): Boolean {
    if (reduceOnly || closePosition) return false
    return when (positionSide) {
        "LONG" -> side == "BUY"
        "SHORT" -> side == "SELL"
        else -> true
    }
}
