package com.binancemanager.futures.ui.terminal

import com.binancemanager.futures.binance.SymbolRules
import com.binancemanager.futures.domain.OrderRequest
import com.binancemanager.futures.domain.TpSlKind
import com.binancemanager.futures.domain.TpSlPreviewLine
import com.binancemanager.futures.domain.inferIsLong
import com.binancemanager.futures.domain.tpSlPreview
import com.binancemanager.futures.domain.usdtToCoin
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.domain.tpSlPriceFromRoi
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
    /** TP/SL inputs are ROI % (on margin, leverage-adjusted) instead of prices. */
    val tpSlRoi: Boolean = false,
) {
    val needsPrice get() = type == "LIMIT" || type == "STOP"
    val needsStop get() = type == "STOP" || type == "STOP_MARKET"
    val isTrailing get() = type == "TRAILING_STOP_MARKET"
    val allowsTpSl get() = type == "LIMIT" || type == "MARKET" || type == "STOP" || type == "STOP_MARKET"
    val hasTrigger get() = needsStop || isTrailing

    /** Why TP/SL fields are unavailable for the current form, or null when they can be used. */
    val tpSlBlockedReason: String?
        get() = when {
            reduceOnly || hedgeClose -> "TP/SL chỉ áp dụng cho lệnh MỞ vị thế (đang bật Reduce-only / đóng vị thế)."
            isTrailing -> "Lệnh Trailing Stop không hỗ trợ TP/SL kèm theo. Hãy đặt TP/SL sau khi có vị thế (tab Vị thế → TP/SL)."
            else -> null
        }
    val tpSlActive get() = allowsTpSl && tpSlBlockedReason == null
    /** Entry price the TP/SL will be measured against, when known without market data. */
    val entryHint: BigDecimal? get() = if (needsPrice) parseDecimal(price) else if (needsStop) parseDecimal(stopPrice) else null
}

const val TPSL_NOTE =
    "Binance Futures không có TP/SL gắn sẵn trong lệnh. Lệnh MARKET khớp ngay: TP/SL được đặt ngay (closePosition). " +
        "Lệnh chưa khớp (Limit/Stop): TP/SL được lưu trên máy và tự đặt khi lệnh khớp — cần mở app (sẽ đồng bộ khi mở lại); " +
        "nếu hủy lệnh thì TP/SL chờ bị bỏ."

/**
 * Converts a TP/SL form input into a price. In ROI mode the input is a percent of margin, resolved against [entry].
 */
fun resolveTpSlInput(text: String, roi: Boolean, kind: TpSlKind, isLong: Boolean, entry: BigDecimal?, leverage: Int, label: String): BigDecimal {
    val v = parseDecimal(text)?.takeIf { it.signum() > 0 } ?: throw IllegalArgumentException("Hãy nhập $label hợp lệ (> 0).")
    if (!roi) return v
    val e = entry?.takeIf { it.signum() > 0 } ?: throw IllegalArgumentException("Chưa có giá vào lệnh để quy đổi ROI% → giá. Hãy nhập giá thay vì ROI%.")
    return tpSlPriceFromRoi(isLong, kind, e, v, leverage)
        ?: throw IllegalArgumentException("$label: ROI% quá lớn, giá tính ra không hợp lệ.")
}

/** TP/SL estimate for one possible side of the order (the side is only known once Buy/Sell is pressed, so it may be inferred or both shown). */
data class SideTpSlPreview(val title: String?, val lines: List<TpSlPreviewLine>, val notice: String? = null)

/**
 * Live TP/SL estimate for the order form. In price mode the side is inferred from where TP/SL sit relative to [entry];
 * in ROI mode both Long and Short results are shown. [entry] is the limit/stop price or the mark price for Market.
 */
