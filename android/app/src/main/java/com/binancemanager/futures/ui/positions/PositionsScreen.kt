package com.binancemanager.futures.ui.positions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.LaunchedEffect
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
import com.binancemanager.futures.domain.PendingTpSl
import com.binancemanager.futures.domain.Position
import com.binancemanager.futures.domain.TpSlKind
import com.binancemanager.futures.domain.TpSlRequest
import com.binancemanager.futures.domain.estimatePnl
import com.binancemanager.futures.domain.planClose
import com.binancemanager.futures.domain.tpSlPreview
import com.binancemanager.futures.binance.fmt
import com.binancemanager.futures.ui.common.TpSlPreviewBlock
import com.binancemanager.futures.domain.TpSlSpec
import com.binancemanager.futures.domain.isOpeningOrder
import com.binancemanager.futures.domain.tpSlPriceFromRoi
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
fun PositionsScreen(onOpenChart: (String) -> Unit = {}, vm: PositionsViewModel = koinViewModel()) {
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
                    PositionCard(p, marks[p.symbol]?.mark ?: p.markPrice, vm, store.rulesFor(p.symbol)?.priceDecimals ?: 2, onOpenChart)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = { confirmCancelAll = true }, enabled = orders.isNotEmpty()) { Text("Hủy tất cả", color = Down) }
            }
            LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (orders.isEmpty()) item { Text("Không có lệnh đang mở.", color = TextDim) }
                items(orders, key = { it.orderId }) { o ->
                    OrderCard(o, marks[o.symbol]?.mark ?: 0.0, vm, store.rulesFor(o.symbol)?.priceDecimals ?: 2, store.rulesFor(o.symbol)?.qtyDecimals ?: 3, onOpenChart)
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
private fun PositionCard(p: Position, mark: Double, vm: PositionsViewModel, decimals: Int, onOpenChart: (String) -> Unit) {
    val pnl = p.pnlAt(mark)
    var tpSl by remember { mutableStateOf(false) }
    var close by remember { mutableStateOf(false) }
    var margin by remember { mutableStateOf(false) }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SymbolLink(p.symbol, onOpenChart)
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
    if (tpSl) TpSlDialog(p, mark, decimals, vm) { tpSl = false }
    if (close) CloseDialog(p, mark, decimals, vm) { close = false }
    if (margin) MarginDialog(p, vm) { margin = false }
}

@Composable
private fun TpSlFields(
    tp: String,
    onTp: (String) -> Unit,
    sl: String,
    onSl: (String) -> Unit,
    entry: BigDecimal?,
    isLong: Boolean,
    leverage: Int,
    decimals: Int,
    tpLabel: String = "Take Profit (để trống = hủy)",
    slLabel: String = "Stop Loss (để trống = hủy)",
    qty: BigDecimal? = null,
    ref: BigDecimal? = entry,
) {
    var roi by remember { mutableStateOf(false) }
    var tpRoi by remember { mutableStateOf("") }
    var slRoi by remember { mutableStateOf("") }
    fun fromRoi(text: String, kind: TpSlKind): String? {
        val v = parseDecimal(text) ?: return null
        return entry?.let { tpSlPriceFromRoi(isLong, kind, it, v, leverage) }?.setScale(decimals.coerceIn(0, 10), RoundingMode.HALF_UP)?.toPlainString()
    }
    DecimalField(tp, { onTp(it) }, tpLabel, Modifier.fillMaxWidth(), suffix = "USDT")
    DecimalField(sl, { onSl(it) }, slLabel, Modifier.fillMaxWidth(), suffix = "USDT")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Nhập theo: ", color = TextDim, fontSize = 12.sp)
        ChipRow(listOf(false, true), roi, { if (it) "ROI %" else "Giá" }, { roi = it })
    }
    if (roi) {
        if (entry == null) {
            Text("Chưa có giá vào để quy đổi ROI%. Hãy nhập giá.", color = Down, fontSize = 11.sp)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalField(tpRoi, { tpRoi = it; fromRoi(it, TpSlKind.TAKE_PROFIT)?.let(onTp) }, "TP ROI", Modifier.weight(1f), suffix = "%")
                DecimalField(slRoi, { slRoi = it; fromRoi(it, TpSlKind.STOP_LOSS)?.let(onSl) }, "SL ROI", Modifier.weight(1f), suffix = "%")
            }
            Text(
                "ROI% tính trên ký quỹ (x$leverage) so với giá vào ${entry.stripTrailingZeros().toPlainString()}; giá tương ứng được điền ở trên.",
                color = TextDim, fontSize = 11.sp,
            )
        }
    }
    Text(
        if (isLong) "Long: TP phải > giá hiện tại, SL phải < giá hiện tại." else "Short: TP phải < giá hiện tại, SL phải > giá hiện tại.",
        color = TextDim, fontSize = 11.sp,
    )
    TpSlPreviewBlock(tpSlPreview(isLong, entry, ref, parseDecimal(tp), parseDecimal(sl), qty, leverage))
}

