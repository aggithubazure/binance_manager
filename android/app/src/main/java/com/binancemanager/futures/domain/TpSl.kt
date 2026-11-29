package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.fmt
import java.math.BigDecimal

enum class TpSlKind(val orderType: String, val label: String) {
    TAKE_PROFIT(TP_TYPE, "Take Profit"),
    STOP_LOSS(SL_TYPE, "Stop Loss"),
}

/** Order types Binance only accepts on the Algo Order API (POST /fapi/v1/order answers -4120). */
val CONDITIONAL_TYPES = setOf("STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET")

fun isConditionalType(type: String) = type in CONDITIONAL_TYPES

/**
 * Renames /fapi/v1/order parameters to their /fapi/v1/algoOrder equivalents: stopPrice -> triggerPrice,
 * activationPrice -> activatePrice, clientOrderId -> clientAlgoId. (Sending stopPrice would be accepted but never trigger.)
 */
fun toAlgoParams(params: Map<String, Any?>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    params.forEach { (k, v) ->
        when (k) {
            "stopPrice" -> out["triggerPrice"] = v
            "activationPrice" -> out["activatePrice"] = v
            "clientOrderId" -> out["clientAlgoId"] = v
            "newOrderRespType" -> Unit
            else -> out[k] = v
        }
    }
    return out
}

/** TP must be on the profit side of [ref], SL on the loss side. */
fun validateTpSlDirection(isLong: Boolean, kind: TpSlKind, stop: BigDecimal, ref: BigDecimal, refLabel: String) {
    val wantAbove = (kind == TpSlKind.TAKE_PROFIT) == isLong
    val word = when {
        wantAbove && stop <= ref -> "lớn hơn"
        !wantAbove && stop >= ref -> "nhỏ hơn"
        else -> return
    }
    val direction = if (isLong) "Long" else "Short"
    throw OrderValidationException(
        "Giá ${kind.label} của vị thế $direction phải $word $refLabel (${ref.fmt()}).",
        "INVALID_TPSL_PRICE",
    )
}

/**
 * Price at which a position entered at [entry] with [leverage] reaches [roiPercent] ROI
 * (profit for TP, loss for SL). Returns null if the result is not a positive price.
 */
fun tpSlPriceFromRoi(isLong: Boolean, kind: TpSlKind, entry: BigDecimal, roiPercent: BigDecimal, leverage: Int): BigDecimal? {
    if (entry.signum() <= 0 || roiPercent.signum() <= 0 || leverage <= 0) return null
    val move = roiPercent.divide(BigDecimal(100) * BigDecimal(leverage), 12, java.math.RoundingMode.HALF_UP)
    val up = (kind == TpSlKind.TAKE_PROFIT) == isLong
    val price = entry * (if (up) BigDecimal.ONE + move else BigDecimal.ONE - move)
    return price.takeIf { it.signum() > 0 }
}

/**
 * Existing closePosition TP/SL orders that must be cancelled before placing the new ones:
 * same symbol and position side, of a replaced kind.
 */
fun ordersToReplace(existing: List<OpenOrder>, symbol: String, positionSide: String, kinds: Set<TpSlKind>): List<OpenOrder> {
    val types = kinds.map { it.orderType }.toSet()
    return existing.filter {
        it.symbol == symbol && it.positionSide == positionSide && it.type in types && it.closePosition
    }
}

/** Parameters of a conditional closePosition order protecting an open position. */
fun closeConditionalParams(
    symbol: String,
    closingSide: String,
    positionSide: String?,
    kind: TpSlKind,
    stop: BigDecimal,
    workingType: String,
    priceProtect: Boolean?,
): Map<String, Any?> = linkedMapOf(
    "symbol" to symbol,
    "side" to closingSide,
    "type" to kind.orderType,
    "stopPrice" to stop,
    "closePosition" to true,
    "workingType" to workingType,
    "priceProtect" to priceProtect,
    "positionSide" to positionSide?.takeIf { it == "LONG" || it == "SHORT" },
    "newOrderRespType" to "RESULT",
)

/** Market/limit order that reduces [pos]. reduceOnly is rejected by Binance in hedge mode. */
fun closingParams(pos: Position, type: String, quantity: BigDecimal, price: BigDecimal? = null): Map<String, Any?> {
    val hedge = pos.positionSide == "LONG" || pos.positionSide == "SHORT"
    return linkedMapOf(
        "symbol" to pos.symbol,
        "side" to if (pos.positionAmt > 0) "SELL" else "BUY",
        "type" to type,
        "quantity" to quantity,
        "price" to price,
        "timeInForce" to if (type == "LIMIT") "GTC" else null,
        "positionSide" to if (hedge) pos.positionSide else null,
        "reduceOnly" to if (hedge) null else true,
        "newOrderRespType" to "RESULT",
    )
}
