package com.binancemanager.futures

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import com.binancemanager.futures.domain.Candle
import com.binancemanager.futures.ui.terminal.CandleChart
import com.binancemanager.futures.ui.terminal.ChartLine
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ChartRenderSmokeTest {
    @get:Rule(order = 0)
    val registerActivity = object : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            org.robolectric.Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(
                android.content.ComponentName(app.packageName, androidx.activity.ComponentActivity::class.java.name),
            )
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private fun candles(n: Int) = List(n) { i ->
        val base = 58000.0 + Math.sin(i / 7.0) * 300
        Candle(1_700_000_000_000L + i * 900_000L, base, base + 80, base - 90, base + 20, 100.0 + i)
    }

    @Test
    fun rendersAndHandlesGesturesIncludingEmptyAndFlatData() {
        var data by mutableStateOf(emptyList<Candle>())
        compose.setContent {
            Column {
                CandleChart(
                    candles = data,
                    lines = listOf(ChartLine(58100.0, "Entry", Color.Blue), ChartLine(0.0, "x", Color.Red), ChartLine(1e9, "far", Color.Red)),
                    decimals = 2,
                )
            }
        }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { longClick(Offset(100f, 100f)) }
        data = candles(300)
        compose.waitForIdle()
        compose.onRoot().performTouchInput { longClick(Offset(100f, 100f)) }
        compose.onRoot().performTouchInput { click(Offset(200f, 120f)) }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onRoot().performTouchInput { pinch(Offset(100f, 100f), Offset(200f, 100f), Offset(50f, 100f), Offset(300f, 100f)) }
        compose.waitForIdle()
        data = List(3) { Candle(1L + it, 5.0, 5.0, 5.0, 5.0, 0.0) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { longClick(Offset(10f, 10f)) }
        data = candles(1)
        compose.waitForIdle()
        compose.onRoot().performTouchInput { longClick(Offset(10f, 10f)) }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
    }
}
