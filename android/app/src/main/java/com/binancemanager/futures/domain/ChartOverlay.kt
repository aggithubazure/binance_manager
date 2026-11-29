package com.binancemanager.futures.domain

enum class OverlayKind { MARK, ENTRY, LIQ, TP, SL, ORDER_BUY, ORDER_SELL, TRAIL, PENDING_TP, PENDING_SL }

data class OverlayLine(val price: Double, val label: String, val kind: OverlayKind)

private val TP_ORDER_TYPES = setOf("TAKE_PROFIT", "TAKE_PROFIT_MARKET")

/**
 * Every price marker of [symbol] shown on the chart: mark, position entry/liquidation, open orders
 * (regular and algo) and TP/SL, plus TP/SL still waiting for their entry order to fill.
 * Recomputed from the live orders/positions flows, so any edit shows up as soon as the store refreshes.
 */
fun buildOverlayLines(
    symbol: String,
    mark: Double?,
    positions: List<Position>,
    orders: List<OpenOrder>,
    pending: List<PendingTpSl> = emptyList(),
): List<OverlayLine> {
    val out = ArrayList<OverlayLine>()
    mark?.takeIf { it > 0 }?.let { out += OverlayLine(it, "Mark", OverlayKind.MARK) }
    positions.filter { it.symbol == symbol }.forEach { p ->
        if (p.entryPrice > 0) out += OverlayLine(p.entryPrice, "Entry ${p.side}", OverlayKind.ENTRY)
        if (p.liquidationPrice > 0) out += OverlayLine(p.liquidationPrice, "Liq", OverlayKind.LIQ)
        p.takeProfit?.let { out += OverlayLine(it.stopPrice, "TP", OverlayKind.TP) }
        p.stopLoss?.let { out += OverlayLine(it.stopPrice, "SL", OverlayKind.SL) }
    }
    val mine = orders.filter { it.symbol == symbol }
    mine.forEach { o ->
        val closing = o.closePosition || o.reduceOnly
        val trigger = if (o.stopPrice > 0) o.stopPrice else (o.activationPrice ?: 0.0)
        when {
            o.type == "TRAILING_STOP_MARKET" -> if (trigger > 0) out += OverlayLine(trigger, "Trailing", OverlayKind.TRAIL)
            o.type in TP_ORDER_TYPES && closing -> out += OverlayLine(trigger, "TP", OverlayKind.TP)
            o.type.startsWith("STOP") && closing -> out += OverlayLine(trigger, "SL", OverlayKind.SL)
            else -> {
                val price = if (o.price > 0) o.price else trigger
                val kind = if (o.side == "BUY") OverlayKind.ORDER_BUY else OverlayKind.ORDER_SELL
                val name = when (o.type) {
                    "LIMIT" -> "Limit"
                    "STOP", "STOP_MARKET" -> "Stop"
                    "TAKE_PROFIT", "TAKE_PROFIT_MARKET" -> "TP lệnh"
                    else -> o.type
                }
                if (price > 0) out += OverlayLine(price, "$name ${o.side}", kind)
            }
        }
    }
    val openIds = mine.map { it.orderId }.toSet()
    pending.filter { it.symbol == symbol && it.orderId in openIds }.forEach { p ->
        p.tpSpec()?.let { out += OverlayLine(it.stopPrice.toDouble(), "TP chờ", OverlayKind.PENDING_TP) }
        p.slSpec()?.let { out += OverlayLine(it.stopPrice.toDouble(), "SL chờ", OverlayKind.PENDING_SL) }
    }
    // A position's attached TP/SL is also an algo order: keep a single line per label+price.
    return out.filter { it.price > 0 }.distinctBy { it.label to it.price }
}
