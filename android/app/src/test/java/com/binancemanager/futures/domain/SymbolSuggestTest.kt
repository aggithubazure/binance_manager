package com.binancemanager.futures.domain

import com.binancemanager.futures.data.SymbolNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SymbolSuggestTest {
    private val all = listOf(
        "1000PEPEUSDT", "AVAXUSDT", "BNBUSDT", "BTCUSDT", "DOGEUSDT", "ETHUSDT", "ETCUSDT",
        "SOLUSDT", "XRPUSDT", "WBTCUSDT", "BTCDOMUSDT", "ETHBTCUSDT", "SUIUSDT",
    )

    @Test fun recentIsMostRecentFirstDedupedAndCapped() {
        var r = emptyList<String>()
        r = pushRecent(r, "btcusdt")
        r = pushRecent(r, "ETHUSDT")
        r = pushRecent(r, "BTCUSDT")
        assertEquals(listOf("BTCUSDT", "ETHUSDT"), r)
        (1..30).forEach { r = pushRecent(r, "C${it}USDT") }
        assertEquals(RECENT_KEEP, r.size)
        assertEquals("C30USDT", r.first())
        assertEquals(r, pushRecent(r, "  "))
    }

    @Test fun recentRoundTripsThroughStorageString() {
        val r = listOf("BTCUSDT", "ETHUSDT")
        assertEquals(r, decodeRecent(encodeRecent(r)))
        assertEquals(emptyList<String>(), decodeRecent(null))
        assertEquals(listOf("A", "B"), decodeRecent(" a,,B ,A"))
    }

    @Test fun emptyQueryShowsRecentThenDefaultsUpToSix() {
        assertEquals(DEFAULT_SYMBOLS, suggestSymbols("", emptyList(), all + DEFAULT_SYMBOLS))
        val s = suggestSymbols("", listOf("AVAXUSDT", "SUIUSDT"), all)
        assertEquals(listOf("AVAXUSDT", "SUIUSDT", "BTCUSDT", "ETHUSDT", "BNBUSDT", "SOLUSDT"), s)
        assertEquals(SUGGESTION_LIMIT, s.size)
    }

    @Test fun recentLimitedToSixAndToTradableSymbols() {
        val recent = listOf("GONEUSDT") + all.take(9)
        val s = suggestSymbols("", recent, all)
        assertEquals(6, s.size)
        assertEquals(false, "GONEUSDT" in s)
    }

    @Test fun emptyAvailableDoesNotFilterWhileExchangeInfoLoads() {
        assertEquals(listOf("XYZUSDT") + DEFAULT_SYMBOLS.take(5), suggestSymbols("", listOf("XYZUSDT"), emptyList()))
    }

    @Test fun searchRanksExactThenPrefixThenContains() {
        assertEquals(listOf("BTCUSDT", "BTCDOMUSDT", "ETHBTCUSDT", "WBTCUSDT"), suggestSymbols("btc", emptyList(), all))
        assertEquals(listOf("ETCUSDT", "ETHBTCUSDT", "ETHUSDT"), suggestSymbols("et", emptyList(), all))
    }

    @Test fun searchPrefersRecentInsideAGroupAndCapsAtSix() {
        assertEquals("ETHUSDT", suggestSymbols("ET", listOf("ETHUSDT"), all).first())
        val many = (1..20).map { "AB${it}USDT" }
        assertEquals(6, suggestSymbols("AB", emptyList(), many).size)
        assertEquals(emptyList<String>(), suggestSymbols("ZZZ", emptyList(), all))
    }

    @Test fun symbolNavIsConsumedOnce() {
        val nav = SymbolNav()
        assertNull(nav.pending.value)
        nav.request("SOLUSDT")
        assertEquals("SOLUSDT", nav.pending.value)
        nav.consume("ETHUSDT")
        assertEquals("SOLUSDT", nav.pending.value)
        nav.consume("SOLUSDT")
        assertNull(nav.pending.value)
    }
}
