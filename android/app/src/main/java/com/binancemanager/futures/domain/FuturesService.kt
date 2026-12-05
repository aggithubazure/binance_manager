package com.binancemanager.futures.domain

import com.binancemanager.futures.account.Env
import com.binancemanager.futures.audit.AuditRecord
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceApiException
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.BinanceErrors
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.binance.BinanceNetworkException
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.arr
import com.binancemanager.futures.binance.bool
import com.binancemanager.futures.binance.checkMinNotional
import com.binancemanager.futures.binance.fmt
import com.binancemanager.futures.binance.jsonOf
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.binance.normalizePrice
import com.binancemanager.futures.binance.normalizeQuantity
import com.binancemanager.futures.binance.obj
import com.binancemanager.futures.binance.quoteToQuantity
import com.binancemanager.futures.binance.str
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal

val MARKET_LOT_TYPES = setOf("MARKET", "STOP_MARKET", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET")
val LIMIT_TIF_TYPES = setOf("LIMIT", "STOP", "TAKE_PROFIT")

data class TpSlSpec(val stopPrice: BigDecimal, val workingType: String = "MARK_PRICE", val priceProtect: Boolean? = null)

data class OrderRequest(
    val symbol: String,
    val side: String,
    val type: String,
    val quantity: BigDecimal? = null,
    val quoteAmount: BigDecimal? = null,
    val price: BigDecimal? = null,
    val stopPrice: BigDecimal? = null,
    val timeInForce: String? = null,
    val reduceOnly: Boolean? = null,
    val positionSide: String? = null,
    val closePosition: Boolean? = null,
    val workingType: String? = null,
    val priceProtect: Boolean? = null,
    val activationPrice: BigDecimal? = null,
    val callbackRate: BigDecimal? = null,
    val takeProfit: TpSlSpec? = null,
    val stopLoss: TpSlSpec? = null,
) {
    /** Local shape validation (mirrors the backend schema); throws a Vietnamese message. */
    fun validateShape() {
        fun bad(msg: String): Nothing = throw OrderValidationException(msg, "INVALID_REQUEST")
        if (closePosition == true) {
            if (type != "STOP_MARKET" && type != "TAKE_PROFIT_MARKET") bad("closePosition chỉ dùng được với STOP_MARKET / TAKE_PROFIT_MARKET")
            if (quantity != null || quoteAmount != null || reduceOnly == true) bad("closePosition không đi kèm khối lượng/reduceOnly")
        } else if ((quantity == null) == (quoteAmount == null)) {
            bad("Hãy nhập khối lượng (coin hoặc USDT).")
        }
        if (type in setOf("LIMIT", "STOP", "TAKE_PROFIT") && price == null) bad("Lệnh $type cần giá.")
        if (type in setOf("STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET") && stopPrice == null) bad("Lệnh $type cần giá kích hoạt.")
        if (type == "TRAILING_STOP_MARKET") {
            val cb = callbackRate ?: bad("Lệnh TRAILING_STOP_MARKET cần callback rate (0.1 - 5).")
            if (cb < BigDecimal("0.1") || cb > BigDecimal(5)) bad("Callback rate phải trong khoảng 0.1% - 5%.")
        }
        if (type == "MARKET" && (price != null || stopPrice != null)) bad("Lệnh MARKET không nhận giá/giá kích hoạt.")
        if ((takeProfit != null || stopLoss != null) &&
            (reduceOnly == true || closePosition == true || type in setOf("TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET"))
        ) {
            bad("TP/SL đi kèm chỉ áp dụng cho lệnh mở vị thế.")
        }
    }
}

data class TpSlRequest(
    val symbol: String,
    val positionSide: String? = null,
    val takeProfit: TpSlSpec? = null,
    val stopLoss: TpSlSpec? = null,
    val cancelTakeProfit: Boolean = false,
    val cancelStopLoss: Boolean = false,
)

data class ClosePositionRequest(
    val symbol: String,
    val positionSide: String? = null,
    val type: String = "MARKET",
    val percent: BigDecimal = BigDecimal(100),
    val price: BigDecimal? = null,
    /** Custom coin quantity to close; when set it replaces [percent]. */
    val quantity: BigDecimal? = null,
)

data class PlaceOrderResult(
    val order: JsonObject,
    val quantity: BigDecimal?,
    val price: BigDecimal?,
    val stopPrice: BigDecimal?,
    val takeProfit: JsonObject? = null,
    val stopLoss: JsonObject? = null,
    val takeProfitError: String? = null,
    val stopLossError: String? = null,
    /** TP/SL saved locally; they will be placed once the entry order fills. */
    val tpSlDeferred: Boolean = false,
)

/** Outcome of [FuturesService.applyPendingTpSl]; [error] is a Vietnamese message when placing failed. */
data class PendingTpSlOutcome(val symbol: String, val orderId: Long, val applied: Boolean, val error: String? = null)

private val FILLED_STATUSES = setOf("FILLED", "PARTIALLY_FILLED")
private val DEAD_STATUSES = setOf("CANCELED", "EXPIRED", "REJECTED", "EXPIRED_IN_MATCH")
private const val ORDER_NOT_FOUND = -2013

data class SymbolConfig(val symbol: String, val leverage: Int?, val marginType: String?)

data class BulkResult(val total: Int, val succeeded: Int, val failed: Int, val errors: List<String>)

/** Futures operations for one account, talking to Binance directly. Every state change is audited locally. */
class FuturesService(
    private val accountId: String,
    private val accountName: String,
    val env: Env,
    private val client: BinanceClient,
    private val rules: ExchangeInfoRepository,
    private val audit: AuditSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pending: PendingTpSlStore = InMemoryPendingTpSlStore(),
) {
    // --- audit -------------------------------------------------------------------------------

    private suspend fun <T> audited(
        action: String,
        symbol: String?,
        payload: Map<String, Any?>,
        okCodes: Set<Int> = emptySet(),
        summary: (T) -> Any? = { null },
        call: suspend () -> T,
    ): T? {
        val result = try {
            call()
        } catch (e: BinanceApiException) {
            if (e.code in okCodes) {
                record(action, symbol, "success", payload + mapOf("no_change" to true, "binance_code" to e.code), null)
                return null
            }
            record(action, symbol, "failed", payload + mapOf("binance_code" to e.code), e.userMessage)
            throw e
        } catch (e: BinanceException) {
            record(action, symbol, "failed", payload, e.userMessage)
            throw e
        }
        record(action, symbol, "success", payload + mapOf("result" to summary(result)), null)
        return result
    }

    private suspend fun record(action: String, symbol: String?, status: String, payload: Map<String, Any?>, error: String?) {
        runCatching { audit.record(AuditRecord(accountId, accountName, action, symbol, status, jsonOf(payload), error)) }
    }

    private fun orderSummary(o: JsonElement): Any? {
        val obj = o as? JsonObject ?: return null
        val keys = listOf("orderId", "symbol", "side", "type", "status", "origQty", "executedQty", "price", "avgPrice", "stopPrice")
        return obj.filterKeys { it in keys }
    }

    // --- read models -------------------------------------------------------------------------

    suspend fun balance(): Balance = parseBalance(client.account().obj())

    suspend fun accountCanTrade(): Boolean = client.account().obj().bool("canTrade")

    /** Regular open orders plus open algo (conditional) orders; both endpoints are separate on Binance. */
    suspend fun openOrders(symbol: String? = null): List<OpenOrder> = coroutineScope {
        val regular = async { parseOpenOrders(client.openOrders(symbol)) }
        val algo = async { parseAlgoOrders(client.openAlgoOrders(symbol)) }
        (regular.await() + algo.await()).sortedByDescending { it.updateTime }
    }

    suspend fun positions(symbol: String? = null, openOrders: List<OpenOrder>? = null): List<Position> = coroutineScope {
        val risk = async { client.positionRisk(symbol) }
        val orders = openOrders ?: async { openOrders(symbol) }.await()
        parsePositions(risk.await(), orders)
    }

    suspend fun symbolConfig(symbol: String): SymbolConfig {
        val row = client.positionRisk(symbol).arr().map { it.obj() }.firstOrNull { it.str("symbol") == symbol }
            ?: return SymbolConfig(symbol, null, null)
        return SymbolConfig(
            symbol,
            row.str("leverage")?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 },
            row.str("marginType")?.uppercase()?.takeIf { it.isNotEmpty() },
        )
    }

    suspend fun dualSidePosition(): Boolean = client.signedGet("/fapi/v1/positionSide/dual").obj().bool("dualSidePosition")

    suspend fun klines(symbol: String, interval: String, limit: Int = 300): List<Candle> = parseCandles(client.klines(symbol, interval, limit))

    suspend fun pnlHistory(days: Int, tzOffsetMinutes: Int, symbol: String? = null): PnlHistory {
        val now = clock()
        val start = pnlStartMs(days, tzOffsetMinutes, now)
        val batches = coroutineScope { INCOME_TYPES.map { t -> async { income(t, start, now, symbol) } }.awaitAll() }
        return buildPnlHistory(INCOME_TYPES.zip(batches).toMap(), days, tzOffsetMinutes, now)
    }

    private suspend fun income(type: String, startMs: Long, endMs: Long, symbol: String?): List<JsonObject> {
        val rows = ArrayList<JsonObject>()
        var cursor = startMs
        repeat(INCOME_MAX_PAGES) {
            val page = client.signedGet(
                "/fapi/v1/income",
                mapOf("incomeType" to type, "symbol" to symbol, "startTime" to cursor, "endTime" to endMs, "limit" to INCOME_PAGE_LIMIT),
            ).arr().map { it.obj() }
            rows += page
            if (page.size < INCOME_PAGE_LIMIT) return rows
            cursor = page.maxOf { it.lng("time") } + 1
        }
        return rows
    }

    suspend fun historyOrders(symbol: String, limit: Int = 100): List<JsonObject> =
        client.signedGet("/fapi/v1/allOrders", mapOf("symbol" to symbol, "limit" to limit)).arr().map { it.obj() }
            .sortedByDescending { it.lng("time") }

    suspend fun historyTrades(symbol: String, days: Int = 7, limit: Int = 100): List<JsonObject> {
        // userTrades only accepts a window of at most 7 days
        val start = clock() - days.coerceAtMost(7) * 86_400_000L
        return client.signedGet("/fapi/v1/userTrades", mapOf("symbol" to symbol, "startTime" to start, "limit" to limit))
            .arr().map { it.obj() }.sortedByDescending { it.lng("time") }
    }

    suspend fun historyFunding(days: Int = 30, symbol: String? = null): List<JsonObject> {
        val end = clock()
        return income(INCOME_FUNDING, end - days * 86_400_000L, end, symbol).sortedByDescending { it.lng("time") }
    }

    // --- account settings --------------------------------------------------------------------

    suspend fun setLeverage(symbol: String, leverage: Int) {
        require(leverage in 1..125) { "Đòn bẩy phải trong khoảng 1-125." }
        audited("LEVERAGE_CHANGE", symbol, mapOf("leverage" to leverage)) {
            client.signedPost("/fapi/v1/leverage", mapOf("symbol" to symbol, "leverage" to leverage))
        }
    }

    /** @return true if the margin type actually changed. */
    suspend fun setMarginType(symbol: String, marginType: String): Boolean =
        audited("MARGIN_TYPE_CHANGE", symbol, mapOf("margin_type" to marginType), okCodes = setOf(-4046)) {
            client.signedPost("/fapi/v1/marginType", mapOf("symbol" to symbol, "marginType" to marginType))
        } != null

    suspend fun setPositionMode(dual: Boolean): Boolean =
        audited("POSITION_MODE_CHANGE", null, mapOf("dual_side_position" to dual), okCodes = setOf(-4059)) {
            client.signedPost("/fapi/v1/positionSide/dual", mapOf("dualSidePosition" to dual))
        } != null

    suspend fun adjustPositionMargin(symbol: String, amount: BigDecimal, add: Boolean, positionSide: String?) {
        if (amount.signum() <= 0) throw OrderValidationException("Số tiền margin phải lớn hơn 0.", "INVALID_AMOUNT")
        val params = mapOf(
            "symbol" to symbol,
            "amount" to amount,
            "type" to if (add) 1 else 2,
            "positionSide" to positionSide?.takeIf { it == "LONG" || it == "SHORT" },
        )
        audited("POSITION_MARGIN_CHANGE", symbol, mapOf("action" to if (add) "add" else "reduce", "amount" to amount, "position_side" to positionSide)) {
            client.signedPost("/fapi/v1/positionMargin", params)
        }
    }

    // --- orders ------------------------------------------------------------------------------

    suspend fun placeOrder(req: OrderRequest): PlaceOrderResult {
        req.validateShape()
        val r = rules.getTradableRules(req.symbol, env)
        val marketLot = req.type in MARKET_LOT_TYPES
        val price = req.price?.let { normalizePrice(r, it) }
        val stopPrice = req.stopPrice?.let { normalizePrice(r, it, "Giá kích hoạt") }
        val activation = req.activationPrice?.let { normalizePrice(r, it, "Giá kích hoạt trailing") }

        var ref = price ?: stopPrice ?: activation
        val needsRef = req.quoteAmount != null
        val wantsRef = needsRef || req.takeProfit != null || req.stopLoss != null || !(req.reduceOnly == true || req.closePosition == true)
        var refLabel = "giá đặt lệnh"
        if (ref == null && wantsRef) {
            try {
                ref = BigDecimal(client.markPrice(req.symbol))
                refLabel = "giá đánh dấu hiện tại"
            } catch (e: BinanceException) {
                if (needsRef) throw e
            }
        }

        var quantity: BigDecimal? = null
        if (req.closePosition != true) {
            quantity = if (req.quantity != null) {
                normalizeQuantity(r, req.quantity, marketLot)
            } else {
                quoteToQuantity(r, req.quoteAmount!!, ref!!, marketLot)
            }
            if (ref != null && req.reduceOnly != true) checkMinNotional(r, ref, quantity)
        }

        val attached = listOf(TpSlKind.TAKE_PROFIT to req.takeProfit, TpSlKind.STOP_LOSS to req.stopLoss).mapNotNull { (kind, spec) ->
            spec ?: return@mapNotNull null
            val stop = normalizePrice(r, spec.stopPrice, "Giá ${kind.label}")
            if (ref != null) validateTpSlDirection(req.side == "BUY", kind, stop, ref, refLabel)
            Triple(kind, spec, stop)
        }

        val params = linkedMapOf<String, Any?>(
            "symbol" to req.symbol,
            "side" to req.side,
            "type" to req.type,
            "quantity" to quantity,
            "price" to price,
            "stopPrice" to stopPrice,
            "timeInForce" to (req.timeInForce ?: if (req.type in LIMIT_TIF_TYPES) "GTC" else null),
            "reduceOnly" to if (req.reduceOnly == true) true else null,
            "positionSide" to req.positionSide,
            "closePosition" to if (req.closePosition == true) true else null,
            "workingType" to req.workingType,
            "priceProtect" to req.priceProtect,
            "activationPrice" to activation,
            "callbackRate" to req.callbackRate,
            "newOrderRespType" to "RESULT",
        )
        val order = audited("ORDER_CREATE", req.symbol, mapOf("params" to params), summary = ::orderSummary) {
            submitOrder(params)
        }!!

        var tp: JsonObject? = null
        var sl: JsonObject? = null
        var tpErr: String? = null
        var slErr: String? = null
        val closingSide = if (req.side == "BUY") "SELL" else "BUY"
        // closePosition orders need an open position: until the entry order has (partly) filled, keep them locally.
        if (attached.isNotEmpty() && order.str("status") !in FILLED_STATUSES) {
            val orderId = order.lng("orderId")
            if (orderId != null) {
                savePending(req.symbol, orderId, req.positionSide, attached.firstOrNull { it.first == TpSlKind.TAKE_PROFIT }?.third,
                    attached.firstOrNull { it.first == TpSlKind.STOP_LOSS }?.third, attached.first().second.workingType)
                return PlaceOrderResult(order, quantity, price, stopPrice, tpSlDeferred = true)
            }
        }
        for ((kind, spec, stop) in attached) {
            try {
                val placed = placeCloseConditional(kind, req.symbol, closingSide, req.positionSide, spec, stop, order.lng("orderId"))
                if (kind == TpSlKind.TAKE_PROFIT) tp = placed else sl = placed
            } catch (e: BinanceException) {
                if (kind == TpSlKind.TAKE_PROFIT) tpErr = e.userMessage else slErr = e.userMessage
            }
        }
        return PlaceOrderResult(order, quantity, price, stopPrice, tp, sl, tpErr, slErr)
    }

    private suspend fun placeCloseConditional(
        kind: TpSlKind,
        symbol: String,
        closingSide: String,
        positionSide: String?,
        spec: TpSlSpec,
        stop: BigDecimal,
        parentOrderId: Long?,
    ): JsonObject {
        val params = closeConditionalParams(symbol, closingSide, positionSide, kind, stop, spec.workingType, spec.priceProtect)
        return audited(
            "ORDER_CREATE", symbol, mapOf("params" to params, "kind" to kind.name, "parent_order_id" to parentOrderId),
            summary = ::orderSummary,
        ) { submitOrder(params) }!!
    }

    /**
     * Sends [params] (built with /fapi/v1/order names) to the right endpoint: conditional types go to the Algo Order API,
     * and the answer is normalised to the order shape (orderId = algoId, stopPrice = triggerPrice, status = algoStatus).
     */
    private suspend fun submitOrder(params: Map<String, Any?>): JsonObject =
        if (isConditionalType(params["type"] as? String ?: "")) algoAsOrderJson(client.newAlgoOrder(toAlgoParams(params)).obj())
        else client.newOrder(params).obj()

    private suspend fun cancelOne(symbol: String, o: OpenOrder) {
        if (o.isAlgo) client.cancelAlgoOrder(o.orderId) else client.cancelOrder(symbol, o.orderId)
    }

    /** Modify a LIMIT order's price/quantity (Binance PUT /fapi/v1/order). */
    suspend fun amendOrder(symbol: String, orderId: Long, side: String, quantity: BigDecimal, price: BigDecimal): JsonObject {
        val r = rules.getTradableRules(symbol, env)
        val q = normalizeQuantity(r, quantity)
        val p = normalizePrice(r, price)
        checkMinNotional(r, p, q)
        val params = mapOf("symbol" to symbol, "orderId" to orderId, "side" to side, "quantity" to q, "price" to p)
        return audited("ORDER_AMEND", symbol, mapOf("params" to params), summary = ::orderSummary) {
            client.modifyOrder(params).obj()
        }!!
    }

    suspend fun cancelOrder(symbol: String, orderId: Long, isAlgo: Boolean = false) {
        audited("ORDER_CANCEL", symbol, mapOf("order_id" to orderId, "algo" to isAlgo)) {
            if (isAlgo) client.cancelAlgoOrder(orderId) else client.cancelOrder(symbol, orderId)
        }
        pending.remove(accountId, symbol, orderId)
    }

    /**
     * Edits a conditional (algo) order. The Algo API has no amend endpoint, so this cancels the order and places it again
     * with the new trigger price / quantity. If the re-placement fails, the original order is restored on a best-effort
     * basis and the failure is reported explicitly.
     */
    suspend fun amendAlgoOrder(o: OpenOrder, triggerPrice: BigDecimal, quantity: BigDecimal?): JsonObject {
        require(o.isAlgo) { "Không phải lệnh điều kiện." }
        if (o.type == "TRAILING_STOP_MARKET") throw OrderValidationException("Lệnh trailing stop không sửa được, hãy hủy và đặt lại.", "INVALID_REQUEST")
        val r = rules.getTradableRules(o.symbol, env)
        val trigger = normalizePrice(r, triggerPrice, "Giá kích hoạt")
        val qty = if (o.closePosition) null else normalizeQuantity(r, quantity ?: BigDecimal.valueOf(o.quantity), o.type in MARKET_LOT_TYPES)
        fun build(trig: BigDecimal, q: BigDecimal?) = linkedMapOf<String, Any?>(
            "symbol" to o.symbol,
            "side" to o.side,
            "type" to o.type,
            "quantity" to q,
            "price" to o.price.takeIf { it > 0 && o.type in LIMIT_TIF_TYPES }?.let { BigDecimal.valueOf(it) },
            "stopPrice" to trig,
            "timeInForce" to o.timeInForce.takeIf { o.type in LIMIT_TIF_TYPES },
            "reduceOnly" to if (o.reduceOnly && !o.closePosition) true else null,
            "positionSide" to o.positionSide.takeIf { it == "LONG" || it == "SHORT" },
            "closePosition" to if (o.closePosition) true else null,
            "workingType" to o.workingType,
        )
        val params = build(trigger, qty)
        return audited("ORDER_AMEND", o.symbol, mapOf("params" to params, "old_algo_id" to o.orderId), summary = ::orderSummary) {
            try {
                client.cancelAlgoOrder(o.orderId)
            } catch (e: BinanceApiException) {
                if (e.code !in BinanceErrors.ALREADY_GONE_CODES) throw e
                throw OrderValidationException("Lệnh điều kiện #${o.orderId} đã được kích hoạt hoặc bị hủy, không thể sửa.", "ORDER_GONE")
            }
            val placed = try {
                submitOrder(params)
            } catch (e: BinanceException) {
                val restored = try {
                    submitOrder(build(BigDecimal.valueOf(o.stopPrice), o.quantity.takeIf { !o.closePosition }?.let { BigDecimal.valueOf(it) }))
                    true
                } catch (_: BinanceException) {
                    false
                }
                throw OrderValidationException(
                    "Đã hủy lệnh cũ nhưng đặt lại lệnh mới thất bại (${e.userMessage}). " +
                        if (restored) "Lệnh cũ đã được đặt lại như ban đầu." else "Lệnh cũ CHƯA được khôi phục, hãy kiểm tra và đặt lại thủ công.",
                    "AMEND_REPLACE_FAILED",
                )
            }
            migratePending(o.symbol, o.orderId, placed.lng("orderId"))
            placed
        }!!
    }

    private suspend fun migratePending(symbol: String, oldId: Long, newId: Long) {
        val p = pending.all(accountId).firstOrNull { it.symbol == symbol && it.orderId == oldId } ?: return
        pending.remove(accountId, symbol, oldId)
        if (newId != 0L) pending.put(p.copy(orderId = newId))
    }

    // --- TP/SL waiting for an entry order ----------------------------------------------------

    private suspend fun savePending(symbol: String, orderId: Long, positionSide: String?, tp: BigDecimal?, sl: BigDecimal?, workingType: String) {
        if (tp == null && sl == null) {
            pending.remove(accountId, symbol, orderId)
            return
        }
        val ps = positionSide?.takeIf { it == "LONG" || it == "SHORT" }
        pending.put(PendingTpSl(accountId, symbol, orderId, ps, tp?.fmt(), sl?.fmt(), workingType, clock()))
    }

    suspend fun pendingTpSl(): List<PendingTpSl> = pending.all(accountId)

    /**
     * Sets (or clears, when both are null) the TP/SL that will be placed once the unfilled entry order [o] fills.
     * Prices are validated against the order's own price, since that will be the entry.
     */
    suspend fun setOrderTpSl(o: OpenOrder, takeProfit: TpSlSpec?, stopLoss: TpSlSpec?) {
        if (!isOpeningOrder(o.side, o.positionSide, o.reduceOnly, o.closePosition)) {
            throw OrderValidationException("Lệnh đóng/reduce-only không thể gắn TP/SL.", "INVALID_REQUEST")
        }
        val r = rules.getTradableRules(o.symbol, env)
        var ref = o.price.takeIf { it > 0 } ?: o.stopPrice.takeIf { it > 0 }
        var refLabel = "giá lệnh"
        if (ref == null) {
            ref = BigDecimal(client.markPrice(o.symbol)).toDouble()
            refLabel = "giá đánh dấu hiện tại"
        }
        val refBd = BigDecimal.valueOf(ref)
        val tp = takeProfit?.let { normalizePrice(r, it.stopPrice, "Giá Take Profit") }
        val sl = stopLoss?.let { normalizePrice(r, it.stopPrice, "Giá Stop Loss") }
        tp?.let { validateTpSlDirection(o.side == "BUY", TpSlKind.TAKE_PROFIT, it, refBd, refLabel) }
        sl?.let { validateTpSlDirection(o.side == "BUY", TpSlKind.STOP_LOSS, it, refBd, refLabel) }
        val payload = mapOf(
            "order_id" to o.orderId, "pending" to true,
            "take_profit" to tp, "stop_loss" to sl,
        )
        audited("POSITION_TPSL", o.symbol, payload) {
            savePending(o.symbol, o.orderId, o.positionSide, tp, sl, (takeProfit ?: stopLoss)?.workingType ?: "MARK_PRICE")
        }
    }

    /**
     * Reacts to the status of an entry order: places its pending TP/SL once it (partly) fills, drops it when the
     * order dies unfilled. Returns null when there is nothing to report.
     */
    suspend fun applyPendingTpSl(symbol: String, orderId: Long, status: String): PendingTpSlOutcome? {
        val p = pending.all(accountId).firstOrNull { it.symbol == symbol && it.orderId == orderId } ?: return null
        return when (status) {
            in FILLED_STATUSES, "FINISHED" -> {
                pending.remove(accountId, symbol, orderId)
                try {
                    setPositionTpSl(TpSlRequest(symbol, p.positionSide, p.tpSpec(), p.slSpec()))
                    PendingTpSlOutcome(symbol, orderId, true)
                } catch (e: BinanceException) {
                    if (e is BinanceNetworkException) pending.put(p)
                    PendingTpSlOutcome(symbol, orderId, false, e.userMessage)
                }
            }
            in DEAD_STATUSES -> {
                pending.remove(accountId, symbol, orderId)
                null
            }
            else -> null
        }
    }

    /** Entry orders of type STOP/TAKE_PROFIT are algo orders: when /order does not know the id, ask the Algo API. */
    private suspend fun algoEntryStatus(p: PendingTpSl): String? = try {
        client.getAlgoOrder(p.orderId).obj().str("algoStatus")
    } catch (e: BinanceApiException) {
        pending.remove(accountId, p.symbol, p.orderId)
        null
    } catch (e: BinanceNetworkException) {
        null
    }

    /** Catches fills that happened while the app had no live connection (or before the pending TP/SL was saved). */
    suspend fun reconcilePendingTpSl(open: List<OpenOrder>): List<PendingTpSlOutcome> {
        val results = ArrayList<PendingTpSlOutcome>()
        for (p in pending.all(accountId)) {
            val live = open.firstOrNull { it.symbol == p.symbol && it.orderId == p.orderId }
            val status = if (live != null) {
                live.status
            } else {
                try {
                    client.getOrder(p.symbol, p.orderId).obj().str("status")
                } catch (e: BinanceApiException) {
                    if (e.code == ORDER_NOT_FOUND) algoEntryStatus(p) else null
                } catch (e: BinanceNetworkException) {
                    null
                }
            } ?: continue
            applyPendingTpSl(p.symbol, p.orderId, status)?.let { results += it }
        }
        return results
    }

    /** Cancels both the regular and the algo (conditional) open orders of [symbol]. */
    suspend fun cancelAllOrders(symbol: String) {
        audited("ORDER_CANCEL_ALL", symbol, emptyMap()) {
            client.cancelAllOpenOrders(symbol)
            client.cancelAllAlgoOpenOrders(symbol)
        }
    }

    /** Cancels every open order, symbol by symbol; a failure on one symbol does not stop the others. */
    suspend fun cancelAllOpenOrders(): BulkResult {
        val symbols = openOrders().map { it.symbol }.distinct()
        val errors = ArrayList<String>()
        var ok = 0
        for (s in symbols) {
            try {
                cancelAllOrders(s)
                ok++
            } catch (e: BinanceException) {
                errors += "$s: ${e.userMessage}"
            }
        }
        return BulkResult(symbols.size, ok, errors.size, errors)
    }

    // --- positions ---------------------------------------------------------------------------

    private suspend fun findPosition(symbol: String, positionSide: String?): Position {
        var open = parsePositions(client.positionRisk(symbol), emptyList())
        if (positionSide != null) open = open.filter { it.positionSide == positionSide }
        if (open.isEmpty()) throw OrderValidationException("Không có vị thế đang mở cho $symbol.", "NO_POSITION")
        if (open.size > 1) throw OrderValidationException("$symbol có cả vị thế LONG và SHORT, hãy chọn vị thế cụ thể.", "POSITION_SIDE_REQUIRED")
        return open.first()
    }

    /** Replace/cancel the TP/SL closePosition orders of a position: cancel the old ones first, then place the new ones. */
    suspend fun setPositionTpSl(req: TpSlRequest): JsonObject {
        if (req.takeProfit == null && req.stopLoss == null && !req.cancelTakeProfit && !req.cancelStopLoss) {
            throw OrderValidationException("Cần đặt hoặc hủy ít nhất một trong TP/SL.", "INVALID_REQUEST")
        }
        if ((req.takeProfit != null && req.cancelTakeProfit) || (req.stopLoss != null && req.cancelStopLoss)) {
            throw OrderValidationException("Không thể vừa đặt vừa hủy cùng một loại TP/SL.", "INVALID_REQUEST")
        }
        val r = rules.getTradableRules(req.symbol, env)
        val pos = findPosition(req.symbol, req.positionSide)
        val closingSide = if (pos.isLong) "SELL" else "BUY"
        val mark = BigDecimal.valueOf(pos.markPrice)

        val newOrders = listOf(TpSlKind.TAKE_PROFIT to req.takeProfit, TpSlKind.STOP_LOSS to req.stopLoss).mapNotNull { (kind, spec) ->
            spec ?: return@mapNotNull null
            val stop = normalizePrice(r, spec.stopPrice, "Giá ${kind.label}")
            if (mark.signum() > 0) validateTpSlDirection(pos.isLong, kind, stop, mark, "giá đánh dấu hiện tại")
            Triple(kind, spec, stop)
        }
        val replaceKinds = buildSet {
            newOrders.forEach { add(it.first) }
            if (req.cancelTakeProfit) add(TpSlKind.TAKE_PROFIT)
            if (req.cancelStopLoss) add(TpSlKind.STOP_LOSS)
        }

        val cancelled = ArrayList<Long>()
        val placedIds = ArrayList<Long?>()
        val payload = mapOf(
            "position_side" to pos.positionSide,
            "take_profit" to req.takeProfit?.let { mapOf("stop_price" to it.stopPrice, "working_type" to it.workingType) },
            "stop_loss" to req.stopLoss?.let { mapOf("stop_price" to it.stopPrice, "working_type" to it.workingType) },
            "cancel_take_profit" to req.cancelTakeProfit,
            "cancel_stop_loss" to req.cancelStopLoss,
        )
        val result = audited("POSITION_TPSL", req.symbol, payload, summary = { mapOf("cancelled" to cancelled.toList(), "placed" to placedIds.toList()) }) {
            val existing = openOrders(req.symbol)
            for (o in ordersToReplace(existing, req.symbol, pos.positionSide, replaceKinds)) {
                try {
                    cancelOne(req.symbol, o)
                } catch (e: BinanceApiException) {
                    if (e.code !in BinanceErrors.ALREADY_GONE_CODES) throw e
                }
                cancelled += o.orderId
            }
            val placed = HashMap<TpSlKind, JsonObject>()
            for ((kind, spec, stop) in newOrders) {
                val params = closeConditionalParams(req.symbol, closingSide, pos.positionSide, kind, stop, spec.workingType, spec.priceProtect)
                val order = submitOrder(params)
                placed[kind] = order
                placedIds += order.lng("orderId")
            }
            placed
        }!!
        return jsonOf(
            mapOf(
                "symbol" to req.symbol,
                "cancelled" to cancelled.toList(),
                "take_profit" to result[TpSlKind.TAKE_PROFIT],
                "stop_loss" to result[TpSlKind.STOP_LOSS],
            ),
        )
    }

    suspend fun closePosition(req: ClosePositionRequest): JsonObject {
        if (req.quantity == null && (req.percent.signum() <= 0 || req.percent > BigDecimal(100))) throw OrderValidationException("Phần trăm đóng phải trong khoảng (0, 100].", "INVALID_PERCENT")
        if (req.type == "LIMIT" && req.price == null) throw OrderValidationException("Đóng vị thế bằng LIMIT cần nhập giá.", "INVALID_PRICE")
        val pos = findPosition(req.symbol, req.positionSide)
        val r = rules.getTradableRules(req.symbol, env)
        val market = req.type == "MARKET"
        val full = BigDecimal.valueOf(pos.size)
        val price = req.price?.let { normalizePrice(r, it) }
        val quantity = when {
            req.quantity != null -> resolveCloseQuantity(r, full, req.quantity, market, price ?: BigDecimal.valueOf(pos.markPrice))
            req.percent.compareTo(BigDecimal(100)) == 0 -> full
            else -> normalizeQuantity(r, full.multiply(req.percent).divide(BigDecimal(100)), market)
        }
        val params = closingParams(pos, req.type, quantity, price)
        return audited("POSITION_CLOSE", req.symbol, mapOf("percent" to req.percent, "quantity" to req.quantity, "params" to params), summary = ::orderSummary) {
            client.newOrder(params).obj()
        }!!
    }

    suspend fun closeAllPositions(): BulkResult {
        val open = parsePositions(client.positionRisk(), emptyList())
        val errors = ArrayList<String>()
        var ok = 0
        for (pos in open) {
            try {
                val params = closingParams(pos, "MARKET", BigDecimal.valueOf(pos.size))
                audited("POSITION_CLOSE_ALL", pos.symbol, mapOf("params" to params), summary = ::orderSummary) { client.newOrder(params) }
                ok++
            } catch (e: BinanceException) {
                errors += "${pos.symbol}: ${e.userMessage}"
            }
        }
        return BulkResult(open.size, ok, errors.size, errors)
    }

    companion object {
        const val INCOME_PAGE_LIMIT = 1000
        const val INCOME_MAX_PAGES = 20
    }
}

fun BigDecimal.plainStr(): String = fmt()
