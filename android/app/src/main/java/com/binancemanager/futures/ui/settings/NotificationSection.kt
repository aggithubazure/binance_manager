package com.binancemanager.futures.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.binancemanager.futures.notify.NotifyCategory
import com.binancemanager.futures.settings.AppSettings
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.TextDim

private fun notificationsAllowed(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled() &&
    (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

private fun ignoringBatteryOptimizations(c: Context) =
    c.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(c.packageName) == true

@Composable
internal fun NotificationSection(vm: SettingsViewModel, s: AppSettings) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(notificationsAllowed(context)) }
    var batteryOk by remember { mutableStateOf(ignoringBatteryOptimizations(context)) }
    var wantBackground by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        allowed = notificationsAllowed(context)
        batteryOk = ignoringBatteryOptimizations(context)
        onPauseOrDispose {}
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = notificationsAllowed(context)
        if (granted && wantBackground) vm.setBackgroundNotify(true)
        else if (wantBackground) vm.store.ui.error("Cần cấp quyền thông báo để bật theo dõi khớp lệnh nền.")
        wantBackground = false
    }

    SectionCard {
        Text("Thông báo khớp lệnh", fontWeight = FontWeight.Bold, color = Gold)
        if (!allowed) {
            Text("Thông báo của ứng dụng đang bị tắt. Hãy cấp quyền để nhận thông báo khi ở nền.", color = Down, fontSize = 12.sp)
            OutlinedButton(
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowedByPermission(context)) {
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Cấp quyền thông báo") }
        }
        ToggleRow("Entry khớp", "Lệnh mở vị thế khớp (kể cả khớp một phần).", s.notifyEntry) { vm.setNotify(NotifyCategory.ENTRY, it) }
        ToggleRow("TP khớp", "Take Profit khớp, kèm PnL đã chốt.", s.notifyTp) { vm.setNotify(NotifyCategory.TP, it) }
        ToggleRow("SL khớp", "Stop Loss / Trailing Stop khớp, kèm PnL.", s.notifySl) { vm.setNotify(NotifyCategory.SL, it) }
        ToggleRow("Khác", "Thanh lý, ADL, margin call, đóng vị thế, lệnh bị hủy/hết hạn/từ chối.", s.notifyOther) { vm.setNotify(NotifyCategory.OTHER, it) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Thử Entry" to NotifyCategory.ENTRY, "Thử TP" to NotifyCategory.TP, "Thử SL" to NotifyCategory.SL, "Thử khác" to NotifyCategory.OTHER)
                .forEach { (label, c) ->
                    OutlinedButton(onClick = { vm.sendTestNotification(c) }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp)) {
                        Text(label, fontSize = 11.sp, maxLines = 1)
                    }
                }
        }
        OutlinedButton(
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Đổi âm báo từng loại (cài đặt hệ thống)") }
        Text("Mỗi loại có âm báo và kiểu rung riêng. Khi app đang mở chỉ hiện thanh thông báo trong app và phát âm, không đẩy thông báo hệ thống.", color = TextDim, fontSize = 11.sp)

        ToggleRow(
            "Thông báo khớp lệnh nền",
            "Chạy dịch vụ nền (có thông báo thường trực nhỏ) giữ kết nối user data stream của các tài khoản đang bật để báo khớp lệnh ngay cả khi đóng app. Tốn pin/dữ liệu hơn.",
            s.backgroundNotify,
        ) { on ->
            if (!on) {
                vm.setBackgroundNotify(false)
            } else if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowedByPermission(context)) {
                wantBackground = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                vm.setBackgroundNotify(true)
            }
        }
        if (s.backgroundNotify) {
            ToggleRow("Tự chạy lại sau khi khởi động máy", "Khởi động lại dịch vụ nền sau reboot hoặc cập nhật app.", s.bootStart, vm::setBootStart)
            if (!batteryOk) {
                Text(
                    "Để Android không dừng dịch vụ khi tắt màn hình: bấm nút dưới, chọn Binance Futures → \"Không tối ưu hóa\" / \"Không hạn chế\". " +
                        "Một số máy (Xiaomi, Oppo, Samsung...) còn cần bật \"Tự khởi chạy\" và khóa app trong danh sách gần đây.",
                    color = TextDim,
                    fontSize = 11.sp,
                )
                OutlinedButton(
                    onClick = { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Bỏ tối ưu pin") }
            } else {
                Text("Đã bỏ tối ưu pin cho ứng dụng.", color = TextDim, fontSize = 11.sp)
            }
        }
    }
}

private fun notificationsAllowedByPermission(c: Context) =
    ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
