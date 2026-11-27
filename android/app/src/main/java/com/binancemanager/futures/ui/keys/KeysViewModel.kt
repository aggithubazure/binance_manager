package com.binancemanager.futures.ui.keys

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.account.Account
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.account.InvalidAccountInput
import com.binancemanager.futures.data.KeyManager
import com.binancemanager.futures.data.TestResult
import com.binancemanager.futures.data.TradingStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class KeysViewModel(
    private val keys: KeyManager,
    accounts: AccountRepository,
    val store: TradingStore,
) : ViewModel() {
    val accounts: StateFlow<List<Account>> = accounts.accounts

    private val _testing = MutableStateFlow<Set<String>>(emptySet())
    val testing: StateFlow<Set<String>> = _testing.asStateFlow()
    private val _result = MutableStateFlow<Pair<String, TestResult>?>(null)
    val result: StateFlow<Pair<String, TestResult>?> = _result.asStateFlow()

    /** @return null on success, otherwise a Vietnamese error message for the dialog. */
    suspend fun add(name: String, env: Env, key: String, secret: String): String? = try {
        keys.add(name, env, key, secret)
        store.ui.info("Đã thêm key '$name' (${env.label}).")
        null
    } catch (e: InvalidAccountInput) {
        e.message ?: "Thông tin key không hợp lệ."
    }

    fun rename(id: String, name: String) = viewModelScope.launch {
        try {
            keys.rename(id, name)
        } catch (e: InvalidAccountInput) {
            store.ui.error(e.message ?: "Tên không hợp lệ.")
        }
    }

    fun setEnabled(id: String, enabled: Boolean) = viewModelScope.launch { keys.setEnabled(id, enabled) }

    fun delete(a: Account) = viewModelScope.launch {
        keys.delete(a.id)
        store.ui.info("Đã xóa key '${a.name}' khỏi điện thoại.")
    }

    fun setActive(id: String) = viewModelScope.launch { keys.setActive(id) }

    fun test(id: String) = viewModelScope.launch {
        _testing.value = _testing.value + id
        val r = keys.test(id)
        _testing.value = _testing.value - id
        _result.value = id to r
    }

    fun clearResult() {
        _result.value = null
    }
}
