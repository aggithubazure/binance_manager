package com.binancemanager.futures.binance

import com.binancemanager.futures.account.Credentials
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

class BinanceClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun client(clock: () -> Long = { 1_499_827_319_559L }, secret: String = "s".repeat(64)) = BinanceClient(
        OkHttpClient(),
        server.url("/").toString(),
        Credentials("k".repeat(64), secret),
        TimeSync(clock),
    )

    @Test fun `hmac matches the public Binance test vector`() {
        val secret = "NhqPtmdSJYdKjVHjA7PZj4Mge3R5YNiP1e3UZjInClVN65XAbvqqM6A7H5fATj0j"
        val payload = "symbol=LTCBTC&side=BUY&type=LIMIT&timeInForce=GTC&quantity=1&price=0.1&recvWindow=5000&timestamp=1499827319559"
        assertEquals("c8db56825ae71d6d79447849e617115f4a920fa2acdcab2b053c4b2838bd6b71", Signer.hmacSha256Hex(secret, payload))
    }

    @Test fun `signed url signs exactly the query that is sent`() {
        val secret = "NhqPtmdSJYdKjVHjA7PZj4Mge3R5YNiP1e3UZjInClVN65XAbvqqM6A7H5fATj0j"
        val url = client(secret = secret).signedUrl(
            "/fapi/v1/order",
            linkedMapOf("symbol" to "LTCBTC", "side" to "BUY", "type" to "LIMIT", "timeInForce" to "GTC", "quantity" to 1, "price" to "0.1", "skipped" to null),
        )
        val query = url.substringAfter("?").substringBefore("&signature=")
        val signature = url.substringAfter("&signature=")
        assertEquals("symbol=LTCBTC&side=BUY&type=LIMIT&timeInForce=GTC&quantity=1&price=0.1&recvWindow=5000&timestamp=1499827319559", query)
        assertEquals("c8db56825ae71d6d79447849e617115f4a920fa2acdcab2b053c4b2838bd6b71", signature)
    }

    @Test fun `params drop nulls and render BigDecimal and booleans plainly`() {
        val q = BinanceClient.encodeParams(linkedMapOf("a" to BigDecimal("1E-8"), "b" to true, "c" to null, "d" to "x y"))
        assertEquals("a=0.00000001&b=true&d=x%20y", q.replace("+", "%20"))
    }

    @Test fun `signed request sends api key header and signature`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"canTrade":true}"""))
        val body = client().account().obj()
        assertTrue(body.bool("canTrade"))
        val req = server.takeRequest()
        assertEquals("k".repeat(64), req.getHeader("X-MBX-APIKEY"))
        assertTrue(req.path!!.startsWith("/fapi/v2/account?"))
        assertNotNull(req.requestUrl!!.queryParameter("signature"))
        assertEquals("5000", req.requestUrl!!.queryParameter("recvWindow"))
    }

    @Test fun `timestamp error resyncs the clock once and retries`() = runBlocking {
        val seen = ArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            private var orderCalls = 0
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return when {
                    request.path!!.startsWith("/fapi/v1/time") -> MockResponse().setBody("""{"serverTime":1499827329559}""")
                    orderCalls++ == 0 -> MockResponse().setResponseCode(400).setBody("""{"code":-1021,"msg":"Timestamp for this request is outside of the recvWindow."}""")
                    else -> MockResponse().setBody("""{"orderId":1}""")
                }
            }
        }
        val result = client().newOrder(mapOf("symbol" to "BTCUSDT")).obj()
        assertEquals(1L, result.lng("orderId"))
        assertEquals(3, seen.size)
        val firstTs = seen[0].requestUrl!!.queryParameter("timestamp")!!.toLong()
        val retryTs = seen[2].requestUrl!!.queryParameter("timestamp")!!.toLong()
        assertEquals(1_499_827_319_559L, firstTs)
        assertEquals(firstTs + 10_000, retryTs)
    }

    @Test fun `api errors carry the Vietnamese translation and never leak the secret`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"code":-2019,"msg":"Margin is insufficient."}"""))
        try {
            client(secret = "TOPSECRETVALUE1234567890").newOrder(mapOf("symbol" to "BTCUSDT"))
            fail("expected exception")
        } catch (e: BinanceApiException) {
            assertEquals(-2019, e.code)
            assertTrue(e.userMessage.contains("Ký quỹ") || e.userMessage.contains("ký quỹ") || e.userMessage.contains("margin", ignoreCase = true))
            assertFalse(e.message!!.contains("TOPSECRET"))
        }
    }

    @Test fun `listen key request is not signed`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"listenKey":"abc123"}"""))
        assertEquals("abc123", client().createListenKey())
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertNull(req.requestUrl!!.queryParameter("signature"))
    }

    @Test fun `algo order endpoints use the documented paths and parameters`() = runBlocking {
        repeat(5) { server.enqueue(MockResponse().setBody("[]")) }
        val c = client()
        c.newAlgoOrder(mapOf("symbol" to "BTCUSDT", "side" to "SELL", "type" to "STOP_MARKET", "triggerPrice" to "60000", "closePosition" to true))
        c.openAlgoOrders("BTCUSDT")
        c.cancelAlgoOrder(42)
        c.cancelAllAlgoOpenOrders("BTCUSDT")
        c.getAlgoOrder(42)
        val reqs = (1..5).map { server.takeRequest() }
        assertEquals(listOf("POST", "GET", "DELETE", "DELETE", "GET"), reqs.map { it.method })
        assertEquals(
            listOf("/fapi/v1/algoOrder", "/fapi/v1/openAlgoOrders", "/fapi/v1/algoOrder", "/fapi/v1/algoOpenOrders", "/fapi/v1/algoOrder"),
            reqs.map { it.path!!.substringBefore("?") },
        )
        assertEquals("CONDITIONAL", reqs[0].requestUrl!!.queryParameter("algoType"))
        assertEquals("60000", reqs[0].requestUrl!!.queryParameter("triggerPrice"))
        assertEquals("42", reqs[2].requestUrl!!.queryParameter("algoId"))
        assertEquals("BTCUSDT", reqs[3].requestUrl!!.queryParameter("symbol"))
        assertTrue(reqs.all { it.requestUrl!!.queryParameter("signature") != null })
    }

    @Test fun `credentials toString is masked`() {
        val text = Credentials("vmPUabcdefghijklmnop8k9L", "supersecretsupersecret").toString()
        assertTrue(text.contains("vmPU...8k9L"))
        assertFalse(text.contains("supersecret"))
    }

    @Test fun `a key with an invisible character is a BinanceException not a crash`() {
        val bad = BinanceClient(OkHttpClient(), server.url("/").toString(), Credentials("k".repeat(30) + "\u200b", "s".repeat(64)), TimeSync { 1L })
        try {
            runBlocking { bad.account() }
            fail()
        } catch (e: BinanceException) {
            assertFalse(e.message!!.contains("kkkk"))
        }
        assertEquals(0, server.requestCount)
    }
}
