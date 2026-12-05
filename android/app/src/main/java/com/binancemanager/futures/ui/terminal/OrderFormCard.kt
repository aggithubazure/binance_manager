package com.binancemanager.futures.ui.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.binance.SymbolRules
import com.binancemanager.futures.ui.common.ChipRow
import com.binancemanager.futures.ui.common.DecimalField
import com.binancemanager.futures.ui.common.SectionCard
import com.binancemanager.futures.ui.common.TpSlPreviewBlock
import com.binancemanager.futures.ui.common.fmt
import com.binancemanager.futures.ui.common.parseDecimal
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun OrderFormCard(
    form: OrderForm,
    onForm: (OrderForm) -> Unit,
    hedge: Boolean,
    available: Double,
    leverage: Int,
    mark: Double,
    rules: SymbolRules?,
    enabled: Boolean,
    onSubmit: (side: String) -> Unit,
) {
    val base = rules?.baseAsset ?: "coin"
    SectionCard {
        Text("Đặt lệnh", fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
        ChipRow(ORDER_TYPES, form.type, ::orderTypeLabel, { onForm(form.copy(type = it)) })

        if (hedge) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Hedge mode: ", color = TextDim, fontSize = 12.sp)
                ChipRow(listOf(false, true), form.hedgeClose, { if (it) "Đóng vị thế" else "Mở vị thế" }, { onForm(form.copy(hedgeClose = it)) })
            }
        }

        if (form.needsPrice) {
            DecimalField(form.price, { onForm(form.copy(price = it)) }, "Giá", Modifier.fillMaxWidth(), suffix = "USDT")
        }
        if (form.needsStop) {
            DecimalField(form.stopPrice, { onForm(form.copy(stopPrice = it)) }, "Giá kích hoạt (Stop)", Modifier.fillMaxWidth(), suffix = "USDT")
        }
        if (form.isTrailing) {
            DecimalField(form.callback, { onForm(form.copy(callback = it)) }, "Callback rate (0.1 - 5)", Modifier.fillMaxWidth(), suffix = "%")
            DecimalField(form.activation, { onForm(form.copy(activation = it)) }, "Giá kích hoạt trailing (tùy chọn)", Modifier.fillMaxWidth(), suffix = "USDT")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DecimalField(
                form.quantity,
                { onForm(form.copy(quantity = it)) },
                "Khối lượng",
                Modifier.weight(1f),
                suffix = if (form.coinUnit) base else "USDT",
            )
            OutlinedButton(onClick = { onForm(form.copy(coinUnit = !form.coinUnit, quantity = "")) }) {
                Text(if (form.coinUnit) "Coin → USDT" else "USDT → Coin", fontSize = 12.sp)
            }
        }
        val ref = (parseDecimal(form.price)?.toDouble() ?: parseDecimal(form.stopPrice)?.toDouble() ?: mark).takeIf { it > 0 }
        val q = parseDecimal(form.quantity)?.toDouble()
        if (q != null && ref != null) {
            val approx = if (form.coinUnit) "≈ ${fmt(q * ref)} USDT" else "≈ ${fmt(q / ref, rules?.qtyDecimals ?: 4)} $base"
            Text(approx, color = TextDim, fontSize = 12.sp)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(25, 50, 75, 100).forEach { pct ->
                OutlinedButton(
                    onClick = {
                        // % of available balance × leverage = notional in USDT (rounded down to cents)
                        val notional = BigDecimal(available * leverage * pct / 100.0).setScale(2, RoundingMode.DOWN)
                        onForm(form.copy(coinUnit = false, quantity = notional.toPlainString()))
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp),
                ) { Text("$pct%", fontSize = 12.sp) }
            }
        }
        Text("% = số dư khả dụng × đòn bẩy x$leverage (${fmt(available)} USDT)", color = TextDim, fontSize = 11.sp)

        if (form.needsPrice) {
            ChipRow(listOf("GTC", "IOC", "FOK", "GTX"), form.tif, { it }, { onForm(form.copy(tif = it)) })
        }
        if (form.hasTrigger || form.allowsTpSl) {
            ChipRow(listOf("MARK_PRICE", "CONTRACT_PRICE"), form.workingType, { if (it == "MARK_PRICE") "Mark" else "Last" }, { onForm(form.copy(workingType = it)) })
        }
        if (!hedge) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Reduce-only", fontSize = 13.sp)
                Switch(form.reduceOnly, { onForm(form.copy(reduceOnly = it)) })
            }
        }
        val blocked = form.tpSlBlockedReason
        if (form.allowsTpSl) {
            if (blocked != null) {
                Text(blocked, color = TextDim, fontSize = 11.sp)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TP/SL kèm theo: ", color = TextDim, fontSize = 12.sp)
                    ChipRow(listOf(false, true), form.tpSlRoi, { if (it) "ROI %" else "Giá" }, { onForm(form.copy(tpSlRoi = it)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecimalField(
                        form.takeProfit, { onForm(form.copy(takeProfit = it)) },
                        if (form.tpSlRoi) "TP ROI (tùy chọn)" else "TP giá (tùy chọn)", Modifier.weight(1f),
                        suffix = if (form.tpSlRoi) "%" else "USDT",
                    )
                    DecimalField(
                        form.stopLoss, { onForm(form.copy(stopLoss = it)) },
                        if (form.tpSlRoi) "SL ROI (tùy chọn)" else "SL giá (tùy chọn)", Modifier.weight(1f),
                        suffix = if (form.tpSlRoi) "%" else "USDT",
                    )
                }
                Text(
                    (if (form.tpSlRoi) "ROI% tính trên ký quỹ (đòn bẩy x$leverage), so với giá vào lệnh. " else "") +
                        "Mua/Long: TP > giá vào, SL < giá vào. Bán/Short: ngược lại.",
                    color = TextDim, fontSize = 11.sp,
                )
                val previewEntry = form.entryHint ?: mark.takeIf { it > 0 }?.let { BigDecimal.valueOf(it) }
                orderFormTpSlPreview(form, previewEntry, leverage).forEach { sp ->
                    TpSlPreviewBlock(sp.lines, sp.title)
                    sp.notice?.let { Text("⚠ $it", color = Down, fontSize = 11.sp) }
                }
                Text(TPSL_NOTE, color = TextDim, fontSize = 11.sp)
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { onSubmit("BUY") },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Up, contentColor = androidx.compose.ui.graphics.Color.White),
            ) { Text(if (hedge) (if (form.hedgeClose) "Đóng Short" else "Mua / Long") else "Mua / Long") }
            Button(
                onClick = { onSubmit("SELL") },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Down, contentColor = androidx.compose.ui.graphics.Color.White),
            ) { Text(if (hedge) (if (form.hedgeClose) "Đóng Long" else "Bán / Short") else "Bán / Short") }
        }
    }
}
