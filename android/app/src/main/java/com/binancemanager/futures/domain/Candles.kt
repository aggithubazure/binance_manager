package com.binancemanager.futures.domain

const val MAX_CANDLES = 1500

/** Applies one realtime kline update: replaces the forming candle, appends a new one, ignores stale ticks. */
fun applyCandleTick(candles: List<Candle>, tick: Candle): List<Candle> {
    val last = candles.lastOrNull() ?: return candles
    return when {
        tick.time == last.time -> candles.dropLast(1) + tick
        tick.time > last.time -> (candles + tick).takeLast(MAX_CANDLES)
        else -> {
            val i = candles.indexOfFirst { it.time == tick.time }
            if (i < 0) candles else candles.toMutableList().also { it[i] = tick }
        }
    }
}

/** Merges freshly fetched candles (REST) into the list by open time; the incoming version wins. */
fun mergeCandles(existing: List<Candle>, incoming: List<Candle>): List<Candle> {
    if (incoming.isEmpty()) return existing
    if (existing.isEmpty()) return incoming
    val byTime = java.util.TreeMap<Long, Candle>()
    existing.forEach { byTime[it.time] = it }
    incoming.forEach { byTime[it.time] = it }
    return byTime.values.toList().takeLast(MAX_CANDLES)
}

/** Slice [start, end) of the candle list that is on screen; [offset] is the number of candles hidden on the right. */
data class Viewport(val start: Int, val end: Int) {
    val size: Int get() = end - start
}

fun viewport(total: Int, visible: Float, offset: Float): Viewport {
    if (total <= 0) return Viewport(0, 0)
    val count = Math.round(visible).coerceIn(1, total)
    val end = (total - Math.round(offset)).coerceIn(count, total)
    return Viewport(end - count, end)
}

/** Global candle index under horizontal position [x] of a plot [plotW] pixels wide, or null outside the plot. */
fun candleIndexAt(x: Float, plotW: Float, vp: Viewport): Int? {
    if (vp.size <= 0 || plotW <= 0f || x < 0f || x > plotW) return null
    val step = plotW / vp.size
    return vp.start + (x / step).toInt().coerceIn(0, vp.size - 1)
}

/** Candle body change in percent (close vs open). */
fun candleChangePct(c: Candle): Double = if (c.open > 0) (c.close - c.open) / c.open * 100 else 0.0

fun compactNumber(v: Double): String = when {
    v >= 1e9 -> String.format(java.util.Locale.US, "%.2fB", v / 1e9)
    v >= 1e6 -> String.format(java.util.Locale.US, "%.2fM", v / 1e6)
    v >= 1e3 -> String.format(java.util.Locale.US, "%.2fK", v / 1e3)
    else -> String.format(java.util.Locale.US, "%.2f", v)
}
