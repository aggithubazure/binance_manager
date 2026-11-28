package com.binancemanager.futures.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal

class OrderFormTest {
    private val limit = OrderForm(type = "LIMIT", coinUnit = true, quantity = "0.01", price = "65000")

    @Test fun `price mode passes tp and sl through`() {
        val req = buildOrderRequest(limit.copy(takeProfit = "70000", stopLoss = "60000"), "BTCUSDT", "BUY", false)
        assertEquals(BigDecimal("70000"), req.takeProfit!!.stopPrice)
        assertEquals(BigDecimal("60000"), req.stopLoss!!.stopPrice)
    }

    @Test fun `roi mode resolves against the limit price with leverage`() {
        val form = limit.copy(takeProfit = "10", stopLoss = "5", tpSlRoi = true)
        val long = buildOrderRequest(form, "BTCUSDT", "BUY", false, leverage = 10)
        assertEquals(0, BigDecimal("65650").compareTo(long.takeProfit!!.stopPrice))
        assertEquals(0, BigDecimal("64675").compareTo(long.stopLoss!!.stopPrice))
        val short = buildOrderRequest(form, "BTCUSDT", "SELL", false, leverage = 10)
        assertEquals(0, BigDecimal("64350").compareTo(short.takeProfit!!.stopPrice))
        assertEquals(0, BigDecimal("65325").compareTo(short.stopLoss!!.stopPrice))
    }

    @Test fun `market order uses mark price as entry for roi and needs it`() {
        val form = OrderForm(type = "MARKET", coinUnit = true, quantity = "0.01", takeProfit = "20", tpSlRoi = true)
        val req = buildOrderRequest(form, "BTCUSDT", "BUY", false, markPrice = BigDecimal("100"), leverage = 10)
        assertEquals(0, BigDecimal("102").compareTo(req.takeProfit!!.stopPrice))
        try {
            buildOrderRequest(form, "BTCUSDT", "BUY", false)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("ROI"))
        }
    }

    @Test fun `stop market entries can carry tp and sl`() {
        val form = OrderForm(type = "STOP_MARKET", coinUnit = true, quantity = "0.01", stopPrice = "66000", takeProfit = "70000")
        assertTrue(form.tpSlActive)
        assertNotNull(buildOrderRequest(form, "BTCUSDT", "BUY", false).takeProfit)
    }

    @Test fun `reduce only hedge close and trailing explain why tp sl is unavailable and send none`() {
        val base = limit.copy(takeProfit = "70000", stopLoss = "60000")
        listOf(base.copy(reduceOnly = true), base.copy(hedgeClose = true), base.copy(type = "TRAILING_STOP_MARKET")).forEach { f ->
            assertNotNull(f.tpSlBlockedReason)
            val req = buildOrderRequest(f, "BTCUSDT", "BUY", f.hedgeClose)
            assertNull(req.takeProfit)
            assertNull(req.stopLoss)
        }
    }

    @Test fun `invalid tp text is reported in vietnamese`() {
        try {
            buildOrderRequest(limit.copy(takeProfit = "abc"), "BTCUSDT", "BUY", false)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.startsWith("Hãy nhập TP"))
        }
    }
}
