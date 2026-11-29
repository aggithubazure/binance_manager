package com.binancemanager.futures.account

import com.binancemanager.futures.crypto.SecretCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID

/**
 * [marketWsUrl] is the base for `<base>/ws/<stream>` market streams (kline, markPrice...).
 * Mainnet legacy `wss://fstream.binance.com/ws` was retired on 2026-04-23: market data lives under `/market`,
 * user data under `/private`. Testnet is kept on its legacy host.
 */
enum class Env(val label: String, val restUrl: String, val marketWsUrl: String, private val privateWsUrl: String?) {
    MAINNET("Mainnet", "https://fapi.binance.com", "wss://fstream.binance.com/market", "wss://fstream.binance.com/private"),
    TESTNET("Testnet", "https://testnet.binancefuture.com", "wss://stream.binancefuture.com", null),
    ;

    /** User data stream URL for a listenKey (never log it). */
    fun userStreamUrl(listenKey: String): String =
        if (privateWsUrl != null) "$privateWsUrl/ws?listenKey=$listenKey&events=$USER_EVENTS" else "$marketWsUrl/ws/$listenKey"

    companion object {
        const val USER_EVENTS = "ORDER_TRADE_UPDATE/ACCOUNT_UPDATE/ACCOUNT_CONFIG_UPDATE/MARGIN_CALL/ALGO_UPDATE"
    }
}

/** Public, non-secret view of a stored key. [maskedKey] is the only representation of the key shown in the UI. */
data class Account(
    val id: String,
    val name: String,
    val env: Env,
    val maskedKey: String,
    val enabled: Boolean,
    val createdAt: Long,
)

class Credentials(val apiKey: String, val apiSecret: String) {
    override fun toString() = "Credentials(apiKey=${maskKey(apiKey)}, apiSecret=***)"
}

fun maskKey(key: String): String =
    if (key.length <= 8) "*".repeat(key.length) else key.take(4) + "..." + key.takeLast(4)

/** Raw persistence of the serialized account list (SharedPreferences in the app, memory in tests). */
interface AccountStorage {
    fun read(): String?
    fun write(value: String)
}

class InMemoryAccountStorage(var value: String? = null) : AccountStorage {
    override fun read() = value
    override fun write(value: String) {
        this.value = value
    }
}

class InvalidAccountInput(message: String) : Exception(message)

@Serializable
internal data class StoredAccount(
    val id: String,
    val name: String,
    val env: String,
    val maskedKey: String,
    val enabled: Boolean,
    val createdAt: Long,
    val keyEnc: String,
    val secretEnc: String,
)

/**
 * Accounts with API key/secret encrypted by [cipher]. Only ciphertext is ever persisted;
 * plaintext credentials leave this class only through [credentials].
 */
class AccountRepository(
    private val storage: AccountStorage,
    private val cipher: SecretCipher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val _accounts = MutableStateFlow(load().mapNotNull { it.toAccountOrNull() })
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    private fun load(): List<StoredAccount> = runCatching {
        storage.read()?.let { json.decodeFromString<List<StoredAccount>>(it) }
    }.getOrNull() ?: emptyList()

    private fun commit(list: List<StoredAccount>) {
        storage.write(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(StoredAccount.serializer()), list))
        _accounts.value = list.mapNotNull { it.toAccountOrNull() }
    }

    // A record with an unknown env (e.g. written by another version) is hidden but kept on disk, never a crash.
    private fun StoredAccount.toAccountOrNull() =
        Env.entries.firstOrNull { it.name == env }?.let { Account(id, name, it, maskedKey, enabled, createdAt) }

    private fun StoredAccount.toAccount() = toAccountOrNull() ?: throw InvalidAccountInput("Môi trường key không hợp lệ.")

    private fun enc(text: String) = Base64.getEncoder().encodeToString(cipher.encrypt(text.toByteArray(Charsets.UTF_8)))
    private fun dec(text: String) = String(cipher.decrypt(Base64.getDecoder().decode(text)), Charsets.UTF_8)

    fun add(name: String, env: Env, apiKey: String, apiSecret: String): Account = synchronized(lock) {
        val key = apiKey.trim()
        val secret = apiSecret.trim()
        validate(name, key, secret)
        val stored = StoredAccount(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            env = env.name,
            maskedKey = maskKey(key),
            enabled = true,
            createdAt = clock(),
            keyEnc = enc(key),
            secretEnc = enc(secret),
        )
        commit(load() + stored)
        stored.toAccount()
    }

    fun rename(id: String, name: String) = synchronized(lock) {
        if (name.isBlank()) throw InvalidAccountInput("Tên không được để trống.")
        commit(load().map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    fun setEnabled(id: String, enabled: Boolean) = synchronized(lock) {
        commit(load().map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun delete(id: String) = synchronized(lock) {
        commit(load().filterNot { it.id == id })
    }

    fun get(id: String): Account? = _accounts.value.firstOrNull { it.id == id }

    fun credentials(id: String): Credentials? = synchronized(lock) {
        val stored = load().firstOrNull { it.id == id } ?: return null
        try {
            Credentials(dec(stored.keyEnc), dec(stored.secretEnc))
        } catch (e: com.binancemanager.futures.crypto.DecryptionException) {
            throw e
        } catch (e: Exception) {
            // Corrupt base64, Keystore failure, ...: callers handle DecryptionException with a clear message.
            throw com.binancemanager.futures.crypto.DecryptionException(e)
        }
    }

    companion object {
        private fun isPrintableAscii(c: Char) = c.code in 0x21..0x7E

        fun validate(name: String, key: String, secret: String) {
            if (name.isBlank()) throw InvalidAccountInput("Hãy nhập tên gợi nhớ cho key.")
            if (key.length < 16 || !key.all(::isPrintableAscii)) throw InvalidAccountInput("API Key không hợp lệ (quá ngắn, chứa khoảng trắng hoặc ký tự lạ như dấu tiếng Việt/ký tự ẩn).")
            if (secret.length < 16 || !secret.all(::isPrintableAscii)) throw InvalidAccountInput("API Secret không hợp lệ (quá ngắn, chứa khoảng trắng hoặc ký tự lạ như dấu tiếng Việt/ký tự ẩn).")
        }
    }
}
