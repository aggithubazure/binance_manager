package com.binancemanager.futures.account

import android.content.Context
import com.binancemanager.futures.binance.RulesStore
import java.io.File

/** Stores the encrypted account blob in private SharedPreferences (excluded from backups). */
class PrefsAccountStorage(context: Context) : AccountStorage {
    private val prefs = context.getSharedPreferences("accounts_secure", Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY, null)

    override fun write(value: String) {
        prefs.edit().putString(KEY, value).apply()
    }

    private companion object {
        const val KEY = "accounts"
    }
}

/** Caches exchangeInfo rules as JSON in the app's private files dir. */
class FileRulesStore(dir: File) : RulesStore {
    private val file = File(dir, "exchange_rules.json")

    override fun read(env: Env): String? = File(file.parentFile, "exchange_rules_${env.name.lowercase()}.json").takeIf { it.exists() }?.readText()

    override fun write(env: Env, value: String) {
        File(file.parentFile, "exchange_rules_${env.name.lowercase()}.json").writeText(value)
    }
}
