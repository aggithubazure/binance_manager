package com.binancemanager.futures.ui.positions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.account.Env
import com.binancemanager.futures.domain.ClosePositionRequest
import com.binancemanager.futures.domain.OpenOrder
import com.binancemanager.futures.domain.Position
import com.binancemanager.futures.domain.TpSlRequest
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.ui.common.Badge
import com.binancemanager.futures.ui.common.ChipRow
import com.binancemanager.futures.ui.common.ConfirmDialog
import com.binancemanager.futures.ui.common.DecimalField
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.common.Stat
import com.binancemanager.futures.ui.common.fmt
import com.binancemanager.futures.ui.common.fmtPct
import com.binancemanager.futures.ui.common.fmtPrice
import com.binancemanager.futures.ui.common.fmtSigned
import com.binancemanager.futures.ui.common.parseDecimal
import com.binancemanager.futures.ui.common.pnlColor
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Surface2
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import org.koin.androidx.compose.koinViewModel
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun PositionsScreen(vm: PositionsViewModel = koinViewModel()) {
    val store = vm.store
    val positions by store.positions.collectAsState()
    val orders by store.orders.collectAsState()
    val marks by store.marks.collectAsState()
    val session by store.session.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var confirmCancelAll by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Vị thế (${positions.size})") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Lệnh mở (${orders.size})") })
        }
        if (session.service == null) {
            Text("Chưa có API Key nào đang bật. Thêm key ở tab Key.", Modifier.padding(16.dp), color = TextDim)
            return@Column
        }
        if (tab == 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = { confirmCloseAll = true }, enabled = positions.isNotEmpty()) { Text("Đóng tất cả", color = Down) }
            }
            LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (positions.isEmpty()) item { Text("Không có vị thế đang mở.", color = TextDim) }
                items(positions, key = { it.key }) { p ->
                    PositionCard(p, marks[p.symbol]?.mark ?: p.markPrice, vm, store.rulesFor(p.symbol)?.priceDecimals ?: 2)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = { confirmCancelAll = true }, enabled = orders.isNotEmpty()) { Text("Hủy tất cả", color = Down) }
            }
            LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (orders.isEmpty()) item { Text("Không có lệnh đang mở.", color = TextDim) }
                items(orders, key = { it.orderId }) { o ->
                    OrderCard(o, marks[o.symbol]?.mark ?: 0.0, vm, store.rulesFor(o.symbol)?.priceDecimals ?: 2, store.rulesFor(o.symbol)?.qtyDecimals ?: 3)
                }
            }
        }
    }

    val mainnet = session.env == Env.MAINNET
    if (confirmCloseAll) {
        ConfirmDialog(
            "Đóng tất cả vị thế?",
            "Sẽ đóng ${positions.size} vị thế bằng lệnh Market" + if (mainnet) " trên MAINNET (tiền thật)." else " (Testnet).",
            "Đóng tất cả", { confirmCloseAll = false; vm.closeAll() }, { confirmCloseAll = false }, danger = true,
        )
    }
    if (confirmCancelAll) {
        ConfirmDialog(
            "Hủy tất cả lệnh?",
            "Sẽ hủy ${orders.size} lệnh đang mở (gồm cả TP/SL)" + if (mainnet) " trên MAINNET." else ".",
            "Hủy tất cả", { confirmCancelAll = false; vm.cancelAll() }, { confirmCancelAll = false }, danger = true,
        )
    }
}

