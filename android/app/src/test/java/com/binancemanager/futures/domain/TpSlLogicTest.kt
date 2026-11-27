package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.OrderValidationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal
import java.time.ZoneOffset

class TpSlLogicTest {
    @Test fun `long TP must be above and SL below the mark`() {
        validateTpSlDirection(true, TpSlKind.TAKE_PROFIT, BigDecimal("70000"), BigDecimal("65000"), "mark")
        validateTpSlDirection(true, TpSlKind.STOP_LOSS, BigDecimal("60000"), BigDecimal("65000"), "mark")
        assertRejected { validateTpSlDirection(true, TpSlKind.TAKE_PROFIT, BigDecimal("65000"), BigDecimal("65000"), "mark") }
        assertRejected { validateTpSlDirection(true, TpSlKind.STOP_LOSS, BigDecimal("66000"), BigDecimal("65000"), "mark") }
    }

    @Test fun `short is the mirror image`() {
        validateTpSlDirection(false, TpSlKind.TAKE_PROFIT, BigDecimal("60000"), BigDecimal("65000"), "mark")
        validateTpSlDirection(false, TpSlKind.STOP_LOSS, BigDecimal("70000"), BigDecimal("65000"), "mark")
        assertRejected { validateTpSlDirection(false, TpSlKind.TAKE_PROFIT, BigDecimal("66000"), BigDecimal("65000"), "mark") }
        assertRejected { validateTpSlDirection(false, TpSlKind.STOP_LOSS, BigDecimal("64000"), BigDecimal("65000"), "mark") }
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("expected rejection")
        } catch (e: OrderValidationException) {
            assertEquals("INVALID_TPSL_PRICE", e.code)
        }
    }

    private fun o(id: Long, type: String, close: Boolean, ps: String = "BOTH", symbol: String = "BTCUSDT") = OpenOrder(
        id, null, symbol, "SELL", type, type, null, "NEW", 0.0, 0.0, 0.0, 0.0, 1.0, false, close, ps, null, null, null, 0,
    )

    @Test fun `replacement targets only matching closePosition orders of the same symbol and side`() {
        val existing = listOf(
            o(1, TP_TYPE, true),
            o(2, SL_TYPE, true),
            o(3, TP_TYPE, false), // regular conditional order with quantity: keep
            o(4, TP_TYPE, true, symbol = "ETHUSDT"),
            o(5, TP_TYPE, true, ps = "LONG"),
        )
        assertEquals(listOf(1L), ordersToReplace(existing, "BTCUSDT", "BOTH", setOf(TpSlKind.TAKE_PROFIT)).map { it.orderId })
        assertEquals(listOf(1L, 2L), ordersToReplace(existing, "BTCUSDT", "BOTH", setOf(TpSlKind.TAKE_PROFIT, TpSlKind.STOP_LOSS)).map { it.orderId })
        assertEquals(listOf(5L), ordersToReplace(existing, "BTCUSDT", "LONG", setOf(TpSlKind.TAKE_PROFIT)).map { it.orderId })
    }

    @Test fun `conditional params omit positionSide in one-way mode`() {
        val p = closeConditionalParams("BTCUSDT", "SELL", "BOTH", TpSlKind.STOP_LOSS, BigDecimal("60000"), "MARK_PRICE", null)
        assertNull(p["positionSide"])
        assertEquals(SL_TYPE, p["type"])
        assertEquals(true, p["closePosition"])
        assertEquals("LONG", closeConditionalParams("BTCUSDT", "SELL", "LONG", TpSlKind.STOP_LOSS, BigDecimal.ONE, "MARK_PRICE", null)["positionSide"])
    }
}

class PnlTest {
    private fun row(timeMs: Long, income: String) = Json.parseToJsonElement("""{"time":$timeMs,"income":"$income"}""") as JsonObject

    @Test fun `income is bucketed by local day and zero filled`() {
        val now = java.time.LocalDate.of(2025, 1, 10).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val day9 = java.time.LocalDate.of(2025, 1, 9).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val day10 = now
        val hist = buildPnlHistory(
            mapOf(
                INCOME_REALIZED to listOf(row(day9, "10.5"), row(day10, "-4"), row(day10, "1")),
                INCOME_FUNDING to listOf(row(day9, "-0.5")),
                INCOME_COMMISSION to listOf(row(day10, "-0.25")),
            ),
            days = 3, tzOffsetMinutes = 0, nowMs = now,
        )
        assertEquals(listOf("2025-01-08", "2025-01-09", "2025-01-10"), hist.days.map { it.date })
        assertEquals(0.0, hist.days[0].net, 1e-9)
        assertEquals(10.0, hist.days[1].net, 1e-9)
        assertEquals(-3.25, hist.days[2].net, 1e-9)
        assertEquals(6.75, hist.days[2].cumulative, 1e-9)
        assertEquals(3, hist.totals.trades)
        assertEquals(1, hist.totals.profitableDays)
        assertEquals(1, hist.totals.losingDays)
        assertEquals(6.75, hist.totals.net, 1e-9)
    }

    @Test fun `timezone offset moves late-evening trades to the next local day`() {
        val now = java.time.LocalDate.of(2025, 1, 10).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val late = java.time.LocalDate.of(2025, 1, 9).atTime(20, 0).toInstant(ZoneOffset.UTC).toEpochMilli() // 03:00 on the 10th at UTC+7
        val hist = buildPnlHistory(mapOf(INCOME_REALIZED to listOf(row(late, "5"))), 2, 420, now)
        assertEquals("2025-01-10", hist.days.last().date)
        assertEquals(5.0, hist.days.last().net, 1e-9)
        assertTrue(hist.days.first().net == 0.0)
    }
}
