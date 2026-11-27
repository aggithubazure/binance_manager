package com.binancemanager.futures.binance

import com.binancemanager.futures.account.Env
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

object BigDecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("BigDecimal", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: BigDecimal) = encoder.encodeString(value.toPlainString())
    override fun deserialize(decoder: Decoder): BigDecimal = BigDecimal(decoder.decodeString())
}

@Serializable
data class SymbolRules(
    val symbol: String,
    val status: String,
    val contractType: String,
    val baseAsset: String,
    val quoteAsset: String,
    val pricePrecision: Int,
    val quantityPrecision: Int,
    @Serializable(with = BigDecimalSerializer::class) val tickSize: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val minPrice: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val maxPrice: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val stepSize: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val minQty: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val maxQty: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val marketStepSize: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val marketMinQty: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val marketMaxQty: BigDecimal,
    @Serializable(with = BigDecimalSerializer::class) val minNotional: BigDecimal,
) {
    companion object {
        fun fromBinance(raw: JsonObject): SymbolRules {
            val filters = raw["filters"].arr().mapNotNull { it as? JsonObject }.associateBy { it.str("filterType") }
            val price = filters["PRICE_FILTER"] ?: JsonObject(emptyMap())
            val lot = filters["LOT_SIZE"] ?: JsonObject(emptyMap())
            val marketLot = filters["MARKET_LOT_SIZE"] ?: lot
            val notional = filters["MIN_NOTIONAL"] ?: JsonObject(emptyMap())
            return SymbolRules(
                symbol = raw.str("symbol").orEmpty(),
                status = raw.str("status").orEmpty(),
                contractType = raw.str("contractType").orEmpty(),
                baseAsset = raw.str("baseAsset").orEmpty(),
                quoteAsset = raw.str("quoteAsset").orEmpty(),
                pricePrecision = raw.str("pricePrecision")?.toIntOrNull() ?: 8,
                quantityPrecision = raw.str("quantityPrecision")?.toIntOrNull() ?: 8,
                tickSize = price.bd("tickSize"),
                minPrice = price.bd("minPrice"),
                maxPrice = price.bd("maxPrice"),
                stepSize = lot.bd("stepSize"),
                minQty = lot.bd("minQty"),
                maxQty = lot.bd("maxQty"),
                marketStepSize = marketLot.bd("stepSize"),
                marketMinQty = marketLot.bd("minQty"),
                marketMaxQty = marketLot.bd("maxQty"),
                minNotional = if (notional.str("notional") != null) notional.bd("notional") else notional.bd("minNotional"),
            )
        }
    }

    val isTradingUsdtPerp: Boolean get() = status == "TRADING" && quoteAsset == "USDT" && contractType == "PERPETUAL"

    /** Number of decimals to show for prices of this symbol. */
    val priceDecimals: Int get() = tickSize.stripTrailingZeros().scale().coerceAtLeast(0)
    val qtyDecimals: Int get() = stepSize.stripTrailingZeros().scale().coerceAtLeast(0)
}

/** Floor [value] to a multiple of [step] (no-op when step is 0). */
fun roundDown(value: BigDecimal, step: BigDecimal): BigDecimal =
    if (step.signum() <= 0) value else value.divide(step, 0, RoundingMode.FLOOR).multiply(step)

fun normalizePrice(rules: SymbolRules, price: BigDecimal, field: String = "Giá"): BigDecimal {
    if (price.signum() <= 0) throw OrderValidationException("$field phải lớn hơn 0.", "INVALID_PRICE")
    val rounded = roundDown(price, rules.tickSize)
    if (rounded.signum() <= 0 || (rules.minPrice.signum() > 0 && rounded < rules.minPrice)) {
        throw OrderValidationException(
            "$field ${price.fmt()} thấp hơn mức tối thiểu ${rules.minPrice.fmt()} của ${rules.symbol}.",
            "PRICE_TOO_LOW",
        )
    }
    if (rules.maxPrice.signum() > 0 && rounded > rules.maxPrice) {
        throw OrderValidationException(
            "$field ${price.fmt()} vượt mức tối đa ${rules.maxPrice.fmt()} của ${rules.symbol}.",
            "PRICE_TOO_HIGH",
        )
    }
    return rounded
}

fun normalizeQuantity(rules: SymbolRules, quantity: BigDecimal, market: Boolean = false): BigDecimal {
    val step = if (market) rules.marketStepSize else rules.stepSize
    val minQty = if (market) rules.marketMinQty else rules.minQty
    val maxQty = if (market) rules.marketMaxQty else rules.maxQty
    if (quantity.signum() <= 0) throw OrderValidationException("Khối lượng phải lớn hơn 0.", "INVALID_QUANTITY")
    val rounded = roundDown(quantity, step)
    if (rounded.signum() <= 0 || rounded < minQty) {
        throw OrderValidationException(
            "Khối lượng ${quantity.fmt()} (sau khi làm tròn: ${rounded.fmt()}) nhỏ hơn mức tối thiểu ${minQty.fmt()} của ${rules.symbol}.",
            "QUANTITY_TOO_LOW",
        )
    }
    if (maxQty.signum() > 0 && rounded > maxQty) {
        throw OrderValidationException(
            "Khối lượng ${rounded.fmt()} vượt mức tối đa ${maxQty.fmt()} của ${rules.symbol}.",
            "QUANTITY_TOO_HIGH",
        )
    }
    return rounded
}

