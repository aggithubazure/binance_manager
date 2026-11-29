package com.binancemanager.futures.ws

import com.binancemanager.futures.account.Credentials
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.binance.BinanceClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class NormalizeTest {
    private fun obj(text: String) = Json.parseToJsonElement(text)

    @Test fun `mark price array frame is normalized`() {
        val marks = normalizeMarkPrices(
            obj(
                """[{"e":"markPriceUpdate","E":1562305380000,"s":"BTCUSDT","p":"11794.15","i":"11784.62","P":"11784.25","r":"0.00038167","T":1562306400000},
                {"e":"other","s":"X"}]""",
            ),
        )
        assertEquals(1, marks.size)
        assertEquals("BTCUSDT", marks[0].symbol)
        assertEquals(11794.15, marks[0].mark, 1e-9)
        assertEquals(0.00038167, marks[0].fundingRate, 1e-12)
        assertEquals(1562306400000L, marks[0].nextFundingTime)
    }

    @Test fun `ACCOUNT_UPDATE is normalized`() {
        val ev = normalizeUserEvent(
            obj(
                """{"e":"ACCOUNT_UPDATE","E":1564745798939,"T":1564745798938,"a":{"m":"ORDER",
                "B":[{"a":"USDT","wb":"122624.12345678","cw":"100.12345678","bc":"50.12345678"}],
                "P":[{"s":"BTCUSDT","pa":"-0.089","ep":"19700.03933","cr":"-1.0","up":"1.2","mt":"isolated","iw":"23.12345678","ps":"BOTH"}]}}""",
            ),
        ) as AccountUpdate
        assertEquals("ORDER", ev.reason)
        assertEquals("USDT", ev.balances.single().asset)
        assertEquals(122624.12345678, ev.balances.single().walletBalance, 1e-9)
        val p = ev.positions.single()
        assertEquals(-0.089, p.positionAmt, 1e-9)
        assertEquals("ISOLATED", p.marginType)
        assertEquals("BOTH", p.positionSide)
    }

    @Test fun `ORDER_TRADE_UPDATE is normalized`() {
        val ev = normalizeUserEvent(
            obj(
                """{"e":"ORDER_TRADE_UPDATE","E":1568879465651,"T":1568879465650,"o":{"s":"BTCUSDT","c":"abc","S":"SELL","o":"TRAILING_STOP_MARKET",
                "f":"GTC","q":"0.001","p":"0","ap":"0","sp":"7103.04","x":"NEW","X":"NEW","i":8886774,"l":"0","z":"0","L":"0","n":"0","T":1568879465650,
                "wt":"CONTRACT_PRICE","ot":"TRAILING_STOP_MARKET","ps":"LONG","cp":false,"AP":"7476.89","cr":"5.0","rp":"0","R":true}}""",
            ),
        ) as OrderUpdate
        assertEquals("NEW", ev.executionType)
        assertEquals(8886774L, ev.order.orderId)
        assertEquals("TRAILING_STOP_MARKET", ev.order.type)
        assertEquals(7103.04, ev.order.stopPrice, 1e-9)
        assertEquals("LONG", ev.order.positionSide)
        assertEquals(7476.89, ev.order.activationPrice!!, 1e-9)
        assertEquals(5.0, ev.order.callbackRate!!, 1e-9)
        assertTrue(ev.order.reduceOnly)
        assertTrue("NEW" !in TERMINAL_ORDER_STATUSES)
        assertTrue("FILLED" in TERMINAL_ORDER_STATUSES)
    }

    @Test fun `ALGO_UPDATE is normalized into an algo order`() {
        val ev = normalizeUserEvent(
            obj(
                """{"e":"ALGO_UPDATE","T":1750515742297,"E":1750515742303,"o":{"caid":"Q5xaq5EGKgXXa0fD7fs0Ip","aid":2148719,"at":"CONDITIONAL",
                "o":"TAKE_PROFIT","s":"BNBUSDT","S":"SELL","ps":"BOTH","f":"GTD","q":"0.01","X":"TRIGGERED","ai":"","ap":"0.00000","aq":"0.00",
                "tp":"750","p":"750","V":"EXPIRE_MAKER","wt":"CONTRACT_PRICE","pP":false,"cp":false,"pr":false,"tt":0,"gtd":1750914000000,"rm":"Reduce Only reject"}}""",
            ),
        ) as AlgoUpdate
        assertEquals(2148719L, ev.order.orderId)
        assertTrue(ev.order.isAlgo)
        assertEquals("TAKE_PROFIT", ev.order.type)
        assertEquals("TRIGGERED", ev.order.status)
        assertEquals(750.0, ev.order.stopPrice, 1e-9)
        assertEquals("BNBUSDT", ev.order.symbol)
        assertEquals("Reduce Only reject", ev.failureReason)
    }

    @Test fun `leverage config update and unknown events`() {
        val lev = normalizeUserEvent(obj("""{"e":"ACCOUNT_CONFIG_UPDATE","E":1,"ac":{"s":"BTCUSDT","l":25}}""")) as LeverageUpdate
        assertEquals(25, lev.leverage)
        assertNull(normalizeUserEvent(obj("""{"e":"TRADE_LITE"}""")))
        assertNull(normalizeUserEvent(obj("[1,2]")))
    }

    @Test fun `kline frame is normalized`() {
        val tick = normalizeKline(
            obj("""{"e":"kline","E":1,"s":"BTCUSDT","k":{"t":1638747660000,"i":"1m","o":"1","h":"3","l":"0.5","c":"2","v":"10","x":true}}"""),
        )!!
        assertEquals("1m", tick.interval)
        assertEquals(2.0, tick.candle.close, 0.0)
        assertTrue(tick.closed)
    }
}

