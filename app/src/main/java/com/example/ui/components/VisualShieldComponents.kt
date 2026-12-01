package com.example.ui.components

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.VisualShieldMode
import com.example.vision.SafaaVisualShieldEngine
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
 * Honest On-Device Compose thumbnail shield (used in Home feed, Related videos, and Mini-Player).
 * - In [VisualShieldMode.MANUAL_ONLY] (default): renders crisp thumbnails immediately with zero ML overhead.
 * - In [VisualShieldMode.ALL_FACES]: blurs ONLY when Google ML Kit detects a real human face,
 *   strictly respecting the Trusted Channels whitelist.
 */
@Composable
fun VisualShieldThumbnail(
  imageUrl: String,
  contentDescription: String?,
  engine: SafaaVisualShieldEngine,
  mode: VisualShieldMode,
  channelWhitelisted: Boolean = false,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
) {
  val activeProtection = mode == VisualShieldMode.ALL_FACES && !channelWhitelisted && imageUrl.isNotBlank()
  var isBlurred by remember(imageUrl, activeProtection, mode) {
    val cached = if (activeProtection) engine.getCachedThumbnailDecision(imageUrl, mode) else false
    mutableStateOf(cached ?: activeProtection)
  }
  var isConfirmedBlocked by remember(imageUrl, activeProtection, mode) {
    val cached = if (activeProtection) engine.getCachedThumbnailDecision(imageUrl, mode) else false
    mutableStateOf(cached == true)
  }

  LaunchedEffect(imageUrl, activeProtection, mode) {
    if (!activeProtection) {
      isBlurred = false
      isConfirmedBlocked = false
      return@LaunchedEffect
    }
    val cached = engine.getCachedThumbnailDecision(imageUrl, mode)
    if (cached != null) {
      isBlurred = cached
      isConfirmedBlocked = cached
      return@LaunchedEffect
    }
    val shouldBlur = engine.shouldBlurThumbnailUrl(imageUrl, mode)
    isBlurred = shouldBlur
    isConfirmedBlocked = shouldBlur
  }

  Box(modifier = modifier) {
    val imageModifier = if (isBlurred && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      Modifier.fillMaxSize().blur(22.dp)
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
              colorScheme.background.copy(alpha = 0.42f)
            } else {
              colorScheme.background.copy(alpha = 0.92f)
            },
          ),
      )
      if (isConfirmedBlocked) {
        Surface(
          color = colorScheme.surface.copy(alpha = 0.90f),
          shape = CircleShape,
          border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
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
 * Real-time On-Device Video Frame Shielding Effect:
 * - Samples `TextureView.getBitmap(224, 224)` every 300ms while playing.
 * - Runs ML Kit + ONNX strictly off the Main Thread (`Dispatchers.Default`).
 * - Applies hardware `RenderEffect.createBlurEffect` on Android 12+ (API 31+) directly onto
 *   `PlayerView` with 1.5s cooldown/hysteresis, and reports [onShieldActiveChanged] for the
 *   sleek frosted/opaque veil overlay while audio keeps playing uninterrupted.
 */
@Composable
fun VideoVisualShieldEffect(
  playerViewRef: PlayerView?,
  isPlaying: Boolean,
  mode: VisualShieldMode,
  isChannelWhitelisted: Boolean,
  manualOverride: ManualVisualOverride,
  engine: SafaaVisualShieldEngine,
  onShieldActiveChanged: (Boolean) -> Unit,
) {
  var lastDetectedAtMs by remember(playerViewRef) { mutableLongStateOf(0L) }
  var isShieldActive by remember(playerViewRef) { mutableStateOf(false) }

  fun applyHardwareBlur(view: PlayerView?, active: Boolean) {
    if (view == null) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      runCatching {
        view.setRenderEffect(
          if (active) {
            RenderEffect.createBlurEffect(52f, 52f, Shader.TileMode.CLAMP)
          } else {
            null
          },
        )
      }
    }
  }

  DisposableEffect(playerViewRef) {
    onDispose {
      applyHardwareBlur(playerViewRef, false)
      onShieldActiveChanged(false)
    }
  }

  LaunchedEffect(
    playerViewRef,
    isPlaying,
    mode,
    isChannelWhitelisted,
    manualOverride,
  ) {
    // Handle explicit manual overrides & MANUAL_ONLY / whitelisted bypass immediately
    when {
      manualOverride == ManualVisualOverride.FORCE_BLUR -> {
        isShieldActive = true
        applyHardwareBlur(playerViewRef, true)
        onShieldActiveChanged(true)
        return@LaunchedEffect
      }
      manualOverride == ManualVisualOverride.FORCE_SHOW ||
        mode == VisualShieldMode.MANUAL_ONLY ||
        isChannelWhitelisted -> {
        lastDetectedAtMs = 0L
        isShieldActive = false
        applyHardwareBlur(playerViewRef, false)
        onShieldActiveChanged(false)
        return@LaunchedEffect
      }
    }

    // Auto real-time Google ML Kit Face Detection every 300ms while playing (ALL_FACES mode)
    while (isActive) {
      if (isPlaying && playerViewRef != null) {
        val textureView = playerViewRef.videoSurfaceView as? TextureView
        val frameBitmap = if (textureView != null && textureView.isAvailable) {
          runCatching { textureView.getBitmap(224, 224) }.getOrNull()
        } else {
          null
        }

        if (frameBitmap != null) {
          val scan = engine.analyzeVideoFrame(frameBitmap, mode)
          val nowMs = SystemClock.elapsedRealtime()
          if (scan.shouldBlur) {
            lastDetectedAtMs = nowMs
          }
          val nextActive = SafaaVisualShieldEngine.shouldKeepBlurActive(
            detectedNow = scan.shouldBlur,
            lastDetectedAtMs = lastDetectedAtMs,
            nowMs = nowMs,
          )
          if (nextActive != isShieldActive) {
            isShieldActive = nextActive
            applyHardwareBlur(playerViewRef, nextActive)
            onShieldActiveChanged(nextActive)
          }
        }
      } else {
        // Keep existing blur if paused on a blocked frame, otherwise ensure cleared
        if (!isShieldActive) {
          applyHardwareBlur(playerViewRef, false)
        }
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
      colorScheme.background.copy(alpha = 0.62f)
    } else {
      colorScheme.background.copy(alpha = 0.96f)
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
              text = if (isManualBlur) "التمويه اليدوي مفعّل" else "صفاء البصري مفعّل",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = colorScheme.onSurface,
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
