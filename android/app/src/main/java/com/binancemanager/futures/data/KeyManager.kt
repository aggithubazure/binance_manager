package com.binancemanager.futures.data

import com.binancemanager.futures.account.Account
import com.binancemanager.futures.account.AccountRepository
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.audit.AuditRecord
import com.binancemanager.futures.audit.AuditSink
import com.binancemanager.futures.binance.BinanceClient
import com.binancemanager.futures.binance.BinanceException
import com.binancemanager.futures.binance.TimeSync
import com.binancemanager.futures.binance.bool
import com.binancemanager.futures.binance.jsonOf
import com.binancemanager.futures.binance.obj
import com.binancemanager.futures.crypto.DecryptionException
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

data class TestResult(val ok: Boolean, val message: String)

/** Add / rename / toggle / delete / test API keys. Everything stays on the phone; only masked keys are audited. */
class KeyManager(
    private val accounts: AccountRepository,
    private val settings: SettingsRepository,
    private val audit: AuditSink,
    private val http: OkHttpClient,
    private val timeSync: TimeSync,
) {
    private suspend fun record(action: String, account: Account?, extra: Map<String, Any?> = emptyMap()) {
        runCatching {
            audit.record(
                AuditRecord(
                    account?.id,
                    account?.name,
                    action,
                    null,
                    "success",
                    jsonOf(mapOf("masked_key" to account?.maskedKey, "env" to account?.env?.name) + extra),
                ),
            )
        }
    }

    suspend fun add(name: String, env: Env, apiKey: String, apiSecret: String): Account {
        val first = accounts.accounts.value.isEmpty()
        val acc = accounts.add(name, env, apiKey, apiSecret)
        if (first || settings.settings.first().activeAccountId == null) settings.setActiveAccount(acc.id)
        record("KEY_ADD", acc)
        return acc
    }

    suspend fun rename(id: String, name: String) {
        accounts.rename(id, name)
        record("KEY_RENAME", accounts.get(id), mapOf("new_name" to name))
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        accounts.setEnabled(id, enabled)
        record("KEY_TOGGLE", accounts.get(id), mapOf("enabled" to enabled))
    }

    suspend fun delete(id: String) {
        val acc = accounts.get(id)
        accounts.delete(id)
        if (settings.settings.first().activeAccountId == id) settings.setActiveAccount(null)
        record("KEY_DELETE", acc)
    }

    suspend fun setActive(id: String) = settings.setActiveAccount(id)

    /** GET /fapi/v2/account: validates key, secret, IP restriction and the Futures trading permission. */
    suspend fun test(id: String): TestResult {
        val acc = accounts.get(id) ?: return TestResult(false, "Không tìm thấy key.")
        val creds = try {
            accounts.credentials(id)
        } catch (e: DecryptionException) {
            return TestResult(false, "Không giải mã được key đã lưu. Hãy xóa và thêm lại key.")
        } ?: return TestResult(false, "Không tìm thấy key.")
        val client = BinanceClient(http, acc.env.restUrl, creds, timeSync)
        return try {
            runCatching { timeSync.sync(client) }
            val canTrade = client.account().obj().bool("canTrade")
            if (canTrade) {
                TestResult(true, "Kết nối thành công (${acc.env.label}). Key có quyền giao dịch Futures.")
            } else {
                TestResult(false, "Kết nối được nhưng key KHÔNG có quyền giao dịch Futures. Hãy bật 'Enable Futures' trong Binance.")
            }
        } catch (e: BinanceException) {
            TestResult(false, e.userMessage)
        }
    }
}
