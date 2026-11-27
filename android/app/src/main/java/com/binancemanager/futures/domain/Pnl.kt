package com.binancemanager.futures.domain

import com.binancemanager.futures.binance.bd
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.binance.str
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

const val INCOME_REALIZED = "REALIZED_PNL"
const val INCOME_FUNDING = "FUNDING_FEE"
const val INCOME_COMMISSION = "COMMISSION"
val INCOME_TYPES = listOf(INCOME_REALIZED, INCOME_FUNDING, INCOME_COMMISSION)

/** First day (local, shifted by [tzOffsetMinutes]) of a [days]-day window ending today. */
fun pnlFirstDay(days: Int, tzOffsetMinutes: Int, nowMs: Long): LocalDate =
    localDate(nowMs, tzOffsetMinutes).minusDays((days - 1).toLong())

fun localDate(ms: Long, tzOffsetMinutes: Int): LocalDate =
    Instant.ofEpochMilli(ms).plusSeconds(tzOffsetMinutes * 60L).atOffset(ZoneOffset.UTC).toLocalDate()

/** Start of the window in UTC millis. */
fun pnlStartMs(days: Int, tzOffsetMinutes: Int, nowMs: Long): Long =
    pnlFirstDay(days, tzOffsetMinutes, nowMs).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() - tzOffsetMinutes * 60_000L

/** Groups /fapi/v1/income rows into per-day buckets (zero-filled) in the user's timezone. */
fun buildPnlHistory(incomes: Map<String, List<JsonObject>>, days: Int, tzOffsetMinutes: Int, nowMs: Long): PnlHistory {
    val first = pnlFirstDay(days, tzOffsetMinutes, nowMs)
    class Bucket(var realized: BigDecimal = BigDecimal.ZERO, var funding: BigDecimal = BigDecimal.ZERO, var commission: BigDecimal = BigDecimal.ZERO, var trades: Int = 0)

    val buckets = LinkedHashMap<LocalDate, Bucket>()
    for (i in 0 until days) buckets[first.plusDays(i.toLong())] = Bucket()
    for ((type, rows) in incomes) {
        for (row in rows) {
            val b = buckets[localDate(row.lng("time"), tzOffsetMinutes)] ?: continue
            val amount = row.bd("income")
            when (type) {
                INCOME_REALIZED -> {
                    b.realized += amount
                    b.trades++
                }
                INCOME_FUNDING -> b.funding += amount
                INCOME_COMMISSION -> b.commission += amount
            }
        }
    }
    var cumulative = BigDecimal.ZERO
    var tR = BigDecimal.ZERO
    var tF = BigDecimal.ZERO
    var tC = BigDecimal.ZERO
    var trades = 0
    var profitable = 0
    var losing = 0
    val out = buckets.map { (date, b) ->
        val net = b.realized + b.funding + b.commission
        cumulative += net
        tR += b.realized
        tF += b.funding
        tC += b.commission
        trades += b.trades
        if (b.trades > 0 || net.signum() != 0) {
            if (net.signum() > 0) profitable++
            if (net.signum() < 0) losing++
        }
        PnlDay(date.toString(), b.realized.toDouble(), b.funding.toDouble(), b.commission.toDouble(), net.toDouble(), cumulative.toDouble(), b.trades)
    }
    return PnlHistory(out, PnlTotals(tR.toDouble(), tF.toDouble(), tC.toDouble(), cumulative.toDouble(), trades, profitable, losing))
}

@Suppress("unused")
private fun JsonObject.type() = str("incomeType")
