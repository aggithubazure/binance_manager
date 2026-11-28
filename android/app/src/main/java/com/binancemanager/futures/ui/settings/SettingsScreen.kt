package com.binancemanager.futures.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.audit.AuditEntity
import com.binancemanager.futures.audit.auditActionLabel
import com.binancemanager.futures.ui.common.ConfirmDialog
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(vm: SettingsViewModel = koinViewModel()) {
    var showAudit by remember { mutableStateOf(false) }
    if (showAudit) {
        AuditScreen(vm) { showAudit = false }
        return
    }
    val s by vm.settings.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard {
            Text("Bảo mật", fontWeight = FontWeight.Bold, color = Gold)
            ToggleRow("Khóa ứng dụng (sinh trắc học / PIN)", "Yêu cầu xác thực mỗi khi mở lại app.", s.appLock, vm::setAppLock)
            ToggleRow("Xác thực trước khi đặt lệnh", "Hỏi vân tay/PIN trước mỗi thao tác giao dịch.", s.authBeforeOrder, vm::setAuthBeforeOrder)
            ToggleRow("Chặn chụp màn hình ở tab Key", "FLAG_SECURE: ẩn nội dung khỏi ảnh chụp và danh sách ứng dụng gần đây.", s.secureKeyScreen, vm::setSecureKeyScreen)
            if (!vm.authAvailable) Text("Thiết bị chưa có khóa màn hình/sinh trắc học nên chưa thể bật các khóa trên.", color = Down, fontSize = 12.sp)
        }
        SectionCard {
            Text("Giao dịch", fontWeight = FontWeight.Bold, color = Gold)
            ToggleRow("Xác nhận trước khi đặt lệnh", "Luôn bật khi dùng Mainnet.", s.confirmOrders, vm::setConfirmOrders)
        }
        NotificationSection(vm, s)
        SectionCard {
            Text("Nhật ký (Audit log)", fontWeight = FontWeight.Bold, color = Gold)
            Text("Lịch sử đặt lệnh, sửa TP/SL, đóng, hủy, thêm/xóa key. Chỉ lưu trên máy, không chứa secret.", color = TextDim, fontSize = 13.sp)
            OutlinedButton(onClick = { showAudit = true }, Modifier.fillMaxWidth()) { Text("Xem nhật ký") }
        }
        SectionCard {
            Text("Về ứng dụng", fontWeight = FontWeight.Bold, color = Gold)
            Text(
                "Ứng dụng chạy độc lập, gọi trực tiếp Binance Futures từ điện thoại; không qua máy chủ trung gian. " +
                    "Giao dịch futures có rủi ro cao. Người dùng tự chịu trách nhiệm.",
                color = TextDim,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
internal fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            Text(subtitle, color = TextDim, fontSize = 11.sp)
        }
        Switch(checked, onChange)
    }
}

private val fmtTs = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US)

@Composable
private fun AuditScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val rows by vm.audit.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại") }
            Text("Nhật ký (${rows.size})", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { confirmClear = true }, enabled = rows.isNotEmpty()) { Text("Xóa", color = Down) }
        }
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rows.isEmpty()) item { Text("Chưa có hoạt động nào.", color = TextDim) }
            items(rows, key = { it.id }) { AuditRow(it) }
        }
    }
    if (confirmClear) {
        ConfirmDialog("Xóa toàn bộ nhật ký?", "Thao tác này không thể hoàn tác.", "Xóa", { vm.clearAudit(); confirmClear = false }, { confirmClear = false }, danger = true)
    }
}

@Composable
private fun AuditRow(e: AuditEntity) {
    val ok = e.status == "success"
    SectionCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(auditActionLabel(e.action) + (e.symbol?.let { " • $it" } ?: ""), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(if (ok) "OK" else "LỖI", color = if (ok) Up else Down, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Text("${fmtTs.format(Date(e.ts))} • ${e.accountName ?: "-"}", color = TextDim, fontSize = 11.sp)
        e.error?.let { Text(it, color = Down, fontSize = 12.sp) }
        Text(e.payload.take(300), color = TextDim, fontSize = 11.sp)
    }
}
