package com.binancemanager.futures.binance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal

fun testRules(
    symbol: String = "BTCUSDT",
    tick: String = "0.10",
    step: String = "0.001",
    minQty: String = "0.001",
    minNotional: String = "100",
) = SymbolRules(
    symbol, "TRADING", "PERPETUAL", symbol.removeSuffix("USDT"), "USDT", 2, 3,
    BigDecimal(tick), BigDecimal("0.10"), BigDecimal("1000000"),
    BigDecimal(step), BigDecimal(minQty), BigDecimal("1000"),
    BigDecimal(step), BigDecimal(minQty), BigDecimal("120"),
    BigDecimal(minNotional),
)

class RulesTest {
    private val rules = testRules()

    @Test fun `price is floored to tick size`() {
        assertEquals(BigDecimal("65000.10"), normalizePrice(rules, BigDecimal("65000.19")).setScale(2))
        assertEquals("65000", normalizePrice(testRules(tick = "1"), BigDecimal("65000.99")).fmt())
    }

    @Test fun `quantity is floored never rounded up`() {
        assertEquals("0.012", normalizeQuantity(rules, BigDecimal("0.0129999")).fmt())
        assertEquals("0.123", normalizeQuantity(rules, BigDecimal("0.1239999")).fmt())
    }

    @Test fun `floating point noise does not change the result`() {
        assertEquals("0.3", roundDown(BigDecimal("0.3"), BigDecimal("0.1")).fmt())
        assertEquals("1.1", roundDown(BigDecimal("1.1"), BigDecimal("0.1")).fmt())
    }

    @Test fun `quantity below minQty is rejected with Vietnamese message`() {
        try {
            normalizeQuantity(rules, BigDecimal("0.0004"))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("QUANTITY_TOO_LOW", e.code)
            assertTrue(e.message!!.contains("tối thiểu"))
        }
    }

    @Test fun `min notional is enforced`() {
        checkMinNotional(rules, BigDecimal("65000"), BigDecimal("0.002"))
        try {
            checkMinNotional(rules, BigDecimal("65000"), BigDecimal("0.001"))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("NOTIONAL_TOO_LOW", e.code)
        }
    }

    @Test fun `usdt to coin conversion floors to step`() {
        // 1000 USDT @ 65000 = 0.015384615... -> 0.015
        assertEquals("0.015", quoteToQuantity(rules, BigDecimal("1000"), BigDecimal("65000")).fmt())
        assertEquals("1000", quoteToQuantity(testRules("DOGEUSDT", "0.00001", "1", "1", "5"), BigDecimal("100"), BigDecimal("0.1")).fmt())
    }

    @Test fun `coin to usdt conversion is exact`() {
        assertEquals("975", quantityToQuote(BigDecimal("0.015"), BigDecimal("65000")).fmt())
    }

    @Test fun `non positive inputs are rejected`() {
        for (block in listOf<() -> Unit>(
            { normalizePrice(rules, BigDecimal.ZERO) },
            { normalizeQuantity(rules, BigDecimal("-1")) },
            { quoteToQuantity(rules, BigDecimal.ZERO, BigDecimal.ONE) },
        )) {
            try {
                block()
                fail()
            } catch (_: OrderValidationException) {
            }
        }
    }

    @Test fun `fmt never uses scientific notation`() {
        assertEquals("0.00000001", BigDecimal("1E-8").fmt())
        assertEquals("100", BigDecimal("1E+2").fmt())
    }

    @Test fun `rules are parsed from exchangeInfo filters`() {
        val raw = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"symbol":"ETHUSDT","status":"TRADING","contractType":"PERPETUAL","baseAsset":"ETH","quoteAsset":"USDT",
            "pricePrecision":2,"quantityPrecision":3,"filters":[
            {"filterType":"PRICE_FILTER","tickSize":"0.01","minPrice":"0.01","maxPrice":"100000"},
            {"filterType":"LOT_SIZE","stepSize":"0.001","minQty":"0.001","maxQty":"10000"},
            {"filterType":"MARKET_LOT_SIZE","stepSize":"0.001","minQty":"0.001","maxQty":"500"},
            {"filterType":"MIN_NOTIONAL","notional":"20"}]}""",
        ).obj()
        val r = SymbolRules.fromBinance(raw)
        assertEquals("0.01", r.tickSize.fmt())
        assertEquals("500", r.marketMaxQty.fmt())
        assertEquals("20", r.minNotional.fmt())
        assertTrue(r.isTradingUsdtPerp)
        assertEquals(2, r.priceDecimals)
    }
}
