package com.dxrkfuture.usbhuskplayer.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalIsDarkTheme = compositionLocalOf { true }

private val DarkColorScheme = darkColorScheme(
    primary = HuskAccentDark,
    onPrimary = HuskOnAccentDark,
    primaryContainer = Color(0xFF252833),
    onPrimaryContainer = Color(0xFFF4F5F8),
    secondary = Color(0xFFB4B7C5),
    onSecondary = Color(0xFF181A20),
    secondaryContainer = Color(0xFF20222A),
    onSecondaryContainer = Color(0xFFE2E4EC),
    tertiary = HiResAmberDark,
    onTertiary = Color(0xFF3A2600),
    background = HuskDarkBg,
    onBackground = HuskSoftWhite,
    surface = HuskDarkBg,
    onSurface = HuskSoftWhite,
    surfaceVariant = HuskDarkContainerHigh,
    onSurfaceVariant = HuskMutedText,
    surfaceDim = HuskDarkSurfaceDim,
    surfaceBright = HuskDarkContainerHighest,
    surfaceContainerLowest = HuskDarkSurfaceDim,
    surfaceContainerLow = HuskDarkCard,
    surfaceContainer = HuskDarkContainer,
    surfaceContainerHigh = HuskDarkContainerHigh,
    surfaceContainerHighest = HuskDarkContainerHighest,
    outline = HuskDarkOutline,
    outlineVariant = HuskDarkOutlineVariant,
    error = Color(0xFFFF5C6C),
    onError = Color(0xFF2B0007),
    errorContainer = Color(0xFF3D141B),
    onErrorContainer = Color(0xFFFFD9DD)
)

private val LightColorScheme = lightColorScheme(
    primary = HuskAccentLight,
    onPrimary = HuskOnAccentLight,
    primaryContainer = Color(0xFFE6E8EF),
    onPrimaryContainer = Color(0xFF14151A),
    secondary = Color(0xFF5A5E6B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECEEF4),
    onSecondaryContainer = Color(0xFF1A1C23),
    tertiary = HiResAmberLight,
    onTertiary = Color.White,
    background = HuskLightBg,
    onBackground = Color(0xFF111216),
    surface = HuskLightBg,
    onSurface = Color(0xFF111216),
    surfaceVariant = HuskLightContainerHigh,
    onSurfaceVariant = Color(0xFF686C7A),
    surfaceDim = HuskLightSurfaceDim,
    surfaceBright = HuskLightCard,
    surfaceContainerLowest = HuskLightCard,
    surfaceContainerLow = HuskLightContainer,
    surfaceContainer = HuskLightContainer,
    surfaceContainerHigh = HuskLightContainerHigh,
    surfaceContainerHighest = HuskLightContainerHighest,
    outline = HuskLightOutline,
    outlineVariant = HuskLightOutlineVariant,
    error = Color(0xFFD92D43),
    onError = Color.White,
    errorContainer = Color(0xFFFFE5E8),
    onErrorContainer = Color(0xFF4F0511)
)

@Composable
fun AlsaPlayerTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    useMonet: Boolean = false,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        AppThemeMode.SYSTEM -> systemDark
        AppThemeMode.DARK, AppThemeMode.AMOLED -> true
        AppThemeMode.LIGHT -> false
    }
    val context = LocalContext.current
    val baseScheme: ColorScheme = if (useMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (isDark) DarkColorScheme else LightColorScheme
    }
    val colorScheme = if (themeMode == AppThemeMode.AMOLED) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceDim = Color.Black,
            surfaceContainerLowest = Color(0xFF050507),
            surfaceContainerLow = Color(0xFF0A0B0E),
            surfaceContainer = Color(0xFF101116),
            surfaceContainerHigh = Color(0xFF15171F),
            surfaceContainerHighest = Color(0xFF1C1F29)
        )
    } else {
        baseScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }
    }

    CompositionLocalProvider(LocalIsDarkTheme provides isDark) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
