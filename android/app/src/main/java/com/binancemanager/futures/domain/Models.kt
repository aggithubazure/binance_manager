package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.arr
import com.binancemanager.futures.binance.bd
import com.binancemanager.futures.binance.bool
import com.binancemanager.futures.binance.dbl
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.binance.obj
import com.binancemanager.futures.binance.optDbl
import com.binancemanager.futures.binance.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

const val TP_TYPE = "TAKE_PROFIT_MARKET"
const val SL_TYPE = "STOP_MARKET"

data class AssetBalance(val asset: String, val wallet: Double, val available: Double, val unrealized: Double, val margin: Double)

data class Balance(
    val wallet: Double,
    val margin: Double,
    val available: Double,
    val unrealized: Double,
    val maintMargin: Double,
    val initialMargin: Double,
    val canTrade: Boolean,
    val assets: List<AssetBalance> = emptyList(),
) {
    val marginRatio: Double get() = if (margin > 0) maintMargin / margin * 100 else 0.0
}

data class AttachedOrder(val orderId: Long, val type: String, val stopPrice: Double, val workingType: String?)

data class Position(
    val symbol: String,
    val side: String, // LONG | SHORT
    val positionSide: String, // BOTH | LONG | SHORT
    val size: Double,
    val positionAmt: Double,
    val entryPrice: Double,
    val markPrice: Double,
    val liquidationPrice: Double,
    val leverage: Int,
    val marginType: String,
    val unrealizedPnl: Double,
    val notional: Double,
    val isolatedMargin: Double,
    val takeProfit: AttachedOrder? = null,
    val stopLoss: AttachedOrder? = null,
) {
    val isLong: Boolean get() = side == "LONG"
    val key: String get() = "$symbol|$positionSide"
    val initialMargin: Double get() = if (leverage > 0) kotlin.math.abs(notional) / leverage else 0.0
    val roe: Double get() = if (initialMargin > 0) unrealizedPnl / initialMargin * 100 else 0.0

    /** Unrealized PnL recomputed from a live mark price. */
    fun pnlAt(mark: Double): Double = (mark - entryPrice) * size * (if (isLong) 1 else -1)
    fun roeAt(mark: Double): Double {
        val m = if (leverage > 0) size * entryPrice / leverage else 0.0
        return if (m > 0) pnlAt(mark) / m * 100 else 0.0
    }
}

data class OpenOrder(
    val orderId: Long,
    val clientOrderId: String?,
    val symbol: String,
    val side: String,
    val type: String,
    val originalType: String?,
    val timeInForce: String?,
    val status: String,
    val quantity: Double,
    val filledQty: Double,
    val price: Double,
    val avgPrice: Double,
    val stopPrice: Double,
    val reduceOnly: Boolean,
    val closePosition: Boolean,
    val positionSide: String,
    val workingType: String?,
    val activationPrice: Double?,
    val callbackRate: Double?,
    val updateTime: Long,
    /** Conditional order living on the Algo Order API; [orderId] is then the algoId and cancelling uses DELETE /fapi/v1/algoOrder. */
    val isAlgo: Boolean = false,
) {
    /** Reference price used to value an order in USDT: limit price, else trigger price, else [mark]. */
    fun refPrice(mark: Double): Double = when {
        price > 0 -> price
        stopPrice > 0 -> stopPrice
        (activationPrice ?: 0.0) > 0 -> activationPrice!!
        else -> mark
    }
}

data class MarkPrice(
    val symbol: String,
    val mark: Double,
    val index: Double,
    val fundingRate: Double,
    val nextFundingTime: Long,
    val eventTime: Long,
)

data class Candle(val time: Long, val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double)

data class PnlDay(
    val date: String,
    val realized: Double,
    val funding: Double,
    val commission: Double,
    val net: Double,
    val cumulative: Double,
    val trades: Int,
)

data class PnlTotals(
    val realized: Double,
    val funding: Double,
    val commission: Double,
    val net: Double,
    val trades: Int,
    val profitableDays: Int,
    val losingDays: Int,
)

data class PnlHistory(val days: List<PnlDay>, val totals: PnlTotals)

// --- parsers -----------------------------------------------------------------------------------

fun parseBalance(info: JsonObject): Balance = Balance(
    wallet = info.dbl("totalWalletBalance"),
    margin = info.dbl("totalMarginBalance"),
    available = info.dbl("availableBalance"),
    unrealized = info.dbl("totalUnrealizedProfit"),
    maintMargin = info.dbl("totalMaintMargin"),
    initialMargin = info.dbl("totalInitialMargin"),
    canTrade = info.bool("canTrade"),
    assets = info["assets"].arr().mapNotNull { it as? JsonObject }.map {
        AssetBalance(it.str("asset").orEmpty(), it.dbl("walletBalance"), it.dbl("availableBalance"), it.dbl("unrealizedProfit"), it.dbl("marginBalance"))
    }.filter { it.wallet != 0.0 || it.unrealized != 0.0 },
)

