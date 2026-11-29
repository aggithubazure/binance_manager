package com.binancemanager.futures.domain

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTest {
    private fun c(t: Long, o: Double = 1.0, h: Double = 2.0, l: Double = 0.5, cl: Double = 1.5, v: Double = 10.0) = Candle(t, o, h, l, cl, v)

    @Test
    fun tickReplacesFormingCandleAndAppendsNewOne() {
        val base = listOf(c(1000), c(2000))
        assertEquals(listOf(c(1000), c(2000, cl = 1.9)), applyCandleTick(base, c(2000, cl = 1.9)))
        assertEquals(listOf(c(1000), c(2000), c(3000)), applyCandleTick(base, c(3000)))
        assertEquals(base, applyCandleTick(base, c(500)))
        assertEquals(emptyList<Candle>(), applyCandleTick(emptyList(), c(1000)))
    }

    @Test
    fun staleTickUpdatesMatchingOlderCandle() {
        val out = applyCandleTick(listOf(c(1000), c(2000)), c(1000, cl = 1.2))
        assertEquals(1.2, out[0].close, 1e-9)
    }

    @Test
    fun mergeKeepsOrderAndPrefersIncoming() {
        val merged = mergeCandles(listOf(c(1000), c(2000)), listOf(c(2000, cl = 1.7), c(3000)))
        assertEquals(listOf(1000L, 2000L, 3000L), merged.map { it.time })
        assertEquals(1.7, merged[1].close, 1e-9)
        val older = mergeCandles(listOf(c(3000), c(4000)), listOf(c(1000), c(2000)))
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L), older.map { it.time })
        assertEquals(listOf(c(1000)), mergeCandles(emptyList(), listOf(c(1000))))
    }

    @Test
    fun viewportAndCandleIndex() {
        assertEquals(Viewport(30, 100), viewport(100, 70f, 0f))
        assertEquals(Viewport(20, 90), viewport(100, 70f, 10f))
        assertEquals(Viewport(0, 5), viewport(5, 70f, 0f))
        assertEquals(Viewport(0, 0), viewport(0, 70f, 0f))
        val vp = Viewport(30, 100) // 70 candles over 700 px -> 10 px each
        assertEquals(30, candleIndexAt(0f, 700f, vp))
        assertEquals(30, candleIndexAt(9.9f, 700f, vp))
        assertEquals(31, candleIndexAt(10f, 700f, vp))
        assertEquals(99, candleIndexAt(700f, 700f, vp))
        assertNull(candleIndexAt(701f, 700f, vp))
        assertNull(candleIndexAt(-1f, 700f, vp))
    }

    @Test
    fun changePctAndCompactNumber() {
        assertEquals(10.0, candleChangePct(c(1, o = 100.0, cl = 110.0)), 1e-9)
        assertEquals(-5.0, candleChangePct(c(1, o = 100.0, cl = 95.0)), 1e-9)
        assertEquals(0.0, candleChangePct(c(1, o = 0.0, cl = 5.0)), 1e-9)
        assertEquals("12.35K", compactNumber(12345.0))
        assertEquals("1.50M", compactNumber(1_500_000.0))
        assertEquals("7.00", compactNumber(7.0))
    }

    private fun order(
        id: Long, type: String, side: String = "BUY", price: Double = 0.0, stop: Double = 0.0,
        close: Boolean = false, reduce: Boolean = false, algo: Boolean = false, symbol: String = "BTCUSDT",
    ) = OpenOrder(
        orderId = id, clientOrderId = null, symbol = symbol, side = side, type = type, originalType = type, timeInForce = "GTC",
        status = "NEW", quantity = 1.0, filledQty = 0.0, price = price, avgPrice = 0.0, stopPrice = stop, reduceOnly = reduce,
        closePosition = close, positionSide = "BOTH", workingType = "MARK_PRICE", activationPrice = null, callbackRate = null,
        updateTime = 0, isAlgo = algo,
    )

    private fun position(tp: Double? = null, sl: Double? = null) = Position(
        symbol = "BTCUSDT", side = "LONG", positionSide = "BOTH", size = 1.0, positionAmt = 1.0, entryPrice = 100.0, markPrice = 101.0,
        liquidationPrice = 50.0, leverage = 10, marginType = "CROSSED", unrealizedPnl = 1.0, notional = 101.0, isolatedMargin = 0.0,
        takeProfit = tp?.let { AttachedOrder(1, TP_TYPE, it, "MARK_PRICE") },
        stopLoss = sl?.let { AttachedOrder(2, SL_TYPE, it, "MARK_PRICE") },
    )

    @Test
    fun overlayDrawsOrdersAndFollowsEdits() {
        val before = buildOverlayLines("BTCUSDT", 101.0, listOf(position()), listOf(order(7, "LIMIT", price = 95.0)))
        assertEquals(listOf("Mark" to 101.0, "Entry LONG" to 100.0, "Liq" to 50.0, "Limit BUY" to 95.0), before.map { it.label to it.price })
        // The user edits the limit price: the rebuilt overlay moves the line.
        val after = buildOverlayLines("BTCUSDT", 101.0, listOf(position()), listOf(order(7, "LIMIT", price = 97.5)))
        assertTrue(after.any { it.label == "Limit BUY" && it.price == 97.5 })
        assertTrue(after.none { it.price == 95.0 })
    }

    @Test
    fun overlayShowsAlgoTpSlOnceAndIgnoresOtherSymbols() {
        val algo = listOf(
            order(11, "TAKE_PROFIT_MARKET", "SELL", stop = 120.0, close = true, algo = true),
            order(12, "STOP_MARKET", "SELL", stop = 90.0, close = true, algo = true),
            order(13, "LIMIT", "SELL", price = 5.0, symbol = "ETHUSDT"),
        )
        val lines = buildOverlayLines("BTCUSDT", null, listOf(position(tp = 120.0, sl = 90.0)), algo)
        assertEquals(1, lines.count { it.kind == OverlayKind.TP })
        assertEquals(1, lines.count { it.kind == OverlayKind.SL })
        assertTrue(lines.none { it.price == 5.0 })
        assertTrue(lines.none { it.kind == OverlayKind.MARK })
    }

    @Test
    fun overlayClassifiesReduceOnlyStopsAndTrailingAndPending() {
        val orders = listOf(
            order(1, "STOP_MARKET", "SELL", stop = 88.0, reduce = true, algo = true),
            order(2, "STOP", "BUY", price = 111.0, stop = 110.0, algo = true),
            order(3, "LIMIT", "BUY", price = 90.0),
        )
        val pending = listOf(PendingTpSl("a", "BTCUSDT", 3, null, "130", "80", "MARK_PRICE", 0))
        val lines = buildOverlayLines("BTCUSDT", null, emptyList(), orders, pending)
        assertTrue(lines.any { it.kind == OverlayKind.SL && it.price == 88.0 })
        assertTrue(lines.any { it.kind == OverlayKind.ORDER_BUY && it.label == "Stop BUY" })
        assertTrue(lines.any { it.kind == OverlayKind.PENDING_TP && it.price == BigDecimal("130").toDouble() })
        assertTrue(lines.any { it.kind == OverlayKind.PENDING_SL && it.price == 80.0 })
        // Pending TP/SL disappears once its entry order is no longer open.
        val gone = buildOverlayLines("BTCUSDT", null, emptyList(), orders.filter { it.orderId != 3L }, pending)
        assertTrue(gone.none { it.kind == OverlayKind.PENDING_TP })
    }
}
