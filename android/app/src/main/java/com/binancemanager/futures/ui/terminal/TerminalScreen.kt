package com.binancemanager.futures.ui.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.binancemanager.futures.domain.PendingTpSl
import com.binancemanager.futures.domain.SUGGESTION_LIMIT
import com.binancemanager.futures.domain.suggestSymbols
import com.binancemanager.futures.domain.buildOverlayLines
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.ui.common.Badge
import com.binancemanager.futures.ui.common.ChipRow
import com.binancemanager.futures.ui.common.ConfirmDialog
import com.binancemanager.futures.ui.common.DecimalField
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.common.fmtPrice
import com.binancemanager.futures.ui.common.fmtPct
import com.binancemanager.futures.ui.common.pnlColor
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.Surface2
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

@Composable
fun TerminalScreen(vm: TerminalViewModel = koinViewModel()) {
    val store = vm.store
    val state by vm.state.collectAsState()
    val session by store.session.collectAsState()
    val marks by store.marks.collectAsState()
    val symbols by store.symbols.collectAsState()
    val positions by store.positions.collectAsState()
    val balance by store.balance.collectAsState()
    val settings by store.settings.collectAsState()
    val scope = rememberCoroutineScope()

    // The kline socket only lives while the screen is visible.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) vm.startStream()
            if (e == Lifecycle.Event.ON_STOP) vm.stopStream()
        }
        owner.lifecycle.addObserver(obs)
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) vm.startStream()
        onDispose {
            owner.lifecycle.removeObserver(obs)
            vm.stopStream()
        }
    }

    val rules = store.rulesFor(state.symbol)
    val decimals = rules?.priceDecimals ?: 2
    val mark = marks[state.symbol]
    val myPositions = positions.filter { it.symbol == state.symbol }

    var form by remember { mutableStateOf(OrderForm()) }
    var pickSymbol by remember { mutableStateOf(false) }
    var leverageDialog by remember { mutableStateOf(false) }
    var marginDialog by remember { mutableStateOf(false) }
    var modeDialog by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }

    val orders by store.orders.collectAsState()
    val pendingRev by store.pendingRev.collectAsState()
    var pendingTpSl by remember { mutableStateOf<List<PendingTpSl>>(emptyList()) }
    LaunchedEffect(pendingRev, orders) { pendingTpSl = store.pendingTpSl() }
    val lines = remember(state.symbol, mark?.mark, positions, orders, pendingTpSl) {
        buildOverlayLines(state.symbol, mark?.mark, positions, orders, pendingTpSl).map { it.toChartLine() }
    }

    fun submit(side: String) {
        try {
            buildOrderRequest(form, state.symbol, side, state.dualSide, mark?.mark?.let { java.math.BigDecimal.valueOf(it) }, state.leverage ?: 1)
            if (settings.confirmOrders || session.env == Env.MAINNET) pending = side else place(vm, form, side, scope)
        } catch (e: IllegalArgumentException) {
            store.ui.error(e.message ?: "Dữ liệu không hợp lệ.")
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.clickable { pickSymbol = true }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(state.symbol, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Icon(Icons.Default.ArrowDropDown, contentDescription = "Chọn symbol")
                Text("Perp", color = TextDim, fontSize = 12.sp)
            }
            IconButton(onClick = { vm.refreshAll() }) { Icon(Icons.Default.Refresh, contentDescription = "Làm mới") }
        }

        val last = state.candles.lastOrNull()?.close
        val first = state.candles.firstOrNull()?.open
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(fmtPrice(mark?.mark ?: last ?: 0.0, decimals), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Gold)
                Text("Mark price", fontSize = 11.sp, color = TextDim)
            }
            Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                Text("Last ${fmtPrice(last ?: 0.0, decimals)}", fontSize = 13.sp)
                if (last != null && first != null && first > 0) {
                    Text(fmtPct((last - first) / first * 100), fontSize = 12.sp, color = pnlColor(last - first))
                }
                mark?.let {
                    Text("Funding ${"%.4f".format(it.fundingRate * 100)}%", fontSize = 12.sp, color = TextDim)
                }
            }
        }

        ChipRow(INTERVALS, state.interval, ::intervalLabel, vm::selectInterval)
        CandleChart(
            candles = state.candles,
            lines = lines,
            decimals = decimals,
            resetKey = state.symbol + state.interval,
            onNeedOlder = vm::loadOlder,
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { leverageDialog = true }, modifier = Modifier.weight(1f)) {
                Text(state.leverage?.let { "x$it" } ?: "Đòn bẩy", fontSize = 13.sp)
            }
            OutlinedButton(onClick = { marginDialog = true }, modifier = Modifier.weight(1f)) {
                Text(state.marginType?.let { if (it == "ISOLATED") "Isolated" else "Cross" } ?: "Margin", fontSize = 13.sp)
            }
            OutlinedButton(onClick = { modeDialog = true }, modifier = Modifier.weight(1f)) {
                Text(if (state.dualSide) "Hedge" else "One-Way", fontSize = 13.sp)
            }
        }

        if (session.service == null) {
            SectionCard {
                Text("Chưa có API Key nào đang bật", fontWeight = FontWeight.Bold)
                Text("Biểu đồ và giá hiển thị công khai. Hãy thêm key ở tab Key để đặt lệnh.", color = TextDim, fontSize = 13.sp)
            }
        } else {
            if (session.env == Env.MAINNET) Badge("MAINNET - TIỀN THẬT", Down)
            else Badge("TESTNET", Gold)
            OrderFormCard(
                form = form,
                onForm = { form = it },
                hedge = state.dualSide,
                available = balance?.available ?: 0.0,
                leverage = state.leverage ?: 1,
                mark = mark?.mark ?: last ?: 0.0,
                rules = rules,
                enabled = true,
                onSubmit = ::submit,
            )
        }
        if (myPositions.isNotEmpty()) {
            SectionCard {
                Text("Vị thế ${state.symbol}", fontWeight = FontWeight.Bold)
                myPositions.forEach { p ->
                    val m = mark?.mark ?: p.markPrice
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${p.side} ${fmtPrice(p.size, rules?.qtyDecimals ?: 3)}", color = if (p.isLong) Up else Down)
                        Text("${fmtPct(p.roeAt(m))}  (${com.binancemanager.futures.ui.common.fmtSigned(p.pnlAt(m))} USDT)", color = pnlColor(p.pnlAt(m)))
                    }
                }
            }
        }
    }

    val side = pending
    if (side != null) {
        val env = session.env
        ConfirmDialog(
            title = if (env == Env.MAINNET) "Xác nhận đặt lệnh (MAINNET)" else "Xác nhận đặt lệnh (Testnet)",
            text = describeOrder(form, state.symbol, side, rules) +
                if (env == Env.MAINNET) "\n\nĐây là tài khoản thật, lệnh sẽ dùng tiền thật." else "",
            confirmLabel = "Đặt lệnh",
            danger = env == Env.MAINNET,
            onConfirm = {
                pending = null
                place(vm, form, side, scope)
            },
            onDismiss = { pending = null },
        )
    }

    if (pickSymbol) {
        SymbolPicker(
            symbols = symbols.map { it.symbol },
            recent = settings.recentSymbols,
            current = state.symbol,
            onPick = { vm.selectSymbol(it); pickSymbol = false },
            onDismiss = { pickSymbol = false },
        )
    }
    if (leverageDialog) {
        LeverageDialog(state.leverage ?: 1, state.symbol, onApply = { vm.setLeverage(it); leverageDialog = false }, onDismiss = { leverageDialog = false })
    }
    if (marginDialog) {
        ChoiceDialog(
            title = "Chế độ ký quỹ ${state.symbol}",
            options = listOf("CROSSED" to "Cross", "ISOLATED" to "Isolated"),
            current = state.marginType?.let { if (it == "ISOLATED") "ISOLATED" else "CROSSED" },
            note = "Không đổi được khi đang có vị thế hoặc lệnh mở của symbol này.",
            onApply = { vm.setMarginType(it); marginDialog = false },
            onDismiss = { marginDialog = false },
        )
    }
    if (modeDialog) {
        ChoiceDialog(
            title = "Chế độ vị thế (toàn tài khoản)",
            options = listOf("ONE" to "One-Way", "HEDGE" to "Hedge"),
            current = if (state.dualSide) "HEDGE" else "ONE",
            note = "Không đổi được khi đang có vị thế hoặc lệnh mở.",
            onApply = { vm.setPositionMode(it == "HEDGE"); modeDialog = false },
            onDismiss = { modeDialog = false },
        )
    }
}

