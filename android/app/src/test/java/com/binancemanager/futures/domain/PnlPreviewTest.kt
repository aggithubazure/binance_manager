package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.fmt
import com.binancemanager.futures.binance.testRules
import com.binancemanager.futures.ui.terminal.OrderForm
import com.binancemanager.futures.ui.terminal.orderFormTpSlPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal

private fun bd(s: String) = BigDecimal(s)

class PnlPreviewTest {
    @Test fun `long pnl and roi at take profit and stop loss`() {
        val tp = estimatePnl(true, bd("60000"), bd("63000"), bd("0.1"), 10)!!
        assertEquals("300", tp.pnl.fmt())
        assertEquals("50", tp.roiPct.setScale(6).fmt())
        val sl = estimatePnl(true, bd("60000"), bd("59000"), bd("0.1"), 10)!!
        assertEquals("-100", sl.pnl.fmt())
        assertEquals("-16.666667", sl.roiPct.setScale(6, java.math.RoundingMode.HALF_UP).fmt())
    }

    @Test fun `short pnl is inverted`() {
        val tp = estimatePnl(false, bd("60000"), bd("57000"), bd("0.1"), 5)!!
        assertEquals("300", tp.pnl.fmt())
        assertEquals("25", tp.roiPct.setScale(6).fmt())
        assertEquals("-100", estimatePnl(false, bd("60000"), bd("61000"), bd("0.1"), 5)!!.pnl.fmt())
    }

    @Test fun `missing inputs give no estimate`() {
        assertNull(estimatePnl(true, null, bd("1"), bd("1"), 1))
        assertNull(estimatePnl(true, bd("1"), bd("1"), null, 1))
        assertNull(estimatePnl(true, bd("1"), bd("0"), bd("1"), 1))
    }

    @Test fun `preview flags the wrong side against the reference price`() {
        val lines = tpSlPreview(true, bd("60000"), bd("61000"), bd("60500"), bd("59000"), bd("1"), 10)
        val tp = lines.first { it.kind == TpSlKind.TAKE_PROFIT }
        assertNotNull(tp.warning) // TP 60500 is below mark 61000: would trigger immediately
        assertNull(lines.first { it.kind == TpSlKind.STOP_LOSS }.warning)
        assertEquals("500", tp.estimate!!.pnl.fmt())
    }

    @Test fun `preview for a short checks the opposite directions`() {
        val lines = tpSlPreview(false, bd("60000"), bd("60000"), bd("61000"), bd("59000"), bd("1"), 10)
        assertTrue(lines.all { it.warning != null })
    }

    @Test fun `side is inferred from tp and sl around the entry`() {
        assertEquals(true, inferIsLong(bd("100"), bd("110"), bd("95")))
        assertEquals(false, inferIsLong(bd("100"), bd("90"), bd("105")))
        assertNull(inferIsLong(bd("100"), bd("110"), bd("105")))
        assertEquals(false, inferIsLong(bd("100"), null, bd("105")))
    }

    @Test fun `order form preview in price mode infers side and converts usdt qty at entry`() {
        val f = OrderForm(type = "LIMIT", price = "60000", quantity = "6000", coinUnit = false, takeProfit = "63000", stopLoss = "59000")
        val p = orderFormTpSlPreview(f, bd("60000"), 10).single()
        assertEquals("300", p.lines.first { it.kind == TpSlKind.TAKE_PROFIT }.estimate!!.pnl.fmt())
        assertEquals("-100", p.lines.first { it.kind == TpSlKind.STOP_LOSS }.estimate!!.pnl.fmt())
        assertTrue(p.lines.all { it.warning == null })
    }

    @Test fun `order form preview in roi mode shows both sides with signed pnl`() {
        val f = OrderForm(type = "MARKET", quantity = "0.1", coinUnit = true, takeProfit = "50", stopLoss = "20", tpSlRoi = true)
        val previews = orderFormTpSlPreview(f, bd("60000"), 10)
        assertEquals(2, previews.size)
        for (p in previews) {
            assertEquals("300", p.lines.first { it.kind == TpSlKind.TAKE_PROFIT }.estimate!!.pnl.fmt())
            assertEquals("-120", p.lines.first { it.kind == TpSlKind.STOP_LOSS }.estimate!!.pnl.fmt())
            assertTrue(p.lines.all { it.warning == null })
        }
    }

