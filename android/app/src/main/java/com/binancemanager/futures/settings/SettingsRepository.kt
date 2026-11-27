package com.binancemanager.futures.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

data class AppSettings(
    val activeAccountId: String? = null,
    val appLock: Boolean = false,
    val authBeforeOrder: Boolean = false,
    val secureKeyScreen: Boolean = true,
    val confirmOrders: Boolean = true,
    val lastSymbol: String = "BTCUSDT",
    val interval: String = "15m",
)

class SettingsRepository(private val context: Context) {
    private object K {
        val active = stringPreferencesKey("active_account")
        val appLock = booleanPreferencesKey("app_lock")
        val authBeforeOrder = booleanPreferencesKey("auth_before_order")
        val secureKeyScreen = booleanPreferencesKey("secure_key_screen")
        val confirmOrders = booleanPreferencesKey("confirm_orders")
        val lastSymbol = stringPreferencesKey("last_symbol")
        val interval = stringPreferencesKey("interval")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        val d = AppSettings()
        AppSettings(
            activeAccountId = p[K.active],
            appLock = p[K.appLock] ?: d.appLock,
            authBeforeOrder = p[K.authBeforeOrder] ?: d.authBeforeOrder,
            secureKeyScreen = p[K.secureKeyScreen] ?: d.secureKeyScreen,
            confirmOrders = p[K.confirmOrders] ?: d.confirmOrders,
            lastSymbol = p[K.lastSymbol] ?: d.lastSymbol,
            interval = p[K.interval] ?: d.interval,
        )
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit { block(it) }
    }

    suspend fun setActiveAccount(id: String?) = edit { if (id == null) it.remove(K.active) else it[K.active] = id }
    suspend fun setAppLock(v: Boolean) = edit { it[K.appLock] = v }
    suspend fun setAuthBeforeOrder(v: Boolean) = edit { it[K.authBeforeOrder] = v }
    suspend fun setSecureKeyScreen(v: Boolean) = edit { it[K.secureKeyScreen] = v }
    suspend fun setConfirmOrders(v: Boolean) = edit { it[K.confirmOrders] = v }
    suspend fun setLastSymbol(v: String) = edit { it[K.lastSymbol] = v }
    suspend fun setInterval(v: String) = edit { it[K.interval] = v }
}