@Composable
private fun PositionCard(p: Position, mark: Double, vm: PositionsViewModel, decimals: Int) {
    val pnl = p.pnlAt(mark)
    var tpSl by remember { mutableStateOf(false) }
    var close by remember { mutableStateOf(false) }
    var margin by remember { mutableStateOf(false) }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(p.symbol, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Badge(p.side, if (p.isLong) Up else Down)
            Badge("${if (p.marginType == "ISOLATED") "Isolated" else "Cross"} x${p.leverage}", TextDim)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("PnL (USDT)", fmtSigned(pnl), color = pnlColor(pnl))
            Stat("ROI", fmtPct(p.roeAt(mark)), color = pnlColor(pnl))
            Stat("Notional", fmt(kotlin.math.abs(p.size * mark)))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Khối lượng", fmt(p.size, 4), Modifier.weight(1f))
            Stat("Entry", fmtPrice(p.entryPrice, decimals), Modifier.weight(1f))
            Stat("Mark", fmtPrice(mark, decimals), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Thanh lý", if (p.liquidationPrice > 0) fmtPrice(p.liquidationPrice, decimals) else "-", Modifier.weight(1f))
            Stat("Margin", fmt(if (p.marginType == "ISOLATED") p.isolatedMargin else p.initialMargin), Modifier.weight(1f))
            Stat("TP / SL", "${p.takeProfit?.let { fmtPrice(it.stopPrice, decimals) } ?: "-"} / ${p.stopLoss?.let { fmtPrice(it.stopPrice, decimals) } ?: "-"}", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { tpSl = true }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text("TP/SL", fontSize = 12.sp) }
            if (p.marginType == "ISOLATED") {
                OutlinedButton(onClick = { margin = true }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text("Margin", fontSize = 12.sp) }
            }
            Button(
                onClick = { close = true },
                Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Down, contentColor = Color.White),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp),
            ) { Text("Đóng", fontSize = 12.sp) }
        }
    }
    if (tpSl) TpSlDialog(p, decimals, vm) { tpSl = false }
    if (close) CloseDialog(p, mark, decimals, vm) { close = false }
    if (margin) MarginDialog(p, vm) { margin = false }
}

@Composable
private fun TpSlDialog(p: Position, decimals: Int, vm: PositionsViewModel, onDismiss: () -> Unit) {
    var tp by remember { mutableStateOf(p.takeProfit?.let { fmtPrice(it.stopPrice, decimals) }.orEmpty()) }
    var sl by remember { mutableStateOf(p.stopLoss?.let { fmtPrice(it.stopPrice, decimals) }.orEmpty()) }
    var wt by remember { mutableStateOf(p.takeProfit?.workingType ?: p.stopLoss?.workingType ?: "MARK_PRICE") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("TP/SL ${p.symbol} (${p.side})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalField(tp, { tp = it }, "Take Profit (để trống = hủy)", Modifier.fillMaxWidth())
                DecimalField(sl, { sl = it }, "Stop Loss (để trống = hủy)", Modifier.fillMaxWidth())
                ChipRow(listOf("MARK_PRICE", "CONTRACT_PRICE"), wt, { if (it == "MARK_PRICE") "Mark price" else "Last price" }, { wt = it })
                Text("Lệnh TP/SL cũ sẽ bị hủy rồi đặt lại (closePosition).", fontSize = 12.sp, color = TextDim)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val tpV = parseDecimal(tp)
                val slV = parseDecimal(sl)
                val oldTp = p.takeProfit
                val oldSl = p.stopLoss
                fun changed(v: BigDecimal?, old: com.binancemanager.futures.domain.AttachedOrder?) =
                    v != null && (old == null || v.toDouble() != old.stopPrice)
                val req = TpSlRequest(
                    symbol = p.symbol,
                    positionSide = p.positionSide,
                    takeProfit = if (changed(tpV, oldTp)) TpSlSpec(tpV!!, wt) else null,
                    stopLoss = if (changed(slV, oldSl)) TpSlSpec(slV!!, wt) else null,
                    cancelTakeProfit = tp.isBlank() && oldTp != null,
                    cancelStopLoss = sl.isBlank() && oldSl != null,
                )
                if (req.takeProfit != null || req.stopLoss != null || req.cancelTakeProfit || req.cancelStopLoss) vm.setTpSl(req)
                onDismiss()
            }) { Text("Lưu") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}

@Composable
private fun CloseDialog(p: Position, mark: Double, decimals: Int, vm: PositionsViewModel, onDismiss: () -> Unit) {
    var market by remember { mutableStateOf(true) }
    var percent by remember { mutableStateOf(100) }
    var price by remember { mutableStateOf(fmtPrice(mark, decimals)) }
    var confirm by remember { mutableStateOf(false) }
    val req = ClosePositionRequest(
        p.symbol,
        p.positionSide,
        if (market) "MARKET" else "LIMIT",
        BigDecimal(percent),
        if (market) null else parseDecimal(price),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đóng ${p.symbol} (${p.side})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(listOf(true, false), market, { if (it) "Market" else "Limit" }, { market = it })
                ChipRow(listOf(25, 50, 75, 100), percent, { "$it%" }, { percent = it })
                if (!market) DecimalField(price, { price = it }, "Giá đóng", Modifier.fillMaxWidth(), suffix = "USDT")
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm = true }, enabled = market || req.price != null) { Text("Đóng", color = Down) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
    if (confirm) {
        ConfirmDialog(
            "Xác nhận đóng vị thế",
            "Đóng $percent% ${p.symbol} (${p.side}) bằng lệnh ${if (market) "Market" else "Limit @ $price"}?",
            "Xác nhận",
            { vm.close(req); confirm = false; onDismiss() },
            { confirm = false },
            danger = true,
        )
    }
}

@Composable
private fun MarginDialog(p: Position, vm: PositionsViewModel, onDismiss: () -> Unit) {
    var amount by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(true) }
    val v = parseDecimal(amount)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Margin ${p.symbol} (Isolated)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Margin hiện tại: ${fmt(p.isolatedMargin)} USDT", color = TextDim, fontSize = 13.sp)
                ChipRow(listOf(true, false), add, { if (it) "Nạp thêm" else "Rút bớt" }, { add = it })
                DecimalField(amount, { amount = it }, "Số tiền", Modifier.fillMaxWidth(), suffix = "USDT")
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.adjustMargin(p, v!!, add); onDismiss() }, enabled = v != null && v.signum() > 0) { Text("Xác nhận") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}