private fun place(vm: TerminalViewModel, form: OrderForm, side: String, scope: kotlinx.coroutines.CoroutineScope) {
    val st = vm.state.value
    val req = try {
        val markNow = vm.store.marks.value[st.symbol]?.mark?.let { java.math.BigDecimal.valueOf(it) }
        buildOrderRequest(form, st.symbol, side, st.dualSide, markNow, st.leverage ?: 1)
    } catch (e: IllegalArgumentException) {
        vm.store.ui.error(e.message ?: "Dữ liệu không hợp lệ.")
        return
    }
    scope.launch { vm.store.placeOrder(req) }
}

@Composable
private fun SymbolPicker(symbols: List<String>, recent: List<String>, current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = remember(query, symbols, recent) { suggestSymbols(query, recent, symbols) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chọn cặp giao dịch") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text("Tìm (BTC, ETH...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (symbols.isEmpty()) Text("Đang tải danh sách...", color = TextDim, modifier = Modifier.padding(top = 8.dp))
                Text(
                    if (query.isBlank()) "Xem gần đây" else "Kết quả (tối đa $SUGGESTION_LIMIT)",
                    color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
                )
                if (shown.isEmpty() && query.isNotBlank() && symbols.isNotEmpty()) {
                    Text("Không tìm thấy cặp phù hợp.", color = TextDim, modifier = Modifier.padding(top = 8.dp))
                }
                shown.forEach { s ->
                    Text(
                        s,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 10.dp),
                        color = if (s == current) Gold else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (s == current) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Đóng") } },
        containerColor = Surface2,
    )
}
@Composable
private fun LeverageDialog(current: Int, symbol: String, onApply: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    val value = text.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đòn bẩy $symbol") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalField(text, { text = it.filter(Char::isDigit) }, "Đòn bẩy (1-125)", Modifier.fillMaxWidth(), suffix = "x")
                ChipRow(listOf(1, 3, 5, 10, 20, 50, 100, 125), value ?: -1, { "x$it" }, { text = it.toString() })
            }
        },
        confirmButton = {
            TextButton(onClick = { value?.let(onApply) }, enabled = value != null && value in 1..125) { Text("Áp dụng") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}

@Composable
internal fun ChoiceDialog(
    title: String,
    options: List<Pair<String, String>>,
    current: String?,
    note: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(current ?: options.first().first) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(options.map { it.first }, selected, { k -> options.first { it.first == k }.second }, { selected = it })
                Text(note, color = TextDim, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onApply(selected) }) { Text("Áp dụng") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}

