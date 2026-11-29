package com.binancemanager.futures.ui.terminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.domain.OverlayKind
import com.binancemanager.futures.domain.OverlayLine
import com.binancemanager.futures.domain.candleChangePct
import com.binancemanager.futures.domain.candleIndexAt
import com.binancemanager.futures.domain.compactNumber
import com.binancemanager.futures.domain.viewport
import com.binancemanager.futures.ui.common.fmtPrice
import com.binancemanager.futures.ui.theme.Bg
import com.binancemanager.futures.ui.theme.Down
import com.binancemanager.futures.ui.theme.Gold
import com.binancemanager.futures.ui.theme.Outline
import com.binancemanager.futures.ui.theme.TextDim
import com.binancemanager.futures.ui.theme.Up
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A horizontal price marker (last price, entry, liquidation, TP, SL, open orders...). */
data class ChartLine(val price: Double, val label: String, val color: Color, val dashed: Boolean = true)

fun OverlayLine.toChartLine(): ChartLine = when (kind) {
    OverlayKind.MARK -> ChartLine(price, label, Gold, dashed = false)
    OverlayKind.ENTRY -> ChartLine(price, label, Color(0xFF5B9DFF))
    OverlayKind.LIQ -> ChartLine(price, label, Color(0xFFB36BFF))
    OverlayKind.TP, OverlayKind.PENDING_TP -> ChartLine(price, label, Up)
    OverlayKind.SL, OverlayKind.PENDING_SL -> ChartLine(price, label, Down)
    OverlayKind.ORDER_BUY -> ChartLine(price, label, Color(0xFF4DD0E1))
    OverlayKind.ORDER_SELL -> ChartLine(price, label, Color(0xFFFF8A65))
    OverlayKind.TRAIL -> ChartLine(price, label, Color(0xFFFFB74D))
}

private const val OUT_PINCH = 1
private const val OUT_TAP = 2
private const val OUT_PAN = 3
private const val OUT_VERTICAL = 4

private val timeFormat = ThreadLocal.withInitial { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US) }

/**
 * Candlestick chart drawn on a Canvas.
 * - Horizontal drag pans (older candles are requested through [onNeedOlder] near the left edge), pinch zooms.
 * - Vertical drags are left to the parent scroll; long-press (or tap) shows a crosshair with the candle's O/H/L/C,
 *   % change, volume and time, and dragging after the long-press moves it.
 * Marker lines more than 25% away from the visible range are skipped so they don't flatten the candles.
 */
