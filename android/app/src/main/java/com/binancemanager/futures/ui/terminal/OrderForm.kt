package com.binancemanager.futures.ui.terminal

import com.binancemanager.futures.binance.SymbolRules
import com.binancemanager.futures.domain.OrderRequest
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.ui.common.parseDecimal
import java.math.BigDecimal

val ORDER_TYPES = listOf("LIMIT", "MARKET", "STOP", "STOP_MARKET", "TRAILING_STOP_MARKET")

fun orderTypeLabel(t: String) = when (t) {
    "LIMIT" -> "Limit"
    "MARKET" -> "Market"
    "STOP" -> "Stop Limit"
    "STOP_MARKET" -> "Stop Market"
    "TRAILING_STOP_MARKET" -> "Trailing Stop"
    "TAKE_PROFIT_MARKET" -> "Take Profit Market"
    else -> t
}

data class OrderForm(
    val type: String = "LIMIT",
    val coinUnit: Boolean = false, // false = USDT, true = coin
    val quantity: String = "",
    val price: String = "",
    val stopPrice: String = "",
    val activation: String = "",
    val callback: String = "1",
    val tif: String = "GTC",
    val reduceOnly: Boolean = false,
    val hedgeClose: Boolean = false,
    val workingType: String = "MARK_PRICE",
    val takeProfit: String = "",
    val stopLoss: String = "",
) {
    val needsPrice get() = type == "LIMIT" || type == "STOP"
    val needsStop get() = type == "STOP" || type == "STOP_MARKET"
    val isTrailing get() = type == "TRAILING_STOP_MARKET"
    val allowsTpSl get() = type == "LIMIT" || type == "MARKET" || type == "STOP"
    val hasTrigger get() = needsStop || isTrailing
}

/** Throws [IllegalArgumentException] with a Vietnamese message when the form is incomplete. */
fun buildOrderRequest(f: OrderForm, symbol: String, side: String, hedge: Boolean): OrderRequest {
    fun need(text: String, label: String): BigDecimal =
        parseDecimal(text)?.takeIf { it.signum() > 0 } ?: throw IllegalArgumentException("Hãy nhập $label hợp lệ (> 0).")

    val amount = need(f.quantity, if (f.coinUnit) "khối lượng (coin)" else "khối lượng (USDT)")
    val positionSide = if (hedge) {
        // Hedge mode: BUY opens LONG / closes SHORT, SELL opens SHORT / closes LONG.
        val long = (side == "BUY") != f.hedgeClose
        if (long) "LONG" else "SHORT"
    } else {
        null
    }
    val tpSl = f.allowsTpSl && !f.reduceOnly
    fun spec(text: String, label: String) = if (tpSl && text.isNotBlank()) TpSlSpec(need(text, label), f.workingType) else null
    return OrderRequest(
        symbol = symbol,
        side = side,
        type = f.type,
        quantity = if (f.coinUnit) amount else null,
        quoteAmount = if (f.coinUnit) null else amount,
        price = if (f.needsPrice) need(f.price, "giá") else null,
        stopPrice = if (f.needsStop) need(f.stopPrice, "giá kích hoạt") else null,
        timeInForce = if (f.needsPrice) f.tif else null,
        reduceOnly = if (!hedge && f.reduceOnly) true else null,
        positionSide = positionSide,
        workingType = if (f.hasTrigger) f.workingType else null,
        activationPrice = if (f.isTrailing && f.activation.isNotBlank()) need(f.activation, "giá kích hoạt trailing") else null,
        callbackRate = if (f.isTrailing) need(f.callback, "callback rate (%)") else null,
        takeProfit = spec(f.takeProfit, "giá TP"),
        stopLoss = spec(f.stopLoss, "giá SL"),
    )
}

/** Human-readable summary shown in the confirmation dialog. */
fun describeOrder(f: OrderForm, symbol: String, side: String, rules: SymbolRules?): String = buildString {
    append(if (side == "BUY") "MUA" else "BÁN").append(' ').append(symbol).append(" • ").append(orderTypeLabel(f.type)).append('\n')
    append("Khối lượng: ").append(f.quantity).append(if (f.coinUnit) " ${rules?.baseAsset ?: "coin"}" else " USDT").append('\n')
    if (f.needsPrice) append("Giá: ").append(f.price).append('\n')
    if (f.needsStop) append("Giá kích hoạt: ").append(f.stopPrice).append('\n')
    if (f.isTrailing) append("Callback: ").append(f.callback).append("%\n")
    if (f.allowsTpSl && !f.reduceOnly) {
        if (f.takeProfit.isNotBlank()) append("TP: ").append(f.takeProfit).append('\n')
        if (f.stopLoss.isNotBlank()) append("SL: ").append(f.stopLoss).append('\n')
    }
    if (f.reduceOnly) append("Reduce-only\n")
}.trim()
