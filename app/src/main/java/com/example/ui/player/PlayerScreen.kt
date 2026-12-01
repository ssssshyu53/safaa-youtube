package com.example.ui.player

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.CloudVocalState
import com.example.data.NewPipeRepository
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.player.AudioMode
import com.example.ui.components.ManualVisualOverride
import com.example.ui.components.SponsorSeekBar
import com.example.ui.components.VideoVisualShieldEffect
import com.example.ui.components.VideoVisualShieldVeil
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.home.formatDurationSeconds
import com.example.ui.home.formatViewsCount
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.ShieldTriggerReason
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
  viewModel: PlayerViewModel,
  onNavigateBack: () -> Unit,
  onOpenShorts: (String) -> Unit = {},
) {
  val context = LocalContext.current
  val activity = context as? Activity

  val loadState by viewModel.loadState.collectAsStateWithLifecycle()
  val snapshot by viewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val cloudVocalState by viewModel.cloudVocalState.collectAsStateWithLifecycle()
  val relatedVideos by viewModel.relatedVideos.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()

  var isFullscreen by rememberSaveable { mutableStateOf(false) }
  var showControls by remember { mutableStateOf(true) }
  var showQualitySheet by remember { mutableStateOf(false) }
  var doubleTapSeekBadge by remember { mutableStateOf<String?>(null) }

  // Real-time Safaa Visual Shield state (TextureView ref + manual Eye override)
  val activeBundle = (loadState as? StreamLoadState.Ready)?.bundle ?: snapshot.currentBundle
  val currentVideoId = activeBundle?.videoId
  var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
  var manualVisualOverride by remember(currentVideoId) { mutableStateOf(ManualVisualOverride.AUTO) }
  var isVisualShieldActive by remember(currentVideoId) { mutableStateOf(false) }
  var shieldTriggerReason by remember(currentVideoId) { mutableStateOf(ShieldTriggerReason.NONE) }

  val isChannelWhitelisted = settings.isChannelWhitelisted(activeBundle?.uploaderName)
  val isAiMode = snapshot.audioMode == AudioMode.AI_VOCALS

  // Attach real-time 250ms TextureView Dual-Model HaramBlur scanner + hysteresis + API 31+ RenderEffect blur
  VideoVisualShieldEffect(
    playerViewRef = playerViewRef,
    isPlaying = snapshot.isPlaying,
    mode = settings.visualShieldMode,
    strictness = settings.visualShieldStrictness,
    isChannelWhitelisted = isChannelWhitelisted,
    manualOverride = manualVisualOverride,
    engine = viewModel.visualShieldEngine,
    videoKey = currentVideoId,
    onShieldActiveChanged = { isVisualShieldActive = it },
    onTriggerReasonChanged = { shieldTriggerReason = it },
  )

  LaunchedEffect(showControls, snapshot.isPlaying) {
    if (showControls && snapshot.isPlaying) {
      delay(3_500L)
      showControls = false
    }
  }

  LaunchedEffect(doubleTapSeekBadge) {
    if (doubleTapSeekBadge != null) {
      delay(750L)
      doubleTapSeekBadge = null
    }
  }

  LaunchedEffect(isFullscreen) {
    val window = activity?.window ?: return@LaunchedEffect
    val insetsController = WindowCompat.getInsetsController(window, window.decorView)
    insetsController.systemBarsBehavior =
      WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (isFullscreen) {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      insetsController.hide(WindowInsetsCompat.Type.systemBars())
    } else {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
      insetsController.show(WindowInsetsCompat.Type.systemBars())
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      activity?.let { act ->
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val insetsController = WindowCompat.getInsetsController(act.window, act.window.decorView)
        insetsController.show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  BackHandler(enabled = isFullscreen) {
    isFullscreen = false
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBackground)
      .then(if (!isFullscreen) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier)
      .testTag("watch_screen_root"),
  ) {
    // 1. 16:9 Native TextureView Video Player (fills entire screen in fullscreen landscape)
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .then(if (isFullscreen) Modifier.fillMaxSize() else Modifier.aspectRatio(16f / 9f))
        .background(Color.Black)
        .pointerInput(Unit) {
          detectTapGestures(
            onTap = { showControls = !showControls },
            onDoubleTap = { offset ->
              val isRightSide = offset.x > size.width / 2f
              if (isRightSide) {
                viewModel.seekBy(10_000L)
                doubleTapSeekBadge = "+10 ثوانٍ ⏩"
              } else {
                viewModel.seekBy(-10_000L)
                doubleTapSeekBadge = "⏪ -10 ثوانٍ"
              }
            },
          )
        },
    ) {
      if (loadState is StreamLoadState.Ready || snapshot.currentBundle != null) {
        AndroidView(
          factory = { ctx ->
            val pv = LayoutInflater.from(ctx)
              .inflate(R.layout.view_safaa_player, null, false) as PlayerView
            pv.apply {
              useController = false
              keepScreenOn = true
              resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
              player = viewModel.playbackController.player
            }.also { playerViewRef = it }
          },
          update = { pv ->
            if (playerViewRef !== pv) playerViewRef = pv
            if (pv.player !== viewModel.playbackController.player) {
              pv.player = viewModel.playbackController.player
            }
          },
          onRelease = { pv ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
              runCatching { pv.setRenderEffect(null) }
            }
            pv.player = null
            if (playerViewRef === pv) playerViewRef = null
          },
          modifier = Modifier
            .fillMaxSize()
            .testTag("watch_texture_player_view"),
        )
      }

      // Real-Time Visual Shield Veil (audio keeps playing seamlessly underneath!)
      VideoVisualShieldVeil(
        visible = isVisualShieldActive && loadState is StreamLoadState.Ready,
        isManualBlur = manualVisualOverride == ManualVisualOverride.FORCE_BLUR,
        triggerReason = shieldTriggerReason,
        onTemporaryReveal = { manualVisualOverride = ManualVisualOverride.FORCE_SHOW },
        modifier = Modifier.fillMaxSize(),
      )

      // Extraction Loading / Error overlays
      when (val s = loadState) {
        StreamLoadState.Loading -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.72f)),
            contentAlignment = Alignment.Center,
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              CircularProgressIndicator(color = AcousticEmerald)
              Spacer(modifier = Modifier.height(10.dp))
              Text(
                text = "جاري تجهيز الفيديو...",
                color = TextPrimary,
                style = MaterialTheme.typography.bodySmall,
              )
            }
          }
        }

        is StreamLoadState.Error -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.88f))
              .padding(20.dp),
            contentAlignment = Alignment.Center,
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              Icon(Icons.Filled.Warning, contentDescription = null, tint = StudioCoral, modifier = Modifier.size(34.dp))
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = s.message,
                color = TextPrimary,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(12.dp))
              Button(
                onClick = { viewModel.retryLoad() },
                colors = ButtonDefaults.buttonColors(
                  containerColor = AcousticEmerald,
                  contentColor = AcousticEmeraldDark,
                ),
                modifier = Modifier.testTag("watch_retry_button"),
              ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("إعادة المحاولة", fontWeight = FontWeight.Bold)
              }
            }
          }
        }

        is StreamLoadState.Ready -> Unit
      }

      // Cloud AI Waiting / Fallback Upload Prompt Overlay inside Player
      val currentCloudState = cloudVocalState
      val isCloudWaiting = isAiMode && (
        currentCloudState is CloudVocalState.CheckingCache ||
          currentCloudState is CloudVocalState.ServerProcessing ||
          currentCloudState is CloudVocalState.QueuedLongVideo ||
          currentCloudState is CloudVocalState.FallbackUploadRequired ||
          currentCloudState is CloudVocalState.FallbackUploading
        )
      if (isCloudWaiting && loadState is StreamLoadState.Ready) {
        val statusMsg = when (currentCloudState) {
          is CloudVocalState.CheckingCache -> currentCloudState.message
          is CloudVocalState.ServerProcessing -> currentCloudState.message
          is CloudVocalState.QueuedLongVideo -> currentCloudState.message
          is CloudVocalState.FallbackUploadRequired -> currentCloudState.message
          is CloudVocalState.FallbackUploading -> currentCloudState.message
          else -> ""
        }
        val colorScheme = MaterialTheme.colorScheme
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background.copy(alpha = 0.80f))
            .padding(horizontal = 16.dp),
          contentAlignment = Alignment.Center,
        ) {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = colorScheme.surface.copy(alpha = 0.94f),
            border = BorderStroke(
              width = 1.dp,
              color = if (currentCloudState is CloudVocalState.FallbackUploadRequired) {
                colorScheme.tertiary.copy(alpha = 0.55f)
              } else {
                colorScheme.primary.copy(alpha = 0.40f)
              },
            ),
            modifier = Modifier.fillMaxWidth(0.92f),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
              Text(
                text = statusMsg,
                color = colorScheme.onSurface,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(10.dp))
              if (currentCloudState is CloudVocalState.FallbackUploadRequired) {
                Row(
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Button(
                    onClick = { viewModel.confirmLargeFallbackUpload() },
                    colors = ButtonDefaults.buttonColors(
                      containerColor = colorScheme.primary,
                      contentColor = colorScheme.onPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("watch_confirm_fallback_upload_button"),
                  ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                      text = "رفع الصوت (~${currentCloudState.estimatedSizeMb} MB)",
                      fontSize = 12.sp,
                      fontWeight = FontWeight.Bold,
                    )
                  }
                  OutlinedButton(
                    onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  ) {
                    Text("الصوت الأصلي", color = colorScheme.onSurface, fontSize = 12.sp)
                  }
                }
              } else {
                if (currentCloudState is CloudVocalState.FallbackUploading) {
                  LinearProgressIndicator(
                    progress = { (currentCloudState.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                      .fillMaxWidth()
                      .height(4.dp)
                      .clip(RoundedCornerShape(999.dp)),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant,
                  )
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = "${currentCloudState.progressPercent}%",
                    color = colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                  )
                } else {
                  LinearProgressIndicator(
                    modifier = Modifier
                      .fillMaxWidth()
                      .height(4.dp)
                      .clip(RoundedCornerShape(999.dp)),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant,
                  )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                  onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                  border = BorderStroke(1.dp, colorScheme.outline),
                  contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                  modifier = Modifier.testTag("watch_play_original_now_button"),
                ) {
                  Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colorScheme.onSurface, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = stringResource(R.string.play_original_now),
                    color = colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }
            }
          }
        }
      }

      // Double-tap ±10s seek visual badge
      androidx.compose.animation.AnimatedVisibility(
        visible = doubleTapSeekBadge != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.Center),
      ) {
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = Color.Black.copy(alpha = 0.72f),
        ) {
          Text(
            text = doubleTapSeekBadge.orEmpty(),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          )
        }
      }

      // Buffering Spinner
      if (snapshot.isBuffering && !isCloudWaiting && loadState is StreamLoadState.Ready) {
        CircularProgressIndicator(
          color = AcousticEmerald,
          strokeWidth = 3.dp,
          modifier = Modifier
            .size(36.dp)
            .align(Alignment.Center),
        )
      }

      // Transport Controls Overlay
      androidx.compose.animation.AnimatedVisibility(
        visible = showControls && !isCloudWaiting && loadState is StreamLoadState.Ready,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.fillMaxSize(),
      ) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(
              Brush.verticalGradient(
                colors = listOf(
                  Color.Black.copy(alpha = 0.65f),
                  Color.Black.copy(alpha = 0.2f),
                  Color.Black.copy(alpha = 0.78f),
                )
              )
            ),
        ) {
          // Top bar inside player: Minimize / Back + Quick-Touch Visual Shield Eye + Quality
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .align(Alignment.TopCenter)
              .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(
              onClick = {
                if (isFullscreen) isFullscreen = false else onNavigateBack()
              },
              modifier = Modifier
                .size(48.dp)
                .testTag("watch_back_minimize_button"),
            ) {
              Icon(
                imageVector = if (isFullscreen) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.minimize_player_desc),
                tint = Color.White,
              )
            }

            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              // Quick-Touch Manual Blur/Reveal Eye Button (Obsidian Dark + Emerald Theme)
              val overlayScheme = MaterialTheme.colorScheme
              Surface(
                onClick = { manualVisualOverride = manualVisualOverride.next(isVisualShieldActive) },
                shape = CircleShape,
                color = if (isVisualShieldActive) {
                  overlayScheme.primary
                } else {
                  overlayScheme.surface.copy(alpha = 0.82f)
                },
                border = BorderStroke(
                  width = 1.dp,
                  color = if (isVisualShieldActive) {
                    overlayScheme.primary
                  } else {
                    overlayScheme.outline.copy(alpha = 0.75f)
                  },
                ),
                modifier = Modifier
                  .size(48.dp)
                  .testTag("watch_visual_eye_button"),
              ) {
                Box(contentAlignment = Alignment.Center) {
                  Icon(
                    imageVector = if (isVisualShieldActive) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(R.string.visual_shield_manual_toggle_desc),
                    tint = if (isVisualShieldActive) overlayScheme.onPrimary else overlayScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                  )
                }
              }

              if (activeBundle != null) {
                Surface(
                  onClick = { showQualitySheet = true },
                  shape = RoundedCornerShape(999.dp),
                  color = Color.Black.copy(alpha = 0.55f),
                  modifier = Modifier.testTag("watch_overlay_quality_pill"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(Icons.Filled.HighQuality, contentDescription = null, tint = AcousticEmerald, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = snapshot.selectedVideoQuality?.label ?: "HD",
                      color = Color.White,
                      fontSize = 11.sp,
                      fontWeight = FontWeight.Bold,
                    )
                  }
                }
              }
            }
          }

          // Center transport buttons (-10s, Play/Pause, +10s)
          Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(
              onClick = { viewModel.seekBy(-10_000L) },
              modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .testTag("seek_back_10_button"),
            ) {
              Icon(Icons.Filled.Replay10, contentDescription = stringResource(R.string.seek_back_desc), tint = Color.White)
            }

            IconButton(
              onClick = { viewModel.togglePlayPause() },
              modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(AcousticEmerald)
                .testTag("play_pause_button"),
            ) {
              Icon(
                imageVector = if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.play_pause_desc),
                tint = AcousticEmeraldDark,
                modifier = Modifier.size(32.dp),
              )
            }

            IconButton(
              onClick = { viewModel.seekBy(10_000L) },
              modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .testTag("seek_forward_10_button"),
            ) {
              Icon(Icons.Filled.Forward10, contentDescription = stringResource(R.string.seek_forward_desc), tint = Color.White)
            }
          }

          // Bottom timeline + Fullscreen toggle
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .align(Alignment.BottomCenter)
              .padding(horizontal = 12.dp, vertical = 4.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = "${formatDurationSeconds(snapshot.currentPositionMs / 1000L)} / ${formatDurationSeconds(snapshot.durationMs / 1000L)}",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
              )
              IconButton(
                onClick = { isFullscreen = !isFullscreen },
                modifier = Modifier
                  .size(40.dp)
                  .testTag("fullscreen_toggle_button"),
              ) {
                Icon(
                  imageVector = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                  contentDescription = stringResource(R.string.fullscreen_toggle_desc),
                  tint = Color.White,
                )
              }
            }
            SponsorSeekBar(
              currentPositionMs = snapshot.currentPositionMs,
              bufferedPositionMs = snapshot.bufferedPositionMs,
              durationMs = snapshot.durationMs,
              sponsorSegments = snapshot.sponsorSegments,
              onSeekTo = viewModel::seekTo,
            )
          }
        }
      }

      // SponsorBlock Undo Banner
      val skipped = snapshot.lastSkippedSegment
      if (skipped != null) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = ObsidianSurface.copy(alpha = 0.94f),
          border = BorderStroke(1.dp, SponsorAmber),
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 52.dp, start = 16.dp, end = 16.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "${stringResource(R.string.sponsorblock_skipped_prefix)}: ${skipped.segment.category.arabicLabel}",
              color = TextPrimary,
              fontSize = 12.sp,
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = { viewModel.undoSponsorSkip() }) {
              Text(stringResource(R.string.sponsorblock_undo), color = SponsorAmber, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }

    // 2. Below-Player YouTube Watch Details + Safaa AI Action Bar + Related Videos (hidden in fullscreen)
    if (!isFullscreen) {
      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .background(ObsidianBackground)
          .testTag("watch_details_and_related_list"),
        contentPadding = PaddingValues(bottom = 24.dp),
      ) {
        // Video Title & Channel Row + Whitelist Channel Button
        item(key = "watch_header") {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 12.dp),
          ) {
            Text(
              text = activeBundle?.title?.ifBlank { "جاري تحميل العنوان..." } ?: "جاري تحميل الفيديو...",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = TextPrimary,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box(
                modifier = Modifier
                  .size(34.dp)
                  .clip(CircleShape)
                  .background(ObsidianSurfaceElevated),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = activeBundle?.uploaderName?.firstOrNull()?.toString() ?: "ص",
                  color = AcousticEmerald,
                  fontWeight = FontWeight.Bold,
                )
              }
              Spacer(modifier = Modifier.width(10.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = activeBundle?.uploaderName.orEmpty(),
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                  color = TextPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = if (isAiMode) "وضع صفاء AI نشط · بدون إعلانات" else "الصوت الأصلي نشط · بدون إعلانات",
                  style = MaterialTheme.typography.bodySmall,
                  color = if (isAiMode) AcousticEmerald else TextSecondary,
                )
              }

              // Direct Whitelist Channel button ("إضافة قناة موثوقة" / "قناة موثوقة ✓")
              val channelName = activeBundle?.uploaderName.orEmpty()
              if (channelName.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                  onClick = { viewModel.toggleWhitelistChannel(channelName) },
                  shape = RoundedCornerShape(999.dp),
                  color = if (isChannelWhitelisted) AcousticEmerald.copy(alpha = 0.18f) else ObsidianSurfaceElevated,
                  border = BorderStroke(
                    1.dp,
                    if (isChannelWhitelisted) AcousticEmerald else ObsidianBorder,
                  ),
                  modifier = Modifier.testTag("watch_whitelist_channel_button"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Filled.VerifiedUser,
                      contentDescription = null,
                      tint = if (isChannelWhitelisted) AcousticEmerald else TextSecondary,
                      modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = if (isChannelWhitelisted) {
                        stringResource(R.string.channel_whitelisted_badge)
                      } else {
                        stringResource(R.string.add_trusted_channel_action)
                      },
                      color = if (isChannelWhitelisted) AcousticEmerald else TextPrimary,
                      fontSize = 11.sp,
                      fontWeight = FontWeight.SemiBold,
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Primary YouTube-Style Action Bar: [بدون موسيقى (صفاء AI) | الصوت الأصلي]
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = ObsidianSurface,
              border = BorderStroke(1.dp, ObsidianBorder),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Surface(
                  onClick = { viewModel.setAudioMode(AudioMode.AI_VOCALS) },
                  shape = RoundedCornerShape(10.dp),
                  color = if (isAiMode) AcousticEmerald else Color.Transparent,
                  modifier = Modifier
                    .weight(1.25f)
                    .height(48.dp)
                    .testTag("mode_ai_vocals_button"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Filled.GraphicEq,
                      contentDescription = null,
                      tint = if (isAiMode) AcousticEmeraldDark else TextSecondary,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                      text = stringResource(R.string.mode_ai_vocals),
                      color = if (isAiMode) AcousticEmeraldDark else TextPrimary,
                      fontWeight = FontWeight.Bold,
                      fontSize = 12.sp,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }

                Surface(
                  onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                  shape = RoundedCornerShape(10.dp),
                  color = if (!isAiMode) ObsidianSurfaceElevated else Color.Transparent,
                  border = if (!isAiMode) BorderStroke(1.dp, TextSecondary.copy(alpha = 0.4f)) else null,
                  modifier = Modifier
                    .weight(0.85f)
                    .height(48.dp)
                    .testTag("mode_original_audio_button"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Filled.MusicNote,
                      contentDescription = null,
                      tint = if (!isAiMode) TextPrimary else TextSecondary,
                      modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                      text = stringResource(R.string.mode_original_audio),
                      color = if (!isAiMode) TextPrimary else TextSecondary,
                      fontWeight = FontWeight.SemiBold,
                      fontSize = 12.sp,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Secondary YouTube Action Pills: Manual Blur Eye + Quality + Share
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              val actionScheme = MaterialTheme.colorScheme
              Surface(
                onClick = { manualVisualOverride = manualVisualOverride.next(isVisualShieldActive) },
                shape = RoundedCornerShape(999.dp),
                color = if (isVisualShieldActive) {
                  actionScheme.primaryContainer
                } else {
                  actionScheme.surfaceVariant
                },
                border = BorderStroke(
                  width = 1.dp,
                  color = if (isVisualShieldActive) actionScheme.primary else actionScheme.outline,
                ),
                modifier = Modifier
                  .height(48.dp)
                  .testTag("watch_action_visual_toggle"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = if (isVisualShieldActive) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = null,
                    tint = if (isVisualShieldActive) actionScheme.primary else actionScheme.onSurface,
                    modifier = Modifier.size(17.dp),
                  )
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = if (isVisualShieldActive) "مموه" else "تمويه",
                    color = if (isVisualShieldActive) actionScheme.primary else actionScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }

              Surface(
                onClick = { showQualitySheet = true },
                shape = RoundedCornerShape(999.dp),
                color = ObsidianSurfaceElevated,
                modifier = Modifier
                  .height(42.dp)
                  .testTag("watch_quality_button"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Filled.HighQuality, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = snapshot.selectedVideoQuality?.label ?: "الجودة",
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }

              Surface(
                onClick = {
                  val urlToShare = activeBundle?.canonicalUrl ?: return@Surface
                  val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, activeBundle.title)
                    putExtra(Intent.EXTRA_TEXT, "${activeBundle.title}\n$urlToShare")
                  }
                  runCatching {
                    context.startActivity(Intent.createChooser(shareIntent, "مشاركة الفيديو"))
                  }
                },
                shape = RoundedCornerShape(999.dp),
                color = ObsidianSurfaceElevated,
                modifier = Modifier
                  .height(42.dp)
                  .testTag("watch_share_button"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Filled.Share, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(17.dp))
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = stringResource(R.string.share_video_action),
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }
            }

            // Cloud Vocal Error Banner (with instant Retry & Original Audio buttons)
            if (isAiMode && cloudVocalState is CloudVocalState.Error) {
              val errState = cloudVocalState as CloudVocalState.Error
              Spacer(modifier = Modifier.height(10.dp))
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioCoral.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, StudioCoral.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Text(
                    text = errState.message,
                    color = TextPrimary,
                    style = MaterialTheme.typography.bodySmall,
                  )
                  Spacer(modifier = Modifier.height(8.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                      onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                      colors = ButtonDefaults.buttonColors(
                        containerColor = AcousticEmerald,
                        contentColor = AcousticEmeraldDark,
                      ),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                      Text(stringResource(R.string.play_original_now), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                      onClick = { viewModel.retryCloudVocalSeparation() },
                      border = BorderStroke(1.dp, ObsidianBorder),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                      Text("إعادة المحاولة", color = TextPrimary, fontSize = 12.sp)
                    }
                  }
                }
              }
            } else if (isAiMode && cloudVocalState is CloudVocalState.Ready) {
              val readyState = cloudVocalState as CloudVocalState.Ready
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = if (readyState.fromCache) "✨ تم التشغيل الفوري من الكاش السحابي (صفاء V4)" else "✨ تم العزل السحابي بنجاح (صفاء V4)",
                color = AcousticEmerald,
                style = MaterialTheme.typography.labelSmall,
              )
            }

            val playerErr = snapshot.playerErrorMessage
            if (!playerErr.isNullOrBlank()) {
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = playerErr,
                color = StudioCoral,
                style = MaterialTheme.typography.bodySmall,
              )
            }
          }
          HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.7f))
        }

        // Native Related Videos Section ("الفيديوهات المقترحة") with Blur-First Visual Shield
        if (relatedVideos.isNotEmpty()) {
          item(key = "related_header") {
            Text(
              text = stringResource(R.string.related_videos_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = TextPrimary,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
          }

          items(relatedVideos, key = { it.videoId }) { related ->
            RelatedVideoRow(
              video = related,
              visualShieldEngine = viewModel.visualShieldEngine,
              visualShieldMode = settings.visualShieldMode,
              visualShieldStrictness = settings.visualShieldStrictness,
              channelWhitelisted = settings.isChannelWhitelisted(related.uploaderName),
              onClick = {
                if (related.isShort || NewPipeRepository.isShortsUrl(related.url)) {
                  onOpenShorts(related.videoId)
                } else {
                  viewModel.openAnotherVideo(NewPipeRepository.normalizeYouTubeUrl(related.url))
                }
              },
            )
          }
        }
      }
    }
  }

  if (showQualitySheet && activeBundle != null) {
    WatchQualityBottomSheet(
      options = activeBundle.videoOptions,
      selected = snapshot.selectedVideoQuality ?: activeBundle.selectedVideo,
      onSelect = { opt ->
        viewModel.selectVideoQuality(opt)
        showQualitySheet = false
      },
      onDismiss = { showQualitySheet = false },
    )
  }
}