class BackoffTest {
    @Test fun `mainnet streams use the routed market and private endpoints and testnet keeps the legacy host`() {
        assertEquals("wss://fstream.binance.com/market", Env.MAINNET.marketWsUrl)
        assertTrue(Env.MAINNET.userStreamUrl("LK").startsWith("wss://fstream.binance.com/private/ws?listenKey=LK&events="))
        assertTrue("ALGO_UPDATE" in Env.USER_EVENTS && "ORDER_TRADE_UPDATE" in Env.USER_EVENTS)
        assertEquals("wss://stream.binancefuture.com/ws/LK", Env.TESTNET.userStreamUrl("LK"))
    }
    @Test fun `delay grows exponentially with jitter and is capped`() {
        val b = Backoff(1.0, 60.0, 2.0) { 1.0 } // max jitter => full delay
        assertEquals(listOf(1.0, 2.0, 4.0, 8.0, 16.0, 32.0, 60.0, 60.0), List(8) { b.nextDelay() })
        b.reset()
        assertEquals(1.0, b.nextDelay(), 0.0)
        val low = Backoff(1.0, 60.0, 2.0) { 0.0 }
        assertEquals(0.5, low.nextDelay(), 0.0)
    }
}

class ReconnectTest {
    private class FakeConnector(private val scripts: List<suspend kotlinx.coroutines.flow.FlowCollector<WsFrame>.() -> Unit>) : SocketConnector {
        val urls = CopyOnWriteArrayList<String>()
        override fun connect(url: String): Flow<WsFrame> {
            val index = urls.size
            urls += url
            return flow { scripts[minOf(index, scripts.size - 1)](this) }
        }
    }

    private val frame = """[{"e":"markPriceUpdate","E":1,"s":"BTCUSDT","p":"100","i":"100","r":"0.0001","T":2}]"""

    @Test fun `market stream reconnects after a dropped connection and keeps delivering`() = runBlocking {
        val received = CopyOnWriteArrayList<String>()
        val second = CompletableDeferred<Unit>()
        val connector = FakeConnector(
            listOf(
                {
                    emit(WsFrame.Opened)
                    emit(WsFrame.Message(frame))
                    throw java.io.IOException("dropped")
                },
                {
                    emit(WsFrame.Opened)
                    emit(WsFrame.Message(frame))
                    second.complete(Unit)
                    awaitCancellation()
                },
            ),
        )
        val states = CopyOnWriteArrayList<ConnState>()
        val stream = MarketStream(Env.MAINNET.marketWsUrl, { received += it.single().symbol }, connector, Backoff(0.001, 0.002, 2.0), { states += it })
        val job: Job = launch { stream.run() }
        withTimeout(5_000) { second.await() }
        job.cancel()
        assertEquals(listOf("BTCUSDT", "BTCUSDT"), received.toList())
        assertEquals(2, connector.urls.size)
        assertEquals("wss://fstream.binance.com/market/ws/!markPrice@arr@1s", connector.urls[0])
        assertTrue(ConnState.RECONNECTING in states)
        assertEquals(2, stream.connectCount)
    }

    @Test fun `user stream fetches a listenKey, resyncs on reconnect and stops on fatal auth errors`() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setBody("""{"listenKey":"LK1"}"""))
            server.enqueue(MockResponse().setBody("""{"listenKey":"LK2"}"""))
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":-2015,"msg":"Invalid API-key"}"""))
            val client = BinanceClient(OkHttpClient(), server.url("/").toString(), Credentials("k".repeat(40), "s".repeat(40)))
            val events = CopyOnWriteArrayList<UserEvent>()
            var resyncs = 0
            val fatal = CompletableDeferred<String>()
            val connector = FakeConnector(
                listOf(
                    {
                        emit(WsFrame.Opened)
                        emit(WsFrame.Message("""{"e":"ACCOUNT_UPDATE","E":1,"a":{"m":"ORDER","B":[],"P":[]}}"""))
                        emit(WsFrame.Message("""{"e":"listenKeyExpired","E":2}"""))
                        awaitCancellation()
                    },
                    {
                        emit(WsFrame.Opened)
                        emit(WsFrame.Message("""{"e":"ACCOUNT_UPDATE","E":3,"a":{"m":"ORDER","B":[],"P":[]}}"""))
                        throw java.io.IOException("drop")
                    },
                ),
            )
            val stream = UserStream(
                Env.MAINNET::userStreamUrl, client, { events += it }, { resyncs++ }, { fatal.complete(it) },
                connector, Backoff(0.001, 0.002, 2.0),
            )
            val job = launch { stream.run() }
            val msg = withTimeout(5_000) { fatal.await() }
            job.join()
            assertEquals(
                listOf(Env.MAINNET.userStreamUrl("LK1"), Env.MAINNET.userStreamUrl("LK2")),
                connector.urls.toList(),
            )
            assertTrue(connector.urls[0].startsWith("wss://fstream.binance.com/private/ws?listenKey=LK1&events="))
            assertEquals(2, events.size)
            assertEquals(1, resyncs)
            assertTrue(msg.isNotBlank())
        } finally {
            server.shutdown()
        }
    }

    @Suppress("unused")
    private fun unused(o: JsonObject) = o
}
