package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import coil.transform.Transformation
import com.example.R
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.player.PlaybackController
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.ShieldTriggerReason
import com.example.vision.modesty.SafaaModelStores
import com.example.vision.modesty.SafaaThumbnailsCensor
import com.example.vision.modesty.VerifiedModelStore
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

private class SafaaModestyCoilTransformation(
  private val appContext: Context,
  private val policy: SafaaThumbnailsCensor.Policy,
  private val sourceKey: String,
) : Transformation {
  override val cacheKey: String = "safaa_modesty_${policy.signature}|$sourceKey"

  override suspend fun transform(input: Bitmap, size: Size): Bitmap =
    SafaaThumbnailsCensor.cover(appContext, input, policy, sourceKey)
}

/**
 * Hybrid Sawn + HaramBlur Compose Thumbnail Shield (Home, Related Videos, Mini-Player, Shorts):
 * - When Sawn's Modesty ONNX models (`YuNet + genderage + YOLO11n-seg + NSFW`) are ready: pixelates
 *   ONLY the detected female body outline/box/face directly via Coil transformation while keeping
 *   men, text, and backgrounds crystal clear!
 * - Before Modesty models finish downloading: instant Blur-First fallback via bundled
 *   `NudeNet v3 + InsightFace + ML Kit` so zero unverified frames ever flash.
 */
