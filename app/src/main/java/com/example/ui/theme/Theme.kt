package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.data.AppThemeMode

private val SafaaDarkColorScheme = darkColorScheme(
  primary = AcousticEmerald,
  onPrimary = AcousticEmeraldDark,
  primaryContainer = AcousticEmeraldContainer,
  onPrimaryContainer = AcousticEmerald,
  secondary = TelemetryCyan,
  onSecondary = ObsidianBackground,
  secondaryContainer = TelemetryCyanContainer,
  onSecondaryContainer = TelemetryCyan,
  tertiary = SponsorAmber,
  onTertiary = ObsidianBackground,
  background = ObsidianBackground,
  onBackground = TextPrimary,
  surface = ObsidianSurface,
  onSurface = TextPrimary,
  surfaceVariant = ObsidianSurfaceElevated,
  onSurfaceVariant = TextSecondary,
  surfaceContainer = ObsidianSurface,
  surfaceContainerHigh = ObsidianSurfaceElevated,
  surfaceContainerHighest = ObsidianSurfaceHighest,
  outline = ObsidianBorder,
  outlineVariant = ObsidianBorder,
  error = StudioCoral,
  onError = TextPrimary,
)

private val SafaaLightColorScheme = lightColorScheme(
  primary = DaylightEmerald,
  onPrimary = Color.White,
  primaryContainer = DaylightEmeraldContainer,
  onPrimaryContainer = DaylightEmerald,
  secondary = DaylightCyan,
  onSecondary = Color.White,
  secondaryContainer = DaylightCyanContainer,
  onSecondaryContainer = DaylightCyan,
  tertiary = DaylightAmber,
  onTertiary = Color.White,
  background = DaylightBackground,
  onBackground = DaylightTextPrimary,
  surface = DaylightSurface,
  onSurface = DaylightTextPrimary,
  surfaceVariant = DaylightSurfaceElevated,
  onSurfaceVariant = DaylightTextSecondary,
  surfaceContainer = DaylightSurface,
  surfaceContainerHigh = DaylightSurfaceElevated,
  surfaceContainerHighest = DaylightSurfaceHighest,
  outline = DaylightBorder,
  outlineVariant = DaylightBorder,
  error = DaylightCoral,
  onError = Color.White,
)

@Composable
fun resolveIsDarkTheme(themeMode: AppThemeMode): Boolean = when (themeMode) {
  AppThemeMode.DARK -> true
  AppThemeMode.LIGHT -> false
  AppThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun SafaaTheme(
  themeMode: AppThemeMode = AppThemeMode.DARK,
  content: @Composable () -> Unit,
) {
  val isDark = resolveIsDarkTheme(themeMode)
  val colorScheme = if (isDark) SafaaDarkColorScheme else SafaaLightColorScheme

  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      content = content,
    )
  }
}
