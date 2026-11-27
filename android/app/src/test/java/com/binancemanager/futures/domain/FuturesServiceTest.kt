package com.binancemanager.futures.domain

import com.binancemanager.futures.account.Credentials
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.audit.AuditRecord
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.RulesStore
import com.binancemanager.futures.binance.TimeSync
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList

private const val EXCHANGE_INFO = """{"symbols":[{"symbol":"BTCUSDT","status":"TRADING","contractType":"PERPETUAL","baseAsset":"BTC","quoteAsset":"USDT",
"pricePrecision":2,"quantityPrecision":3,"filters":[
{"filterType":"PRICE_FILTER","tickSize":"0.10","minPrice":"0.10","maxPrice":"1000000"},
{"filterType":"LOT_SIZE","stepSize":"0.001","minQty":"0.001","maxQty":"1000"},
{"filterType":"MARKET_LOT_SIZE","stepSize":"0.001","minQty":"0.001","maxQty":"120"},
{"filterType":"MIN_NOTIONAL","notional":"100"}]}]}"""

private fun order(id: Long, type: String, side: String, closePosition: Boolean, stop: String = "0", price: String = "0", ps: String = "BOTH") =
    """{"orderId":$id,"symbol":"BTCUSDT","side":"$side","type":"$type","origType":"$type","status":"NEW","origQty":"0.01","executedQty":"0",
    "price":"$price","avgPrice":"0","stopPrice":"$stop","reduceOnly":false,"closePosition":$closePosition,"positionSide":"$ps","workingType":"MARK_PRICE","updateTime":1}"""

class FuturesServiceTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val audits = CopyOnWriteArrayList<AuditRecord>()
    private var positionRisk = riskRow("0.010", "BOTH")
    private var openOrders = "[" + listOf(
        order(11, "TAKE_PROFIT_MARKET", "SELL", true, "70000"),
        order(12, "STOP_MARKET", "SELL", true, "60000"),
        order(13, "LIMIT", "BUY", false, price = "50000"),
    ).joinToString(",") + "]"
    private var cancelResponse: () -> MockResponse = { MockResponse().setBody("""{"orderId":0,"status":"CANCELED"}""") }

    private fun riskRow(amt: String, ps: String) =
        """[{"symbol":"BTCUSDT","positionAmt":"$amt","entryPrice":"64000","markPrice":"65000","liquidationPrice":"50000","leverage":"10",
        "marginType":"cross","unRealizedProfit":"10","notional":"650","isolatedMargin":"0","positionSide":"$ps"}]"""

    @Before fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    val path = request.path!!.substringBefore("?")
                    return when {
                        path == "/fapi/v1/exchangeInfo" -> MockResponse().setBody(EXCHANGE_INFO)
                        path == "/fapi/v1/premiumIndex" -> MockResponse().setBody("""{"symbol":"BTCUSDT","markPrice":"65000.00"}""")
                        path == "/fapi/v2/positionRisk" -> MockResponse().setBody(positionRisk)
                        path == "/fapi/v1/openOrders" -> MockResponse().setBody(openOrders)
                        path == "/fapi/v1/order" && request.method == "DELETE" -> cancelResponse()
                        path == "/fapi/v1/order" && request.method == "POST" ->
                            MockResponse().setBody("""{"orderId":${100 + requests.size},"symbol":"BTCUSDT","status":"NEW"}""")
                        else -> MockResponse().setResponseCode(404).setBody("""{"code":-1,"msg":"unexpected $path"}""")
                    }
                }
            }
            start()
        }
    }

    @After fun tearDown() = server.shutdown()

    private fun service(): FuturesService {
        val client = BinanceClient(OkHttpClient(), server.url("/").toString(), Credentials("k".repeat(40), "SECRETVALUE" + "x".repeat(30)), TimeSync { 1L })
        val store = object : RulesStore {
            override fun read(env: Env): String? = null
            override fun write(env: Env, value: String) = Unit
        }
        val rules = ExchangeInfoRepository({ client }, store)
        return FuturesService("acc1", "Test", Env.MAINNET, client, rules, AuditSink { audits += it }, { 1L })
    }

    private fun mutating() = requests.filter { it.method != "GET" }
    private fun RecordedRequest.q(name: String) = requestUrl!!.queryParameter(name)

    @Test fun `replacing take profit cancels only the old TP then places the new one`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("70000.07"))))
        val m = mutating()
        assertEquals(listOf("DELETE", "POST"), m.map { it.method })
        assertEquals("11", m[0].q("orderId"))
        assertEquals("TAKE_PROFIT_MARKET", m[1].q("type"))
        assertEquals("70000", m[1].q("stopPrice").let { BigDecimal(it).stripTrailingZeros().toPlainString() })
        assertEquals("SELL", m[1].q("side"))
        assertEquals("true", m[1].q("closePosition"))
        assertNull(m[1].q("positionSide"))
        assertNull(m[1].q("quantity"))
    }

    @Test fun `cancel flags remove existing orders without placing new ones`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", cancelStopLoss = true))
        val m = mutating()
        assertEquals(listOf("DELETE"), m.map { it.method })
        assertEquals("12", m[0].q("orderId"))
    }

    @Test fun `limit orders are never cancelled by tpsl replacement`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("71000")), stopLoss = TpSlSpec(BigDecimal("59000"))))
        assertEquals(setOf("11", "12"), mutating().filter { it.method == "DELETE" }.map { it.q("orderId") }.toSet())
    }

    @Test fun `wrong side take profit is rejected before anything is cancelled`() = runBlocking {
        try {
            service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("60000"))))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("INVALID_TPSL_PRICE", e.code)
        }
        assertTrue(mutating().isEmpty())
    }

    @Test fun `already gone cancel errors are ignored`() = runBlocking {
        cancelResponse = { MockResponse().setResponseCode(400).setBody("""{"code":-2011,"msg":"Unknown order sent."}""") }
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("71000"))))
        assertEquals(listOf("DELETE", "POST"), mutating().map { it.method })
    }

    @Test fun `hedge positions send positionSide and one-way close uses reduceOnly`() = runBlocking {
        service().closePosition(ClosePositionRequest("BTCUSDT", percent = BigDecimal(50)))
        val close = mutating().single()
        assertEquals("SELL", close.q("side"))
        assertEquals("MARKET", close.q("type"))
        assertEquals("0.005", close.q("quantity"))
        assertEquals("true", close.q("reduceOnly"))
        assertNull(close.q("positionSide"))

        requests.clear()
        positionRisk = riskRow("-0.020", "SHORT")
        service().closePosition(ClosePositionRequest("BTCUSDT", positionSide = "SHORT"))
        val hedge = mutating().single()
        assertEquals("BUY", hedge.q("side"))
        assertEquals("0.02", hedge.q("quantity"))
        assertNull(hedge.q("reduceOnly"))
        assertEquals("SHORT", hedge.q("positionSide"))
    }

    @Test fun `usdt amount is converted to a floored coin quantity and price to tick`() = runBlocking {
        val result = service().placeOrder(
            OrderRequest("BTCUSDT", "BUY", "LIMIT", quoteAmount = BigDecimal("1000"), price = BigDecimal("65000.19")),
        )
        val post = mutating().single()
        assertEquals("0.015", post.q("quantity"))
        assertEquals("65000.1", post.q("price"))
        assertEquals("GTC", post.q("timeInForce"))
        assertEquals(BigDecimal("0.015"), result.quantity)
    }

    @Test fun `order below min notional is rejected locally`() = runBlocking {
        try {
            service().placeOrder(OrderRequest("BTCUSDT", "BUY", "LIMIT", quantity = BigDecimal("0.001"), price = BigDecimal("65000")))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("NOTIONAL_TOO_LOW", e.code)
        }
        assertTrue(mutating().isEmpty())
    }

    @Test fun `attached tp and sl are placed as closePosition orders on the closing side`() = runBlocking {
        val result = service().placeOrder(
            OrderRequest(
                "BTCUSDT", "BUY", "MARKET", quantity = BigDecimal("0.01"),
                takeProfit = TpSlSpec(BigDecimal("70000")), stopLoss = TpSlSpec(BigDecimal("60000")),
            ),
        )
        val posts = mutating()
        assertEquals(listOf("MARKET", "TAKE_PROFIT_MARKET", "STOP_MARKET"), posts.map { it.q("type") })
        assertEquals(listOf("SELL", "SELL"), posts.drop(1).map { it.q("side") })
        assertTrue(posts.drop(1).all { it.q("closePosition") == "true" })
        assertEquals(null, result.takeProfitError)
    }

    @Test fun `audit log records the action and never the credentials`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("71000"))))
        assertEquals("POSITION_TPSL", audits.single().action)
        assertEquals("success", audits.single().status)
        val text = audits.joinToString { it.payload.toString() + it.error }
        assertFalse(text.contains("SECRETVALUE"))
        assertFalse(text.contains("signature"))
    }

    @Test fun `failed orders are audited with the translated error`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(400).setBody("""{"code":-2019,"msg":"Margin is insufficient."}""")
        }
        try {
            service().cancelOrder("BTCUSDT", 5)
            fail()
        } catch (_: Exception) {
        }
        assertEquals("failed", audits.single().status)
    }
}