@Composable
private fun RelatedVideoRow(
  video: VideoSearchResult,
  visualShieldEngine: SafaaVisualShieldEngine,
  visualShieldMode: VisualShieldMode,
  visualShieldStrictness: VisualShieldStrictness,
  channelWhitelisted: Boolean,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 8.dp)
      .testTag("related_video_${video.videoId}"),
    verticalAlignment = Alignment.Top,
  ) {
    Box(
      modifier = Modifier
        .width(156.dp)
        .aspectRatio(16f / 9f)
        .clip(RoundedCornerShape(10.dp))
        .background(ObsidianSurface),
    ) {
      VisualShieldThumbnail(
        imageUrl = video.thumbnailUrl,
        contentDescription = video.title,
        engine = visualShieldEngine,
        mode = visualShieldMode,
        strictness = visualShieldStrictness,
        channelWhitelisted = channelWhitelisted,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
      if (video.durationSeconds > 0L) {
        Surface(
          shape = RoundedCornerShape(4.dp),
          color = Color.Black.copy(alpha = 0.82f),
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(5.dp),
        ) {
          Text(
            text = formatDurationSeconds(video.durationSeconds),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
          )
        }
      }
    }

    Spacer(modifier = Modifier.width(12.dp))

    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = video.title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(modifier = Modifier.height(4.dp))
      if (video.uploaderName.isNotBlank()) {
        Text(
          text = video.uploaderName,
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (video.viewCount > 0L) {
        Text(
          text = formatViewsCount(video.viewCount),
          style = MaterialTheme.typography.labelSmall,
          color = TextSecondary,
        )
      }
    }
  }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchQualityBottomSheet(
  options: List<VideoQualityOption>,
  selected: VideoQualityOption,
  onSelect: (VideoQualityOption) -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = ObsidianSurface,
    contentColor = TextPrimary,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
      Text(
        text = stringResource(R.string.video_quality_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
      )
      Spacer(modifier = Modifier.height(12.dp))
      options.forEach { option ->
        val isSelected = option.url == selected.url
        Surface(
          onClick = { onSelect(option) },
          shape = RoundedCornerShape(12.dp),
          color = if (isSelected) AcousticEmerald.copy(alpha = 0.16f) else ObsidianSurfaceElevated,
          border = BorderStroke(1.dp, if (isSelected) AcousticEmerald else ObsidianBorder),
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = option.label,
              color = if (isSelected) AcousticEmerald else TextPrimary,
              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            )
            Text(
              text = if (isSelected) "نشطة" else option.codec.take(14),
              color = if (isSelected) AcousticEmerald else TextSecondary,
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(24.dp))
    }
  }
}
