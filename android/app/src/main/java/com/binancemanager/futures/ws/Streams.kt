package com.binancemanager.futures.ws

import com.binancemanager.futures.account.Env
import com.binancemanager.futures.binance.BinanceApiException
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.BinanceErrors
import com.binancemanager.futures.binance.str
import com.binancemanager.futures.domain.MarkPrice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.random.Random

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, ERROR }

sealed interface WsFrame {
    data object Opened : WsFrame
    data class Message(val text: String) : WsFrame
}

/** Abstraction over the socket so reconnect logic can be tested without a network. */
fun interface SocketConnector {
    /** Cold flow: emits [WsFrame.Opened] then messages; completes when closed, throws on failure. */
    fun connect(url: String): Flow<WsFrame>
}

class OkHttpSocketConnector(private val client: OkHttpClient) : SocketConnector {
    override fun connect(url: String): Flow<WsFrame> = callbackFlow {
        val ws = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    trySend(WsFrame.Opened)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    trySend(WsFrame.Message(text))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                    close()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close()
                }

                // Never include the throwable text: the URL may carry a listenKey.
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    close(java.io.IOException("WebSocket failure (${t.javaClass.simpleName})"))
                }
            },
        )
        awaitClose { ws.cancel() }
    }
}

/** Exponential backoff with equal jitter: delay in [d/2, d] where d = min(cap, base * factor^n). Seconds. */
class Backoff(
    private val base: Double = 1.0,
    private val cap: Double = 60.0,
    private val factor: Double = 2.0,
    private val rng: () -> Double = { Random.nextDouble() },
) {
    var attempt = 0
        private set

    fun nextDelay(): Double {
        val raw = minOf(cap, base * Math.pow(factor, attempt.toDouble()))
        attempt++
        return raw / 2 + rng() * raw / 2
    }

    fun reset() {
        attempt = 0
    }
}

/** Reconnecting will not help (e.g. the API key was revoked). */
class StreamFatal(val code: Int?, override val message: String) : Exception(message)

private class ForcedReconnect : Exception()