@Composable
private fun OrderCard(o: OpenOrder, mark: Double, vm: PositionsViewModel, priceDec: Int, qtyDec: Int) {
    var amend by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf(false) }
    val ref = o.refPrice(mark)
    val usdt = if (ref > 0) o.quantity * ref else 0.0
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(o.symbol, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Badge(o.side, if (o.side == "BUY") Up else Down)
            Badge(o.type, TextDim)
            if (o.reduceOnly) Badge("Reduce", TextDim)
            if (o.closePosition) Badge("Close", TextDim)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Giá", if (o.price > 0) fmtPrice(o.price, priceDec) else "-", Modifier.weight(1f))
            Stat("Kích hoạt", if (o.stopPrice > 0) fmtPrice(o.stopPrice, priceDec) else "-", Modifier.weight(1f))
            Stat(
                "Khối lượng",
                if (o.closePosition) "Toàn bộ" else "${fmt(o.quantity, qtyDec)}" + if (usdt > 0) "\n≈ ${fmt(usdt)} USDT" else "",
                Modifier.weight(1f),
            )
        }
        if (o.callbackRate != null) Text("Trailing ${o.callbackRate}%", fontSize = 12.sp, color = TextDim)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (o.type == "LIMIT") OutlinedButton(onClick = { amend = true }, Modifier.weight(1f)) { Text("Sửa") }
            OutlinedButton(onClick = { cancel = true }, Modifier.weight(1f)) { Text("Hủy", color = Down) }
        }
    }
    if (amend) AmendDialog(o, priceDec, qtyDec, vm) { amend = false }
    if (cancel) {
        ConfirmDialog("Hủy lệnh?", "Hủy lệnh #${o.orderId} ${o.symbol} ${o.side} ${o.type}?", "Hủy lệnh", { cancel = false; vm.cancel(o) }, { cancel = false }, danger = true)
    }
}

@Composable
private fun AmendDialog(o: OpenOrder, priceDec: Int, qtyDec: Int, vm: PositionsViewModel, onDismiss: () -> Unit) {
    var price by remember { mutableStateOf(fmtPrice(o.price, priceDec)) }
    var coin by remember { mutableStateOf(true) }
    var qty by remember { mutableStateOf(fmtPrice(o.quantity, qtyDec)) }
    val p = parseDecimal(price)
    val q = parseDecimal(qty)
    val coinQty = if (coin) q else if (p != null && p.signum() > 0) q?.divide(p, 12, RoundingMode.DOWN) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sửa lệnh ${o.symbol}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalField(price, { price = it }, "Giá", Modifier.fillMaxWidth(), suffix = "USDT")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DecimalField(qty, { qty = it }, "Khối lượng", Modifier.weight(1f), suffix = if (coin) "coin" else "USDT")
                    OutlinedButton(onClick = {
                        // switch unit and convert the current value so the order size stays the same
                        val pv = p
                        val qv = q
                        if (pv != null && qv != null && pv.signum() > 0) {
                            qty = if (coin) qv.multiply(pv).setScale(2, RoundingMode.DOWN).toPlainString()
                            else qv.divide(pv, qtyDec.coerceAtLeast(0), RoundingMode.DOWN).toPlainString()
                        }
                        coin = !coin
                    }) { Text(if (coin) "→ USDT" else "→ Coin", fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.amend(o, coinQty!!, p!!); onDismiss() },
                enabled = p != null && p.signum() > 0 && coinQty != null && coinQty.signum() > 0,
            ) { Text("Lưu") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}
