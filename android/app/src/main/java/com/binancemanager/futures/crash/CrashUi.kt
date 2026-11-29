package com.binancemanager.futures.crash

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.ui.theme.Bg
import com.binancemanager.futures.ui.theme.TextDim

private const val SHOWN_CHARS = 6000

/** Shown on the launch after a crash. The report holds no API key or secret. */
@Composable
fun CrashReportDialog(report: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ứng dụng đã gặp lỗi ở lần chạy trước") },
        text = {
            Column {
                Text("Báo cáo lỗi lưu cục bộ (không chứa API key/secret). Hãy sao chép và gửi cho người hỗ trợ.", fontSize = 12.sp, color = TextDim)
                Text(
                    report.takeLast(SHOWN_CHARS),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 8.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = { TextButton(onClick = { CrashReporter.copyToClipboard(context, report) }) { Text("Sao chép") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Đóng") } },
    )
}

/** Fallback UI when the app could not even initialise: shows the report instead of closing. */
@Composable
fun StartupFailureScreen(report: String, onRetryClear: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().background(Bg).padding(16.dp)) {
        Text("Không khởi động được ứng dụng", fontSize = 18.sp)
        Text("Dữ liệu key của bạn không bị xóa. Hãy sao chép báo cáo bên dưới để chẩn đoán.", fontSize = 12.sp, color = TextDim, modifier = Modifier.padding(vertical = 8.dp))
        Text(report.takeLast(SHOWN_CHARS), fontSize = 10.sp, modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))
        Row {
            Button(onClick = { CrashReporter.copyToClipboard(context, report) }) { Text("Sao chép báo cáo") }
            TextButton(onClick = onRetryClear) { Text("Xóa báo cáo") }
        }
    }
}
