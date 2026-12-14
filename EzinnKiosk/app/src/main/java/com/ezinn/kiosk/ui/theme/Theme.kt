package com.ezinn.kiosk.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object EzinnColors {
    val BgObsidian = Color(0xFF070B12)
    val SurfaceDark = Color(0xFF0E1523)
    val SurfaceElevated = Color(0xFF152033)
    val SurfaceHighlight = Color(0xFF1C2B44)
    val BorderSubtle = Color(0xFF243451)
    val BorderBright = Color(0xFF344C75)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    // Brand signature cyan matching EZinn cabinet LED perimeter + hospitality gold & status tones
    val CyanGlow = Color(0xFF00E5C3)
    val CyanDeep = Color(0xFF00A896)
    val SkyAccent = Color(0xFF38BDF8)
    val AmberGold = Color(0xFFFBBF24)
    val EmeraldOk = Color(0xFF10B981)
    val CoralError = Color(0xFFFB7185)
    val ErrorBg = Color(0xFF2B121B)
    val WarnBg = Color(0xFF291F0C)
    val SuccessBg = Color(0xFF0D2820)
}

private val EzinnDarkColorScheme = darkColorScheme(
    primary = EzinnColors.CyanGlow,
    onPrimary = Color(0xFF031A16),
    secondary = EzinnColors.SkyAccent,
    onSecondary = Color(0xFF041827),
    tertiary = EzinnColors.AmberGold,
    background = EzinnColors.BgObsidian,
    onBackground = EzinnColors.TextPrimary,
    surface = EzinnColors.SurfaceDark,
    onSurface = EzinnColors.TextPrimary,
    surfaceVariant = EzinnColors.SurfaceElevated,
    onSurfaceVariant = EzinnColors.TextSecondary,
    error = EzinnColors.CoralError,
    outline = EzinnColors.BorderSubtle
)

private val EzinnTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 42.sp, lineHeight = 48.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.4.sp)
)

@Composable
fun EzinnKioskTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EzinnDarkColorScheme,
        typography = EzinnTypography,
        content = content
    )
}
