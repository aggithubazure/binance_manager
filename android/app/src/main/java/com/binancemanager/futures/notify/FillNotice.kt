package com.binancemanager.futures.notify

import com.binancemanager.futures.account.Env
import com.binancemanager.futures.domain.isOpeningOrder
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.ws.AlgoUpdate
import com.binancemanager.futures.ws.MarginCall
import com.binancemanager.futures.ws.OrderUpdate
import java.math.BigDecimal
import java.util.Locale

enum class NotifyCategory { ENTRY, TP, SL, OTHER }

enum class FillKind(val title: String, val category: NotifyCategory, val urgent: Boolean = false) {
    ENTRY("Entry khớp", NotifyCategory.ENTRY),
    TAKE_PROFIT("TP khớp", NotifyCategory.TP),
    STOP_LOSS("SL khớp", NotifyCategory.SL),
    CLOSE("Đóng vị thế", NotifyCategory.OTHER),
    LIQUIDATION("THANH LÝ", NotifyCategory.OTHER, urgent = true),
    ADL("ADL – giảm vị thế tự động", NotifyCategory.OTHER, urgent = true),
    CANCELED("Lệnh bị hủy", NotifyCategory.OTHER),
    EXPIRED("Lệnh hết hạn", NotifyCategory.OTHER),
    REJECTED("Lệnh bị từ chối", NotifyCategory.OTHER, urgent = true),
    MARGIN_CALL("MARGIN CALL", NotifyCategory.OTHER, urgent = true),
    ;

    val isFill get() = this in setOf(ENTRY, TAKE_PROFIT, STOP_LOSS, CLOSE, LIQUIDATION, ADL)
    val showsPnl get() = this in setOf(TAKE_PROFIT, STOP_LOSS, CLOSE, LIQUIDATION, ADL)
}

fun AppSettings.allows(category: NotifyCategory) = when (category) {
    NotifyCategory.ENTRY -> notifyEntry
    NotifyCategory.TP -> notifyTp
    NotifyCategory.SL -> notifySl
    NotifyCategory.OTHER -> notifyOther
}

data class NoticeAccount(val id: String, val name: String, val env: Env)

data class FillNotice(
    val kind: FillKind,
    val partial: Boolean,
    val account: NoticeAccount,
    val symbol: String,
    val side: String,
    val positionSide: String,
    val price: Double,
    val filledQty: Double,
    val totalQty: Double,
    val realizedPnl: Double,
    val orderId: Long,
    /** Same key = same occurrence; changes whenever the cumulative filled quantity or the outcome changes. */
    val key: String,
    /** Extra explanation (e.g. Binance's rejection reason of a conditional order). */
    val detail: String? = null,
) {
    val notional get() = filledQty * price

    val baseAsset: String get() = QUOTES.firstOrNull { symbol.endsWith(it) && symbol.length > it.length }
        ?.let { symbol.removeSuffix(it) } ?: symbol

    val quote: String get() = QUOTES.firstOrNull { symbol.endsWith(it) } ?: "USDT"

    val title: String get() {
        val label = if (partial) "${kind.title} (một phần)" else kind.title
        return "$label • $symbol ${sideLabel()}".trim()
    }

    val body: String get() = buildString {
        if (kind.isFill) {
            append("Giá ${plain(price)}")
            append(" • KL ")
            append(if (partial) "${plain(filledQty)}/${plain(totalQty)}" else plain(filledQty))
            append(" $baseAsset ≈ ${String.format(Locale.US, "%.2f", notional)} $quote")
            if (kind.showsPnl) append("\nPnL ${String.format(Locale.US, "%+.2f", realizedPnl)} $quote")
        } else if (totalQty > 0) {
            append("KL ${plain(totalQty)} $baseAsset")
            if (price > 0) append(" • giá ${plain(price)}")
            if (filledQty > 0) append(" • đã khớp ${plain(filledQty)}")
        }
        if (!detail.isNullOrBlank()) {
            if (isNotEmpty()) append('\n')
            append("Lý do: $detail")
        }
        if (isNotEmpty()) append('\n')
        append("Tài khoản: ${account.name} (${account.env.label})")
    }

    /** Single line for the in-app snackbar. */
    val oneLine: String get() = "$title: " + body.replace("\n", " • ")

    private fun sideLabel(): String = when {
        positionSide == "LONG" || positionSide == "SHORT" -> positionSide
        side == "BUY" -> "MUA"
        side == "SELL" -> "BÁN"
        else -> side
    }

    private companion object {
        val QUOTES = listOf("USDT", "USDC", "BUSD")
    }
}

private fun plain(v: Double): String = BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()

private val TP_TYPES = setOf("TAKE_PROFIT", "TAKE_PROFIT_MARKET")
private val SL_TYPES = setOf("STOP", "STOP_MARKET", "TRAILING_STOP_MARKET")
private val FILL_STATUSES = setOf("FILLED", "PARTIALLY_FILLED")

/**
 * Maps an ORDER_TRADE_UPDATE to the kind of notification it deserves, or null when it is noise
 * (NEW / AMENDMENT / zero-quantity updates...).
 *
 * A triggered conditional order turns into a MARKET/LIMIT order but keeps its original type (`ot`),
 * which is what tells a TP from an SL.
 */
