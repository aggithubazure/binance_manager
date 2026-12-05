package com.binancemanager.futures.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.domain.TpSlKind
import com.binancemanager.futures.domain.TpSlPreviewLine
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.TextDim

/** Live "if TP/SL hits" estimate: green when profit, red when loss, plus wrong-side warnings. Fees are not included. */
@Composable
fun TpSlPreviewBlock(lines: List<TpSlPreviewLine>, header: String? = null) {
    if (lines.isEmpty()) return
    Column {
        if (header != null) Text(header, color = TextDim, fontSize = 11.sp)
        lines.forEach { l ->
            val name = if (l.kind == TpSlKind.TAKE_PROFIT) "TP" else "SL"
            val est = l.estimate
            if (est != null) {
                Text(
                    "$name @ ${l.price.stripTrailingZeros().toPlainString()}: ${fmtSigned(est.pnl.toDouble())} USDT (${fmtPct(est.roiPct.toDouble())} ROI)",
                    color = pnlColor(est.pnl.toDouble()), fontSize = 12.sp,
                )
            } else {
                Text("$name @ ${l.price.stripTrailingZeros().toPlainString()}: chưa đủ dữ liệu để ước tính (cần giá vào và khối lượng)", color = TextDim, fontSize = 11.sp)
            }
            l.warning?.let { Text("⚠ $it", color = Down, fontSize = 11.sp) }
        }
        Text("Ước tính chưa gồm phí (taker ~0.05%/chiều).", color = TextDim, fontSize = 10.sp)
    }
}
