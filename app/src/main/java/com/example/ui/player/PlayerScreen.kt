package com.example.ui.player

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.AudioSeparationEngine
import com.example.data.AudioTrackOption
import com.example.data.CloudVocalState
import com.example.data.NewPipeRepository
import com.example.download.DownloadStatus
import com.example.download.SafaaDownloadManager
import com.example.download.SafaaDownloadTask
import com.example.ui.downloads.DownloadOptionsSheet
import com.example.ui.downloads.DownloadsManagerSheet
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.player.AudioMode
import com.example.player.OnDeviceVocalState
import com.example.ui.components.ManualVisualOverride
import com.example.ui.components.SafaaVideoViewport
import com.example.ui.components.SponsorSeekBar
import com.example.ui.components.VideoVisualShieldEffect
import com.example.ui.components.VideoVisualShieldVeil
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.components.rememberSafaaWindowLayout
import com.example.ui.home.formatDurationSeconds
import com.example.ui.home.formatViewsCount
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.ShieldTriggerReason
import com.example.vision.modesty.SafaaModestyManager
import com.example.vision.modesty.VerifiedModelStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
  viewModel: PlayerViewModel,
  downloadManager: SafaaDownloadManager? = null,
  onNavigateBack: () -> Unit,
  onOpenShorts: (String) -> Unit = {},
  onOpenChannel: (channelUrl: String, channelName: String) -> Unit = { _, _ -> },
) {
  val context = LocalContext.current
  val activity = context as? Activity
  val windowLayout = rememberSafaaWindowLayout()
  val colors = MaterialTheme.colorScheme

  val loadState by viewModel.loadState.collectAsStateWithLifecycle()
  val snapshot by viewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val cloudVocalState by viewModel.cloudVocalState.collectAsStateWithLifecycle()
  val onDeviceVocalState by viewModel.onDeviceVocalState.collectAsStateWithLifecycle()
  val modestyModelState by viewModel.modestyModelState.collectAsStateWithLifecycle()
  val relatedVideos by viewModel.relatedVideos.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()

  var isFullscreen by rememberSaveable { mutableStateOf(false) }
  var showControls by remember { mutableStateOf(true) }
  var showQualitySheet by remember { mutableStateOf(false) }
  var showDownloadSheet by remember { mutableStateOf(false) }
  var showDownloadsManagerSheet by remember { mutableStateOf(false) }
  var showAudioTracksSheet by remember { mutableStateOf(false) }
  var doubleTapSeekBadge by remember { mutableStateOf<String?>(null) }

  val emptyDownloadsFlow = remember { MutableStateFlow(emptyList<SafaaDownloadTask>()) }
  val downloadTasks by (downloadManager?.tasksFlow ?: emptyDownloadsFlow).collectAsStateWithLifecycle()
  val notifPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { _ -> }
  fun requestNotificationPermissionIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  val activeBundle = (loadState as? StreamLoadState.Ready)?.bundle ?: snapshot.currentBundle
  val currentVideoId = activeBundle?.videoId
  var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
  var manualVisualOverride by remember(currentVideoId) { mutableStateOf(ManualVisualOverride.AUTO) }
  var isVisualShieldActive by remember(currentVideoId) { mutableStateOf(false) }
  var shieldTriggerReason by remember(currentVideoId) { mutableStateOf(ShieldTriggerReason.NONE) }

  val isChannelWhitelisted = settings.isChannelWhitelisted(activeBundle?.uploaderName)
  val isAiMode = snapshot.audioMode == AudioMode.AI_VOCALS
  val activeEngine = snapshot.audioEngine

  val useSawnCensorSurface = snapshot.hasDashModestyAnalysis &&
    modestyModelState.status == VerifiedModelStore.Status.READY &&
    settings.visualShieldMode != VisualShieldMode.MANUAL_ONLY &&
    !isChannelWhitelisted

  // Drive GPU override mode live so toggling the Eye button NEVER tears down the SurfaceView -> zero black screen!
  LaunchedEffect(useSawnCensorSurface, manualVisualOverride) {
    if (useSawnCensorSurface) {
      val mode = when (manualVisualOverride) {
        ManualVisualOverride.AUTO -> SafaaModestyManager.OVERRIDE_AUTO
        ManualVisualOverride.FORCE_SHOW -> SafaaModestyManager.OVERRIDE_FORCE_SHOW
        ManualVisualOverride.FORCE_BLUR -> SafaaModestyManager.OVERRIDE_FORCE_BLUR
      }
      viewModel.playbackController.modestyManager.setManualOverrideMode(mode)
    }
  }
  DisposableEffect(currentVideoId) {
    onDispose {
      viewModel.playbackController.modestyManager.setManualOverrideMode(SafaaModestyManager.OVERRIDE_AUTO)
    }
  }

  // Fallback TextureView dual-ONNX scanner (for HLS / progressive streams or manual blur)
  VideoVisualShieldEffect(
    playerViewRef = playerViewRef,
    isPlaying = snapshot.isPlaying,
    mode = settings.visualShieldMode,
    strictness = settings.visualShieldStrictness,
    isChannelWhitelisted = isChannelWhitelisted,
    manualOverride = manualVisualOverride,
    engine = viewModel.visualShieldEngine,
    videoKey = currentVideoId,
    disabledBySawnSurface = useSawnCensorSurface,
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

  val isShieldActiveNow = when (manualVisualOverride) {
    ManualVisualOverride.FORCE_SHOW -> false
    ManualVisualOverride.FORCE_BLUR -> true
    ManualVisualOverride.AUTO -> useSawnCensorSurface || isVisualShieldActive
  }
  val isOnDeviceWaiting = isAiMode &&
    (
      onDeviceVocalState is OnDeviceVocalState.DownloadingModels ||
        onDeviceVocalState is OnDeviceVocalState.PreparingAudio
      )

  val videoCanvas: @Composable (Modifier) -> Unit = { boxModifier ->
    // 1. 16:9 Video Canvas (Sawn EGL Surgical Censor Surface OR Fallback TextureView)
    Box(
      modifier = boxModifier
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
        SafaaVideoViewport(
          playbackController = viewModel.playbackController,
          useSawnCensorSurface = useSawnCensorSurface,
          videoWidth = snapshot.videoWidth,
          videoHeight = snapshot.videoHeight,
          fillCropMode = false,
          onPlayerViewChanged = { pv -> playerViewRef = pv },
          modifier = Modifier.fillMaxSize(),
        )
      }

      val showFullVeil = loadState is StreamLoadState.Ready && (
        manualVisualOverride == ManualVisualOverride.FORCE_BLUR ||
          (!useSawnCensorSurface && isVisualShieldActive)
        )

      VideoVisualShieldVeil(
        visible = showFullVeil,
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
              CircularProgressIndicator(color = colors.primary)
              Spacer(modifier = Modifier.height(10.dp))
              Text(
                text = "جاري تجهيز الفيديو...",
                color = Color.White,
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
              Icon(Icons.Filled.Warning, contentDescription = null, tint = colors.error, modifier = Modifier.size(34.dp))
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = s.message,
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(12.dp))
              Button(
                onClick = { viewModel.retryLoad() },
                colors = ButtonDefaults.buttonColors(
                  containerColor = colors.primary,
                  contentColor = colors.onPrimary,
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

      // On-Device Vocal Isolation Waiting Overlay
      if (isOnDeviceWaiting && loadState is StreamLoadState.Ready) {
        val statusMsg = when (val ds = onDeviceVocalState) {
          is OnDeviceVocalState.DownloadingModels ->
            "جاري تحميل ملفات عزل الموسيقى (${ds.progressPercent}%)..."
          is OnDeviceVocalState.PreparingAudio ->
            "جاري عزل الموسيقى فورياً على جهازك..."
          else -> ""
        }
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .padding(horizontal = 16.dp),
          contentAlignment = Alignment.Center,
        ) {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.surface.copy(alpha = 0.95f),
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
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
                color = colors.onSurface,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(10.dp))
              val explicitPercent = (onDeviceVocalState as? OnDeviceVocalState.DownloadingModels)?.progressPercent
              if (explicitPercent != null) {
                LinearProgressIndicator(
                  progress = { (explicitPercent / 100f).coerceIn(0f, 1f) },
                  modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp)),
                  color = colors.primary,
                  trackColor = colors.surfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = "$explicitPercent%",
                  color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Medium,
                )
              } else {
                LinearProgressIndicator(
                  modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp)),
                  color = colors.primary,
                  trackColor = colors.surfaceVariant,
                )
              }
              Spacer(modifier = Modifier.height(10.dp))
              OutlinedButton(
                onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                border = BorderStroke(1.dp, colors.outline),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.testTag("watch_play_original_now_button"),
              ) {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = stringResource(R.string.play_original_now),
                  color = colors.onSurface,
                  fontSize = 12.sp,
                  fontWeight = FontWeight.SemiBold,
                )
              }
            }
          }
        }
      }

      // Active Sawn Surgical Shield subtle pill indicator (only when controls hidden so it never overlaps back button)
      if (!showControls && useSawnCensorSurface && isShieldActiveNow && !showFullVeil && loadState is StreamLoadState.Ready) {
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = Color.Black.copy(alpha = 0.62f),
          border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f)),
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 10.dp, top = 10.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.Shield,
              contentDescription = null,
              tint = colors.primary,
              modifier = Modifier.size(13.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = "صفاء البصري",
              color = Color.White,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
            )
          }
        }
      }

      // Double-tap ±10s seek badge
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
      if (snapshot.isBuffering && !isOnDeviceWaiting && loadState is StreamLoadState.Ready) {
        CircularProgressIndicator(
          color = colors.primary,
          strokeWidth = 3.dp,
          modifier = Modifier
            .size(36.dp)
            .align(Alignment.Center),
        )
      }

      // Transport Controls Overlay
      androidx.compose.animation.AnimatedVisibility(
        visible = showControls && !isOnDeviceWaiting && loadState is StreamLoadState.Ready,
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
              if (useSawnCensorSurface && isShieldActiveNow) {
                Surface(
                  shape = RoundedCornerShape(999.dp),
                  color = Color.Black.copy(alpha = 0.62f),
                  border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f)),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Filled.Shield,
                      contentDescription = null,
                      tint = colors.primary,
                      modifier = Modifier.size(13.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = "صفاء البصري",
                      color = Color.White,
                      fontSize = 10.sp,
                      fontWeight = FontWeight.Bold,
                    )
                  }
                }
              }
              Surface(
                onClick = { manualVisualOverride = manualVisualOverride.next(isShieldActiveNow) },
                shape = CircleShape,
                color = if (isShieldActiveNow) {
                  colors.primary
                } else {
                  colors.surface.copy(alpha = 0.85f)
                },
                border = BorderStroke(
                  width = 1.dp,
                  color = if (isShieldActiveNow) colors.primary else colors.outline,
                ),
                modifier = Modifier
                  .size(48.dp)
                  .testTag("watch_visual_eye_button"),
              ) {
                Box(contentAlignment = Alignment.Center) {
                  Icon(
                    imageVector = if (isShieldActiveNow) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(R.string.visual_shield_manual_toggle_desc),
                    tint = if (isShieldActiveNow) colors.onPrimary else colors.onSurface,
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
                    Icon(Icons.Filled.HighQuality, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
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
                .background(colors.primary)
                .testTag("play_pause_button"),
            ) {
              Icon(
                imageVector = if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.play_pause_desc),
                tint = colors.onPrimary,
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
          color = colors.surface.copy(alpha = 0.94f),
          border = BorderStroke(1.dp, colors.tertiary),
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
              color = colors.onSurface,
              fontSize = 12.sp,
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = { viewModel.undoSponsorSkip() }) {
              Text(stringResource(R.string.sponsorblock_undo), color = colors.tertiary, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }
  }

  val watchHeaderContent: @Composable () -> Unit = {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
            Text(
              text = activeBundle?.title?.ifBlank { "جاري تحميل العنوان..." } ?: "جاري تحميل الفيديو...",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = colors.onBackground,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
              val channelClickableModifier = if (!activeBundle?.uploaderName.isNullOrBlank()) {
                Modifier.clickable {
                  onOpenChannel(activeBundle?.channelUrl.orEmpty(), activeBundle?.uploaderName.orEmpty())
                }
              } else {
                Modifier
              }
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                  .weight(1f)
                  .clip(RoundedCornerShape(10.dp))
                  .then(channelClickableModifier)
                  .padding(vertical = 2.dp),
              ) {
                if (!activeBundle?.channelAvatarUrl.isNullOrBlank()) {
                  VisualShieldThumbnail(
                    imageUrl = activeBundle?.channelAvatarUrl.orEmpty(),
                    contentDescription = activeBundle?.uploaderName,
                    engine = viewModel.visualShieldEngine,
                    mode = settings.visualShieldMode,
                    strictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = isChannelWhitelisted,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                      .size(36.dp)
                      .clip(CircleShape)
                      .background(colors.surfaceVariant),
                  )
                } else {
                  Box(
                    modifier = Modifier
                      .size(36.dp)
                      .clip(CircleShape)
                      .background(colors.surfaceVariant),
                    contentAlignment = Alignment.Center,
                  ) {
                    Text(
                      text = activeBundle?.uploaderName?.firstOrNull()?.toString() ?: "ص",
                      color = colors.primary,
                      fontWeight = FontWeight.Bold,
                    )
                  }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = activeBundle?.uploaderName.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    text = if (!isAiMode) {
                      "الصوت الأصلي نشط · بدون إعلانات"
                    } else {
                      "عزل موسيقى فوري نشط · بدون إعلانات"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isAiMode) colors.primary else colors.onSurfaceVariant,
                  )
                }
              }

              val channelName = activeBundle?.uploaderName.orEmpty()
              if (channelName.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                  onClick = { viewModel.toggleWhitelistChannel(channelName) },
                  shape = RoundedCornerShape(999.dp),
                  color = if (isChannelWhitelisted) colors.primary.copy(alpha = 0.18f) else colors.surfaceVariant,
                  border = BorderStroke(
                    1.dp,
                    if (isChannelWhitelisted) colors.primary else colors.outline,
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
                      tint = if (isChannelWhitelisted) colors.primary else colors.onSurfaceVariant,
                      modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = if (isChannelWhitelisted) {
                        stringResource(R.string.channel_whitelisted_badge)
                      } else {
                        stringResource(R.string.add_trusted_channel_action)
                      },
                      color = if (isChannelWhitelisted) colors.primary else colors.onSurface,
                      fontSize = 11.sp,
                      fontWeight = FontWeight.SemiBold,
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Primary Audio Mode Switch: [بدون موسيقى (صفاء AI) | الصوت الأصلي]
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = colors.surface,
              border = BorderStroke(1.dp, colors.outline),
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
                  color = if (isAiMode) colors.primary else Color.Transparent,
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
                      tint = if (isAiMode) colors.onPrimary else colors.onSurfaceVariant,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                      text = stringResource(R.string.mode_ai_vocals),
                      color = if (isAiMode) colors.onPrimary else colors.onSurface,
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
                  color = if (!isAiMode) colors.surfaceVariant else Color.Transparent,
                  border = if (!isAiMode) BorderStroke(1.dp, colors.onSurfaceVariant.copy(alpha = 0.4f)) else null,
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
                      tint = if (!isAiMode) colors.onSurface else colors.onSurfaceVariant,
                      modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                      text = stringResource(R.string.mode_original_audio),
                      color = if (!isAiMode) colors.onSurface else colors.onSurfaceVariant,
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

            // Secondary Action Pills: Manual Visual Eye + Quality + Share (FlowRow avoids clipping on 320dp)
            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Surface(
                onClick = { manualVisualOverride = manualVisualOverride.next(isShieldActiveNow) },
                shape = RoundedCornerShape(999.dp),
                color = if (isShieldActiveNow) colors.primaryContainer else colors.surfaceVariant,
                border = BorderStroke(
                  width = 1.dp,
                  color = if (isShieldActiveNow) colors.primary else colors.outline,
                ),
                modifier = Modifier
                  .height(44.dp)
                  .testTag("watch_action_visual_toggle"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = if (isShieldActiveNow) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = null,
                    tint = if (isShieldActiveNow) colors.primary else colors.onSurface,
                    modifier = Modifier.size(17.dp),
                  )
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = if (isShieldActiveNow) "محجوب" else "تمويه",
                    color = if (isShieldActiveNow) colors.primary else colors.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }

              Surface(
                onClick = { showQualitySheet = true },
                shape = RoundedCornerShape(999.dp),
                color = colors.surfaceVariant,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                  .height(44.dp)
                  .testTag("watch_quality_button"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Filled.HighQuality, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = snapshot.selectedVideoQuality?.label ?: "الجودة",
                    color = colors.onSurface,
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
                color = colors.surfaceVariant,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                  .height(44.dp)
                  .testTag("watch_share_button"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Filled.Share, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(17.dp))
                  Spacer(modifier = Modifier.width(5.dp))
                  Text(
                    text = stringResource(R.string.share_video_action),
                    color = colors.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Row 2: Download + Downloads Manager Pill + Audio Track / Auto-Dubbing Control
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              if (downloadManager != null) {
                Surface(
                  onClick = { if (activeBundle != null) showDownloadSheet = true },
                  enabled = activeBundle != null,
                  shape = RoundedCornerShape(999.dp),
                  color = colors.primaryContainer,
                  border = BorderStroke(1.dp, colors.primary.copy(alpha = if (activeBundle != null) 0.55f else 0.25f)),
                  modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .testTag("watch_download_button"),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      Icons.Filled.Download,
                      contentDescription = null,
                      tint = if (activeBundle != null) colors.primary else colors.onSurfaceVariant,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                      text = if (activeBundle != null) "تحميل بدون موسيقى" else "جاري التحضير...",
                      color = if (activeBundle != null) colors.primary else colors.onSurfaceVariant,
                      fontSize = 12.sp,
                      fontWeight = FontWeight.Bold,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }

                if (downloadTasks.isNotEmpty()) {
                  val activeCount = downloadTasks.count {
                    it.status == DownloadStatus.QUEUED ||
                      it.status == DownloadStatus.DOWNLOADING ||
                      it.status == DownloadStatus.SEPARATING_MUSIC ||
                      it.status == DownloadStatus.MUXING
                  }
                  Surface(
                    onClick = { showDownloadsManagerSheet = true },
                    shape = RoundedCornerShape(999.dp),
                    color = if (activeCount > 0) colors.primary else colors.surfaceVariant,
                    border = BorderStroke(1.dp, if (activeCount > 0) colors.primary else colors.outline),
                    modifier = Modifier
                      .height(42.dp)
                      .testTag("watch_open_downloads_button"),
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 12.dp),
                      horizontalArrangement = Arrangement.Center,
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Icon(
                        Icons.Filled.Download,
                        contentDescription = "التحميلات",
                        tint = if (activeCount > 0) colors.onPrimary else colors.primary,
                        modifier = Modifier.size(16.dp),
                      )
                      Spacer(modifier = Modifier.width(4.dp))
                      Text(
                        text = "التحميلات (${if (activeCount > 0) activeCount else downloadTasks.size})",
                        color = if (activeCount > 0) colors.onPrimary else colors.onSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                      )
                    }
                  }
                }
              }

              Surface(
                onClick = { showAudioTracksSheet = true },
                shape = RoundedCornerShape(999.dp),
                color = colors.surfaceVariant,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                  .weight(1f)
                  .height(42.dp)
                  .testTag("watch_audio_track_button"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp),
                  horizontalArrangement = Arrangement.Center,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(17.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  val trackLabel = activeBundle?.selectedAudioTrack?.displayName?.takeIf { it.isNotBlank() }
                    ?: if (settings.disableAutoDubbing) "الأصلي (بلا دبلجة)" else "مسار الصوت"
                  Text(
                    text = trackLabel,
                    color = colors.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }

            // Live Download Progress Card right below Row 2 so progress is never invisible
            val highlightedDownload = remember(downloadTasks, currentVideoId) {
              downloadTasks.firstOrNull { task ->
                task.videoId == currentVideoId ||
                  task.status == DownloadStatus.QUEUED ||
                  task.status == DownloadStatus.DOWNLOADING ||
                  task.status == DownloadStatus.SEPARATING_MUSIC ||
                  task.status == DownloadStatus.MUXING
              }
            }
            if (highlightedDownload != null && downloadManager != null) {
              Spacer(modifier = Modifier.height(8.dp))
              Surface(
                onClick = {
                  if (highlightedDownload.status == DownloadStatus.COMPLETED) {
                    downloadManager.openDownloadedFile(context, highlightedDownload)
                  } else {
                    showDownloadsManagerSheet = true
                  }
                },
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceVariant,
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("watch_live_download_card"),
              ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = highlightedDownload.title,
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = colors.onSurface,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                      text = when (highlightedDownload.status) {
                        DownloadStatus.QUEUED -> "في الانتظار..."
                        DownloadStatus.DOWNLOADING -> "جاري التحميل ${highlightedDownload.progressPercent}%"
                        DownloadStatus.SEPARATING_MUSIC -> "عزل الموسيقى ${highlightedDownload.progressPercent}%"
                        DownloadStatus.MUXING -> "تجهيز الملف ${highlightedDownload.progressPercent}%"
                        DownloadStatus.COMPLETED -> "افتح الملف ✓"
                        DownloadStatus.FAILED -> "فشل التحميل"
                        DownloadStatus.CANCELLED -> "ملغي"
                      },
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = if (highlightedDownload.status == DownloadStatus.FAILED) colors.error else colors.primary,
                    )
                  }
                  if (highlightedDownload.status != DownloadStatus.COMPLETED &&
                    highlightedDownload.status != DownloadStatus.FAILED &&
                    highlightedDownload.status != DownloadStatus.CANCELLED
                  ) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                      progress = { (highlightedDownload.progressPercent / 100f).coerceIn(0f, 1f) },
                      modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                      color = colors.primary,
                      trackColor = colors.background,
                    )
                  }
                }
              }
            }

            // On-Device Vocal Error Banner
            val activeErrorMsg = if (isAiMode && onDeviceVocalState is OnDeviceVocalState.Error) {
              (onDeviceVocalState as OnDeviceVocalState.Error).message
            } else {
              null
            }

            if (activeErrorMsg != null) {
              Spacer(modifier = Modifier.height(10.dp))
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.error.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Text(
                    text = activeErrorMsg,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.bodySmall,
                  )
                  Spacer(modifier = Modifier.height(8.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                      onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                      colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary,
                      ),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                      Text(stringResource(R.string.play_original_now), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                      onClick = { viewModel.retryCloudVocalSeparation() },
                      border = BorderStroke(1.dp, colors.outline),
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                      Text("إعادة المحاولة", color = colors.onSurface, fontSize = 12.sp)
                    }
                  }
                }
              }
            } else if (isAiMode && onDeviceVocalState is OnDeviceVocalState.Active) {
              Spacer(modifier = Modifier.height(8.dp))
              Text(
                text = "✨ عزل الموسيقى نشط على جهازك",
                color = colors.primary,
                style = MaterialTheme.typography.labelSmall,
              )
            }

            val playerErr = snapshot.playerErrorMessage
            if (!playerErr.isNullOrBlank()) {
              Spacer(modifier = Modifier.height(10.dp))
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.error.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.padding(12.dp)) {
                  Text(
                    text = playerErr,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.bodySmall,
                  )
                  Spacer(modifier = Modifier.height(8.dp))
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                      onClick = { viewModel.retryLoad() },
                      colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary,
                      ),
                      contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                      Text("إعادة المحاولة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    if (isAiMode) {
                      OutlinedButton(
                        onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                        border = BorderStroke(1.dp, colors.outline),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      ) {
                        Text("الصوت الأصلي", color = colors.onSurface, fontSize = 12.sp)
                      }
                    }
                  }
                }
              }
            }
          }
          HorizontalDivider(color = colors.outline.copy(alpha = 0.7f))
  }

  // Adaptive root layout: Fullscreen | 2-Pane Split (Landscape / Tablet) | Stacked Portrait (Phones)
  when {
    isFullscreen -> {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black)
          .testTag("watch_screen_root"),
      ) {
        videoCanvas(Modifier.fillMaxSize())
      }
    }

    windowLayout.useTwoPaneWatch -> {
      Row(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background)
          .statusBarsPadding()
          .navigationBarsPadding()
          .testTag("watch_screen_root"),
      ) {
        Column(
          modifier = Modifier
            .weight(0.58f)
            .fillMaxHeight(),
        ) {
          videoCanvas(
            Modifier
              .fillMaxWidth()
              .aspectRatio(16f / 9f)
              .heightIn(max = (windowLayout.heightDp * 0.62f).dp.coerceAtLeast(200.dp)),
          )
          LazyColumn(
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth()
              .background(colors.background)
              .testTag("watch_details_and_related_list"),
            contentPadding = PaddingValues(bottom = 24.dp),
          ) {
            item(key = "watch_header") {
              watchHeaderContent()
            }
          }
        }
        VerticalDivider(color = colors.outline.copy(alpha = 0.7f))
        LazyColumn(
          modifier = Modifier
            .weight(0.42f)
            .fillMaxHeight()
            .background(colors.background),
          contentPadding = PaddingValues(bottom = 24.dp),
        ) {
          if (relatedVideos.isNotEmpty()) {
            item(key = "related_header") {
              Text(
                text = stringResource(R.string.related_videos_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onBackground,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
              )
            }
            items(relatedVideos, key = { it.videoId }) { related ->
              RelatedVideoRow(
                video = related,
                visualShieldEngine = viewModel.visualShieldEngine,
                visualShieldMode = settings.visualShieldMode,
                visualShieldStrictness = settings.visualShieldStrictness,
                coverStyle = settings.visualShieldCoverStyle,
                nsfwEnabled = settings.modestyNsfwEnabled,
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

    else -> {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(colors.background)
          .statusBarsPadding()
          .navigationBarsPadding()
          .testTag("watch_screen_root"),
      ) {
        videoCanvas(
          Modifier
            .fillMaxWidth()
            .heightIn(max = windowLayout.maxPlayerPortraitHeight)
            .aspectRatio(16f / 9f),
        )
        LazyColumn(
          modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("watch_details_and_related_list"),
          contentPadding = PaddingValues(bottom = 24.dp),
        ) {
          item(key = "watch_header") {
            watchHeaderContent()
          }
          if (relatedVideos.isNotEmpty()) {
            item(key = "related_header") {
              Text(
                text = stringResource(R.string.related_videos_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onBackground,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
              )
            }
            items(relatedVideos, key = { it.videoId }) { related ->
              RelatedVideoRow(
                video = related,
                visualShieldEngine = viewModel.visualShieldEngine,
                visualShieldMode = settings.visualShieldMode,
                visualShieldStrictness = settings.visualShieldStrictness,
                coverStyle = settings.visualShieldCoverStyle,
                nsfwEnabled = settings.modestyNsfwEnabled,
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

  if (showDownloadSheet && activeBundle != null && downloadManager != null) {
    DownloadOptionsSheet(
      bundle = activeBundle,
      initialRemoveMusic = isAiMode,
      onStartDownload = { chosenVideo, chosenAudio, audioOnly, removeMusic ->
        showDownloadSheet = false
        runCatching { requestNotificationPermissionIfNeeded() }
        downloadManager.enqueueDownload(
          bundle = activeBundle,
          selectedVideo = chosenVideo,
          selectedAudio = chosenAudio,
          audioOnly = audioOnly,
          removeMusic = removeMusic,
        )
        showDownloadsManagerSheet = true
        runCatching {
          android.widget.Toast.makeText(
            context,
            if (removeMusic) "بدأ التحميل وعزل الموسيقى في الخلفية..." else "بدأ التحميل...",
            android.widget.Toast.LENGTH_SHORT,
          ).show()
        }
      },
      onDismiss = { showDownloadSheet = false },
    )
  }

  if (showDownloadsManagerSheet && downloadManager != null) {
    DownloadsManagerSheet(
      tasks = downloadTasks,
      onCancel = { downloadManager.cancelDownload(it) },
      onRemove = { downloadManager.removeTask(it) },
      onOpen = { downloadManager.openDownloadedFile(context, it) },
      onDismiss = { showDownloadsManagerSheet = false },
    )
  }

  if (showAudioTracksSheet && activeBundle != null) {
    AudioTracksBottomSheet(
      tracks = activeBundle.audioTracks,
      selectedTrack = activeBundle.selectedAudioTrack,
      disableAutoDubbing = settings.disableAutoDubbing,
      onToggleDisableAutoDubbing = { disabled -> viewModel.setDisableAutoDubbing(disabled) },
      onSelectTrack = { track ->
        viewModel.selectAudioTrack(track)
        showAudioTracksSheet = false
      },
      onDismiss = { showAudioTracksSheet = false },
    )
  }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioTracksBottomSheet(
  tracks: List<AudioTrackOption>,
  selectedTrack: AudioTrackOption?,
  disableAutoDubbing: Boolean,
  onToggleDisableAutoDubbing: (Boolean) -> Unit,
  onSelectTrack: (AudioTrackOption) -> Unit,
  onDismiss: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = colors.surface,
    contentColor = colors.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = "المسار الصوتي والدبلجة التلقائية",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )

      Surface(
        color = colors.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "إلغاء الدبلجة التلقائية دائماً",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
            Text(
              text = "تشغيل لغة الفيديو الأصلية بدلاً من الدبلجة الصوتية الآلية من يوتيوب",
              style = MaterialTheme.typography.labelSmall,
              color = colors.onSurfaceVariant,
            )
          }
          Switch(
            checked = disableAutoDubbing,
            onCheckedChange = onToggleDisableAutoDubbing,
            colors = SwitchDefaults.colors(checkedThumbColor = colors.primary),
          )
        }
      }

      if (tracks.isEmpty()) {
        Text(
          text = "يحتوي هذا الفيديو على مسار صوتي واحد فقط (الأصلي).",
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
          modifier = Modifier.padding(vertical = 8.dp),
        )
      } else {
        tracks.forEach { track ->
          val isSelected = selectedTrack?.id == track.id
          Surface(
            onClick = { onSelectTrack(track) },
            shape = RoundedCornerShape(12.dp),
            color = if (isSelected) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant,
            border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.outline),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = track.displayName,
                color = if (isSelected) colors.primary else colors.onSurface,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
              )
              Text(
                text = if (isSelected) "نشط" else if (track.isOriginal) "أصلي" else "مدبلج",
                color = if (isSelected) colors.primary else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
              )
            }
          }
        }
      }
      Spacer(modifier = Modifier.height(16.dp))
    }
  }
}

@Composable
private fun RelatedVideoRow(
  video: VideoSearchResult,
  visualShieldEngine: SafaaVisualShieldEngine,
  visualShieldMode: VisualShieldMode,
  visualShieldStrictness: VisualShieldStrictness,
  coverStyle: VisualShieldCoverStyle,
  nsfwEnabled: Boolean,
  channelWhitelisted: Boolean,
  onClick: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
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
        .background(colors.surface),
    ) {
      VisualShieldThumbnail(
        imageUrl = video.thumbnailUrl,
        contentDescription = video.title,
        engine = visualShieldEngine,
        mode = visualShieldMode,
        strictness = visualShieldStrictness,
        coverStyle = coverStyle,
        nsfwEnabled = nsfwEnabled,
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
        color = colors.onBackground,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(modifier = Modifier.height(4.dp))
      if (video.uploaderName.isNotBlank()) {
        Text(
          text = video.uploaderName,
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (video.viewCount > 0L) {
        Text(
          text = formatViewsCount(video.viewCount),
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant,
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
  val colors = MaterialTheme.colorScheme
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = colors.surface,
    contentColor = colors.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
      Text(
        text = stringResource(R.string.video_quality_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = colors.onSurface,
      )
      Spacer(modifier = Modifier.height(12.dp))
      options.forEach { option ->
        val isSelected = option.url == selected.url
        Surface(
          onClick = { onSelect(option) },
          shape = RoundedCornerShape(12.dp),
          color = if (isSelected) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant,
          border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.outline),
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
              color = if (isSelected) colors.primary else colors.onSurface,
              fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            )
            Text(
              text = if (isSelected) "نشطة" else option.codec.take(14),
              color = if (isSelected) colors.primary else colors.onSurfaceVariant,
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(24.dp))
    }
  }
}
