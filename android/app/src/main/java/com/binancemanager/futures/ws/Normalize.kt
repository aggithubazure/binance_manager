package com.binancemanager.futures.ws

import com.binancemanager.futures.binance.arr
import com.binancemanager.futures.binance.bool
import com.binancemanager.futures.binance.dbl
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.binance.obj
import com.binancemanager.futures.binance.optDbl
import com.binancemanager.futures.binance.str
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.domain.MarkPrice
import com.binancemanager.futures.domain.OpenOrder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class BalanceDelta(val asset: String, val walletBalance: Double, val crossWalletBalance: Double, val balanceChange: Double)

data class PositionDelta(
    val symbol: String,
    val positionSide: String,
    val positionAmt: Double,
    val entryPrice: Double,
    val unrealizedPnl: Double,
    val marginType: String,
    val isolatedWallet: Double,
)

/** Normalised user data stream events (ACCOUNT_UPDATE, ORDER_TRADE_UPDATE, ...). */
sealed interface UserEvent {
    val eventTime: Long
}

data class AccountUpdate(
    override val eventTime: Long,
    val reason: String?,
    val balances: List<BalanceDelta>,
    val positions: List<PositionDelta>,
) : UserEvent

data class OrderUpdate(
    override val eventTime: Long,
    val executionType: String?,
    val order: OpenOrder,
    val lastFilledQty: Double,
    val lastFilledPrice: Double,
    val commission: Double,
    val realizedPnl: Double,
) : UserEvent

data class LeverageUpdate(override val eventTime: Long, val symbol: String, val leverage: Int) : UserEvent

/**
 * ALGO_UPDATE: lifecycle of a conditional order (Algo Order API). [order].orderId is the algoId and
 * [order].status the algoStatus (NEW, TRIGGERING, TRIGGERED, FINISHED, CANCELED, REJECTED, EXPIRED).
 * Once triggered, the real order is [actualOrderId] and its fills arrive as ORDER_TRADE_UPDATE.
 */
data class AlgoUpdate(
    override val eventTime: Long,
    val order: OpenOrder,
    val actualOrderId: Long,
    val executedQty: Double,
    val failureReason: String?,
) : UserEvent

data class MarginCall(override val eventTime: Long, val crossWalletBalance: Double, val symbols: List<String>) : UserEvent

/** `!markPrice@arr@1s` frame (an array of markPriceUpdate objects) -> compact list. */
fun normalizeMarkPrices(payload: JsonElement): List<MarkPrice> {
    val items = payload as? kotlinx.serialization.json.JsonArray ?: kotlinx.serialization.json.JsonArray(listOf(payload))
    return items.mapNotNull { it as? JsonObject }.filter { it.str("e") == "markPriceUpdate" && it.str("s") != null }.map {
        MarkPrice(
            symbol = it.str("s")!!,
            mark = it.dbl("p"),
            index = it.dbl("i"),
            fundingRate = it.dbl("r"),
            nextFundingTime = it.lng("T"),
            eventTime = it.lng("E"),
        )
    }
}

fun normalizeAccountUpdate(event: JsonObject): AccountUpdate {
    val data = event["a"].obj()
    return AccountUpdate(
        eventTime = event.lng("E"),
        reason = data.str("m"),
        balances = data["B"].arr().map { it.obj() }.map {
            BalanceDelta(it.str("a").orEmpty(), it.dbl("wb"), it.dbl("cw"), it.dbl("bc"))
        },
        positions = data["P"].arr().map { it.obj() }.map {
            PositionDelta(
                symbol = it.str("s").orEmpty(),
                positionSide = it.str("ps") ?: "BOTH",
                positionAmt = it.dbl("pa"),
                entryPrice = it.dbl("ep"),
                unrealizedPnl = it.dbl("up"),
                marginType = it.str("mt").orEmpty().uppercase(),
                isolatedWallet = it.dbl("iw"),
            )
        },
    )
}

