package com.antigem.vfxstudio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object StudioColors {
    val Bg = Color(0xFF080A10)
    val Surface = Color(0xFF10141F)
    val SurfaceElevated = Color(0xFF171D2C)
    val Border = Color(0xFF283248)
    val Cyan = Color(0xFF00E5FF)
    val CyanDim = Color(0xFF003B46)
    val Crimson = Color(0xFFFF2E63)
    val Amber = Color(0xFFFFB703)
    val Green = Color(0xFF22E58B)
    val Purple = Color(0xFF9D6BFF)
    val TextPrimary = Color(0xFFF3F6FF)
    val TextSecondary = Color(0xFF94A3BD)
}

private val StudioDarkScheme = darkColorScheme(
    primary = StudioColors.Cyan,
    onPrimary = Color(0xFF001A20),
    secondary = StudioColors.Crimson,
    onSecondary = Color.White,
    tertiary = StudioColors.Purple,
    background = StudioColors.Bg,
    onBackground = StudioColors.TextPrimary,
    surface = StudioColors.Surface,
    onSurface = StudioColors.TextPrimary,
    surfaceVariant = StudioColors.SurfaceElevated,
    onSurfaceVariant = StudioColors.TextSecondary,
    outline = StudioColors.Border,
    error = StudioColors.Crimson
)

@Composable
fun AntiGemTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StudioDarkScheme,
        content = content
    )
}