@Composable
fun CandleChart(
    candles: List<Candle>,
    lines: List<ChartLine>,
    decimals: Int,
    modifier: Modifier = Modifier,
    resetKey: Any = Unit,
    onNeedOlder: () -> Unit = {},
) {
    var visible by remember { mutableFloatStateOf(70f) }
    var offset by remember { mutableFloatStateOf(0f) } // candles hidden on the right
    var crossTime by remember { mutableStateOf<Long?>(null) }
    var crossY by remember { mutableFloatStateOf(0f) }
    val candlesNow by rememberUpdatedState(candles)
    val olderNow by rememberUpdatedState(onNeedOlder)
    val measurer = rememberTextMeasurer()
    val label = TextStyle(fontSize = 10.sp, color = TextDim)
    val axisW = with(LocalDensity.current) { 64.dp.toPx() }

    LaunchedEffect(resetKey) {
        offset = 0f
        crossTime = null
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(280.dp)
            .background(Bg)
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val longPressMs = viewConfiguration.longPressTimeoutMillis
                fun plotW() = size.width - axisW

                fun select(x: Float, y: Float): Boolean {
                    val list = candlesNow
                    val i = candleIndexAt(x, plotW(), viewport(list.size, visible, offset)) ?: return false
                    crossTime = list[i].time
                    crossY = y.coerceIn(0f, size.height.toFloat())
                    return true
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val outcome = withTimeoutOrNull(longPressMs) {
                        var res = 0
                        while (res == 0) {
                            val ev = awaitPointerEvent()
                            if (ev.changes.count { it.pressed } > 1) {
                                res = OUT_PINCH
                            } else {
                                val c = ev.changes.firstOrNull { it.id == down.id }
                                if (c == null || c.changedToUp()) {
                                    res = OUT_TAP
                                } else {
                                    val d = c.position - down.position
                                    if (d.getDistance() > slop) res = if (abs(d.x) > abs(d.y)) OUT_PAN else OUT_VERTICAL
                                }
                            }
                        }
                        res
                    }
                    when (outcome) {
                        null -> {
                            // Long press: crosshair follows the finger.
                            if (select(down.position.x, down.position.y)) {
                                down.consume()
                                do {
                                    val ev = awaitPointerEvent()
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (c.pressed) {
                                        select(c.position.x, c.position.y)
                                        c.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        }
                        OUT_TAP -> {
                            val list = candlesNow
                            val i = candleIndexAt(down.position.x, plotW(), viewport(list.size, visible, offset))
                            if (i == null || list[i].time == crossTime) crossTime = null
                            else select(down.position.x, down.position.y)
                        }
                        OUT_VERTICAL -> Unit // left to the parent's vertical scroll
                        else -> do {
                            val ev = awaitPointerEvent()
                            val zoom = ev.calculateZoom()
                            val pan = ev.calculatePan()
                            if (zoom != 1f || pan != Offset.Zero) {
                                val n = candlesNow.size
                                visible = (visible / zoom).coerceIn(15f, 500f)
                                val perCandle = plotW().coerceAtLeast(1f) / visible
                                offset = (offset + pan.x / perCandle).coerceIn(0f, max(0f, n - 10f))
                                if (offset + visible >= n - 5) olderNow()
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
            },
    ) {
        if (candles.isEmpty()) {
            drawText(measurer, "Đang tải biểu đồ...", Offset(16f, size.height / 2), label)
            return@Canvas
        }
        val plotW = size.width - axisW
        val vp = viewport(candles.size, visible, offset)
        val slice = candles.subList(vp.start, vp.end)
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
            drawRect(color, Offset(cx - bodyW / 2, min(yo, yc)), Size(bodyW, max(1.5f, abs(yc - yo))))
        }

        shown.forEach { drawMarker(it, ::y, plotW, axisW, decimals, measurer) }

        val t = crossTime
        if (t != null) {
            val idx = candles.binarySearchBy(t) { it.time }
            if (idx in vp.start until vp.end) {
                val cx = (idx - vp.start) * step + step / 2
                val cy = crossY.coerceIn(top, top + plotH)
                drawCrosshair(candles[idx], cx, cy, hi - (cy - top) / plotH * span, plotW, axisW, decimals, measurer)
            }
        }
    }
}

private fun DrawScope.drawCrosshair(
    c: Candle,
    cx: Float,
    cy: Float,
    priceAtY: Double,
    plotW: Float,
    axisW: Float,
    decimals: Int,
    measurer: TextMeasurer,
) {
    val guide = Color(0xFFB7BDC6)
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
    drawLine(guide, Offset(cx, 0f), Offset(cx, size.height), 1f, pathEffect = dash)
    drawLine(guide, Offset(0f, cy), Offset(plotW, cy), 1f, pathEffect = dash)

    val axisLayout = measurer.measure(fmtPrice(priceAtY, decimals), TextStyle(fontSize = 10.sp, color = Color.Black))
    drawRect(guide, Offset(plotW, cy - axisLayout.size.height / 2f - 2f), Size(axisW, axisLayout.size.height + 4f))
    drawText(axisLayout, topLeft = Offset(plotW + 4.dp.toPx(), cy - axisLayout.size.height / 2f))

    val pct = candleChangePct(c)
    val pctColor = if (pct >= 0) Up else Down
    val text = buildAnnotatedString {
        append(timeFormat.get()!!.format(Date(c.time)) + "\n")
        append("O ${fmtPrice(c.open, decimals)}   H ${fmtPrice(c.high, decimals)}\n")
        append("L ${fmtPrice(c.low, decimals)}   C ${fmtPrice(c.close, decimals)}\n")
        withStyle(SpanStyle(color = pctColor)) { append("%+.2f%%".format(Locale.US, pct)) }
        append("   Vol ${compactNumber(c.volume)}")
    }
    val layout = measurer.measure(text as AnnotatedString, TextStyle(fontSize = 10.sp, color = Color.White))
    val pad = 6.dp.toPx()
    val w = layout.size.width + pad * 2
    val h = layout.size.height + pad * 2
    val left = if (cx > plotW / 2) 4.dp.toPx() else plotW - w - 4.dp.toPx()
    drawRect(Color(0xE61E2329), Offset(left, 4.dp.toPx()), Size(w, h))
    drawText(layout, topLeft = Offset(left + pad, 4.dp.toPx() + pad))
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