fun parseOpenOrder(o: JsonObject): OpenOrder = OpenOrder(
    orderId = o.lng("orderId"),
    clientOrderId = o.str("clientOrderId"),
    symbol = o.str("symbol").orEmpty(),
    side = o.str("side").orEmpty(),
    type = o.str("type").orEmpty(),
    originalType = o.str("origType"),
    timeInForce = o.str("timeInForce"),
    status = o.str("status").orEmpty(),
    quantity = o.dbl("origQty"),
    filledQty = o.dbl("executedQty"),
    price = o.dbl("price"),
    avgPrice = o.dbl("avgPrice"),
    stopPrice = o.dbl("stopPrice"),
    reduceOnly = o.bool("reduceOnly"),
    closePosition = o.bool("closePosition"),
    positionSide = o.str("positionSide") ?: "BOTH",
    workingType = o.str("workingType"),
    activationPrice = o.optDbl("activatePrice"),
    callbackRate = o.optDbl("priceRate"),
    updateTime = o.lng("updateTime"),
)

fun parseOpenOrders(arr: JsonElement): List<OpenOrder> = arr.arr().mapNotNull { (it as? JsonObject)?.let(::parseOpenOrder) }

/**
 * Algo (conditional) order -> the order-shaped object the rest of the app understands:
 * algoId becomes orderId, orderType -> type, triggerPrice -> stopPrice, algoStatus -> status.
 */
fun algoAsOrderJson(a: JsonObject): JsonObject = JsonObject(
    buildMap {
        a.forEach { (k, v) -> put(k, v) }
        put("orderId", JsonPrimitive(a.lng("algoId")))
        put("clientOrderId", JsonPrimitive(a.str("clientAlgoId").orEmpty()))
        val type = a.str("orderType") ?: a.str("type").orEmpty()
        put("type", JsonPrimitive(type))
        put("origType", JsonPrimitive(type))
        put("status", JsonPrimitive(a.str("algoStatus") ?: "NEW"))
        put("origQty", JsonPrimitive(a.str("quantity") ?: "0"))
        put("executedQty", JsonPrimitive("0"))
        put("avgPrice", JsonPrimitive(a.str("actualPrice") ?: "0"))
        put("stopPrice", JsonPrimitive(a.str("triggerPrice") ?: "0"))
        put("updateTime", JsonPrimitive(if (a.lng("updateTime") > 0) a.lng("updateTime") else a.lng("createTime")))
        put("priceRate", JsonPrimitive(a.str("callbackRate") ?: a.str("priceRate") ?: "0"))
        put("algo", JsonPrimitive(true))
    },
)

fun parseAlgoOrder(a: JsonObject): OpenOrder = parseOpenOrder(algoAsOrderJson(a)).copy(isAlgo = true)

/** Body of GET /fapi/v1/openAlgoOrders: a bare array (older docs wrapped it as {"orders": [...]}). */
fun parseAlgoOrders(body: JsonElement): List<OpenOrder> {
    val items = (body as? JsonObject)?.get("orders") ?: body
    return items.arr().mapNotNull { (it as? JsonObject)?.let(::parseAlgoOrder) }
}

fun isAttachedTpSl(order: OpenOrder, type: String) = order.type == type && order.closePosition

/** Open positions (non-zero amount) with their attached closePosition TP/SL orders. */
fun parsePositions(risk: JsonElement, openOrders: List<OpenOrder>): List<Position> =
    risk.arr().mapNotNull { it as? JsonObject }.mapNotNull { pos ->
        val amt = pos.bd("positionAmt")
        if (amt.signum() == 0) return@mapNotNull null
        val positionSide = pos.str("positionSide") ?: "BOTH"
        val symbol = pos.str("symbol").orEmpty()
        val side = if (positionSide == "BOTH") (if (amt.signum() > 0) "LONG" else "SHORT") else positionSide
        fun attached(type: String): AttachedOrder? = openOrders.firstOrNull {
            it.symbol == symbol && it.positionSide == positionSide && isAttachedTpSl(it, type)
        }?.let { AttachedOrder(it.orderId, it.type, it.stopPrice, it.workingType) }
        Position(
            symbol = symbol,
            side = side,
            positionSide = positionSide,
            size = amt.abs().toDouble(),
            positionAmt = amt.toDouble(),
            entryPrice = pos.dbl("entryPrice"),
            markPrice = pos.dbl("markPrice"),
            liquidationPrice = pos.dbl("liquidationPrice"),
            leverage = pos.dbl("leverage").toInt().takeIf { it > 0 } ?: 1,
            marginType = pos.str("marginType").orEmpty().uppercase(),
            unrealizedPnl = pos.dbl("unRealizedProfit"),
            notional = pos.dbl("notional"),
            isolatedMargin = pos.dbl("isolatedMargin"),
            takeProfit = attached(TP_TYPE),
            stopLoss = attached(SL_TYPE),
        )
    }

fun parseCandles(klines: JsonElement): List<Candle> = klines.arr().mapNotNull { row ->
    val a = row as? JsonArray ?: return@mapNotNull null
    fun d(i: Int) = (a.getOrNull(i) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
    Candle(d(0).toLong(), d(1), d(2), d(3), d(4), d(5))
}

fun JsonElement.asObjects(): List<JsonObject> = arr().mapNotNull { it as? JsonObject }
fun JsonElement.asObject(): JsonObject = obj()
