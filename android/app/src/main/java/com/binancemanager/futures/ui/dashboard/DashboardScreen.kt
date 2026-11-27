package com.binancemanager.futures.ui.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.binance.dbl
import com.binancemanager.futures.binance.lng
import com.binancemanager.futures.binance.str
import com.binancemanager.futures.domain.PnlDay
import com.binancemanager.futures.domain.PnlHistory
import com.binancemanager.futures.ui.common.ChipRow
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.common.Stat
import com.binancemanager.futures.ui.common.fmt
import com.binancemanager.futures.ui.common.fmtSigned
import com.binancemanager.futures.ui.common.pnlColor
import com.binancemanager.futures.ui.theme.Bg
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import kotlinx.serialization.json.JsonObject
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

@Composable
fun DashboardScreen(vm: DashboardViewModel = koinViewModel()) {
    var tab by remember { mutableIntStateOf(0) }
    val session by vm.store.session.collectAsState()
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            listOf("Tổng quan", "PnL", "Lịch sử").forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) }
        }
        if (session.service == null) {
            Text("Chưa có API Key nào đang bật. Thêm key ở tab Key.", Modifier.padding(16.dp), color = TextDim)
            return@Column
        }
        when (tab) {
            0 -> Overview(vm)
            1 -> PnlTab(vm)
            else -> HistoryTab(vm)
        }
    }
}

