package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.ShieldTriggerReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Per-video manual visual override triggered from the quick-touch Eye button on Player & Shorts.
 */
enum class ManualVisualOverride {
  AUTO,
  FORCE_BLUR,
  FORCE_SHOW;

  fun next(isCurrentlyBlurred: Boolean): ManualVisualOverride = when (this) {
    AUTO -> if (isCurrentlyBlurred) FORCE_SHOW else FORCE_BLUR
    FORCE_BLUR -> FORCE_SHOW
    FORCE_SHOW -> AUTO
  }
}

/**
 * HaramBlur-Style On-Device Compose Thumbnail Shield (Home, Related Videos, Mini-Player, Shorts):
 * - Blur-First: starts blurred when auto-protection is enabled, scans via NudeNet v3 + InsightFace
 *   + ML Kit on `Dispatchers.Default`, and smoothly unblurs ONLY when confirmed safe.
 * - Strictly respects Trusted Channels whitelist and `MANUAL_ONLY` mode.
 */
@Composable
fun VisualShieldThumbnail(
  imageUrl: String,
  contentDescription: String?,
  engine: SafaaVisualShieldEngine,
  mode: VisualShieldMode,
  strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  channelWhitelisted: Boolean = false,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
) {
  val activeProtection = mode != VisualShieldMode.MANUAL_ONLY && !channelWhitelisted && imageUrl.isNotBlank()
  var isBlurred by remember(imageUrl, activeProtection, mode, strictness) {
    val cached = if (activeProtection) engine.getCachedThumbnailDecision(imageUrl, mode, strictness) else false
    mutableStateOf(cached ?: activeProtection)
  }
  var isConfirmedBlocked by remember(imageUrl, activeProtection, mode, strictness) {
    val cached = if (activeProtection) engine.getCachedThumbnailDecision(imageUrl, mode, strictness) else false
    mutableStateOf(cached == true)
  }

  LaunchedEffect(imageUrl, activeProtection, mode, strictness) {
    if (!activeProtection) {
      isBlurred = false
      isConfirmedBlocked = false
      return@LaunchedEffect
    }
    val cached = engine.getCachedThumbnailDecision(imageUrl, mode, strictness)
    if (cached != null) {
      isBlurred = cached
      isConfirmedBlocked = cached
      return@LaunchedEffect
    }
    val shouldBlur = engine.shouldBlurThumbnailUrl(imageUrl, mode, strictness)
    isBlurred = shouldBlur
    isConfirmedBlocked = shouldBlur
  }

  Box(modifier = modifier) {
    val imageModifier = if (isBlurred && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      Modifier.fillMaxSize().blur(24.dp)
    } else {
      Modifier.fillMaxSize()
    }

    AsyncImage(
      model = imageUrl,
      contentDescription = contentDescription,
      contentScale = contentScale,
      modifier = imageModifier,
    )

    if (isBlurred) {
      val colorScheme = MaterialTheme.colorScheme
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
              colorScheme.background.copy(alpha = 0.48f)
            } else {
              colorScheme.background.copy(alpha = 0.94f)
            },
          ),
      )
      if (isConfirmedBlocked) {
        Surface(
          color = colorScheme.surface.copy(alpha = 0.92f),
          shape = CircleShape,
          border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.50f)),
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(24.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Filled.VisibilityOff,
              contentDescription = "محتوى محجوب بواسطة صفاء البصري",
              tint = colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
          }
        }
      }
    }
  }
}

/**
 * Real-time On-Device HaramBlur Video Frame Shielding Effect:
 * - **Pre-Blur Protection**: starts blurred immediately on new videos until the first dual-model
 *   frame scan completes, preventing even a single unblurred flash of inappropriate frames.
 * - **Zero-GC Double-Buffered Capture**: reuses two pre-allocated `320x320` bitmaps with
 *   `TextureView.getBitmap(bitmap)` every 250ms while playing.
 * - Runs NudeNet v3 + InsightFace + ML Kit off Main Thread (`Dispatchers.Default`).
 * - Applies hardware `RenderEffect.createBlurEffect` on API 31+ with 1.5s–2.0s hysteresis cooldown.
 */