fun orderFormTpSlPreview(f: OrderForm, entry: BigDecimal?, leverage: Int): List<SideTpSlPreview> {
    if (!f.tpSlActive || entry == null || entry.signum() <= 0) return emptyList()
    val tpIn = parseDecimal(f.takeProfit)?.takeIf { it.signum() > 0 }
    val slIn = parseDecimal(f.stopLoss)?.takeIf { it.signum() > 0 }
    if (tpIn == null && slIn == null) return emptyList()
    val amount = parseDecimal(f.quantity)?.takeIf { it.signum() > 0 }
    val qty = amount?.let { if (f.coinUnit) it else usdtToCoin(it, entry) }
    if (f.tpSlRoi) {
        return listOf(true, false).map { long ->
            val tp = tpIn?.let { tpSlPriceFromRoi(long, TpSlKind.TAKE_PROFIT, entry, it, leverage) }
            val sl = slIn?.let { tpSlPriceFromRoi(long, TpSlKind.STOP_LOSS, entry, it, leverage) }
            SideTpSlPreview(if (long) "Nếu Mua/Long:" else "Nếu Bán/Short:", tpSlPreview(long, entry, entry, tp, sl, qty, leverage))
        }
    }
    val long = inferIsLong(entry, tpIn, slIn)
        ?: return if (tpIn != null && slIn != null && (tpIn > entry) == (slIn > entry)) {
            listOf(SideTpSlPreview(null, emptyList(), "TP và SL cùng nằm một phía so với giá vào: Long cần TP > giá vào > SL, Short cần TP < giá vào < SL."))
        } else {
            emptyList()
        }
    return listOf(SideTpSlPreview(if (long) "Theo hướng Mua/Long:" else "Theo hướng Bán/Short:", tpSlPreview(long, entry, entry, tpIn, slIn, qty, leverage)))
}

/** Throws [IllegalArgumentException] with a Vietnamese message when the form is incomplete. */
fun buildOrderRequest(f: OrderForm, symbol: String, side: String, hedge: Boolean, markPrice: BigDecimal? = null, leverage: Int = 1): OrderRequest {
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
    val tpSl = f.tpSlActive
    val isLong = side == "BUY"
    val entry = f.entryHint ?: markPrice
    fun spec(text: String, kind: TpSlKind, label: String) =
        if (tpSl && text.isNotBlank()) TpSlSpec(resolveTpSlInput(text, f.tpSlRoi, kind, isLong, entry, leverage, label), f.workingType) else null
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
        takeProfit = spec(f.takeProfit, TpSlKind.TAKE_PROFIT, "TP"),
        stopLoss = spec(f.stopLoss, TpSlKind.STOP_LOSS, "SL"),
    )
}

/** Human-readable summary shown in the confirmation dialog. */
fun describeOrder(f: OrderForm, symbol: String, side: String, rules: SymbolRules?): String = buildString {
    append(if (side == "BUY") "MUA" else "BÁN").append(' ').append(symbol).append(" • ").append(orderTypeLabel(f.type)).append('\n')
    append("Khối lượng: ").append(f.quantity).append(if (f.coinUnit) " ${rules?.baseAsset ?: "coin"}" else " USDT").append('\n')
    if (f.needsPrice) append("Giá: ").append(f.price).append('\n')
    if (f.needsStop) append("Giá kích hoạt: ").append(f.stopPrice).append('\n')
    if (f.isTrailing) append("Callback: ").append(f.callback).append("%\n")
    if (f.tpSlActive) {
        val unit = if (f.tpSlRoi) "% ROI" else ""
        if (f.takeProfit.isNotBlank()) append("TP: ").append(f.takeProfit).append(unit).append('\n')
        if (f.stopLoss.isNotBlank()) append("SL: ").append(f.stopLoss).append(unit).append('\n')
        if ((f.takeProfit.isNotBlank() || f.stopLoss.isNotBlank()) && f.type != "MARKET") {
            append("(TP/SL sẽ tự đặt khi lệnh khớp)\n")
        }
    }
    if (f.reduceOnly) append("Reduce-only\n")
}.trim()
