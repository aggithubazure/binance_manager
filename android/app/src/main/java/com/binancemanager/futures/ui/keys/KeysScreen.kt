package com.binancemanager.futures.ui.keys

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.account.Account
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.ui.common.Badge
import com.binancemanager.futures.ui.common.ChipRow
import com.binancemanager.futures.ui.common.ConfirmDialog
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.Surface2
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun KeysScreen(vm: KeysViewModel = koinViewModel()) {
    val accounts by vm.accounts.collectAsState()
    val settings by vm.store.settings.collectAsState()
    val session by vm.store.session.collectAsState()
    val testing by vm.testing.collectAsState()
    val result by vm.result.collectAsState()
    var addDialog by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Account?>(null) }
    var deleting by remember { mutableStateOf<Account?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionCard {
                Text("Bảo mật API Key", fontWeight = FontWeight.Bold, color = Gold)
                Text(
                    "• Key được mã hóa bằng Android Keystore và chỉ lưu trên điện thoại này.\n" +
                        "• Chỉ bật quyền Enable Futures. TẮT Enable Withdrawals.\n" +
                        "• Nếu có thể, giới hạn IP trên Binance (Restrict access to trusted IPs only).\n" +
                        "• Thử bằng key Testnet trước khi dùng tiền thật.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        item {
            Button(onClick = { addDialog = true }, Modifier.fillMaxWidth()) { Text("+ Thêm API Key") }
        }
        if (accounts.isEmpty()) item { Text("Chưa có key nào. Hãy thêm key Binance Futures (Mainnet hoặc Testnet).", color = TextDim) }
        items(accounts, key = { it.id }) { a ->
            val active = session.account?.id == a.id
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(a.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Badge(a.env.label, if (a.env == Env.MAINNET) Down else Gold)
                    if (active) Badge("ĐANG DÙNG", Up)
                }
                Text(a.maskedKey, color = TextDim, fontSize = 13.sp)
                Text("Thêm lúc ${SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(a.createdAt))}", color = TextDim, fontSize = 11.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(if (a.enabled) "Đang bật" else "Đã tắt", fontSize = 13.sp)
                    Switch(a.enabled, { vm.setEnabled(a.id, it) })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { vm.setActive(a.id) },
                        enabled = a.enabled && !active,
                        modifier = Modifier.weight(1f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp),
                    ) { Text("Dùng", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { vm.test(a.id) },
                        enabled = a.id !in testing,
                        modifier = Modifier.weight(1.3f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp),
                    ) { Text(if (a.id in testing) "Đang thử..." else "Test", fontSize = 12.sp) }
                    OutlinedButton(onClick = { renaming = a }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp)) { Text("Đổi tên", fontSize = 12.sp) }
                    OutlinedButton(onClick = { deleting = a }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp)) { Text("Xóa", color = Down, fontSize = 12.sp) }
                }
            }
        }
    }

    if (addDialog) AddKeyDialog(vm) { addDialog = false }
    renaming?.let { a -> RenameDialog(a, { vm.rename(a.id, it); renaming = null }, { renaming = null }) }
    deleting?.let { a ->
        ConfirmDialog(
            "Xóa key '${a.name}'?",
            "Key ${a.maskedKey} (${a.env.label}) sẽ bị xóa vĩnh viễn khỏi điện thoại. Key trên Binance không bị ảnh hưởng.",
            "Xóa",
            { vm.delete(a); deleting = null },
            { deleting = null },
            danger = true,
        )
    }
    result?.let { (_, r) ->
        AlertDialog(
            onDismissRequest = vm::clearResult,
            title = { Text(if (r.ok) "Kết nối thành công" else "Kết nối thất bại", color = if (r.ok) Up else Down) },
            text = { Text(r.message) },
            confirmButton = { TextButton(onClick = vm::clearResult) { Text("Đóng") } },
            containerColor = Surface2,
        )
    }
}

@Composable
private fun AddKeyDialog(vm: KeysViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var env by remember { mutableStateOf(Env.TESTNET) }
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Thêm API Key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Tên gợi nhớ") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ChipRow(Env.entries, env, { it.label }, { env = it })
                if (env == Env.MAINNET) Text("MAINNET dùng tiền thật.", color = Down, fontSize = 12.sp)
                OutlinedTextField(
                    key, { key = it }, label = { Text("API Key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    visualTransformation = PasswordVisualTransformation(),
                )
                OutlinedTextField(
                    secret, { secret = it }, label = { Text("API Secret") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    visualTransformation = PasswordVisualTransformation(),
                )
                error?.let { Text(it, color = Down, fontSize = 12.sp) }
                Text("Secret chỉ được nhập một lần và sẽ không hiển thị lại.", color = TextDim, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    val err = vm.add(name, env, key, secret)
                    if (err == null) onDismiss() else error = err
                }
            }, enabled = name.isNotBlank() && key.isNotBlank() && secret.isNotBlank()) { Text("Lưu") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}

@Composable
private fun RenameDialog(a: Account, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(a.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đổi tên key") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Lưu") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}
