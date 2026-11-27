package com.binancemanager.futures.ui.terminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.ui.common.fmtPrice
import com.binancemanager.futures.ui.theme.Bg
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Outline
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A horizontal price marker (last price, entry, liquidation, TP, SL...). */
data class ChartLine(val price: Double, val label: String, val color: Color, val dashed: Boolean = true)

/**
 * Candlestick chart drawn on a Canvas: drag to pan, pinch to zoom.
 * Marker lines more than 25% away from the visible range are skipped so they don't flatten the candles.
 */
@Composable
fun CandleChart(candles: List<Candle>, lines: List<ChartLine>, decimals: Int, modifier: Modifier = Modifier) {
    var visible by remember { mutableFloatStateOf(70f) }
    var offset by remember { mutableFloatStateOf(0f) } // candles hidden on the right
    val measurer = rememberTextMeasurer()
    val label = TextStyle(fontSize = 10.sp, color = TextDim)

    Canvas(
        modifier
            .fillMaxWidth()
            .height(280.dp)
            .background(Bg)
            .pointerInput(candles.size) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    visible = (visible / zoom).coerceIn(15f, 300f)
                    val perCandle = width / visible
                    offset = (offset + pan.x / perCandle).coerceIn(0f, max(0f, candles.size - 10f))
                }
            },
    ) {
        if (candles.isEmpty()) {
            drawText(measurer, "Đang tải biểu đồ...", Offset(16f, size.height / 2), label)
            return@Canvas
        }
        val axisW = 64.dp.toPx()
        val plotW = size.width - axisW
        val count = visible.roundToInt().coerceAtMost(candles.size)
        val endExclusive = (candles.size - offset.roundToInt()).coerceIn(count.coerceAtLeast(1), candles.size)
        val slice = candles.subList((endExclusive - count).coerceAtLeast(0), endExclusive)
        if (slice.isEmpty()) return@Canvas

        var lo = slice.minOf { it.low }
        var hi = slice.maxOf { it.high }
        val span0 = (hi - lo).takeIf { it > 0 } ?: (hi * 0.01).coerceAtLeast(1e-9)
        val shown = lines.filter { it.price > 0 && it.price >= lo - span0 * 0.25 && it.price <= hi + span0 * 0.25 }
        shown.forEach { lo = min(lo, it.price); hi = max(hi, it.price) }
        val pad = (hi - lo) * 0.06
        lo -= pad
        hi += pad
        val span = (hi - lo).coerceAtLeast(1e-12)
        val top = 8.dp.toPx()
        val plotH = size.height - top - 8.dp.toPx()
        fun y(p: Double) = top + ((hi - p) / span * plotH).toFloat()

        for (i in 0..4) {
            val price = hi - span * i / 4
            val yy = y(price)
            drawLine(Outline, Offset(0f, yy), Offset(plotW, yy), 1f)
            drawText(measurer, fmtPrice(price, decimals), Offset(plotW + 4.dp.toPx(), yy - 6.dp.toPx()), label)
        }

        val step = plotW / slice.size
        val bodyW = (step * 0.7f).coerceAtLeast(1f)
        slice.forEachIndexed { i, c ->
            val color = if (c.close >= c.open) Up else Down
            val cx = i * step + step / 2
            drawLine(color, Offset(cx, y(c.high)), Offset(cx, y(c.low)), 1.2f)
            val yo = y(c.open)
            val yc = y(c.close)
            drawRect(color, Offset(cx - bodyW / 2, min(yo, yc)), Size(bodyW, max(1.5f, kotlin.math.abs(yc - yo))))
        }

        shown.forEach { drawMarker(it, ::y, plotW, axisW, decimals, measurer) }
    }
}

private fun DrawScope.drawMarker(
    line: ChartLine,
    y: (Double) -> Float,
    plotW: Float,
    axisW: Float,
    decimals: Int,
    measurer: TextMeasurer,
) {
    val yy = y(line.price)
    drawLine(
        line.color,
        Offset(0f, yy),
        Offset(plotW, yy),
        strokeWidth = 1.2f,
        pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null,
    )
    val text = fmtPrice(line.price, decimals)
    val style = TextStyle(fontSize = 10.sp, color = Color.Black)
    val layout = measurer.measure(text, style)
    drawRect(line.color, Offset(plotW, yy - layout.size.height / 2f - 2f), Size(axisW, layout.size.height + 4f))
    drawText(layout, topLeft = Offset(plotW + 4.dp.toPx(), yy - layout.size.height / 2f))
    val tag = measurer.measure(line.label, TextStyle(fontSize = 10.sp, color = line.color))
    drawText(tag, topLeft = Offset(4.dp.toPx(), yy - tag.size.height - 1f))
}

