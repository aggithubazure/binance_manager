package com.binancemanager.futures.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Gold = Color(0xFFFCD535)
val Up = Color(0xFF0ECB81)
val Down = Color(0xFFF6465D)
val Bg = Color(0xFF0B0E11)
val Surface1 = Color(0xFF181A20)
val Surface2 = Color(0xFF1E2329)
val Outline = Color(0xFF2B3139)
val TextDim = Color(0xFF848E9C)

private val Scheme = darkColorScheme(
    primary = Gold,
    onPrimary = Color(0xFF1E2329),
    secondary = Gold,
    onSecondary = Color(0xFF1E2329),
    background = Bg,
    onBackground = Color(0xFFEAECEF),
    surface = Surface1,
    onSurface = Color(0xFFEAECEF),
    surfaceVariant = Surface2,
    onSurfaceVariant = TextDim,
    surfaceContainer = Surface1,
    surfaceContainerHigh = Surface2,
    surfaceContainerHighest = Outline,
    outline = Outline,
    outlineVariant = Outline,
    error = Down,
    onError = Color.White,
)

@Composable
fun BinanceTheme(content: @Composable () -> Unit) {
    // The app is intentionally always dark (gold/black); the system setting is not used.
    MaterialTheme(colorScheme = Scheme, content = content)
}