@Composable
private fun Overview(vm: DashboardViewModel) {
    val balance by vm.store.balance.collectAsState()
    val loading by vm.store.loading.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val b = balance
        if (b == null) {
            Text(if (loading) "Đang tải số dư..." else "Chưa có dữ liệu.", color = TextDim)
        } else {
            SectionCard {
                Text("Tài sản USDⓈ-M Futures", color = TextDim, fontSize = 12.sp)
                Text("${fmt(b.margin)} USDT", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Gold)
                Text("Margin balance", color = TextDim, fontSize = 11.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat("Wallet balance", fmt(b.wallet), Modifier.weight(1f))
                    Stat("Khả dụng", fmt(b.available), Modifier.weight(1f))
                    Stat("PnL chưa chốt", fmtSigned(b.unrealized), Modifier.weight(1f), pnlColor(b.unrealized))
                }
            }
            SectionCard {
                val ratio = b.marginRatio
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Margin ratio", color = TextDim)
                    Text("${fmt(ratio)}%", color = if (ratio > 80) Down else if (ratio > 50) Gold else Up, fontWeight = FontWeight.Bold)
                }
                LinearProgressIndicator(
                    progress = { (ratio / 100).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (ratio > 80) Down else if (ratio > 50) Gold else Up,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat("Maint. margin", fmt(b.maintMargin), Modifier.weight(1f))
                    Stat("Initial margin", fmt(b.initialMargin), Modifier.weight(1f))
                    Stat("Quyền trade", if (b.canTrade) "Có" else "KHÔNG", Modifier.weight(1f), if (b.canTrade) Up else Down)
                }
            }
            if (b.assets.isNotEmpty()) {
                SectionCard {
                    Text("Tài sản", fontWeight = FontWeight.Bold)
                    b.assets.forEach {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(it.asset)
                            Text("${fmt(it.wallet, 4)}  (khả dụng ${fmt(it.available, 4)})", color = TextDim, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = { vm.refreshAll() }, Modifier.fillMaxWidth()) { Text("Làm mới") }
    }
}

@Composable
private fun PnlTab(vm: DashboardViewModel) {
    val days by vm.days.collectAsState()
    val pnl by vm.pnl.collectAsState()
    val loading by vm.pnlLoading.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChipRow(listOf(7, 30, 90), days, { "$it ngày" }, vm::setDays)
        val h = pnl
        if (h == null) {
            Text(if (loading) "Đang tải PnL..." else "Chưa có dữ liệu.", color = TextDim)
            return@Column
        }
        SectionCard {
            Text("Tổng PnL ròng", color = TextDim, fontSize = 12.sp)
            Text("${fmtSigned(h.totals.net)} USDT", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = pnlColor(h.totals.net))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat("Realized", fmtSigned(h.totals.realized), Modifier.weight(1f), pnlColor(h.totals.realized))
                Stat("Funding", fmtSigned(h.totals.funding), Modifier.weight(1f), pnlColor(h.totals.funding))
                Stat("Phí", fmtSigned(h.totals.commission), Modifier.weight(1f), pnlColor(h.totals.commission))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat("Lệnh chốt", h.totals.trades.toString(), Modifier.weight(1f))
                Stat("Ngày lãi", h.totals.profitableDays.toString(), Modifier.weight(1f), Up)
                Stat("Ngày lỗ", h.totals.losingDays.toString(), Modifier.weight(1f), Down)
            }
        }
        SectionCard {
            Text("Biểu đồ PnL", fontWeight = FontWeight.Bold)
            PnlChart(h.days)
            Text("Cột: PnL ròng theo ngày • Đường vàng: lũy kế", color = TextDim, fontSize = 11.sp)
        }
        SectionCard {
            Text("Lịch PnL", fontWeight = FontWeight.Bold)
            PnlCalendar(h)
        }
    }
}

@Composable
private fun PnlChart(days: List<PnlDay>) {
    Canvas(Modifier.fillMaxWidth().height(180.dp).background(Bg)) {
        if (days.isEmpty()) return@Canvas
        val maxAbs = max(days.maxOf { abs(it.net) }, days.maxOf { abs(it.cumulative) }).takeIf { it > 0 } ?: 1.0
        val mid = size.height / 2
        val scale = (mid - 6f) / maxAbs.toFloat()
        val step = size.width / days.size
        drawLine(Color(0xFF2B3139), Offset(0f, mid), Offset(size.width, mid), 1f)
        days.forEachIndexed { i, d ->
            val hgt = (abs(d.net) * scale).toFloat().coerceAtLeast(if (d.net != 0.0) 1.5f else 0f)
            val top = if (d.net >= 0) mid - hgt else mid
            drawRect(if (d.net >= 0) Up else Down, Offset(i * step + step * 0.15f, top), Size(step * 0.7f, hgt))
        }
        val path = androidx.compose.ui.graphics.Path()
        days.forEachIndexed { i, d ->
            val x = i * step + step / 2
            val y = mid - (d.cumulative * scale).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Gold, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
    }
}

@Composable
private fun PnlCalendar(h: PnlHistory) {
    val byMonth = h.days.groupBy { it.date.take(7) }
    byMonth.forEach { (month, list) ->
        Text(month, color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.fillMaxWidth()) {
            listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN").forEach {
                Text(it, Modifier.weight(1f), color = TextDim, fontSize = 10.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        val first = LocalDate.parse(list.first().date)
        val lead = first.dayOfWeek.value - 1
        val cells: List<PnlDay?> = List(lead) { null } + list
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                for (i in 0 until 7) {
                    val d = week.getOrNull(i)
                    Box(Modifier.weight(1f).padding(1.dp).height(46.dp)) {
                        if (d != null) {
                            val c = when {
                                d.net > 0 -> Up
                                d.net < 0 -> Down
                                else -> Color(0xFF2B3139)
                            }
                            Column(
                                Modifier.fillMaxSize().background(c.copy(alpha = if (d.net == 0.0) 0.4f else 0.22f), RoundedCornerShape(4.dp)).padding(2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(d.date.takeLast(2), fontSize = 9.sp, color = TextDim)
                                if (d.net != 0.0) Text(compact(d.net), fontSize = 10.sp, color = c, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun compact(v: Double): String = when {
    abs(v) >= 1000 -> fmtSigned(v / 1000, 1) + "k"
    abs(v) >= 100 -> fmtSigned(v, 0)
    else -> fmtSigned(v, 1)
}

@Composable
private fun HistoryTab(vm: DashboardViewModel) {
    val kind by vm.kind.collectAsState()
    val symbol by vm.symbol.collectAsState()
    val rows by vm.rows.collectAsState()
    val loading by vm.historyLoading.collectAsState()
    LaunchedEffect(Unit) { vm.loadHistory() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipRow(HistoryKind.entries, kind, { it.label }, vm::setKind)
        if (kind != HistoryKind.FUNDING) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                var text by remember(symbol) { mutableStateOf(symbol) }
                OutlinedTextFieldSymbol(text, { text = it.uppercase(); vm.setSymbol(it) }, Modifier.weight(1f))
                OutlinedButton(onClick = { vm.loadHistory() }) { Text("Tải") }
            }
        } else {
            Text("Funding fee 30 ngày gần nhất (mọi symbol).", color = TextDim, fontSize = 12.sp)
        }
        if (loading) Text("Đang tải...", color = TextDim)
        if (!loading && rows.isEmpty()) Text("Không có dữ liệu.", color = TextDim)
        rows.take(150).forEach { HistoryRow(kind, it) }
    }
}

@Composable
private fun OutlinedTextFieldSymbol(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("Symbol") },
        singleLine = true,
        modifier = modifier,
    )
}

private val timeFmt = SimpleDateFormat("dd/MM HH:mm", Locale.US)

@Composable
private fun HistoryRow(kind: HistoryKind, o: JsonObject) {
    val time = timeFmt.format(Date(o.lng("time")))
    SectionCard {
        when (kind) {
            HistoryKind.ORDERS -> {
                val side = o.str("side").orEmpty()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("$side ${o.str("type")}", color = if (side == "BUY") Up else Down, fontWeight = FontWeight.Bold)
                    Text(o.str("status").orEmpty(), color = TextDim, fontSize = 12.sp)
                }
                Text("SL ${o.str("origQty")} (khớp ${o.str("executedQty")}) • giá ${o.str("price")} • TB ${o.str("avgPrice")}", fontSize = 12.sp)
                Text(time, color = TextDim, fontSize = 11.sp)
            }
            HistoryKind.TRADES -> {
                val side = o.str("side").orEmpty()
                val pnl = o.dbl("realizedPnl")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(side, color = if (side == "BUY") Up else Down, fontWeight = FontWeight.Bold)
                    Text("PnL ${fmtSigned(pnl, 4)}", color = pnlColor(pnl), fontSize = 13.sp)
                }
                Text("${o.str("qty")} @ ${o.str("price")} • phí ${o.str("commission")} ${o.str("commissionAsset")}", fontSize = 12.sp)
                Text(time, color = TextDim, fontSize = 11.sp)
            }
            HistoryKind.FUNDING -> {
                val inc = o.dbl("income")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(o.str("symbol").orEmpty(), fontWeight = FontWeight.Bold)
                    Text("${fmtSigned(inc, 4)} ${o.str("asset").orEmpty()}", color = pnlColor(inc))
                }
                Text(time, color = TextDim, fontSize = 11.sp)
            }
        }
    }
}