fun checkMinNotional(rules: SymbolRules, price: BigDecimal, quantity: BigDecimal) {
    val notional = price.multiply(quantity)
    if (rules.minNotional.signum() > 0 && notional < rules.minNotional) {
        throw OrderValidationException(
            "Giá trị lệnh ${notional.setScale(4, RoundingMode.HALF_UP).fmt()} USDT nhỏ hơn mức tối thiểu " +
                "${rules.minNotional.fmt()} USDT của ${rules.symbol}.",
            "NOTIONAL_TOO_LOW",
        )
    }
}

/** Convert a USDT notional into a coin quantity, floored to the symbol's step size. */
fun quoteToQuantity(rules: SymbolRules, quote: BigDecimal, refPrice: BigDecimal, market: Boolean = false): BigDecimal {
    if (quote.signum() <= 0 || refPrice.signum() <= 0) {
        throw OrderValidationException("Khối lượng USDT và giá phải lớn hơn 0.", "INVALID_QUANTITY")
    }
    return normalizeQuantity(rules, quote.divide(refPrice, 18, RoundingMode.FLOOR), market)
}

/** Coin amount -> USDT notional at [price] (display helper). */
fun quantityToQuote(quantity: BigDecimal, price: BigDecimal): BigDecimal = quantity.multiply(price)

/** Persistence of the exchangeInfo snapshot per environment (file cache in the app, memory in tests). */
interface RulesStore {
    fun read(env: Env): String?
    fun write(env: Env, value: String)
}

class ExchangeInfoRepository(
    private val clientFor: (Env) -> BinanceClient,
    private val store: RulesStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val rules = HashMap<Env, Map<String, SymbolRules>>()
    private val loadedMap = HashMap<Env, Long>()
    private val locks = Env.entries.associateWith { Mutex() }
    private val listSerializer = ListSerializer(SymbolRules.serializer())

    fun loadedAt(env: Env): Long? = synchronized(this) { loadedMap[env] }

    fun symbols(env: Env): List<SymbolRules> = synchronized(this) { ensureFromDisk(env); rules[env]?.values?.toList().orEmpty() }

    private fun ensureFromDisk(env: Env) {
        if (rules.containsKey(env)) return
        val text = runCatching { store.read(env) }.getOrNull() ?: return
        runCatching { json.decodeFromString(listSerializer, text) }.getOrNull()?.let { list ->
            rules[env] = list.associateBy { it.symbol }
            loadedMap[env] = loadedMap[env] ?: 0L
        }
    }

    /** Load the cached snapshot from disk, if any (instant, no network). */
    fun loadCache(env: Env): Boolean = synchronized(this) { ensureFromDisk(env); rules.containsKey(env) }

    suspend fun refresh(env: Env): Int = locks.getValue(env).withLock {
        val body = clientFor(env).exchangeInfo().obj()
        val list = body["symbols"].arr().mapNotNull { (it as? JsonObject)?.let(SymbolRules::fromBinance) }
            .filter { it.symbol.isNotEmpty() }
        synchronized(this) {
            rules[env] = list.associateBy { it.symbol }
            loadedMap[env] = clock()
        }
        runCatching { store.write(env, json.encodeToString(listSerializer, list)) }
        list.size
    }

    suspend fun getRules(symbol: String, env: Env): SymbolRules {
        if (!loadCache(env)) refresh(env)
        var r = synchronized(this) { rules[env]?.get(symbol) }
        if (r == null && clock() - (loadedAt(env) ?: 0L) > UNKNOWN_SYMBOL_REFRESH_COOLDOWN_MS) {
            refresh(env)
            r = synchronized(this) { rules[env]?.get(symbol) }
        }
        return r ?: throw OrderValidationException("Cặp giao dịch $symbol không tồn tại trên Binance Futures.", "UNKNOWN_SYMBOL")
    }

    suspend fun getTradableRules(symbol: String, env: Env): SymbolRules {
        val r = getRules(symbol, env)
        if (r.status != "TRADING") {
            throw OrderValidationException("Cặp giao dịch $symbol hiện không được giao dịch (trạng thái: ${r.status}).", "SYMBOL_NOT_TRADING")
        }
        return r
    }

    companion object {
        const val UNKNOWN_SYMBOL_REFRESH_COOLDOWN_MS = 60_000L
    }
}
