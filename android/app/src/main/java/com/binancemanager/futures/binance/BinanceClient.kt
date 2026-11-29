package com.binancemanager.futures.binance

import com.binancemanager.futures.account.Credentials
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.math.BigDecimal
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Signer {
    fun hmacSha256Hex(secret: String, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

fun defaultOkHttp(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .build()

/** Per-environment offset between the phone clock and Binance server time. */
class TimeSync(private val clock: () -> Long = System::currentTimeMillis) {
    private val offsets = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun offsetMs(baseUrl: String): Long = offsets[baseUrl] ?: 0L
    fun nowMs(baseUrl: String): Long = clock() + offsetMs(baseUrl)

    suspend fun sync(client: BinanceClient): Long {
        val started = clock()
        val body = client.publicGet("/fapi/v1/time").obj()
        val finished = clock()
        // Assume the server stamped the response halfway through the round trip.
        val offset = body.lng("serverTime") - (started + finished) / 2
        offsets[client.baseUrl] = offset
        return offset
    }
}

/**
 * Signed REST client for Binance USDⓈ-M Futures, talking directly from the phone.
 * Credentials live only inside this object and never appear in logs or exception messages.
 */
class BinanceClient(
    private val http: OkHttpClient,
    baseUrl: String,
    private val credentials: Credentials? = null,
    private val timeSync: TimeSync = TimeSync(),
    private val recvWindowMs: Long = 5000,
) {
    val baseUrl: String = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }

    // --- transport ---------------------------------------------------------------------------

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isCancelled) return
                val ex = if (e is InterruptedIOException) {
                    BinanceNetworkException("Hết thời gian chờ khi kết nối tới Binance", timeout = true)
                } else {
                    BinanceNetworkException("Không thể kết nối tới Binance (${e.javaClass.simpleName})")
                }
                cont.resumeWithException(ex)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }
        })
    }

    private suspend fun send(method: String, url: String, headers: Map<String, String>): JsonElement {
        val builder = try {
            Request.Builder().url(url).also { b -> headers.forEach { (k, v) -> b.header(k, v) } }
        } catch (_: IllegalArgumentException) {
            // OkHttp rejects non-ASCII/control characters in header values; the value itself is never echoed.
            throw BinanceException("API Key chứa ký tự không hợp lệ (khoảng trắng/ký tự ẩn). Hãy xóa và thêm lại key.")
        }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method, ByteArray(0).toRequestBody())
        }
        val (status, text) = http.newCall(builder.build()).await().use { it.code to (it.body?.string().orEmpty()) }
        val body = runCatching { json.parseToJsonElement(text) }.getOrNull()
        if (status >= 400) {
            val o = body as? JsonObject
            throw BinanceApiException(
                status,
                o?.get("code")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() },
                o?.str("msg") ?: text.take(200),
            )
        }
        return body ?: JsonObject(emptyMap())
    }

    // --- request kinds -----------------------------------------------------------------------

    suspend fun publicGet(path: String, params: Map<String, Any?> = emptyMap()): JsonElement {
        val query = encodeParams(params)
        return send("GET", baseUrl + path + if (query.isNotEmpty()) "?$query" else "", emptyMap())
    }

    internal fun signedUrl(path: String, params: Map<String, Any?>): String {
        val secret = credentials?.apiSecret ?: throw BinanceException("Thiếu API Secret cho yêu cầu có chữ ký.")
        val query = encodeParams(params + mapOf("recvWindow" to recvWindowMs, "timestamp" to timeSync.nowMs(baseUrl)))
        return "$baseUrl$path?$query&signature=${Signer.hmacSha256Hex(secret, query)}"
    }

    suspend fun signedRequest(method: String, path: String, params: Map<String, Any?> = emptyMap()): JsonElement {
        val creds = credentials ?: throw BinanceException("Thiếu API Key cho yêu cầu có chữ ký.")
        val headers = mapOf("X-MBX-APIKEY" to creds.apiKey)
        try {
            return send(method, signedUrl(path, params), headers)
        } catch (e: BinanceApiException) {
            if (e.code != BinanceErrors.TIMESTAMP_OUT_OF_WINDOW) throw e
        }
        // Clock drift: resync once and retry (the rejected request had no effect).
        timeSync.sync(this)
        return send(method, signedUrl(path, params), headers)
    }

    /** API-key-only endpoints (user data stream listenKey): no timestamp, no signature. */
    suspend fun apiKeyRequest(method: String, path: String): JsonElement {
        val creds = credentials ?: throw BinanceException("Thiếu API Key.")
        return send(method, baseUrl + path, mapOf("X-MBX-APIKEY" to creds.apiKey))
    }

    suspend fun signedGet(path: String, params: Map<String, Any?> = emptyMap()) = signedRequest("GET", path, params)
    suspend fun signedPost(path: String, params: Map<String, Any?> = emptyMap()) = signedRequest("POST", path, params)
    suspend fun signedPut(path: String, params: Map<String, Any?> = emptyMap()) = signedRequest("PUT", path, params)
    suspend fun signedDelete(path: String, params: Map<String, Any?> = emptyMap()) = signedRequest("DELETE", path, params)

    // --- endpoint wrappers -------------------------------------------------------------------

    suspend fun exchangeInfo() = publicGet("/fapi/v1/exchangeInfo")
    suspend fun account() = signedGet("/fapi/v2/account")
    suspend fun positionRisk(symbol: String? = null) = signedGet("/fapi/v2/positionRisk", mapOf("symbol" to symbol))
    suspend fun openOrders(symbol: String? = null) = signedGet("/fapi/v1/openOrders", mapOf("symbol" to symbol))
    suspend fun markPrice(symbol: String): String = publicGet("/fapi/v1/premiumIndex", mapOf("symbol" to symbol)).obj().str("markPrice") ?: "0"
    suspend fun premiumIndexAll() = publicGet("/fapi/v1/premiumIndex")
    suspend fun klines(symbol: String, interval: String, limit: Int = 300, endTime: Long? = null) =
        publicGet("/fapi/v1/klines", mapOf("symbol" to symbol, "interval" to interval, "limit" to limit, "endTime" to endTime))

    suspend fun createListenKey(): String = apiKeyRequest("POST", "/fapi/v1/listenKey").obj().str("listenKey")
        ?: throw BinanceException("Binance không trả về listenKey")

    suspend fun keepaliveListenKey() {
        apiKeyRequest("PUT", "/fapi/v1/listenKey")
    }

    suspend fun deleteListenKey() {
        apiKeyRequest("DELETE", "/fapi/v1/listenKey")
    }

    suspend fun newOrder(params: Map<String, Any?>) = signedPost("/fapi/v1/order", params)
    suspend fun modifyOrder(params: Map<String, Any?>) = signedPut("/fapi/v1/order", params)
    suspend fun getOrder(symbol: String, orderId: Long) =
        signedGet("/fapi/v1/order", mapOf("symbol" to symbol, "orderId" to orderId))

    suspend fun cancelOrder(symbol: String, orderId: Long) =
        signedDelete("/fapi/v1/order", mapOf("symbol" to symbol, "orderId" to orderId))

    suspend fun cancelAllOpenOrders(symbol: String) = signedDelete("/fapi/v1/allOpenOrders", mapOf("symbol" to symbol))

    // Conditional orders (STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET, TRAILING_STOP_MARKET) live on the
    // Algo Order endpoints; /fapi/v1/order rejects them with -4120.

    /** POST /fapi/v1/algoOrder; [params] use the algo names (triggerPrice, activatePrice, clientAlgoId). */
    suspend fun newAlgoOrder(params: Map<String, Any?>) =
        signedPost("/fapi/v1/algoOrder", mapOf("algoType" to ALGO_TYPE_CONDITIONAL) + params)

    suspend fun openAlgoOrders(symbol: String? = null) = signedGet("/fapi/v1/openAlgoOrders", mapOf("symbol" to symbol))

    suspend fun cancelAlgoOrder(algoId: Long) = signedDelete("/fapi/v1/algoOrder", mapOf("algoId" to algoId))

    suspend fun cancelAllAlgoOpenOrders(symbol: String) = signedDelete("/fapi/v1/algoOpenOrders", mapOf("symbol" to symbol))

    suspend fun getAlgoOrder(algoId: Long) = signedGet("/fapi/v1/algoOrder", mapOf("algoId" to algoId))

    companion object {
        const val ALGO_TYPE_CONDITIONAL = "CONDITIONAL"

        /** Query string with Binance-style value rendering; null values are dropped. */
        fun encodeParams(params: Map<String, Any?>): String = params.entries
            .filter { it.value != null }
            .joinToString("&") { (k, v) -> "$k=${enc(render(v!!))}" }

        private fun render(v: Any): String = when (v) {
            is Boolean -> if (v) "true" else "false"
            is BigDecimal -> v.fmt()
            else -> v.toString()
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}
