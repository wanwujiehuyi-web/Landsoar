package com.skydive.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Landsoar flagship dark-OLED tonal design token system.
 * Inspired by RikkaHub, mobile-dive, Seal, and Apple Intelligence:
 * calm monochrome-neutral surfaces + ultra-fine hairlines so the luminous
 * voice orb owns the screen.
 */
object SkydiveColors {
    // True OLED & layered neutral dark tonal surfaces
    val ObsidianBg = Color(0xFF090B10)
    val CanvasBg = ObsidianBg
    val NavBarBg = Color(0xFF0C0F17)
    val SurfaceDark = Color(0xFF11141D)
    val SurfaceLow = SurfaceDark
    val ComposerBg = Color(0xFF141824)
    val SurfaceElevated = Color(0xFF171B27)
    val SurfaceMid = SurfaceElevated
    val SurfaceActive = Color(0xFF171D2E)
    val SurfaceVariant = Color(0xFF1F2535)
    val SurfaceHigh = SurfaceVariant

    // Ultra-fine hairlines (never harsh neon card boxes)
    val BorderSubtle = Color(0x12FFFFFF) // White @ 7%
    val Hairline = BorderSubtle
    val BorderStrong = Color(0x21FFFFFF) // White @ 13%
    val BorderActive = Color(0x7360A5FA) // AuroraBlue @ 45%

    // Restrained luminous Aurora accent (reserved for orb, primary CTA, subtle active states)
    val AuroraBlue = Color(0xFF60A5FA)
    val AuroraSky = Color(0xFF38BDF8)
    val AuroraViolet = Color(0xFFA78BFA)
    val AuroraDeep = Color(0xFF4F46E5)
    val AccentSoft = Color(0xFF172540)

    // Backwards-compatible token aliases
    val Cyan = AuroraBlue
    val CyanDeep = AuroraDeep
    val CyanContainer = AccentSoft
    val Indigo = AuroraViolet
    val IndigoContainer = Color(0xFF211C3B)

    // Muted high-legibility semantic accents
    val Emerald = Color(0xFF34D399)
    val EmeraldContainer = Color(0xFF0D2B24)

    val Amber = Color(0xFFFBBF24)
    val AmberContainer = Color(0xFF2E230D)

    val CoralRed = Color(0xFFF87171)
    val RedContainer = Color(0xFF33161A)

    // Calm high-contrast text hierarchy
    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFF949DB2)
    val TextMuted = Color(0xFF5D657A)
}

private val SkydiveDarkColorScheme = darkColorScheme(
    primary = SkydiveColors.AuroraBlue,
    onPrimary = Color(0xFF061529),
    primaryContainer = SkydiveColors.AccentSoft,
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = SkydiveColors.Emerald,
    onSecondary = Color(0xFF042218),
    secondaryContainer = SkydiveColors.EmeraldContainer,
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = SkydiveColors.AuroraViolet,
    onTertiary = Color(0xFF1E1338),
    tertiaryContainer = SkydiveColors.IndigoContainer,
    onTertiaryContainer = Color(0xFFEDE9FE),
    background = SkydiveColors.ObsidianBg,
    onBackground = SkydiveColors.TextPrimary,
    surface = SkydiveColors.SurfaceLow,
    onSurface = SkydiveColors.TextPrimary,
    surfaceVariant = SkydiveColors.SurfaceHigh,
    onSurfaceVariant = SkydiveColors.TextSecondary,
    surfaceContainerLowest = SkydiveColors.ObsidianBg,
    surfaceContainerLow = SkydiveColors.SurfaceLow,
    surfaceContainer = SkydiveColors.SurfaceMid,
    surfaceContainerHigh = SkydiveColors.SurfaceHigh,
    surfaceContainerHighest = Color(0xFF262D40),
    outline = SkydiveColors.BorderStrong,
    outlineVariant = Color(0x14FFFFFF),
    error = SkydiveColors.CoralRed,
    onError = Color(0xFF2B0B0E),
    errorContainer = SkydiveColors.RedContainer,
    onErrorContainer = Color(0xFFFECACA)
)

/**
 * Clean flagship typography with generous CJK vertical metrics;
 * monospace strictly reserved for latency readouts and timestamps.
 */
private val SkydiveTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.35).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 23.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun SkydiveTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = SkydiveDarkColorScheme,
        typography = SkydiveTypography,
        content = content
    )
}