    @Test fun `order form preview warns when tp and sl are on the same side`() {
        val f = OrderForm(type = "LIMIT", price = "100", quantity = "1", coinUnit = true, takeProfit = "110", stopLoss = "105")
        val p = orderFormTpSlPreview(f, bd("100"), 5).single()
        assertNotNull(p.notice)
        assertTrue(p.lines.isEmpty())
    }

    @Test fun `no preview when tp sl is blocked by reduce-only`() {
        val f = OrderForm(type = "LIMIT", price = "100", quantity = "1", coinUnit = true, takeProfit = "110", reduceOnly = true)
        assertTrue(orderFormTpSlPreview(f, bd("100"), 5).isEmpty())
    }
}

class ClosePlanTest {
    private val rules = testRules() // step 0.001, minQty 0.001, minNotional 100
    private val size = bd("0.010")

    @Test fun `percent closes are floored and 100 percent is the exact size`() {
        assertEquals("0.01", planClose(rules, size, true, bd("60000"), 100, null, true).qty!!.fmt())
        assertEquals("0.005", planClose(rules, size, true, bd("60000"), 50, null, true).qty!!.fmt())
        assertEquals("0.002", planClose(rules, bd("0.0099"), true, bd("60000"), 25, null, true).qty!!.fmt())
    }

    @Test fun `custom coin amount is floored to step`() {
        assertEquals("0.004", planClose(rules, size, true, bd("60000"), null, bd("0.0049"), true).qty!!.fmt())
    }

    @Test fun `custom usdt amount converts at the reference price and floors`() {
        // 300 USDT / 60000 = 0.005
        assertEquals("0.005", planClose(rules, size, true, bd("60000"), null, bd("300"), false).qty!!.fmt())
        // 250 USDT / 60000 = 0.004166.. -> 0.004
        assertEquals("0.004", planClose(rules, size, true, bd("60000"), null, bd("250"), false).qty!!.fmt())
        // the limit price is the reference for limit closes: 300 / 50000 = 0.006
        assertEquals("0.006", planClose(rules, size, false, bd("50000"), null, bd("300"), false).qty!!.fmt())
    }

    @Test fun `amount above the position is rejected`() {
        val plan = planClose(rules, size, true, bd("60000"), null, bd("0.02"), true)
        assertNull(plan.qty)
        assertNotNull(plan.error)
        assertNull(planClose(rules, size, true, bd("60000"), null, bd("2000"), false).qty) // 2000 / 60000 = 0.0333
    }

    @Test fun `below min qty or min notional is rejected for partial closes only`() {
        assertNotNull(planClose(rules, size, true, bd("60000"), null, bd("0.0005"), true).error)
        // 0.001 * 60000 = 60 < 100 minNotional
        assertNotNull(planClose(rules, size, true, bd("60000"), null, bd("0.001"), true).error)
        // closing the whole (small) position is always allowed
        val small = bd("0.001")
        assertEquals("0.001", planClose(rules, small, true, bd("60000"), null, small, true).qty!!.fmt())
    }

    @Test fun `empty input is incomplete without an error and missing price blocks usdt`() {
        val empty = planClose(rules, size, true, bd("60000"), null, null, true)
        assertNull(empty.qty)
        assertNull(empty.error)
        assertNotNull(planClose(rules, size, false, null, null, bd("100"), false).error)
        assertFalse(planClose(null, size, true, null, null, bd("1"), true).error.isNullOrBlank())
    }

    @Test fun `resolveCloseQuantity throws a coded error above size`() {
        try {
            resolveCloseQuantity(rules, size, bd("0.5"), true, bd("60000"))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("QUANTITY_EXCEEDS_POSITION", e.code)
        }
    }
}
