package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure JVM-testable responsive window classification covering small phones (320dp),
 * standard phones (360..599dp), landscape phones, foldables (600..839dp), and tablets (840dp+).
 */
data class SafaaWindowLayout(
  val widthDp: Int,
  val heightDp: Int,
  val isLandscape: Boolean,
) {
  val isSmallPhone: Boolean get() = widthDp < 360
  val isWideScreen: Boolean get() = widthDp >= 600 || (isLandscape && widthDp >= 560)
  val isExpandedTablet: Boolean get() = widthDp >= 840
  val useNavigationRail: Boolean get() = isWideScreen
  val useTwoPaneWatch: Boolean get() = isWideScreen
  val feedColumns: Int
    get() = when {
      isExpandedTablet -> 3
      widthDp >= 580 -> 2
      else -> 1
    }
  val shortsGridColumns: Int
    get() = when {
      isExpandedTablet -> 4
      widthDp >= 600 -> 3
      else -> 2
    }
  val maxContentWidth: Dp
    get() = if (isExpandedTablet) 820.dp else 720.dp
  val maxPlayerPortraitHeight: Dp
    get() = (heightDp * 0.40f).dp.coerceIn(200.dp, 380.dp)

  companion object {
    fun fromDimensions(widthDp: Int, heightDp: Int, isLandscape: Boolean): SafaaWindowLayout =
      SafaaWindowLayout(
        widthDp = widthDp.coerceAtLeast(1),
        heightDp = heightDp.coerceAtLeast(1),
        isLandscape = isLandscape,
      )
  }
}

@Composable
fun rememberSafaaWindowLayout(): SafaaWindowLayout {
  val config = LocalConfiguration.current
  val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
  return SafaaWindowLayout.fromDimensions(
    widthDp = config.screenWidthDp,
    heightDp = config.screenHeightDp,
    isLandscape = isLandscape,
  )
}