abstract class ReconnectingStream(
    private val connector: SocketConnector,
    private val backoff: Backoff = Backoff(),
    private val onState: (ConnState) -> Unit = {},
    private val stableMs: Long = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val force = Channel<Unit>(Channel.CONFLATED)
    var connectCount = 0
        private set

    protected abstract suspend fun prepare(): String

    /** Return false to drop the connection and reconnect. */
    protected abstract suspend fun onMessage(text: String): Boolean
    protected open suspend fun onResync() {}
    protected open suspend fun onFatal(e: StreamFatal) {}
    protected open suspend fun background() {}

    fun requestReconnect() {
        force.trySend(Unit)
    }

    suspend fun run() {
        var hadFailure = false
        onState(ConnState.CONNECTING)
        while (true) {
            var startedAt: Long? = null
            try {
                val url = prepare()
                coroutineScope {
                    val bg = launch { background() }
                    val forced = launch {
                        force.receive()
                        throw ForcedReconnect()
                    }
                    try {
                        connector.connect(url).collect { frame ->
                            when (frame) {
                                WsFrame.Opened -> {
                                    startedAt = clock()
                                    connectCount++
                                    onState(ConnState.CONNECTED)
                                    if (hadFailure || connectCount > 1) runCatching { onResync() }
                                }
                                is WsFrame.Message -> if (!onMessage(frame.text)) throw ForcedReconnect()
                            }
                        }
                    } finally {
                        bg.cancel()
                        forced.cancel()
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (e: StreamFatal) {
                onState(ConnState.ERROR)
                onFatal(e)
                return
            } catch (_: Exception) {
                // reconnect below; error text intentionally dropped (URLs may carry a listenKey)
            }
            hadFailure = true
            val started = startedAt
            if (started != null && clock() - started >= stableMs) backoff.reset()
            onState(ConnState.RECONNECTING)
            delay((backoff.nextDelay() * 1000).toLong())
        }
    }
}

private val frameJson = Json { ignoreUnknownKeys = true }

internal fun parseFrame(text: String): JsonElement? = runCatching { frameJson.parseToJsonElement(text) }.getOrNull()

/** Unwraps `{"stream": ..., "data": ...}` combined-stream frames. */
internal fun unwrapData(frame: JsonElement): JsonElement = (frame as? JsonObject)?.get("data") ?: frame

class MarketStream(
    baseUrl: String,
    private val onMarks: (List<MarkPrice>) -> Unit,
    connector: SocketConnector,
    backoff: Backoff = Backoff(),
    onState: (ConnState) -> Unit = {},
) : ReconnectingStream(connector, backoff, onState) {
    private val url = "${baseUrl.trimEnd('/')}/ws/!markPrice@arr@1s"

    override suspend fun prepare() = url

    override suspend fun onMessage(text: String): Boolean {
        val items = parseFrame(text)?.let { normalizeMarkPrices(unwrapData(it)) }.orEmpty()
        if (items.isNotEmpty()) onMarks(items)
        return true
    }
}

class KlineStream(
    baseUrl: String,
    symbol: String,
    interval: String,
    private val onTick: (KlineTick) -> Unit,
    connector: SocketConnector,
    backoff: Backoff = Backoff(),
) : ReconnectingStream(connector, backoff) {
    private val url = "${baseUrl.trimEnd('/')}/ws/${symbol.lowercase()}@kline_$interval"

    override suspend fun prepare() = url

    override suspend fun onMessage(text: String): Boolean {
        parseFrame(text)?.let { normalizeKline(unwrapData(it)) }?.let(onTick)
        return true
    }
}

/** User data stream for one account: listenKey lifecycle (keepalive every 30 min) + event fan-out. */
class UserStream(
    private val urlFor: (listenKey: String) -> String,
    private val client: BinanceClient,
    private val onEvent: (UserEvent) -> Unit,
    private val onResyncNeeded: suspend () -> Unit,
    private val onFatalError: suspend (String) -> Unit,
    connector: SocketConnector,
    backoff: Backoff = Backoff(),
    onState: (ConnState) -> Unit = {},
    private val keepaliveMs: Long = 30 * 60_000L,
) : ReconnectingStream(connector, backoff, onState) {
    @Volatile var listenKey: String? = null
        private set
    var keepaliveCount = 0
        private set

    override suspend fun prepare(): String {
        try {
            listenKey = client.createListenKey()
        } catch (e: BinanceApiException) {
            if (e.code in BinanceErrors.FATAL_AUTH_CODES || e.httpStatus in setOf(401, 403)) throw StreamFatal(e.code, e.userMessage)
            throw e
        }
        return urlFor(listenKey!!)
    }

    override suspend fun onMessage(text: String): Boolean {
        val event = parseFrame(text) ?: return true
        if ((event as? JsonObject)?.str("e") == "listenKeyExpired") return false
        normalizeUserEvent(unwrapData(event))?.let(onEvent)
        return true
    }

    override suspend fun onResync() = onResyncNeeded()

    override suspend fun onFatal(e: StreamFatal) = onFatalError(e.message)

    override suspend fun background() {
        var wait = keepaliveMs
        while (true) {
            delay(wait)
            try {
                client.keepaliveListenKey()
                keepaliveCount++
                wait = keepaliveMs
            } catch (e: CancellationException) {
                throw e
            } catch (e: BinanceApiException) {
                if (e.code == BinanceErrors.LISTEN_KEY_NOT_FOUND) throw ForcedReconnect()
                if (e.code in BinanceErrors.FATAL_AUTH_CODES || e.httpStatus in setOf(401, 403)) throw StreamFatal(e.code, e.userMessage)
                wait = minOf(KEEPALIVE_RETRY_MS, keepaliveMs)
            } catch (_: Exception) {
                wait = minOf(KEEPALIVE_RETRY_MS, keepaliveMs)
            }
        }
    }

    /** Best-effort DELETE so Binance stops the stream as soon as nobody is listening. */
    suspend fun closeListenKey() {
        if (listenKey == null) return
        listenKey = null
        runCatching { client.deleteListenKey() }
    }

    companion object {
        const val KEEPALIVE_RETRY_MS = 30_000L
    }
}

/**
 * App-level live data: mark prices (public stream) + user data stream of the active account.
 * Started when the app is in the foreground, stopped in the background.
 */
class LiveFeed(
    private val scope: CoroutineScope,
    private val connector: SocketConnector,
) {
    private val _marks = MutableStateFlow<Map<String, MarkPrice>>(emptyMap())
    val marks: StateFlow<Map<String, MarkPrice>> = _marks.asStateFlow()

    private val _state = MutableStateFlow(ConnState.DISCONNECTED)
    val state: StateFlow<ConnState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<UserEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<UserEvent> = _events.asSharedFlow()

    private val _resync = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val resync: SharedFlow<Unit> = _resync.asSharedFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    private var marketJob: Job? = null
    private var userJob: Job? = null
    private var userStream: UserStream? = null

    val isRunning: Boolean get() = marketJob?.isActive == true

    fun start(env: Env, client: BinanceClient?) {
        stop()
        marketJob = scope.launch {
            MarketStream(
                env.marketWsUrl,
                onMarks = { list -> _marks.update { it + list.associateBy { m -> m.symbol } } },
                connector = connector,
                onState = { s -> _state.value = s },
            ).run()
        }
        if (client != null) {
            val us = UserStream(
                urlFor = env::userStreamUrl,
                client = client,
                onEvent = { _events.tryEmit(it) },
                onResyncNeeded = { _resync.tryEmit(Unit) },
                onFatalError = { _errors.emit(it) },
                connector = connector,
            )
            userStream = us
            userJob = scope.launch { us.run() }
        }
    }

    fun stop(releaseListenKey: Boolean = true) {
        marketJob?.cancel()
        userJob?.cancel()
        marketJob = null
        userJob = null
        val us = userStream
        userStream = null
        if (us != null && releaseListenKey) scope.launch { us.closeListenKey() }
        _state.value = ConnState.DISCONNECTED
    }

    fun openKlineStream(env: Env, symbol: String, interval: String, onTick: (KlineTick) -> Unit): Job =
        scope.launch { KlineStream(env.marketWsUrl, symbol, interval, onTick, connector).run() }
}
