package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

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

@Composable
fun SafaaTheme(
  content: @Composable () -> Unit,
) {
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
    MaterialTheme(
      colorScheme = SafaaDarkColorScheme,
      typography = Typography,
      content = content,
    )
  }
}
