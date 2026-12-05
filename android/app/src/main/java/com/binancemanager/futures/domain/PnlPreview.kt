package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.SymbolRules
import com.binancemanager.futures.binance.checkMinNotional
import com.binancemanager.futures.binance.fmt
import com.binancemanager.futures.binance.normalizeQuantity
import java.math.BigDecimal
import java.math.RoundingMode

/** Estimated result of closing/triggering at a price: PnL in USDT and ROI on margin in percent (fees not included). */
data class PnlEstimate(val pnl: BigDecimal, val roiPct: BigDecimal)

private fun sign(isLong: Boolean) = if (isLong) BigDecimal.ONE else BigDecimal.ONE.negate()

/** PnL = (exit - entry) × qty × (long +1 / short -1); ROI = price move × leverage. Null when an input is missing or <= 0. */
fun estimatePnl(isLong: Boolean, entry: BigDecimal?, exit: BigDecimal?, qty: BigDecimal?, leverage: Int): PnlEstimate? {
    if (entry == null || exit == null || qty == null || entry.signum() <= 0 || exit.signum() <= 0 || qty.signum() <= 0) return null
    val s = sign(isLong)
    val diff = exit.subtract(entry)
    val pnl = diff.multiply(qty).multiply(s)
    val roi = diff.divide(entry, 12, RoundingMode.HALF_UP).multiply(BigDecimal(100)).multiply(BigDecimal(leverage.coerceAtLeast(1))).multiply(s)
    return PnlEstimate(pnl, roi)
}

/** One TP or SL row of the live preview: estimated result at [price] and a warning when it is on the wrong side. */
data class TpSlPreviewLine(val kind: TpSlKind, val price: BigDecimal, val estimate: PnlEstimate?, val warning: String?)

/**
 * Previews what TP/SL would earn/lose. [entry] is where the position opens (entry price, or the limit/reference price of an unfilled
 * order); [ref] is what the direction is checked against (mark for an open position, [entry] otherwise). Fees are not included.
 */
fun tpSlPreview(isLong: Boolean, entry: BigDecimal?, ref: BigDecimal?, tp: BigDecimal?, sl: BigDecimal?, qty: BigDecimal?, leverage: Int): List<TpSlPreviewLine> {
    val refLabel = if (ref != null && entry != null && ref.compareTo(entry) == 0) "giá vào" else "giá hiện tại"
    fun line(kind: TpSlKind, price: BigDecimal?): TpSlPreviewLine? {
        if (price == null || price.signum() <= 0) return null
        val warning = if (ref != null && ref.signum() > 0 && isWrongSide(isLong, kind, price, ref)) {
            val name = if (kind == TpSlKind.TAKE_PROFIT) "TP" else "SL"
            val dir = if ((kind == TpSlKind.TAKE_PROFIT) == isLong) ">" else "<"
            "$name sai phía: ${if (isLong) "Long" else "Short"} cần $name $dir $refLabel ${ref.fmt()}"
        } else {
            null
        }
        return TpSlPreviewLine(kind, price, estimatePnl(isLong, entry, price, qty, leverage), warning)
    }
    return listOfNotNull(line(TpSlKind.TAKE_PROFIT, tp), line(TpSlKind.STOP_LOSS, sl))
}
/** Side implied by TP/SL prices relative to [entry]: above-TP/below-SL means Long. Null when unknown or contradictory. */
fun inferIsLong(entry: BigDecimal?, tp: BigDecimal?, sl: BigDecimal?): Boolean? {
    if (entry == null || entry.signum() <= 0) return null
    val votes = listOfNotNull(
        tp?.let { if (it > entry) true else if (it < entry) false else null },
        sl?.let { if (it < entry) true else if (it > entry) false else null },
    ).distinct()
    return votes.singleOrNull()
}

/** True when [stop] is on the wrong side of [ref] for this kind (same rule as [validateTpSlDirection]). */
fun isWrongSide(isLong: Boolean, kind: TpSlKind, stop: BigDecimal, ref: BigDecimal): Boolean {
    val wantAbove = (kind == TpSlKind.TAKE_PROFIT) == isLong
    return if (wantAbove) stop <= ref else stop >= ref
}

/**
 * Coin quantity to close for a custom amount. [coinQty] must not exceed [size]; it is floored to the step size and checked
 * against minQty, and (partial closes only) against minNotional at [refPrice]. Closing the full [size] is always allowed.
 */
fun resolveCloseQuantity(rules: SymbolRules, size: BigDecimal, coinQty: BigDecimal, market: Boolean, refPrice: BigDecimal?): BigDecimal {
    if (coinQty.signum() <= 0) throw OrderValidationException("Khối lượng đóng phải lớn hơn 0.", "INVALID_QUANTITY")
    if (coinQty > size) {
        throw OrderValidationException("Khối lượng đóng ${coinQty.fmt()} vượt quá vị thế hiện có (${size.fmt()}).", "QUANTITY_EXCEEDS_POSITION")
    }
    if (coinQty.compareTo(size) == 0) return size
    val q = normalizeQuantity(rules, coinQty, market)
    if (q.compareTo(size) < 0 && refPrice != null && refPrice.signum() > 0) checkMinNotional(rules, refPrice, q)
    return q
}

/** USDT notional -> coin quantity (floored at 18 decimals; the step size is applied by [resolveCloseQuantity]). */
fun usdtToCoin(usdt: BigDecimal, price: BigDecimal): BigDecimal =
    if (price.signum() <= 0) BigDecimal.ZERO else usdt.divide(price, 18, RoundingMode.FLOOR)

/** Resolved close size for the dialog: [qty] in coin (null while the input is incomplete) or a Vietnamese [error]. */
data class ClosePlan(val qty: BigDecimal?, val error: String?)

/**
 * Close size from either a [percent] of the position or a custom [amount] (coin or USDT per [coinUnit], USDT converted at [refPrice]:
 * mark for Market, the limit price for Limit). The result never exceeds [size] and is floored to the step size.
 */
fun planClose(
    rules: SymbolRules?,
    size: BigDecimal,
    market: Boolean,
    refPrice: BigDecimal?,
    percent: Int?,
    amount: BigDecimal?,
    coinUnit: Boolean,
): ClosePlan = try {
    when {
        percent != null -> {
            val raw = size.multiply(BigDecimal(percent)).divide(BigDecimal(100))
            ClosePlan(if (percent >= 100) size else if (rules != null) normalizeQuantity(rules, raw, market) else raw, null)
        }
        amount == null || amount.signum() <= 0 -> ClosePlan(null, null)
        rules == null -> ClosePlan(null, "Chưa tải được quy tắc của cặp này, hãy thử lại sau giây lát.")
        else -> {
            val coin = if (coinUnit) amount else {
                if (refPrice == null || refPrice.signum() <= 0) return ClosePlan(null, "Nhập giá đóng để quy đổi USDT → coin.")
                usdtToCoin(amount, refPrice)
            }
            ClosePlan(resolveCloseQuantity(rules, size, coin, market, refPrice), null)
        }
    }
} catch (e: OrderValidationException) {
    ClosePlan(null, e.message)
}