package com.binancemanager.futures.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.binancemanager.futures.audit.AuditDao
import com.binancemanager.futures.audit.AuditEntity
import com.binancemanager.futures.data.Authenticator
import com.binancemanager.futures.data.TradingStore
import com.binancemanager.futures.notify.FillNotifier
import com.binancemanager.futures.notify.NotifyCategory
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.settings.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val repo: SettingsRepository,
    private val auditDao: AuditDao,
    private val authenticator: Authenticator,
    val store: TradingStore,
    private val notifier: FillNotifier,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = store.settings
    val audit: StateFlow<List<AuditEntity>> =
        auditDao.observe(500).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val authAvailable get() = authenticator.isAvailable()

    /** Turning a lock ON requires a successful authentication first, so the user cannot lock themselves out. */
    private fun lockSetting(enable: Boolean, title: String, apply: suspend (Boolean) -> Unit) = viewModelScope.launch {
        if (enable) {
            if (!authenticator.isAvailable()) {
                store.ui.error("Thiết bị chưa cài sinh trắc học / mã PIN / hình mở khóa. Hãy bật khóa màn hình trong Cài đặt hệ thống.")
                return@launch
            }
            if (!authenticator.authenticate(title)) {
                store.ui.error("Xác thực không thành công, chưa bật.")
                return@launch
            }
        }
        apply(enable)
    }

    fun setAppLock(v: Boolean) = lockSetting(v, "Bật khóa ứng dụng", repo::setAppLock)
    fun setAuthBeforeOrder(v: Boolean) = lockSetting(v, "Bật xác thực trước khi đặt lệnh", repo::setAuthBeforeOrder)
    fun setSecureKeyScreen(v: Boolean) = viewModelScope.launch { repo.setSecureKeyScreen(v) }
    fun setConfirmOrders(v: Boolean) = viewModelScope.launch { repo.setConfirmOrders(v) }
    fun clearAudit() = viewModelScope.launch { auditDao.clear() }
    fun setBackgroundNotify(v: Boolean) = viewModelScope.launch { repo.setBackgroundNotify(v) }
    fun setBootStart(v: Boolean) = viewModelScope.launch { repo.setBootStart(v) }
    fun setNotify(c: NotifyCategory, v: Boolean) = viewModelScope.launch { repo.setNotify(c, v) }
    fun sendTestNotification(c: NotifyCategory) = notifier.sendTest(c)
}