fun classifyOrderUpdate(u: OrderUpdate, algoHint: String? = null): FillKind? {
    val o = u.order
    val cid = o.clientOrderId.orEmpty()
    val x = u.executionType
    val filled = x == "TRADE" && u.lastFilledQty > 0 && o.status in FILL_STATUSES
    val adl = cid.startsWith("adl_autoclose")
    val liquidation = cid.startsWith("autoclose-") || o.type == "LIQUIDATION" || o.originalType == "LIQUIDATION"
    if (adl && filled) return FillKind.ADL
    if (liquidation && (filled || x == "CALCULATED")) return FillKind.LIQUIDATION
    if (filled) {
        val orig = algoHint?.takeIf { it in TP_TYPES || it in SL_TYPES } ?: o.originalType ?: o.type
        val opening = isOpeningOrder(o.side, o.positionSide, o.reduceOnly, o.closePosition)
        val closes = !opening || u.realizedPnl != 0.0
        return when {
            orig in TP_TYPES && closes -> FillKind.TAKE_PROFIT
            orig in SL_TYPES && closes -> FillKind.STOP_LOSS
            !opening -> FillKind.CLOSE
            else -> FillKind.ENTRY
        }
    }
    // Protective (reduce-only / closePosition) orders get cancelled or expired as pure bookkeeping, e.g. the SL
    // after its TP filled, or when the app replaces a TP/SL; that is not worth an alert.
    val bookkeeping = o.closePosition || o.reduceOnly
    return when {
        o.status == "REJECTED" -> FillKind.REJECTED
        bookkeeping -> null
        o.status == "EXPIRED" || o.status == "EXPIRED_IN_MATCH" -> FillKind.EXPIRED
        x == "CANCELED" || o.status == "CANCELED" -> FillKind.CANCELED
        else -> null
    }
}

fun buildFillNotice(u: OrderUpdate, kind: FillKind, account: NoticeAccount): FillNotice {
    val o = u.order
    val price = listOf(o.avgPrice, u.lastFilledPrice, o.price, o.stopPrice).firstOrNull { it > 0 } ?: 0.0
    val key = if (kind.isFill) "${account.id}|${o.orderId}|${o.filledQty}" else "${account.id}|${o.orderId}|${kind.name}"
    return FillNotice(
        kind = kind,
        partial = kind.isFill && o.status == "PARTIALLY_FILLED",
        account = account,
        symbol = o.symbol,
        side = o.side,
        positionSide = o.positionSide,
        price = price,
        filledQty = o.filledQty,
        totalQty = o.quantity,
        realizedPnl = u.realizedPnl,
        orderId = o.orderId,
        key = key,
    )
}

fun noticeFor(u: OrderUpdate, account: NoticeAccount, algoHint: String? = null): FillNotice? =
    classifyOrderUpdate(u, algoHint)?.let { buildFillNotice(u, it, account) }

/**
 * Conditional (algo) order lifecycle -> notification. TRIGGERING/TRIGGERED/FINISHED are silent here because the
 * resulting real order reports its fills as ORDER_TRADE_UPDATE (notifying both would duplicate). Only failures are
 * surfaced: REJECTED always, EXPIRED unless it is protective bookkeeping. User cancels are ignored.
 */
fun noticeFor(e: AlgoUpdate, account: NoticeAccount): FillNotice? {
    val o = e.order
    val kind = when {
        o.status == "REJECTED" -> FillKind.REJECTED
        o.status == "EXPIRED" && !o.closePosition && !o.reduceOnly -> FillKind.EXPIRED
        else -> return null
    }
    return FillNotice(
        kind = kind,
        partial = false,
        account = account,
        symbol = o.symbol,
        side = o.side,
        positionSide = o.positionSide,
        price = o.stopPrice,
        filledQty = 0.0,
        totalQty = o.quantity,
        realizedPnl = 0.0,
        orderId = o.orderId,
        key = "${account.id}|algo${o.orderId}|${kind.name}",
        detail = e.failureReason,
    )
}

/**
 * Remembers which conditional order type produced a real order: ALGO_UPDATE tells (TRIGGERING/TRIGGERED/FINISHED)
 * the actual order id, and the later ORDER_TRADE_UPDATE may report the order only as MARKET/LIMIT.
 */
class AlgoHints(private val capacity: Int = 200) {
    private val map = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > capacity
    }

    fun record(accountId: String, e: AlgoUpdate) {
        if (e.actualOrderId == 0L || e.order.status !in setOf("TRIGGERING", "TRIGGERED", "FINISHED")) return
        synchronized(map) { map["$accountId|${e.actualOrderId}"] = e.order.type }
    }

    fun get(accountId: String, orderId: Long): String? = synchronized(map) { map["$accountId|$orderId"] }
}

fun marginCallNotice(e: MarginCall, account: NoticeAccount) = FillNotice(
    kind = FillKind.MARGIN_CALL,
    partial = false,
    account = account,
    symbol = e.symbols.joinToString(", ").ifEmpty { "-" },
    side = "",
    positionSide = "BOTH",
    price = 0.0,
    filledQty = 0.0,
    totalQty = 0.0,
    realizedPnl = 0.0,
    orderId = 0,
    key = "${account.id}|MC|${e.eventTime / 60_000}",
)

/** Bounded "seen" set; the same occurrence can arrive from two sockets (foreground feed + background monitor). */
class NoticeDeduper(private val capacity: Int = 500) {
    private val seen = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > capacity
    }

    /** @return true the first time [key] is offered. */
    fun firstTime(key: String): Boolean = synchronized(seen) { seen.put(key, Unit) == null }
}