@Composable
private fun TpSlDialog(p: Position, mark: Double, decimals: Int, vm: PositionsViewModel, onDismiss: () -> Unit) {
    var tp by remember { mutableStateOf(p.takeProfit?.let { fmtPrice(it.stopPrice, decimals) }.orEmpty()) }
    var sl by remember { mutableStateOf(p.stopLoss?.let { fmtPrice(it.stopPrice, decimals) }.orEmpty()) }
    var wt by remember { mutableStateOf(p.takeProfit?.workingType ?: p.stopLoss?.workingType ?: "MARK_PRICE") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("TP/SL ${p.symbol} (${p.side})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Entry ${fmtPrice(p.entryPrice, decimals)} • Mark ${fmtPrice(mark, decimals)}", color = TextDim, fontSize = 12.sp)
                TpSlFields(tp, { tp = it }, sl, { sl = it }, BigDecimal.valueOf(p.entryPrice), p.isLong, p.leverage, decimals,
                    qty = BigDecimal.valueOf(p.size), ref = BigDecimal.valueOf(mark))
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
                    v != null && (old == null || v.compareTo(BigDecimal.valueOf(old.stopPrice)) != 0 || old.workingType != wt)
                val req = TpSlRequest(
                    symbol = p.symbol,
                    positionSide = p.positionSide,
                    takeProfit = if (changed(tpV, oldTp)) TpSlSpec(tpV!!, wt) else null,
                    stopLoss = if (changed(slV, oldSl)) TpSlSpec(slV!!, wt) else null,
                    cancelTakeProfit = tp.isBlank() && oldTp != null,
                    cancelStopLoss = sl.isBlank() && oldSl != null,
                )
                if (req.takeProfit != null || req.stopLoss != null || req.cancelTakeProfit || req.cancelStopLoss) {
                    vm.setTpSl(req)
                } else {
                    vm.store.ui.info("TP/SL không thay đổi.")
                }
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
    // percent != null: close a % of the position; null: custom amount typed in [amount] (unit remembered in settings)
    var percent by remember { mutableStateOf<Int?>(100) }
    var amount by remember { mutableStateOf("") }
    var price by remember { mutableStateOf(fmtPrice(mark, decimals)) }
    var confirm by remember { mutableStateOf(false) }
    val settings by vm.store.settings.collectAsState()
    val coinUnit = settings.closeCoinUnit
    val rules = vm.store.rulesFor(p.symbol)
    val qtyDec = rules?.qtyDecimals ?: 4
    val size = BigDecimal.valueOf(p.size)
    val limitPrice = parseDecimal(price)
    val refPrice = (if (market) BigDecimal.valueOf(mark) else limitPrice)?.takeIf { it.signum() > 0 }
    val plan = planClose(rules, size, market, refPrice, percent, parseDecimal(amount), coinUnit)
    val qty = plan.qty
    val shown = if (percent != null) {
        if (qty == null) "" else if (coinUnit) qty.fmt() else refPrice?.let { qty.multiply(it).setScale(2, RoundingMode.DOWN).toPlainString() }.orEmpty()
    } else {
        amount
    }
    val estimate = estimatePnl(p.isLong, BigDecimal.valueOf(p.entryPrice), refPrice, qty, p.leverage)
    val ready = qty != null && qty.signum() > 0 && (market || limitPrice != null && limitPrice.signum() > 0)
    val req = ClosePositionRequest(
        p.symbol,
        p.positionSide,
        if (market) "MARKET" else "LIMIT",
        BigDecimal(percent ?: 100),
        if (market) null else limitPrice,
        quantity = if (percent == null) qty else null,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đóng ${p.symbol} (${p.side})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                ChipRow(listOf(true, false), market, { if (it) "Market" else "Limit" }, { market = it })
                if (!market) DecimalField(price, { price = it }, "Giá đóng", Modifier.fillMaxWidth(), suffix = "USDT")
                Text("Vị thế: ${fmtPrice(p.size, qtyDec)} ${rules?.baseAsset ?: "coin"}", color = TextDim, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(25, 50, 75, 100).forEach { pct ->
                        OutlinedButton(
                            onClick = { percent = pct },
                            modifier = Modifier.weight(1f),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp),
                            colors = if (percent == pct) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)) else ButtonDefaults.outlinedButtonColors(),
                        ) { Text(if (pct == 100) "Max" else "$pct%", fontSize = 12.sp) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DecimalField(
                        shown, { amount = it; percent = null }, "Khối lượng đóng tùy chỉnh", Modifier.weight(1f),
                        suffix = if (coinUnit) rules?.baseAsset ?: "coin" else "USDT",
                    )
                    OutlinedButton(onClick = {
                        // switch unit and convert what is shown so the size stays the same
                        val cur = parseDecimal(shown)
                        if (cur != null && refPrice != null) {
                            amount = if (coinUnit) cur.multiply(refPrice).setScale(2, RoundingMode.DOWN).toPlainString()
                            else cur.divide(refPrice, qtyDec.coerceAtLeast(0), RoundingMode.DOWN).toPlainString()
                            percent = null
                        }
                        vm.setCloseCoinUnit(!coinUnit)
                    }) { Text(if (coinUnit) "→ USDT" else "→ Coin", fontSize = 12.sp) }
                }
                if (qty != null && refPrice != null) {
                    val usdt = qty.multiply(refPrice).setScale(2, RoundingMode.DOWN)
                    val pctOfPos = if (size.signum() > 0) qty.multiply(BigDecimal(100)).divide(size, 1, RoundingMode.DOWN) else BigDecimal.ZERO
                    Text("Sẽ đóng ${qty.fmt()} ${rules?.baseAsset ?: "coin"} ≈ ${usdt.toPlainString()} USDT (${pctOfPos.toPlainString()}% vị thế)", fontSize = 12.sp)
                }
                estimate?.let {
                    Text(
                        "PnL ước tính phần đóng: ${fmtSigned(it.pnl.toDouble())} USDT (${fmtPct(it.roiPct.toDouble())} ROI) - chưa gồm phí",
                        color = pnlColor(it.pnl.toDouble()), fontSize = 12.sp,
                    )
                }
                plan.error?.let { Text(it, color = Down, fontSize = 12.sp) }
                Text("Lệnh đóng là reduce-only; khối lượng được làm tròn xuống theo stepSize.", color = TextDim, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm = true }, enabled = ready) { Text("Đóng", color = Down) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
    if (confirm) {
        ConfirmDialog(
            "Xác nhận đóng vị thế",
            "Đóng ${if (percent != null) "$percent%" else "${qty?.fmt()} coin"} ${p.symbol} (${p.side}) bằng lệnh ${if (market) "Market" else "Limit @ $price"}?",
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
private fun OrderCard(o: OpenOrder, mark: Double, vm: PositionsViewModel, priceDec: Int, qtyDec: Int, onOpenChart: (String) -> Unit) {
    var amend by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf(false) }
    var pendingTpSl by remember { mutableStateOf<PendingTpSl?>(null) }
    val rev by vm.store.pendingRev.collectAsState()
    val opening = isOpeningOrder(o.side, o.positionSide, o.reduceOnly, o.closePosition) && o.type != "TRAILING_STOP_MARKET"
    val editable = o.type == "LIMIT" || opening || (o.isAlgo && o.type != "TRAILING_STOP_MARKET")
    LaunchedEffect(o.orderId, rev) { pendingTpSl = if (opening) vm.pendingFor(o) else null }
    val ref = o.refPrice(mark)
    val usdt = if (ref > 0) o.quantity * ref else 0.0
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SymbolLink(o.symbol, onOpenChart)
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
        pendingTpSl?.let { p ->
            Text(
                "TP/SL chờ khớp: TP ${p.takeProfit ?: "-"} / SL ${p.stopLoss ?: "-"}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editable) OutlinedButton(onClick = { amend = true }, Modifier.weight(1f)) { Text(if (o.type == "LIMIT" || o.isAlgo) (if (opening) "Sửa / TP-SL" else "Sửa") else "TP/SL") }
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
    val isLimit = o.type == "LIMIT"
    val isAlgoEdit = o.isAlgo && o.type != "TRAILING_STOP_MARKET"
    val editsPrice = isLimit || isAlgoEdit
    val editsQty = isLimit || (isAlgoEdit && !o.closePosition)
    val opening = isOpeningOrder(o.side, o.positionSide, o.reduceOnly, o.closePosition) && o.type != "TRAILING_STOP_MARKET"
    var price by remember { mutableStateOf(fmtPrice(if (isAlgoEdit) o.stopPrice else o.price, priceDec)) }
    var coin by remember { mutableStateOf(true) }
    var qty by remember { mutableStateOf(fmtPrice(o.quantity, qtyDec)) }
    var tp by remember { mutableStateOf("") }
    var sl by remember { mutableStateOf("") }
    var initTp by remember { mutableStateOf("") }
    var initSl by remember { mutableStateOf("") }
    var wt by remember { mutableStateOf("MARK_PRICE") }
    var leverage by remember { mutableStateOf(1) }
    LaunchedEffect(o.orderId) {
        leverage = vm.leverageOf(o.symbol)
        vm.pendingFor(o)?.let {
            tp = it.takeProfit.orEmpty()
            sl = it.stopLoss.orEmpty()
            initTp = tp
            initSl = sl
            wt = it.workingType
        }
    }
    val p = parseDecimal(price)
    val q = parseDecimal(qty)
    val coinQty = if (coin) q else if (p != null && p.signum() > 0) q?.divide(p, 12, RoundingMode.DOWN) else null
    val entry = if (editsPrice && !isAlgoEdit) p else (o.price.takeIf { it > 0 } ?: o.stopPrice.takeIf { it > 0 })?.let { BigDecimal.valueOf(it) }
    val tpSlChanged = opening && (tp != initTp || sl != initSl)
    val tpV = parseDecimal(tp)
    val slV = parseDecimal(sl)
    val tpSlValid = (tp.isBlank() || tpV != null && tpV.signum() > 0) && (sl.isBlank() || slV != null && slV.signum() > 0)
    val limitValid = !editsPrice || (p != null && p.signum() > 0 && (!editsQty || (coinQty != null && coinQty.signum() > 0)))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editsPrice) "Sửa lệnh ${o.symbol}" else "TP/SL lệnh ${o.symbol}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (editsPrice) {
                    DecimalField(price, { price = it }, if (isAlgoEdit) "Giá kích hoạt" else "Giá", Modifier.fillMaxWidth(), suffix = "USDT")
                    if (isAlgoEdit) {
                        Text(
                            "Binance không cho sửa lệnh điều kiện tại chỗ: app sẽ HỦY lệnh cũ rồi ĐẶT LẠI lệnh mới. " +
                                "Nếu đặt lại lỗi, app sẽ báo rõ và cố khôi phục lệnh cũ.",
                            color = TextDim, fontSize = 11.sp,
                        )
                    }
                }
                if (editsQty) {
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
                if (opening) {
                    Text("TP/SL khi lệnh khớp", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                    TpSlFields(
                        tp, { tp = it }, sl, { sl = it }, entry, o.side == "BUY", leverage, priceDec,
                        tpLabel = "Take Profit (để trống = xóa)", slLabel = "Stop Loss (để trống = xóa)",
                        qty = coinQty,
                    )
                    ChipRow(listOf("MARK_PRICE", "CONTRACT_PRICE"), wt, { if (it == "MARK_PRICE") "Mark price" else "Last price" }, { wt = it })
                    Text(
                        "Binance không cho gắn TP/SL vào lệnh chưa khớp (closePosition cần có vị thế). TP/SL ở đây được lưu trên máy " +
                            "và tự đặt khi lệnh khớp (cần mở app; sẽ đồng bộ khi mở lại). Hủy lệnh sẽ bỏ TP/SL chờ. " +
                            "Nếu đã có vị thế, hãy sửa TP/SL ở tab Vị thế.",
                        color = TextDim, fontSize = 11.sp,
                    )
                } else {
                    Text("Lệnh đóng vị thế/reduce-only không gắn được TP/SL.", color = TextDim, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val spec = { v: BigDecimal? -> v?.let { TpSlSpec(it, wt) } }
                    val qtyChanged = editsQty && coinQty != null && coinQty.compareTo(BigDecimal.valueOf(o.quantity)) != 0
                    val limitChanged = p != null && when {
                        isLimit -> p.compareTo(BigDecimal.valueOf(o.price)) != 0 || qtyChanged
                        isAlgoEdit -> p.compareTo(BigDecimal.valueOf(o.stopPrice)) != 0 || qtyChanged
                        else -> false
                    }
                    vm.saveOrder(o, limitChanged, coinQty, p, tpSlChanged, spec(tpV), spec(slV))
                    onDismiss()
                },
                enabled = limitValid && tpSlValid,
            ) { Text("Lưu") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy bỏ") } },
        containerColor = Surface2,
    )
}


/** Tappable symbol title: opens the Terminal chart for it (separate from the Sửa/Hủy buttons). */
@Composable
private fun SymbolLink(symbol: String, onOpen: (String) -> Unit) {
    Row(
        Modifier.clickable { onOpen(symbol) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            symbol,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
        )
        androidx.compose.material3.Icon(
            Icons.Default.ArrowDropDown,
            contentDescription = "Xem biểu đồ $symbol",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
    }
}