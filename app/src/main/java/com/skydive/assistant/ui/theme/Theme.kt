package com.skydive.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SkydiveBg = Color(0xFF070B14)
val SkydiveSurface = Color(0xFF101726)
val SkydiveSurfaceHigh = Color(0xFF172136)
val SkydiveBorder = Color(0xFF23324D)
val SkydiveBlue = Color(0xFF2563EB)
val SkydiveCyan = Color(0xFF38BDF8)
val SkydiveGreen = Color(0xFF10B981)
val SkydiveAmber = Color(0xFFF59E0B)
val SkydiveRed = Color(0xFFEF4444)
val SkydiveText = Color(0xFFF8FAFC)
val SkydiveMuted = Color(0xFF94A3B8)

private val DarkColors = darkColorScheme(
    primary = SkydiveBlue,
    onPrimary = Color.White,
    secondary = SkydiveCyan,
    onSecondary = SkydiveBg,
    background = SkydiveBg,
    onBackground = SkydiveText,
    surface = SkydiveSurface,
    onSurface = SkydiveText,
    surfaceVariant = SkydiveSurfaceHigh,
    onSurfaceVariant = SkydiveMuted,
    outline = SkydiveBorder,
    error = SkydiveRed
)

@Composable
fun SkydiveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content
    )
}
