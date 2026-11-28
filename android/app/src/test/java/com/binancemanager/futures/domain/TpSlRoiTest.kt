package com.binancemanager.futures.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class TpSlRoiTest {
    private fun price(isLong: Boolean, kind: TpSlKind, roi: String, lev: Int, entry: String = "100") =
        tpSlPriceFromRoi(isLong, kind, BigDecimal(entry), BigDecimal(roi), lev)?.stripTrailingZeros()?.toPlainString()

    @Test fun `long take profit is above entry and long stop loss below`() {
        assertEquals("110", price(true, TpSlKind.TAKE_PROFIT, "50", 5))
        assertEquals("90", price(true, TpSlKind.STOP_LOSS, "50", 5))
    }

    @Test fun `short take profit is below entry and short stop loss above`() {
        assertEquals("90", price(false, TpSlKind.TAKE_PROFIT, "50", 5))
        assertEquals("110", price(false, TpSlKind.STOP_LOSS, "50", 5))
    }

    @Test fun `roi is measured on margin so leverage scales the price move`() {
        assertEquals("101", price(true, TpSlKind.TAKE_PROFIT, "10", 10))
        assertEquals("110", price(true, TpSlKind.TAKE_PROFIT, "10", 1))
    }

    @Test fun `converted prices pass the direction validation`() {
        val entry = BigDecimal("65000")
        for (long in listOf(true, false)) {
            for (kind in TpSlKind.values()) {
                val p = tpSlPriceFromRoi(long, kind, entry, BigDecimal("20"), 10)!!
                validateTpSlDirection(long, kind, p, entry, "giá vào")
            }
        }
    }

    @Test fun `invalid roi input gives no price`() {
        assertNull(price(true, TpSlKind.STOP_LOSS, "0", 10))
        assertNull(price(true, TpSlKind.STOP_LOSS, "-5", 10))
        assertNull(price(true, TpSlKind.STOP_LOSS, "5", 0))
        // a long loses everything at -100% ROI on 1x leverage, so a price <= 0 is refused
        assertNull(price(true, TpSlKind.STOP_LOSS, "100", 1))
    }

    @Test fun `only opening orders qualify for tp and sl`() {
        assertTrue(isOpeningOrder("BUY", "BOTH", reduceOnly = false, closePosition = false))
        assertTrue(isOpeningOrder("SELL", "SHORT", reduceOnly = false, closePosition = false))
        assertEquals(false, isOpeningOrder("SELL", "LONG", reduceOnly = false, closePosition = false))
        assertEquals(false, isOpeningOrder("BUY", "BOTH", reduceOnly = true, closePosition = false))
        assertEquals(false, isOpeningOrder("SELL", "BOTH", reduceOnly = false, closePosition = true))
    }
}
