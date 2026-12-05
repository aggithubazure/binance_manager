package com.binancemanager.futures.domain

import com.binancemanager.futures.account.Credentials
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.audit.AuditRecord
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.ExchangeInfoRepository
import com.binancemanager.futures.binance.OrderValidationException
import com.binancemanager.futures.binance.RulesStore
import com.binancemanager.futures.binance.lng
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

/** An entry of GET /fapi/v1/openAlgoOrders as documented (orderType, triggerPrice, algoStatus...). */
private fun algoOrder(id: Long, type: String, side: String, closePosition: Boolean, trigger: String, ps: String = "BOTH", qty: String = "0.000") =
    """{"algoId":$id,"clientAlgoId":"c$id","algoType":"CONDITIONAL","orderType":"$type","symbol":"BTCUSDT","side":"$side","positionSide":"$ps",
    "timeInForce":"GTC","quantity":"$qty","algoStatus":"NEW","actualOrderId":"","actualPrice":"0.00000","triggerPrice":"$trigger","price":"0.000000",
    "workingType":"MARK_PRICE","closePosition":$closePosition,"priceProtect":false,"reduceOnly":false,"createTime":1,"updateTime":1,"triggerTime":0}"""

private val CONDITIONAL = setOf("STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET")

class FuturesServiceTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val audits = CopyOnWriteArrayList<AuditRecord>()
    private var positionRisk = riskRow("0.010", "BOTH")
    private var openOrders = "[" + order(13, "LIMIT", "BUY", false, price = "50000") + "]"
    private var openAlgoOrders = "[" + listOf(
        algoOrder(11, "TAKE_PROFIT_MARKET", "SELL", true, "70000"),
        algoOrder(12, "STOP_MARKET", "SELL", true, "60000"),
    ).joinToString(",") + "]"
    private var cancelResponse: () -> MockResponse = { MockResponse().setBody("""{"orderId":0,"status":"CANCELED"}""") }
    private var algoCancelResponse: () -> MockResponse = { MockResponse().setBody("""{"algoId":0,"clientAlgoId":"x","code":"200","msg":"success"}""") }
    private var placeStatus = "FILLED"
    private var getOrderStatus = "FILLED"
    private var algoPlaceResponse: ((RecordedRequest) -> MockResponse)? = null
    private val pendingStore = InMemoryPendingTpSlStore()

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
                        path == "/fapi/v1/openAlgoOrders" -> MockResponse().setBody(openAlgoOrders)
                        path == "/fapi/v1/algoOrder" && request.method == "DELETE" -> algoCancelResponse()
                        path == "/fapi/v1/algoOrder" && request.method == "GET" ->
                            MockResponse().setBody("""{"algoId":${request.requestUrl!!.queryParameter("algoId")},"symbol":"BTCUSDT","algoStatus":"${algoGetStatus}"}""")
                        path == "/fapi/v1/algoOrder" && request.method == "POST" -> algoPlaceResponse?.invoke(request) ?: MockResponse().setBody(
                            """{"algoId":${100 + requests.size},"clientAlgoId":"x","algoType":"CONDITIONAL","orderType":"${request.requestUrl!!.queryParameter("type")}",
                            "symbol":"BTCUSDT","side":"${request.requestUrl!!.queryParameter("side")}","algoStatus":"NEW","triggerPrice":"${request.requestUrl!!.queryParameter("triggerPrice")}",
                            "workingType":"MARK_PRICE","closePosition":${request.requestUrl!!.queryParameter("closePosition") == "true"},"createTime":1}""",
                        )
                        path == "/fapi/v1/algoOpenOrders" && request.method == "DELETE" -> MockResponse().setBody("""{"code":200,"msg":"The operation of cancel all open order is done."}""")
                        path == "/fapi/v1/allOpenOrders" && request.method == "DELETE" -> MockResponse().setBody("""{"code":200,"msg":"The operation of cancel all open order is done."}""")
                        path == "/fapi/v1/order" && request.method == "DELETE" -> cancelResponse()
                        path == "/fapi/v1/order" && request.method == "GET" ->
                            MockResponse().setBody("""{"orderId":${request.requestUrl!!.queryParameter("orderId")},"symbol":"BTCUSDT","status":"$getOrderStatus"}""")
                        // what Binance answers when a conditional type is sent to the old endpoint
                        path == "/fapi/v1/order" && request.method == "POST" && request.q("type") in CONDITIONAL ->
                            MockResponse().setResponseCode(400).setBody("""{"code":-4120,"msg":"Order type not supported for this endpoint. Please use the Algo Order API endpoints instead."}""")
                        path == "/fapi/v1/order" && request.method == "POST" ->
                            MockResponse().setBody("""{"orderId":${100 + requests.size},"symbol":"BTCUSDT","status":"$placeStatus"}""")
                        else -> MockResponse().setResponseCode(404).setBody("""{"code":-1,"msg":"unexpected $path"}""")
                    }
                }
            }
            start()
        }
    }

    private var algoGetStatus = "NEW"

    @After fun tearDown() = server.shutdown()

    private fun service(): FuturesService {
        val client = BinanceClient(OkHttpClient(), server.url("/").toString(), Credentials("k".repeat(40), "SECRETVALUE" + "x".repeat(30)), TimeSync { 1L })
        val store = object : RulesStore {
            override fun read(env: Env): String? = null
            override fun write(env: Env, value: String) = Unit
        }
        val rules = ExchangeInfoRepository({ client }, store)
        return FuturesService("acc1", "Test", Env.MAINNET, client, rules, AuditSink { audits += it }, { 1L }, pendingStore)
    }

    private fun mutating() = requests.filter { it.method != "GET" }
    private fun RecordedRequest.q(name: String) = requestUrl!!.queryParameter(name)

    @Test fun `replacing take profit cancels only the old TP then places the new one via the algo api`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("70000.07"))))
        val m = mutating()
        assertEquals(listOf("DELETE", "POST"), m.map { it.method })
        assertEquals("/fapi/v1/algoOrder", m[0].path!!.substringBefore("?"))
        assertEquals("11", m[0].q("algoId"))
        assertNull(m[0].q("orderId"))
        assertEquals("/fapi/v1/algoOrder", m[1].path!!.substringBefore("?"))
        assertEquals("CONDITIONAL", m[1].q("algoType"))
        assertEquals("TAKE_PROFIT_MARKET", m[1].q("type"))
        assertEquals("70000", m[1].q("triggerPrice").let { BigDecimal(it).stripTrailingZeros().toPlainString() })
        assertNull(m[1].q("stopPrice"))
        assertEquals("SELL", m[1].q("side"))
        assertEquals("true", m[1].q("closePosition"))
        assertEquals("MARK_PRICE", m[1].q("workingType"))
        assertNull(m[1].q("positionSide"))
        assertNull(m[1].q("quantity"))
        assertNull(m[1].q("newOrderRespType"))
    }

    @Test fun `open orders merge regular and algo orders with algoId and triggerPrice`() = runBlocking {
        val orders = service().openOrders("BTCUSDT")
        assertEquals(setOf(11L, 12L, 13L), orders.map { it.orderId }.toSet())
        val tp = orders.single { it.orderId == 11L }
        assertTrue(tp.isAlgo)
        assertEquals("TAKE_PROFIT_MARKET", tp.type)
        assertEquals(70000.0, tp.stopPrice, 0.0)
        assertTrue(tp.closePosition)
        assertFalse(orders.single { it.orderId == 13L }.isAlgo)
    }

    @Test fun `positions show tp and sl taken from algo orders`() = runBlocking {
        val p = service().positions("BTCUSDT").single()
        assertEquals(70000.0, p.takeProfit!!.stopPrice, 0.0)
        assertEquals(60000.0, p.stopLoss!!.stopPrice, 0.0)
        assertEquals(11L, p.takeProfit!!.orderId)
    }

    @Test fun `conditional order types are never sent to the legacy order endpoint`() = runBlocking {
        for (type in listOf("STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET")) {
            requests.clear()
            val limit = type == "STOP" || type == "TAKE_PROFIT"
            service().placeOrder(
                OrderRequest(
                    "BTCUSDT", "BUY", type, quantity = BigDecimal("0.01"), stopPrice = BigDecimal("66000"),
                    price = if (limit) BigDecimal("66100") else null, workingType = "MARK_PRICE",
                ),
            )
            val post = mutating().single()
            assertEquals(type, "/fapi/v1/algoOrder", post.path!!.substringBefore("?"))
            assertEquals(type, post.q("type"))
            assertEquals("66000", BigDecimal(post.q("triggerPrice")).stripTrailingZeros().toPlainString())
            assertNull(post.q("stopPrice"))
            assertEquals(if (limit) "GTC" else null, post.q("timeInForce"))
        }
    }

    @Test fun `trailing stop uses activatePrice and callbackRate on the algo api`() = runBlocking {
        service().placeOrder(
            OrderRequest(
                "BTCUSDT", "SELL", "TRAILING_STOP_MARKET", quantity = BigDecimal("0.01"), reduceOnly = true,
                activationPrice = BigDecimal("66000"), callbackRate = BigDecimal("1.5"),
            ),
        )
        val post = mutating().single()
        assertEquals("/fapi/v1/algoOrder", post.path!!.substringBefore("?"))
        assertEquals("CONDITIONAL", post.q("algoType"))
        assertEquals("66000", BigDecimal(post.q("activatePrice")).stripTrailingZeros().toPlainString())
        assertNull(post.q("activationPrice"))
        assertEquals("1.5", post.q("callbackRate"))
    }

    @Test fun `algo rejection is surfaced with the translated message`() = runBlocking {
        algoPlaceResponse = { MockResponse().setResponseCode(400).setBody("""{"code":-4045,"msg":"Reach max stop order limit."}""") }
        try {
            service().placeOrder(OrderRequest("BTCUSDT", "BUY", "STOP_MARKET", quantity = BigDecimal("0.01"), stopPrice = BigDecimal("66000")))
            fail()
        } catch (e: com.binancemanager.futures.binance.BinanceApiException) {
            assertEquals(-4045, e.code)
        }
    }

    @Test fun `cancelling an algo order uses algoId on the algo endpoint`() = runBlocking {
        service().cancelOrder("BTCUSDT", 11, isAlgo = true)
        val m = mutating().single()
        assertEquals("/fapi/v1/algoOrder", m.path!!.substringBefore("?"))
        assertEquals("DELETE", m.method)
        assertEquals("11", m.q("algoId"))
    }

    @Test fun `cancel all hits both the regular and the algo endpoints`() = runBlocking {
        service().cancelAllOrders("BTCUSDT")
        val paths = mutating().map { it.path!!.substringBefore("?") }
        assertEquals(listOf("/fapi/v1/allOpenOrders", "/fapi/v1/algoOpenOrders"), paths)
        assertTrue(mutating().all { it.q("symbol") == "BTCUSDT" })
    }

    @Test fun `bulk cancel covers symbols that only have algo orders`() = runBlocking {
        openOrders = "[]"
        val result = service().cancelAllOpenOrders()
        assertEquals(1, result.total)
        assertTrue(mutating().any { it.path!!.startsWith("/fapi/v1/algoOpenOrders") })
    }

    @Test fun `amending an algo order cancels it and places the new one`() = runBlocking {
        val svc = service()
        val o = svc.openOrders("BTCUSDT").single { it.orderId == 12L }
        svc.amendAlgoOrder(o, BigDecimal("59000.04"), null)
        val m = mutating()
        assertEquals(listOf("DELETE", "POST"), m.map { it.method })
        assertEquals("12", m[0].q("algoId"))
        assertEquals("STOP_MARKET", m[1].q("type"))
        assertEquals("59000", BigDecimal(m[1].q("triggerPrice")).stripTrailingZeros().toPlainString())
        assertEquals("true", m[1].q("closePosition"))
        assertNull(m[1].q("quantity"))
    }

    @Test fun `failed re-placement after an algo amend is reported and the old order restored`() = runBlocking {
        val svc = service()
        val o = svc.openOrders("BTCUSDT").single { it.orderId == 12L }
        var calls = 0
        algoPlaceResponse = {
            if (++calls == 1) MockResponse().setResponseCode(400).setBody("""{"code":-2021,"msg":"Order would immediately trigger."}""")
            else MockResponse().setBody("""{"algoId":900,"orderType":"STOP_MARKET","algoStatus":"NEW","triggerPrice":"60000"}""")
        }
        try {
            svc.amendAlgoOrder(o, BigDecimal("66000"), null)
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("AMEND_REPLACE_FAILED", e.code)
            assertTrue(e.message!!.contains("đặt lại lệnh mới thất bại"))
            assertTrue(e.message!!.contains("khôi phục") || e.message!!.contains("đặt lại như ban đầu"))
        }
        val posts = mutating().filter { it.method == "POST" }
        assertEquals(2, posts.size)
        assertEquals("60000", BigDecimal(posts[1].q("triggerPrice")).stripTrailingZeros().toPlainString())
    }

    @Test fun `pending tp and sl follow an amended algo entry order to its new id`() = runBlocking {
        val svc = service()
        val entry = parseOpenOrderForTest(500).copy(type = "STOP_MARKET", originalType = "STOP_MARKET", stopPrice = 66000.0, price = 0.0, isAlgo = true)
        svc.setOrderTpSl(entry, TpSlSpec(BigDecimal("70000")), null)
        val placed = svc.amendAlgoOrder(entry, BigDecimal("66500"), BigDecimal("0.01"))
        val saved = pendingStore.all("acc1").single()
        assertEquals(placed.lng("orderId"), saved.orderId)
    }

    @Test fun `pending tp and sl of an algo entry are applied when the algo order finishes`() = runBlocking {
        val svc = service()
        val entry = parseOpenOrderForTest(500).copy(type = "STOP_MARKET", originalType = "STOP_MARKET", stopPrice = 66000.0, price = 0.0, isAlgo = true)
        svc.setOrderTpSl(entry, TpSlSpec(BigDecimal("70000")), null)
        requests.clear()
        val outcome = svc.applyPendingTpSl("BTCUSDT", 500, "FINISHED")!!
        assertTrue(outcome.applied)
        assertTrue(mutating().any { it.method == "POST" && it.path!!.startsWith("/fapi/v1/algoOrder") && it.q("type") == "TAKE_PROFIT_MARKET" })
    }

    @Test fun `reconcile asks the algo api when an entry id is unknown to the order endpoint`() = runBlocking {
        val svc = service()
        val entry = parseOpenOrderForTest(500).copy(type = "STOP_MARKET", originalType = "STOP_MARKET", stopPrice = 66000.0, price = 0.0, isAlgo = true)
        svc.setOrderTpSl(entry, TpSlSpec(BigDecimal("70000")), null)
        server.dispatcher.let { d ->
            val inner = d
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path!!.startsWith("/fapi/v1/order") && request.method == "GET")
                        MockResponse().setResponseCode(400).setBody("""{"code":-2013,"msg":"Order does not exist."}""")
                    else inner.dispatch(request)
            }
        }
        algoGetStatus = "FINISHED"
        val results = svc.reconcilePendingTpSl(emptyList())
        assertEquals(listOf(true), results.map { it.applied })
    }

    @Test fun `cancel flags remove existing orders without placing new ones`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", cancelStopLoss = true))
        val m = mutating()
        assertEquals(listOf("DELETE"), m.map { it.method })
        assertEquals("12", m[0].q("algoId"))
    }

    @Test fun `limit orders are never cancelled by tpsl replacement`() = runBlocking {
        service().setPositionTpSl(TpSlRequest("BTCUSDT", takeProfit = TpSlSpec(BigDecimal("71000")), stopLoss = TpSlSpec(BigDecimal("59000"))))
        assertEquals(setOf("11", "12"), mutating().filter { it.method == "DELETE" }.map { it.q("algoId") }.toSet())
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
        algoCancelResponse = cancelResponse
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

    @Test fun `custom close quantity is floored to step and sent reduce-only`() = runBlocking {
        service().closePosition(ClosePositionRequest("BTCUSDT", quantity = BigDecimal("0.0049")))
        val close = mutating().single()
        assertEquals("SELL", close.q("side"))
        assertEquals("0.004", close.q("quantity"))
        assertEquals("true", close.q("reduceOnly"))
    }

    @Test fun `custom close quantity above the position is rejected before any order`() = runBlocking {
        try {
            service().closePosition(ClosePositionRequest("BTCUSDT", quantity = BigDecimal("0.011")))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("QUANTITY_EXCEEDS_POSITION", e.code)
        }
        assertTrue(mutating().isEmpty())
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
        assertFalse(result.tpSlDeferred)
    }

    private fun pendingLimitOrder(tp: String? = "70000", sl: String? = "60000") = OrderRequest(
        "BTCUSDT", "BUY", "LIMIT", quantity = BigDecimal("0.01"), price = BigDecimal("65000"),
        takeProfit = tp?.let { TpSlSpec(BigDecimal(it)) }, stopLoss = sl?.let { TpSlSpec(BigDecimal(it)) },
    )

    @Test fun `unfilled limit order keeps tp and sl locally instead of sending closePosition orders`() = runBlocking {
        placeStatus = "NEW"
        val result = service().placeOrder(pendingLimitOrder())
        assertTrue(result.tpSlDeferred)
        assertEquals(listOf("LIMIT"), mutating().map { it.q("type") })
        val saved = pendingStore.all("acc1").single()
        assertEquals("70000", saved.takeProfit)
        assertEquals("60000", saved.stopLoss)
        assertEquals(result.order["orderId"].toString().toLong(), saved.orderId)
    }

    @Test fun `wrong side tp on a limit order is rejected before the order is sent`() = runBlocking {
        placeStatus = "NEW"
        try {
            service().placeOrder(pendingLimitOrder(tp = "60000", sl = null))
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("INVALID_TPSL_PRICE", e.code)
        }
        assertTrue(mutating().isEmpty())
        assertTrue(pendingStore.all("acc1").isEmpty())
    }

    @Test fun `stop market entry may carry tp and sl`() = runBlocking {
        placeStatus = "NEW"
        val result = service().placeOrder(
            OrderRequest("BTCUSDT", "BUY", "STOP_MARKET", quantity = BigDecimal("0.01"), stopPrice = BigDecimal("66000"), takeProfit = TpSlSpec(BigDecimal("70000"))),
        )
        assertTrue(result.tpSlDeferred)
        assertEquals("70000", pendingStore.all("acc1").single().takeProfit)
    }

    @Test fun `pending tp and sl are placed as closePosition orders once the entry fills`() = runBlocking {
        placeStatus = "NEW"
        val svc = service()
        val orderId = svc.placeOrder(pendingLimitOrder()).order["orderId"].toString().toLong()
        requests.clear()

        assertNull(svc.applyPendingTpSl("BTCUSDT", orderId, "NEW"))
        assertTrue(mutating().isEmpty())

        val outcome = svc.applyPendingTpSl("BTCUSDT", orderId, "FILLED")!!
        assertTrue(outcome.applied)
        val posts = mutating().filter { it.method == "POST" }
        assertEquals(setOf("TAKE_PROFIT_MARKET", "STOP_MARKET"), posts.map { it.q("type") }.toSet())
        assertTrue(posts.all { it.q("closePosition") == "true" && it.q("side") == "SELL" && it.q("workingType") == "MARK_PRICE" })
        assertTrue(pendingStore.all("acc1").isEmpty())
    }

    @Test fun `pending tp and sl are dropped when the entry order is cancelled`() = runBlocking {
        placeStatus = "NEW"
        val svc = service()
        val orderId = svc.placeOrder(pendingLimitOrder()).order["orderId"].toString().toLong()
        requests.clear()
        assertNull(svc.applyPendingTpSl("BTCUSDT", orderId, "CANCELED"))
        assertTrue(pendingStore.all("acc1").isEmpty())
        assertTrue(mutating().isEmpty())
    }

    @Test fun `reconcile places tp and sl for entries that filled while the app was away`() = runBlocking {
        placeStatus = "NEW"
        val svc = service()
        val orderId = svc.placeOrder(pendingLimitOrder(sl = null)).order["orderId"].toString().toLong()
        requests.clear()
        getOrderStatus = "FILLED"
        val results = svc.reconcilePendingTpSl(emptyList())
        assertEquals(listOf(true), results.map { it.applied })
        assertEquals(orderId, results.single().orderId)
        assertTrue(mutating().any { it.method == "POST" && it.q("type") == "TAKE_PROFIT_MARKET" })
    }

    @Test fun `reconcile keeps pending while the entry is still open and drops it when cancelled`() = runBlocking {
        placeStatus = "NEW"
        val svc = service()
        val orderId = svc.placeOrder(pendingLimitOrder()).order["orderId"].toString().toLong()
        val live = parseOpenOrderForTest(orderId)
        assertTrue(svc.reconcilePendingTpSl(listOf(live)).isEmpty())
        assertEquals(1, pendingStore.all("acc1").size)
        getOrderStatus = "CANCELED"
        svc.reconcilePendingTpSl(emptyList())
        assertTrue(pendingStore.all("acc1").isEmpty())
    }

    private fun parseOpenOrderForTest(id: Long) = OpenOrder(
        id, null, "BTCUSDT", "BUY", "LIMIT", "LIMIT", "GTC", "NEW", 0.01, 0.0, 65000.0, 0.0, 0.0,
        reduceOnly = false, closePosition = false, positionSide = "BOTH", workingType = null, activationPrice = null, callbackRate = null, updateTime = 1,
    )

    @Test fun `tp and sl of an existing unfilled order can be set validated and cleared`() = runBlocking {
        val svc = service()
        val o = parseOpenOrderForTest(777)
        try {
            svc.setOrderTpSl(o, TpSlSpec(BigDecimal("64000")), null)
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("INVALID_TPSL_PRICE", e.code)
        }
        svc.setOrderTpSl(o, TpSlSpec(BigDecimal("70000.07")), TpSlSpec(BigDecimal("60000")))
        val saved = pendingStore.all("acc1").single()
        assertEquals(777L, saved.orderId)
        assertEquals("70000", BigDecimal(saved.takeProfit!!).stripTrailingZeros().toPlainString())
        svc.setOrderTpSl(o, null, null)
        assertTrue(pendingStore.all("acc1").isEmpty())
        assertTrue(mutating().isEmpty())
    }

    @Test fun `reduce only and closing orders cannot get tp or sl`() = runBlocking {
        try {
            service().setOrderTpSl(parseOpenOrderForTest(1).copy(reduceOnly = true), TpSlSpec(BigDecimal("70000")), null)
            fail()
        } catch (e: OrderValidationException) {
            assertEquals("INVALID_REQUEST", e.code)
        }
    }

    @Test fun `cancelling an order also removes its pending tp and sl`() = runBlocking {
        placeStatus = "NEW"
        val svc = service()
        val orderId = svc.placeOrder(pendingLimitOrder()).order["orderId"].toString().toLong()
        svc.cancelOrder("BTCUSDT", orderId)
        assertTrue(pendingStore.all("acc1").isEmpty())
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
