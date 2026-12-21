package com.botforge.harness.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

@Immutable
data class BotForgeColors(
    val canvas: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceTranslucent: Color,
    val bubbleUser: Color,
    val bubbleAgent: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val isDark: Boolean,
)

private val DarkColors = BotForgeColors(
    canvas = Color(0xFF0E1621),
    surface = Color(0xFF17212B),
    surfaceElevated = Color(0xFF202B36),
    surfaceTranslucent = Color(0xFF17212B).copy(alpha = 0.82f),
    bubbleUser = Color(0xFF2B5278),
    bubbleAgent = Color(0xFF182533),
    borderSubtle = Color(0x0FFFFFFF),
    textPrimary = Color(0xFFF5F5F5),
    textSecondary = Color(0xFF8A9BA8),
    textMuted = Color(0xFF5C6F7E),
    accent = Color(0xFF5288C1),
    success = Color(0xFF46C47E),
    warning = Color(0xFFE5A93C),
    danger = Color(0xFFE05D5D),
    isDark = true,
)

private val LightColors = BotForgeColors(
    canvas = Color(0xFFE6EBEE),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF4F6F8),
    surfaceTranslucent = Color(0xFFFFFFFF).copy(alpha = 0.82f),
    bubbleUser = Color(0xFFEFFDDE),
    bubbleAgent = Color(0xFFFFFFFF),
    borderSubtle = Color(0x14101828),
    textPrimary = Color(0xFF14191F),
    textSecondary = Color(0xFF5B6875),
    textMuted = Color(0xFF8E9AA6),
    accent = Color(0xFF3390EC),
    success = Color(0xFF2EA043),
    warning = Color(0xFFC98200),
    danger = Color(0xFFD93838),
    isDark = false,
)

val LocalBotForgeColors = staticCompositionLocalOf { DarkColors }

object BotForgeType {
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)
    val monoSmall = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
    val timestamp = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum")
    val metric = TextStyle(fontSize = 12.sp, fontFeatureSettings = "tnum")
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val title = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
}

@Composable
fun BotForgeTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) DarkColors else LightColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = Color.White,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            error = colors.danger,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = Color.White,
            background = colors.canvas,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            error = colors.danger,
            onError = Color.White,
        )
    }
    CompositionLocalProvider(LocalBotForgeColors provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