@Composable
fun VideoVisualShieldEffect(
  playerViewRef: PlayerView?,
  isPlaying: Boolean,
  mode: VisualShieldMode,
  strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  isChannelWhitelisted: Boolean,
  manualOverride: ManualVisualOverride,
  engine: SafaaVisualShieldEngine,
  videoKey: String? = null,
  onShieldActiveChanged: (Boolean) -> Unit,
  onTriggerReasonChanged: (ShieldTriggerReason) -> Unit = {},
) {
  val autoShieldActive = mode != VisualShieldMode.MANUAL_ONLY && !isChannelWhitelisted
  var lastDetectedAtMs by remember(playerViewRef, videoKey) { mutableLongStateOf(0L) }
  var isShieldActive by remember(playerViewRef, videoKey) {
    mutableStateOf(
      manualOverride == ManualVisualOverride.FORCE_BLUR ||
        (autoShieldActive && manualOverride == ManualVisualOverride.AUTO)
    )
  }

  val frameBuffers = remember {
    arrayOf(
      Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888),
      Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888),
    )
  }

  fun applyHardwareBlur(view: PlayerView?, active: Boolean) {
    if (view == null) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      runCatching {
        view.setRenderEffect(
          if (active) {
            RenderEffect.createBlurEffect(56f, 56f, Shader.TileMode.CLAMP)
          } else {
            null
          },
        )
      }
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      frameBuffers.forEach { bmp ->
        runCatching { if (!bmp.isRecycled) bmp.recycle() }
      }
    }
  }

  DisposableEffect(playerViewRef) {
    onDispose {
      applyHardwareBlur(playerViewRef, false)
      onShieldActiveChanged(false)
      onTriggerReasonChanged(ShieldTriggerReason.NONE)
    }
  }

  LaunchedEffect(
    playerViewRef,
    isPlaying,
    mode,
    strictness,
    isChannelWhitelisted,
    manualOverride,
    videoKey,
  ) {
    when {
      manualOverride == ManualVisualOverride.FORCE_BLUR -> {
        isShieldActive = true
        applyHardwareBlur(playerViewRef, true)
        onShieldActiveChanged(true)
        onTriggerReasonChanged(ShieldTriggerReason.NONE)
        return@LaunchedEffect
      }
      manualOverride == ManualVisualOverride.FORCE_SHOW || !autoShieldActive -> {
        lastDetectedAtMs = 0L
        isShieldActive = false
        applyHardwareBlur(playerViewRef, false)
        onShieldActiveChanged(false)
        onTriggerReasonChanged(ShieldTriggerReason.NONE)
        return@LaunchedEffect
      }
    }

    // Pre-blur until first real frame scan confirms frame safety
    var hasCompletedFirstScan = false
    if (!isShieldActive) {
      isShieldActive = true
      applyHardwareBlur(playerViewRef, true)
      onShieldActiveChanged(true)
    }

    val cooldownMs = SafaaVisualShieldEngine.cooldownMsFor(strictness)
    var bufferIdx = 0

    while (isActive) {
      if (isPlaying && playerViewRef != null) {
        val textureView = playerViewRef.videoSurfaceView as? TextureView
        val targetBmp = frameBuffers[bufferIdx]
        val captured = if (textureView != null && textureView.isAvailable && !targetBmp.isRecycled) {
          runCatching { textureView.getBitmap(targetBmp) }.getOrNull()
        } else {
          null
        }

        if (captured != null) {
          bufferIdx = 1 - bufferIdx
          val scan = engine.analyzeVideoFrame(
            frameBitmap = captured,
            mode = mode,
            strictness = strictness,
            recycleAfterScan = false,
          )
          hasCompletedFirstScan = true
          val nowMs = SystemClock.elapsedRealtime()
          if (scan.shouldBlur) {
            lastDetectedAtMs = nowMs
            onTriggerReasonChanged(scan.reason)
          }
          val nextActive = SafaaVisualShieldEngine.shouldKeepBlurActive(
            detectedNow = scan.shouldBlur,
            lastDetectedAtMs = lastDetectedAtMs,
            nowMs = nowMs,
            cooldownMs = cooldownMs,
          )
          if (!nextActive) {
            onTriggerReasonChanged(ShieldTriggerReason.NONE)
          }
          if (nextActive != isShieldActive) {
            isShieldActive = nextActive
            applyHardwareBlur(playerViewRef, nextActive)
            onShieldActiveChanged(nextActive)
          }
        }
      } else if (hasCompletedFirstScan && !isShieldActive) {
        applyHardwareBlur(playerViewRef, false)
      }
      delay(SafaaVisualShieldEngine.VIDEO_FRAME_SAMPLE_INTERVAL_MS)
    }
  }
}

/**
 * Translucent (API 31+) or sleek opaque (< API 31) shield veil over video playback while audio continues.
 */
@Composable
fun VideoVisualShieldVeil(
  visible: Boolean,
  isManualBlur: Boolean,
  triggerReason: ShieldTriggerReason = ShieldTriggerReason.NONE,
  onTemporaryReveal: () -> Unit,
  modifier: Modifier = Modifier,
) {
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier,
  ) {
    val colorScheme = MaterialTheme.colorScheme
    val veilColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      colorScheme.background.copy(alpha = 0.68f)
    } else {
      colorScheme.background.copy(alpha = 0.96f)
    }
    val titleText = when {
      isManualBlur -> "التمويه اليدوي مفعّل"
      triggerReason != ShieldTriggerReason.NONE -> triggerReason.arabicMessage
      else -> "صفاء البصري مفعّل"
    }
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(veilColor)
        .testTag("visual_shield_active_veil"),
      contentAlignment = Alignment.Center,
    ) {
      Surface(
        color = colorScheme.surface.copy(alpha = 0.94f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
        tonalElevation = 4.dp,
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
              imageVector = Icons.Filled.Shield,
              contentDescription = null,
              tint = colorScheme.primary,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = titleText,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface,
              textAlign = TextAlign.Center,
            )
          }
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "الصوت مستمر بدون انقطاع",
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(4.dp))
          TextButton(
            onClick = onTemporaryReveal,
            modifier = Modifier.testTag("visual_shield_temp_reveal_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Visibility,
              contentDescription = null,
              tint = colorScheme.primary,
              modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = "إظهار مؤقت لهذا الفيديو",
              color = colorScheme.primary,
              fontSize = 12.sp,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }
  }
}
