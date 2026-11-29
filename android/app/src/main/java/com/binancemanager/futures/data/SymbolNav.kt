package com.binancemanager.futures.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One-shot request from other tabs to show a symbol in the Terminal; consumed once by the Terminal. */
class SymbolNav {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    fun request(symbol: String) {
        _pending.value = symbol
    }

    fun consume(symbol: String) {
        _pending.compareAndSet(symbol, null)
    }
}
