package com.binancemanager.futures.binance

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.math.BigDecimal

/** Lenient accessors over Binance JSON, where numbers frequently arrive as strings. */
fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
fun JsonElement?.arr(): JsonArray = this as? JsonArray ?: JsonArray(emptyList())

private fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

fun JsonObject.str(key: String): String? = prim(key)?.contentOrNull
fun JsonObject.dbl(key: String): Double = prim(key)?.contentOrNull?.toDoubleOrNull() ?: 0.0
fun JsonObject.lng(key: String): Long = prim(key)?.contentOrNull?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() } ?: 0L
fun JsonObject.bool(key: String): Boolean = prim(key)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false
fun JsonObject.bd(key: String): BigDecimal = prim(key)?.contentOrNull?.toBigDecimalOrNull() ?: BigDecimal.ZERO
fun JsonObject.optDbl(key: String): Double? = prim(key)?.contentOrNull?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()

fun JsonElement?.asDouble(): Double = (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0

/** Builds a JSON object from loosely typed values (used for audit payloads); BigDecimal is rendered plain. */
fun jsonOf(map: Map<String, Any?>): JsonObject = JsonObject(map.mapValues { (_, v) -> toJson(v) })

fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is Boolean -> JsonPrimitive(v)
    is Number -> if (v is BigDecimal) JsonPrimitive(v.fmt()) else JsonPrimitive(v)
    is String -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to toJson(x) })
    is Iterable<*> -> JsonArray(v.map { toJson(it) })
    else -> JsonPrimitive(v.toString())
}