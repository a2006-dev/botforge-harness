package com.botforge.harness.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    val onAccent: Color,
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
    onAccent = Color.White,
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
    onAccent = Color.White,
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
    val headerTitle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
    val headerSubtitle = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Normal)
    val threadTitle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium)
    val threadPreview = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 18.sp)
    val messageBody = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 21.5.sp)
    val metaTime = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum")
    val codeBody = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
}

val BotForgeTypography = Typography(
    displayLarge = BotForgeType.headerTitle.copy(fontSize = 34.sp, lineHeight = 40.sp),
    displayMedium = BotForgeType.headerTitle.copy(fontSize = 30.sp, lineHeight = 36.sp),
    displaySmall = BotForgeType.headerTitle.copy(fontSize = 26.sp, lineHeight = 32.sp),
    headlineLarge = BotForgeType.headerTitle.copy(fontSize = 24.sp, lineHeight = 30.sp),
    headlineMedium = BotForgeType.headerTitle.copy(fontSize = 20.sp, lineHeight = 26.sp),
    headlineSmall = BotForgeType.headerTitle,
    titleLarge = BotForgeType.headerTitle,
    titleMedium = BotForgeType.threadTitle.copy(fontSize = 15.sp, lineHeight = 20.sp),
    titleSmall = BotForgeType.threadTitle.copy(fontSize = 14.sp),
    bodyLarge = BotForgeType.messageBody,
    bodyMedium = BotForgeType.threadPreview,
    bodySmall = BotForgeType.headerSubtitle,
    labelLarge = BotForgeType.threadTitle.copy(fontSize = 14.sp),
    labelMedium = BotForgeType.headerSubtitle,
    labelSmall = BotForgeType.metaTime,
)

val BotForgeShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private fun BotForgeColors.colorScheme(dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = bubbleUser.copy(alpha = 0.55f),
        onPrimaryContainer = textPrimary,
        inversePrimary = accent.copy(alpha = 0.82f),
        secondary = surfaceElevated,
        onSecondary = textPrimary,
        secondaryContainer = bubbleUser.copy(alpha = 0.32f),
        onSecondaryContainer = textPrimary,
        tertiary = success,
        onTertiary = onAccent,
        tertiaryContainer = success.copy(alpha = 0.18f),
        onTertiaryContainer = success,
        background = canvas,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textSecondary,
        surfaceTint = accent,
        surfaceBright = surfaceElevated,
        surfaceDim = canvas,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = surfaceElevated,
        inverseSurface = textPrimary,
        inverseOnSurface = canvas,
        error = danger,
        onError = onAccent,
        errorContainer = danger.copy(alpha = 0.18f),
        onErrorContainer = danger,
        outline = textMuted,
        outlineVariant = borderSubtle,
        scrim = Color.Black,
    )
} else {
    lightColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = bubbleUser.copy(alpha = 0.55f),
        onPrimaryContainer = textPrimary,
        inversePrimary = accent.copy(alpha = 0.82f),
        secondary = surfaceElevated,
        onSecondary = textPrimary,
        secondaryContainer = bubbleUser.copy(alpha = 0.32f),
        onSecondaryContainer = textPrimary,
        tertiary = success,
        onTertiary = onAccent,
        tertiaryContainer = success.copy(alpha = 0.18f),
        onTertiaryContainer = success,
        background = canvas,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textSecondary,
        surfaceTint = accent,
        surfaceBright = surface,
        surfaceDim = canvas,
        surfaceContainerLowest = surface,
        surfaceContainerLow = surfaceElevated.copy(alpha = 0.6f),
        surfaceContainer = surfaceElevated,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = canvas,
        inverseSurface = textPrimary,
        inverseOnSurface = canvas,
        error = danger,
        onError = onAccent,
        errorContainer = danger.copy(alpha = 0.18f),
        onErrorContainer = danger,
        outline = textMuted,
        outlineVariant = borderSubtle,
        scrim = Color.Black,
    )
}

@Composable
fun BotForgeTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) DarkColors else LightColors
    val scheme = colors.colorScheme(dark)
    CompositionLocalProvider(LocalBotForgeColors provides colors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = BotForgeTypography,
            shapes = BotForgeShapes,
            content = content,
        )
    }
}
