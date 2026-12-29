package com.anmusic.player.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.anmusic.player.model.ThemeMode

@Immutable
data class MinimalColors(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSubtle: Color,
    val sliderTrack: Color,
    val boostWarning: Color,
    val boostWarningSubtle: Color
)

private val PureWhitePalette = MinimalColors(
    isDark = false,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF5F5F5),
    surfaceElevated = Color(0xFFEBEBEB),
    divider = Color(0xFFEAEAEA),
    textPrimary = Color(0xFF111111),
    textSecondary = Color(0xFF515151),
    textTertiary = Color(0xFF686868),
    accent = Color(0xFF111111),
    onAccent = Color(0xFFFFFFFF),
    accentSubtle = Color(0xFFEAEAEA),
    sliderTrack = Color(0xFF787878),
    boostWarning = Color(0xFF333333),
    boostWarningSubtle = Color(0xFFE5E5E5)
)

private val QuietBlackPalette = MinimalColors(
    isDark = true,
    background = Color(0xFF0B0B0B),
    surface = Color(0xFF151515),
    surfaceElevated = Color(0xFF202020),
    divider = Color(0xFF242424),
    textPrimary = Color(0xFFF4F4F4),
    textSecondary = Color(0xFFA1A1A1),
    textTertiary = Color(0xFF919191),
    accent = Color(0xFFFFFFFF),
    onAccent = Color(0xFF0B0B0B),
    accentSubtle = Color(0xFF282828),
    sliderTrack = Color(0xFF777777),
    boostWarning = Color(0xFFE4E4E4),
    boostWarningSubtle = Color(0xFF393939)
)

val LocalMinimalColors = staticCompositionLocalOf { PureWhitePalette }

private fun materialScheme(palette: MinimalColors, inverse: MinimalColors): ColorScheme = with(palette) {
    lightColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentSubtle,
        onPrimaryContainer = textPrimary,
        inversePrimary = inverse.accent,
        secondary = textSecondary,
        onSecondary = background,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = textPrimary,
        tertiary = textSecondary,
        onTertiary = background,
        tertiaryContainer = accentSubtle,
        onTertiaryContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        surface = background,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textSecondary,
        surfaceTint = accent,
        inverseSurface = inverse.surfaceElevated,
        inverseOnSurface = inverse.textPrimary,
        error = boostWarning,
        onError = background,
        errorContainer = boostWarningSubtle,
        onErrorContainer = textPrimary,
        outline = textTertiary,
        outlineVariant = sliderTrack,
        scrim = Color.Black,
        surfaceBright = if (isDark) surfaceElevated else background,
        surfaceDim = if (isDark) background else surfaceElevated,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = accentSubtle,
        primaryFixed = Color(0xFFF0F0F0),
        primaryFixedDim = Color(0xFFD0D0D0),
        onPrimaryFixed = Color(0xFF111111),
        onPrimaryFixedVariant = Color(0xFF484848),
        secondaryFixed = Color(0xFFE8E8E8),
        secondaryFixedDim = Color(0xFFCCCCCC),
        onSecondaryFixed = Color(0xFF111111),
        onSecondaryFixedVariant = Color(0xFF484848),
        tertiaryFixed = Color(0xFFE0E0E0),
        tertiaryFixedDim = Color(0xFFC8C8C8),
        onTertiaryFixed = Color(0xFF111111),
        onTertiaryFixedVariant = Color(0xFF484848)
    )
}

private val LightMaterialScheme = materialScheme(PureWhitePalette, QuietBlackPalette)
private val DarkMaterialScheme = materialScheme(QuietBlackPalette, PureWhitePalette)

val AnMusicTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.2).sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun AnMusicTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette = if (useDark) QuietBlackPalette else PureWhitePalette
    val colorScheme = if (useDark) DarkMaterialScheme else LightMaterialScheme

    CompositionLocalProvider(LocalMinimalColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AnMusicTypography,
            content = content
        )
    }
}

object AnMusicColors {
    val current: MinimalColors
        @Composable get() = LocalMinimalColors.current
}