fun normalizeOrderTradeUpdate(event: JsonObject): OrderUpdate {
    val o = event["o"].obj()
    return OrderUpdate(
        eventTime = event.lng("E"),
        executionType = o.str("x"),
        order = OpenOrder(
            orderId = o.lng("i"),
            clientOrderId = o.str("c"),
            symbol = o.str("s").orEmpty(),
            side = o.str("S").orEmpty(),
            type = o.str("o").orEmpty(),
            originalType = o.str("ot"),
            timeInForce = o.str("f"),
            status = o.str("X").orEmpty(),
            quantity = o.dbl("q"),
            filledQty = o.dbl("z"),
            price = o.dbl("p"),
            avgPrice = o.dbl("ap"),
            stopPrice = o.dbl("sp"),
            reduceOnly = o.bool("R"),
            closePosition = o.bool("cp"),
            positionSide = o.str("ps") ?: "BOTH",
            workingType = o.str("wt"),
            activationPrice = o.optDbl("AP"),
            callbackRate = o.optDbl("cr"),
            updateTime = o.lng("T"),
        ),
        lastFilledQty = o.dbl("l"),
        lastFilledPrice = o.dbl("L"),
        commission = o.dbl("n"),
        realizedPnl = o.dbl("rp"),
    )
}

fun normalizeAlgoUpdate(event: JsonObject): AlgoUpdate {
    val o = event["o"].obj()
    val type = o.str("o").orEmpty()
    val time = o.lng("T").takeIf { it > 0 } ?: event.lng("T").takeIf { it > 0 } ?: event.lng("E")
    return AlgoUpdate(
        eventTime = event.lng("E"),
        order = OpenOrder(
            orderId = o.lng("aid"),
            clientOrderId = o.str("caid"),
            symbol = o.str("s").orEmpty(),
            side = o.str("S").orEmpty(),
            type = type,
            originalType = type,
            timeInForce = o.str("f"),
            status = o.str("X").orEmpty(),
            quantity = o.dbl("q"),
            filledQty = o.dbl("aq"),
            price = o.dbl("p"),
            avgPrice = o.dbl("ap"),
            stopPrice = o.dbl("tp"),
            reduceOnly = o.bool("R"),
            closePosition = o.bool("cp"),
            positionSide = o.str("ps") ?: "BOTH",
            workingType = o.str("wt"),
            activationPrice = null,
            callbackRate = null,
            updateTime = time,
            isAlgo = true,
        ),
        actualOrderId = o.lng("ai"),
        executedQty = o.dbl("aq"),
        failureReason = o.str("rm")?.takeIf { it.isNotBlank() },
    )
}

fun normalizeUserEvent(event: JsonElement): UserEvent? {
    val e = event as? JsonObject ?: return null
    return when (e.str("e")) {
        "ACCOUNT_UPDATE" -> normalizeAccountUpdate(e)
        "ORDER_TRADE_UPDATE" -> normalizeOrderTradeUpdate(e)
        "ALGO_UPDATE" -> normalizeAlgoUpdate(e)
        "ACCOUNT_CONFIG_UPDATE" -> {
            val c = e["ac"].obj()
            if (c.containsKey("l")) LeverageUpdate(e.lng("E"), c.str("s").orEmpty(), c.lng("l").toInt()) else null
        }
        "MARGIN_CALL" -> MarginCall(e.lng("E"), e.dbl("cw"), e["p"].arr().mapNotNull { it.obj().str("s") })
        else -> null
    }
}

val TERMINAL_ORDER_STATUSES = setOf("FILLED", "CANCELED", "EXPIRED", "REJECTED", "EXPIRED_IN_MATCH")

data class KlineTick(val symbol: String, val interval: String, val candle: Candle, val closed: Boolean)

/** `<symbol>@kline_<interval>` event -> candle update. */
fun normalizeKline(frame: JsonElement): KlineTick? {
    val e = frame as? JsonObject ?: return null
    if (e.str("e") != "kline") return null
    val k = e["k"].obj()
    return KlineTick(
        symbol = e.str("s").orEmpty(),
        interval = k.str("i").orEmpty(),
        candle = Candle(k.lng("t"), k.dbl("o"), k.dbl("h"), k.dbl("l"), k.dbl("c"), k.dbl("v")),
        closed = k.bool("x"),
    )
}