@Composable
fun VisualShieldThumbnail(
  imageUrl: String,
  contentDescription: String?,
  engine: SafaaVisualShieldEngine,
  mode: VisualShieldMode,
  strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  coverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
  nsfwEnabled: Boolean = true,
  channelWhitelisted: Boolean = false,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
) {
  val context = LocalContext.current
  val appContext = context.applicationContext
  val modestyState by remember(appContext) { SafaaModelStores.modesty(appContext).stateFlow }
    .collectAsStateWithLifecycle()

  val activeProtection = mode != VisualShieldMode.MANUAL_ONLY && !channelWhitelisted && imageUrl.isNotBlank()
  LaunchedEffect(activeProtection) {
    if (activeProtection) {
      SafaaModelStores.modesty(appContext).start()
    }
  }
  val useSawnSurgical = activeProtection && modestyState.status == VerifiedModelStore.Status.READY

  var isBlurred by remember(imageUrl, activeProtection, useSawnSurgical, mode, strictness) {
    val cached = if (activeProtection && !useSawnSurgical) {
      engine.getCachedThumbnailDecision(imageUrl, mode, strictness, coverStyle, nsfwEnabled)
    } else {
      false
    }
    mutableStateOf(if (useSawnSurgical) false else (cached ?: activeProtection))
  }
  var isConfirmedBlocked by remember(imageUrl, activeProtection, useSawnSurgical, mode, strictness) {
    val cached = if (activeProtection && !useSawnSurgical) {
      engine.getCachedThumbnailDecision(imageUrl, mode, strictness, coverStyle, nsfwEnabled)
    } else {
      false
    }
    mutableStateOf(cached == true)
  }

  LaunchedEffect(imageUrl, activeProtection, useSawnSurgical, mode, strictness, coverStyle, nsfwEnabled) {
    if (!activeProtection || useSawnSurgical) {
      isBlurred = false
      isConfirmedBlocked = false
      return@LaunchedEffect
    }
    val cached = engine.getCachedThumbnailDecision(imageUrl, mode, strictness, coverStyle, nsfwEnabled)
    if (cached != null) {
      isBlurred = cached
      isConfirmedBlocked = cached
      return@LaunchedEffect
    }
    val shouldBlur = engine.shouldBlurThumbnailUrl(imageUrl, mode, strictness, coverStyle, nsfwEnabled)
    isBlurred = shouldBlur
    isConfirmedBlocked = shouldBlur
  }

  val coilModel: Any = remember(imageUrl, useSawnSurgical, mode, coverStyle, strictness, nsfwEnabled) {
    if (!useSawnSurgical) {
      imageUrl
    } else {
      val policy = SafaaThumbnailsCensor.policyFor(
        context = appContext,
        mode = mode,
        coverStyle = coverStyle,
        strictness = strictness,
        nsfwEnabled = nsfwEnabled,
      )
      val transform = SafaaModestyCoilTransformation(appContext, policy, imageUrl)
      ImageRequest.Builder(context)
        .data(imageUrl)
        .allowHardware(false)
        .crossfade(false)
        .transformations(transform)
        .build()
    }
  }

  Box(modifier = modifier) {
    val imageModifier = if (isBlurred && !useSawnSurgical && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      Modifier.fillMaxSize().blur(24.dp)
    } else {
      Modifier.fillMaxSize()
    }

    AsyncImage(
      model = coilModel,
      contentDescription = contentDescription,
      contentScale = contentScale,
      modifier = imageModifier,
    )

    if (isBlurred && !useSawnSurgical) {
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
 * Shared Video Viewport supporting BOTH:
 * 1. **Sawn Hardware OpenGL ES 2.0 Surgical Censor Surface** (`SurfaceView` + `CensorRenderer` +
 *    black curtain overlay on connect + `FaceAnalyzer` 360p DASH range decoding) when available.
 * 2. **HaramBlur TextureView Fallback** (`PlayerView` + 250ms `TextureView` dual-ONNX scan) for HLS,
 *    progressive streams, whitelisted/manual modes, or while Modesty models aren't ready.
 */
@OptIn(UnstableApi::class)
@Composable
fun SafaaVideoViewport(
  playbackController: PlaybackController,
  useSawnCensorSurface: Boolean,
  videoWidth: Int,
  videoHeight: Int,
  fillCropMode: Boolean = false,
  onPlayerViewChanged: (PlayerView?) -> Unit,
  modifier: Modifier = Modifier,
) {
  val player = playbackController.player
  val modestyManager = playbackController.modestyManager

  LaunchedEffect(useSawnCensorSurface) {
    if (useSawnCensorSurface) {
      onPlayerViewChanged(null)
    } else {
      modestyManager.releaseRenderer(player)
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Color.Black)
      .clipToBounds(),
    contentAlignment = Alignment.Center,
  ) {
    if (useSawnCensorSurface) {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        val density = LocalDensity.current
        val parentW = maxWidth
        val parentH = maxHeight
        val aspect = when {
          videoWidth > 0 && videoHeight > 0 -> videoWidth.toFloat() / videoHeight.toFloat()
          fillCropMode -> 9f / 16f
          else -> 16f / 9f
        }
        val parentAspect = with(density) {
          val wPx = parentW.toPx().coerceAtLeast(1f)
          val hPx = parentH.toPx().coerceAtLeast(1f)
          wPx / hPx
        }
        val surfaceModifier = if (fillCropMode) {
          if (aspect >= parentAspect) {
            Modifier.height(parentH).width(parentH * aspect)
          } else {
            Modifier.width(parentW).height(parentW / aspect)
          }
        } else {
          if (aspect >= parentAspect) {
            Modifier.width(parentW).height(parentW / aspect)
          } else {
            Modifier.height(parentH).width(parentH * aspect)
          }
        }

        AndroidView(
          factory = { ctx ->
            val sv = SurfaceView(ctx)
            val curtain = ColorDrawable(android.graphics.Color.BLACK)
            val callback = object : SurfaceHolder.Callback {
              override fun surfaceCreated(holder: SurfaceHolder) {
                val surface = holder.surface
                if (!surface.isValid) return
                curtain.setBounds(0, 0, sv.width.coerceAtLeast(1), sv.height.coerceAtLeast(1))
                sv.overlay.add(curtain)
                try {
                  modestyManager.connectSurface(
                    player = player,
                    output = surface,
                    onFailure = {
                      sv.visibility = View.INVISIBLE
                      player.clearVideoSurface()
                      modestyManager.releaseRenderer(player)
                    },
                    onReady = {
                      sv.overlay.remove(curtain)
                    },
                  )
                } catch (_: RuntimeException) {
                  sv.visibility = View.INVISIBLE
                  player.clearVideoSurface()
                  modestyManager.releaseRenderer(player)
                }
              }

              override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int,
              ) {
                curtain.setBounds(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
              }

              override fun surfaceDestroyed(holder: SurfaceHolder) {
                sv.overlay.remove(curtain)
                try {
                  player.clearVideoSurface()
                } finally {
                  modestyManager.releaseRenderer(player)
                }
              }
            }
            sv.holder.addCallback(callback)
            sv.tag = callback
            sv
          },
          onRelease = { sv ->
            val callback = sv.tag as? SurfaceHolder.Callback
            if (callback != null) {
              sv.holder.removeCallback(callback)
            }
            sv.overlay.clear()
            player.clearVideoSurface()
            modestyManager.releaseRenderer(player)
          },
          modifier = surfaceModifier.testTag("watch_sawn_censor_surface"),
        )
      }
    } else {
      AndroidView(
        factory = { ctx ->
          val pv = LayoutInflater.from(ctx)
            .inflate(R.layout.view_safaa_player, null, false) as PlayerView
          pv.apply {
            useController = false
            keepScreenOn = true
            resizeMode = if (fillCropMode) {
              AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            } else {
              AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            this.player = player
          }.also { onPlayerViewChanged(it) }
        },
        update = { pv ->
          val desiredResize = if (fillCropMode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
          } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
          }
          if (pv.resizeMode != desiredResize) {
            pv.resizeMode = desiredResize
          }
          if (pv.player !== player) {
            pv.player = player
          }
          onPlayerViewChanged(pv)
        },
        onRelease = { pv ->
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { pv.setRenderEffect(null) }
          }
          pv.player = null
          onPlayerViewChanged(null)
        },
        modifier = Modifier
          .fillMaxSize()
          .testTag("watch_texture_player_view"),
      )
    }
  }
}

/**
 * Fallback Full-Frame Real-Time Visual Shielding Effect for non-DASH streams (HLS / Progressive)
 * or while Sawn Modesty models are still downloading.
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
  disabledBySawnSurface: Boolean = false,
  onShieldActiveChanged: (Boolean) -> Unit,
  onTriggerReasonChanged: (ShieldTriggerReason) -> Unit = {},
) {
  val autoShieldActive = !disabledBySawnSurface &&
    mode != VisualShieldMode.MANUAL_ONLY &&
    !isChannelWhitelisted
  var lastDetectedAtMs by remember(playerViewRef, videoKey) { mutableLongStateOf(0L) }
  var isShieldActive by remember(playerViewRef, videoKey, disabledBySawnSurface) {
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
    disabledBySawnSurface,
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
    val veilColor = if (isManualBlur || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
      colorScheme.background.copy(alpha = 0.96f)
    } else {
      colorScheme.background.copy(alpha = 0.68f)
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
