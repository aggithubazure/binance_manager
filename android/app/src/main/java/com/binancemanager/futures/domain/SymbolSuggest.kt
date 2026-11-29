package com.binancemanager.futures.domain

const val SUGGESTION_LIMIT = 6
const val RECENT_KEEP = 20

val DEFAULT_SYMBOLS = listOf("BTCUSDT", "ETHUSDT", "BNBUSDT", "SOLUSDT", "XRPUSDT", "DOGEUSDT")

/** Most recent first, no duplicates, capped. */
fun pushRecent(recent: List<String>, symbol: String, keep: Int = RECENT_KEEP): List<String> {
    val s = symbol.trim().uppercase()
    if (s.isEmpty()) return recent
    return (listOf(s) + recent.filter { it != s }).take(keep)
}

fun encodeRecent(list: List<String>): String = list.joinToString(",")

fun decodeRecent(raw: String?): List<String> =
    raw.orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()

/**
 * Picker contents: with an empty [query] the recent symbols (topped up with [DEFAULT_SYMBOLS]);
 * otherwise the best matches (exact, then prefix, then substring; recent ones first inside a group).
 * [available] is the list of tradable symbols; when it is still empty (exchange info loading) nothing is filtered out.
 */
fun suggestSymbols(
    query: String,
    recent: List<String>,
    available: List<String>,
    limit: Int = SUGGESTION_LIMIT,
): List<String> {
    val q = query.trim().uppercase()
    val ok: (String) -> Boolean = if (available.isEmpty()) { _ -> true } else available.toHashSet()::contains
    if (q.isEmpty()) {
        return (recent + DEFAULT_SYMBOLS).filter(ok).distinct().take(limit)
    }
    val recentRank = recent.withIndex().associate { it.value to it.index }
    fun group(s: String) = when {
        s == q || s == q + "USDT" -> 0
        s.startsWith(q) -> 1
        s.contains(q) -> 2
        else -> 3
    }
    return available.asSequence()
        .map { it to group(it) }
        .filter { it.second < 3 }
        .sortedWith(compareBy({ it.second }, { recentRank[it.first] ?: Int.MAX_VALUE }, { it.first }))
        .map { it.first }
        .take(limit)
        .toList()
}
