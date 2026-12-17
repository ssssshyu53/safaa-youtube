package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.SponsorSegment
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Interactive timeline SeekBar displaying buffered progress, played progress, and color-coded
 * SponsorBlock segment markers directly on the rail. Uses LTR progression for timeline math while
 * preserving Arabic RTL layout around the player.
 */
@Composable
fun SponsorSeekBar(
  currentPositionMs: Long,
  bufferedPositionMs: Long,
  durationMs: Long,
  sponsorSegments: List<SponsorSegment>,
  onSeekTo: (Long) -> Unit,
  modifier: Modifier = Modifier,
  accentColor: Color = MaterialTheme.colorScheme.primary,
) {
  val safeDuration = durationMs.coerceAtLeast(1L)
  val trackBgColor = MaterialTheme.colorScheme.surfaceContainerHighest
  val bufferedTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
  val layoutDirection = LocalLayoutDirection.current
  var isDragging by remember { mutableStateOf(false) }
  var dragFraction by remember { mutableFloatStateOf(0f) }
  var trackWidthPx by remember { mutableFloatStateOf(1f) }

  val displayedFraction = if (isDragging) {
    dragFraction
  } else {
    (currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
  }
  val bufferedFraction = (bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
  val displayedMs = if (isDragging) (dragFraction * safeDuration).toLong() else currentPositionMs

  fun xToFraction(x: Float): Float {
    val raw = (x / trackWidthPx).coerceIn(0f, 1f)
    return if (layoutDirection == LayoutDirection.Rtl) 1f - raw else raw
  }

  Column(modifier = modifier.fillMaxWidth()) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(40.dp)
        .testTag("player_sponsor_seekbar")
        .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
        .pointerInput(safeDuration, layoutDirection) {
          detectTapGestures { offset ->
            val frac = xToFraction(offset.x)
            onSeekTo((frac * safeDuration).toLong())
          }
        }
        .pointerInput(safeDuration, layoutDirection) {
          detectHorizontalDragGestures(
            onDragStart = { offset ->
              isDragging = true
              dragFraction = xToFraction(offset.x)
            },
            onHorizontalDrag = { change, _ ->
              change.consume()
              dragFraction = xToFraction(change.position.x)
            },
            onDragEnd = {
              isDragging = false
              onSeekTo((dragFraction * safeDuration).toLong())
            },
            onDragCancel = {
              isDragging = false
            },
          )
        },
      contentAlignment = Alignment.Center,
    ) {
      Canvas(
        modifier = Modifier
          .fillMaxWidth()
          .height(24.dp)
      ) {
        val barHeight = 5.dp.toPx()
        val cy = size.height / 2f
        val topY = cy - barHeight / 2f
        val corner = CornerRadius(barHeight / 2f, barHeight / 2f)
        val isRtl = layoutDirection == LayoutDirection.Rtl

        // Background track
        drawRoundRect(
          color = trackBgColor,
          topLeft = Offset(0f, topY),
          size = Size(size.width, barHeight),
          cornerRadius = corner,
        )

        // Buffered track
        val bufWidth = size.width * bufferedFraction
        val bufLeft = if (isRtl) size.width - bufWidth else 0f
        drawRoundRect(
          color = bufferedTrackColor,
          topLeft = Offset(bufLeft, topY),
          size = Size(bufWidth, barHeight),
          cornerRadius = corner,
        )

        // Played progress track
        val playedWidth = size.width * displayedFraction
        val playedLeft = if (isRtl) size.width - playedWidth else 0f
        drawRoundRect(
          color = accentColor,
          topLeft = Offset(playedLeft, topY),
          size = Size(playedWidth, barHeight),
          cornerRadius = corner,
        )

        // SponsorBlock color-coded segment markers
        for (segment in sponsorSegments) {
          val startFrac = (segment.startMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
          val endFrac = (segment.endMs.toFloat() / safeDuration.toFloat()).coerceIn(startFrac, 1f)
          val segWidth = ((endFrac - startFrac) * size.width).coerceAtLeast(4.dp.toPx())
          val segLeft = if (isRtl) {
            size.width - (endFrac * size.width)
          } else {
            startFrac * size.width
          }
          drawRoundRect(
            color = Color(segment.category.colorHex),
            topLeft = Offset(segLeft.coerceIn(0f, size.width - segWidth), topY - 1.dp.toPx()),
            size = Size(segWidth, barHeight + 2.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
          )
        }

        // Thumb indicator
        val thumbX = if (isRtl) {
          size.width * (1f - displayedFraction)
        } else {
          size.width * displayedFraction
        }
        val thumbRadius = if (isDragging) 9.dp.toPx() else 6.5.dp.toPx()
        drawCircle(
          color = accentColor.copy(alpha = 0.25f),
          radius = thumbRadius + 4.dp.toPx(),
          center = Offset(thumbX.coerceIn(thumbRadius, size.width - thumbRadius), cy),
        )
        drawCircle(
          color = Color.White,
          radius = thumbRadius,
          center = Offset(thumbX.coerceIn(thumbRadius, size.width - thumbRadius), cy),
        )
      }
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 4.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = formatDurationMs(displayedMs),
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = formatDurationMs(durationMs),
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

fun formatDurationMs(ms: Long): String {
  val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
  val hours = totalSeconds / 3600L
  val minutes = (totalSeconds % 3600L) / 60L
  val seconds = totalSeconds % 60L
  return if (hours > 0L) {
    "%d:%02d:%02d".format(java.util.Locale.US, hours, minutes, seconds)
  } else {
    "%02d:%02d".format(java.util.Locale.US, minutes, seconds)
  }
}

fun formatDurationSeconds(seconds: Long): String = formatDurationMs(seconds * 1000L)

fun formatViewCountArabic(views: Long): String {
  return when {
    views <= 0L -> ""
    views >= 1_000_000L -> "%.1f مليون مشاهدة".format(java.util.Locale.US, views / 1_000_000.0)
    views >= 1_000L -> "%.1f ألف مشاهدة".format(java.util.Locale.US, views / 1_000.0)
    else -> "$views مشاهدة"
  }
}
