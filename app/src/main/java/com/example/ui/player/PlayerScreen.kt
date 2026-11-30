package com.example.ui.player

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.CloudVocalState
import com.example.data.VideoQualityOption
import com.example.player.AudioMode
import com.example.ui.components.SponsorSeekBar
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldContainer
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TelemetryCyan

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
  viewModel: PlayerViewModel,
  onNavigateBack: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  val loadState by viewModel.loadState.collectAsStateWithLifecycle()
  val snapshot by viewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val cloudVocalState by viewModel.cloudVocalState.collectAsStateWithLifecycle()

  val context = LocalContext.current
  val activity = context as? Activity
  val snackbarHostState = remember { SnackbarHostState() }

  var isFullscreen by remember { mutableStateOf(false) }
  var showQualitySheet by remember { mutableStateOf(false) }

  // Request POST_NOTIFICATIONS runtime permission on Android 13+ for MediaSessionService notification
  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
    onResult = { /* Gracefully continue playback even if user declines notifications */ },
  )
  LaunchedEffect(Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
      ) == PackageManager.PERMISSION_GRANTED
      if (!granted) {
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }

  // Handle fullscreen orientation + immersive system bars cleanly
  DisposableEffect(isFullscreen) {
    val window = activity?.window
    if (window != null) {
      val controller = WindowCompat.getInsetsController(window, window.decorView)
      if (isFullscreen) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        controller.systemBarsBehavior =
          WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
      } else {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        controller.show(WindowInsetsCompat.Type.systemBars())
      }
    }
    onDispose {
      if (isFullscreen && activity != null) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val windowInner = activity.window
        WindowCompat.getInsetsController(windowInner, windowInner.decorView)
          .show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  BackHandler(enabled = isFullscreen) {
    isFullscreen = false
  }

  // Show SponsorBlock auto-skip Snackbar with "تراجع" (Undo) action
  val undoLabel = stringResource(R.string.sponsorblock_undo)
  val skippedPrefix = stringResource(R.string.sponsorblock_skipped_prefix)
  LaunchedEffect(snapshot.lastSkippedSegment) {
    val event = snapshot.lastSkippedSegment ?: return@LaunchedEffect
    val result = snackbarHostState.showSnackbar(
      message = "$skippedPrefix: ${event.segment.category.arabicLabel}",
      actionLabel = undoLabel,
      duration = SnackbarDuration.Short,
    )
    if (result == SnackbarResult.ActionPerformed) {
      viewModel.undoSponsorSkip()
    } else {
      viewModel.dismissSponsorSkipBanner()
    }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = ObsidianBackground,
    contentWindowInsets = if (isFullscreen) WindowInsets(0) else WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(snackbarHostState) },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      // Top navigation bar (hidden in immersive fullscreen)
      if (!isFullscreen) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier
              .size(48.dp)
              .testTag("player_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.back_content_desc),
            )
          }

          Surface(
            shape = RoundedCornerShape(50),
            color = ObsidianSurfaceElevated,
            border = BorderStroke(1.dp, ObsidianBorder),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.Headphones,
                contentDescription = null,
                tint = AcousticEmerald,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text = stringResource(R.string.background_playback_badge),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }

          IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
              .size(48.dp)
              .testTag("player_settings_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Settings,
              contentDescription = stringResource(R.string.settings_title),
            )
          }
        }
      }

      // Video viewport container
      Box(
        modifier = if (isFullscreen) {
          Modifier
            .fillMaxSize()
            .background(Color.Black)
        } else {
          Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .background(Color.Black)
        },
        contentAlignment = Alignment.Center,
      ) {
        AndroidView(
          factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.view_safaa_player, null) as PlayerView).apply {
              player = viewModel.playbackController.player
              useController = false
              resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
              keepScreenOn = true
            }
          },
          update = { pv ->
            if (pv.player !== viewModel.playbackController.player) {
              pv.player = viewModel.playbackController.player
            }
          },
          onRelease = { pv ->
            pv.player = null
          },
          modifier = Modifier.fillMaxSize(),
        )

        val isCloudBusy = snapshot.audioMode == AudioMode.AI_VOCALS && (
          cloudVocalState is CloudVocalState.CheckingCache ||
            cloudVocalState is CloudVocalState.PreparingAndUploading ||
            cloudVocalState is CloudVocalState.ProcessingAi
          )
        val cloudError = if (snapshot.audioMode == AudioMode.AI_VOCALS) {
          cloudVocalState as? CloudVocalState.Error
        } else {
          null
        }

        if (snapshot.playerErrorMessage != null) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.88f))
              .padding(16.dp)
              .testTag("player_error_overlay"),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = StudioCoral,
                modifier = Modifier.size(30.dp),
              )
              Text(
                text = snapshot.playerErrorMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
              )
              Button(
                onClick = viewModel::retryLoad,
                colors = ButtonDefaults.buttonColors(containerColor = AcousticEmerald),
                modifier = Modifier.testTag("player_overlay_retry_button"),
              ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = AcousticEmeraldDark, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("إعادة المحاولة", color = AcousticEmeraldDark)
              }
            }
          }
        } else if (isCloudBusy) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.82f))
              .testTag("player_cloud_preparing_overlay"),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.padding(horizontal = 20.dp),
            ) {
              when (val state = cloudVocalState) {
                is CloudVocalState.PreparingAndUploading -> {
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = AcousticEmerald,
                  )
                  LinearProgressIndicator(
                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                      .fillMaxWidth(0.75f)
                      .height(6.dp)
                      .clip(RoundedCornerShape(3.dp)),
                    color = AcousticEmerald,
                    trackColor = ObsidianSurfaceElevated,
                  )
                }
                is CloudVocalState.CheckingCache -> {
                  CircularProgressIndicator(
                    color = AcousticEmerald,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(34.dp),
                  )
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = AcousticEmerald,
                  )
                }
                is CloudVocalState.ProcessingAi -> {
                  CircularProgressIndicator(
                    color = AcousticEmerald,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(34.dp),
                  )
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = AcousticEmerald,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                else -> Unit
              }
              TextButton(
                onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                modifier = Modifier.testTag("player_quick_original_button"),
              ) {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("التشغيل بالصوت الأصلي الآن", color = Color.White, style = MaterialTheme.typography.labelMedium)
              }
            }
          }
        } else if (cloudError != null) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color.Black.copy(alpha = 0.88f))
              .padding(16.dp)
              .testTag("player_cloud_error_overlay"),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = SponsorAmber,
                modifier = Modifier.size(28.dp),
              )
              Text(
                text = cloudError.message,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!cloudError.isTooLong) {
                  TextButton(
                    onClick = viewModel::retryCloudVocalSeparation,
                    modifier = Modifier.testTag("player_cloud_retry_button"),
                  ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = AcousticEmerald, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إعادة المحاولة", color = AcousticEmerald)
                  }
                }
                TextButton(
                  onClick = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
                  modifier = Modifier.testTag("player_cloud_fallback_original_button"),
                ) {
                  Icon(Icons.Filled.MusicNote, contentDescription = null, tint = TelemetryCyan, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("الصوت الأصلي", color = TelemetryCyan)
                }
              }
            }
          }
        } else if (loadState is StreamLoadState.Loading || snapshot.isBuffering) {
          Box(
            modifier = Modifier
              .size(58.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.65f)),
            contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator(
              color = AcousticEmerald,
              strokeWidth = 3.dp,
              modifier = Modifier.size(34.dp),
            )
          }
        }

        // Fullscreen overlay controls when in landscape fullscreen
        if (isFullscreen) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(
                Brush.verticalGradient(
                  colors = listOf(
                    Color.Black.copy(alpha = 0.55f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.78f),
                  )
                )
              )
              .padding(16.dp),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = snapshot.currentBundle?.title.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              IconButton(
                onClick = { isFullscreen = false },
                modifier = Modifier.size(48.dp),
              ) {
                Icon(
                  imageVector = Icons.Filled.FullscreenExit,
                  contentDescription = stringResource(R.string.fullscreen_toggle_desc),
                  tint = Color.White,
                )
              }
            }

            Column(
              modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              SponsorSeekBar(
                currentPositionMs = snapshot.currentPositionMs,
                bufferedPositionMs = snapshot.bufferedPositionMs,
                durationMs = snapshot.durationMs,
                sponsorSegments = snapshot.sponsorSegments,
                onSeekTo = viewModel::seekTo,
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                PlaybackTransportButtons(
                  isPlaying = snapshot.isPlaying,
                  onSeekBack = { viewModel.seekBy(-10_000L) },
                  onTogglePlay = viewModel::togglePlayPause,
                  onSeekForward = { viewModel.seekBy(10_000L) },
                )
                AudioModeCompactChip(
                  audioMode = snapshot.audioMode,
                  onToggle = {
                    val next = if (snapshot.audioMode == AudioMode.AI_VOCALS) {
                      AudioMode.ORIGINAL
                    } else {
                      AudioMode.AI_VOCALS
                    }
                    viewModel.setAudioMode(next)
                  },
                )
              }
            }
          }
        }
      }

      if (!isFullscreen) {
        when (val state = loadState) {
          is StreamLoadState.Error -> {
            Column(
              modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = StudioCoral,
                modifier = Modifier.size(42.dp),
              )
              Spacer(Modifier.height(12.dp))
              Text(
                text = state.message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Spacer(Modifier.height(16.dp))
              Button(
                onClick = viewModel::retryLoad,
                colors = ButtonDefaults.buttonColors(containerColor = AcousticEmerald),
                modifier = Modifier.testTag("retry_video_load_button"),
              ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("إعادة المحاولة")
              }
            }
          }
          else -> {
            Column(
              modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
              verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              // Timeline with SponsorBlock segments
              SponsorSeekBar(
                currentPositionMs = snapshot.currentPositionMs,
                bufferedPositionMs = snapshot.bufferedPositionMs,
                durationMs = snapshot.durationMs,
                sponsorSegments = snapshot.sponsorSegments,
                onSeekTo = viewModel::seekTo,
              )

              // Transport controls + Quality + Fullscreen row
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Surface(
                  modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = snapshot.currentBundle != null) {
                      showQualitySheet = true
                    }
                    .testTag("video_quality_button"),
                  shape = RoundedCornerShape(12.dp),
                  color = ObsidianSurfaceElevated,
                  border = BorderStroke(1.dp, ObsidianBorder),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Filled.HighQuality,
                      contentDescription = stringResource(R.string.video_quality_title),
                      tint = TelemetryCyan,
                      modifier = Modifier.size(18.dp),
                    )
                    Text(
                      text = snapshot.selectedVideoQuality?.label ?: "Auto",
                      style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    )
                  }
                }

                PlaybackTransportButtons(
                  isPlaying = snapshot.isPlaying,
                  onSeekBack = { viewModel.seekBy(-10_000L) },
                  onTogglePlay = viewModel::togglePlayPause,
                  onSeekForward = { viewModel.seekBy(10_000L) },
                )

                IconButton(
                  onClick = { isFullscreen = true },
                  modifier = Modifier
                    .size(48.dp)
                    .testTag("fullscreen_toggle_button"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.Fullscreen,
                    contentDescription = stringResource(R.string.fullscreen_toggle_desc),
                  )
                }
              }

              // Prominent Studio AI Vocal Separation Switcher
              StudioAudioModeToggleCard(
                activeMode = snapshot.audioMode,
                onSelectMode = viewModel::setAudioMode,
              )

              // Live Cloud BS-RoFormer HLS Vocal Isolation Status Card
              CloudVocalStatusCard(
                audioMode = snapshot.audioMode,
                cloudVocalState = cloudVocalState,
                onRetryCloudVocal = viewModel::retryCloudVocalSeparation,
                onSwitchToOriginal = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
              )

              // Video Title & SponsorBlock summary card
              snapshot.currentBundle?.let { bundle ->
                Card(
                  modifier = Modifier.fillMaxWidth(),
                  shape = RoundedCornerShape(16.dp),
                  colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
                  border = BorderStroke(1.dp, ObsidianBorder),
                ) {
                  Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Text(
                      text = bundle.title,
                      style = MaterialTheme.typography.titleMedium,
                      color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                      text = "${bundle.uploaderName} · صوت ${bundle.audioBitrateKbps}kbps · بدون إعلانات",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (snapshot.sponsorSegments.isNotEmpty()) {
                      Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        Icon(
                          imageVector = Icons.Filled.Shield,
                          contentDescription = null,
                          tint = SponsorAmber,
                          modifier = Modifier.size(16.dp),
                        )
                        Text(
                          text = "SponsorBlock: تم رصد ${snapshot.sponsorSegments.size} مقطع دعائي للتخطي التلقائي",
                          style = MaterialTheme.typography.bodySmall,
                          color = SponsorAmber,
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  // Video Quality Bottom Sheet
  if (showQualitySheet) {
    val options = snapshot.currentBundle?.videoOptions.orEmpty()
    ModalBottomSheet(
      onDismissRequest = { showQualitySheet = false },
      containerColor = ObsidianSurface,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = stringResource(R.string.video_quality_title),
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.padding(bottom = 6.dp),
        )
        options.forEach { opt ->
          QualityOptionRow(
            option = opt,
            selected = opt.url == snapshot.selectedVideoQuality?.url,
            onSelect = {
              viewModel.selectVideoQuality(opt)
              showQualitySheet = false
            },
          )
        }
      }
    }
  }
}

@Composable
private fun PlaybackTransportButtons(
  isPlaying: Boolean,
  onSeekBack: () -> Unit,
  onTogglePlay: () -> Unit,
  onSeekForward: () -> Unit,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    IconButton(
      onClick = onSeekBack,
      modifier = Modifier
        .size(48.dp)
        .testTag("seek_back_10s_button"),
    ) {
      Icon(
        imageVector = Icons.Filled.Replay10,
        contentDescription = stringResource(R.string.seek_back_desc),
        tint = Color.White,
      )
    }

    Surface(
      modifier = Modifier
        .size(56.dp)
        .clip(CircleShape)
        .clickable(onClick = onTogglePlay)
        .testTag("play_pause_button"),
      shape = CircleShape,
      color = AcousticEmerald,
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
          contentDescription = stringResource(R.string.play_pause_desc),
          tint = AcousticEmeraldDark,
          modifier = Modifier.size(30.dp),
        )
      }
    }

    IconButton(
      onClick = onSeekForward,
      modifier = Modifier
        .size(48.dp)
        .testTag("seek_forward_10s_button"),
    ) {
      Icon(
        imageVector = Icons.Filled.Forward10,
        contentDescription = stringResource(R.string.seek_forward_desc),
        tint = Color.White,
      )
    }
  }
}

@Composable
private fun StudioAudioModeToggleCard(
  activeMode: AudioMode,
  onSelectMode: (AudioMode) -> Unit,
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
    border = BorderStroke(
      width = 1.2.dp,
      color = if (activeMode == AudioMode.AI_VOCALS) AcousticEmerald else ObsidianBorder,
    ),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(6.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val aiActive = activeMode == AudioMode.AI_VOCALS
      Surface(
        modifier = Modifier
          .weight(1.25f)
          .height(54.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable { onSelectMode(AudioMode.AI_VOCALS) }
          .testTag("toggle_ai_vocals_button"),
        shape = RoundedCornerShape(14.dp),
        color = if (aiActive) AcousticEmerald else ObsidianSurfaceElevated,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp),
          horizontalArrangement = Arrangement.Center,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.GraphicEq,
            contentDescription = null,
            tint = if (aiActive) AcousticEmeraldDark else AcousticEmerald,
            modifier = Modifier.size(20.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.mode_ai_vocals),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (aiActive) AcousticEmeraldDark else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      val origActive = activeMode == AudioMode.ORIGINAL
      Surface(
        modifier = Modifier
          .weight(0.95f)
          .height(54.dp)
          .clip(RoundedCornerShape(14.dp))
          .clickable { onSelectMode(AudioMode.ORIGINAL) }
          .testTag("toggle_original_audio_button"),
        shape = RoundedCornerShape(14.dp),
        color = if (origActive) ObsidianSurfaceElevated else Color.Transparent,
        border = if (origActive) BorderStroke(1.dp, ObsidianBorder) else null,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp),
          horizontalArrangement = Arrangement.Center,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = if (origActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.mode_original_audio),
            style = MaterialTheme.typography.labelLarge,
            color = if (origActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

@Composable
private fun CloudVocalStatusCard(
  audioMode: AudioMode,
  cloudVocalState: CloudVocalState,
  onRetryCloudVocal: () -> Unit,
  onSwitchToOriginal: () -> Unit,
) {
  val statusLabel = when {
    audioMode == AudioMode.ORIGINAL ->
      "الصوت الأصلي نشط — تشغيل فوري بدون استهلاك خدمة العزل السحابي"
    cloudVocalState is CloudVocalState.CheckingCache -> cloudVocalState.message
    cloudVocalState is CloudVocalState.PreparingAndUploading -> cloudVocalState.message
    cloudVocalState is CloudVocalState.ProcessingAi -> cloudVocalState.message
    cloudVocalState is CloudVocalState.Ready -> if (cloudVocalState.fromCache) {
      "${cloudVocalState.message} (بث فوري من الكاش السحابي)"
    } else {
      "${cloudVocalState.message} (BS-RoFormer HLS)"
    }
    cloudVocalState is CloudVocalState.Error -> cloudVocalState.message
    else -> "جاهز لتشغيل العزل السحابي (BS-RoFormer + HLS)"
  }

  val accent = when {
    audioMode == AudioMode.AI_VOCALS && cloudVocalState is CloudVocalState.Error -> SponsorAmber
    audioMode == AudioMode.AI_VOCALS -> AcousticEmerald
    else -> MaterialTheme.colorScheme.onSurfaceVariant
  }

  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("ai_telemetry_card"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(
      containerColor = if (audioMode == AudioMode.AI_VOCALS) AcousticEmeraldContainer.copy(alpha = 0.45f) else ObsidianSurface,
    ),
    border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        AnimatedEqualizerBars(isActive = audioMode == AudioMode.AI_VOCALS && cloudVocalState is CloudVocalState.Ready)
        Text(
          text = statusLabel,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      if (audioMode == AudioMode.AI_VOCALS && cloudVocalState is CloudVocalState.PreparingAndUploading) {
        LinearProgressIndicator(
          progress = { (cloudVocalState.progressPercent / 100f).coerceIn(0f, 1f) },
          modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp)),
          color = AcousticEmerald,
          trackColor = ObsidianSurfaceElevated,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TelemetryBadge(text = "BS-RoFormer Cloud")
        TelemetryBadge(text = "HLS Streaming")
        if (cloudVocalState is CloudVocalState.Ready && cloudVocalState.fromCache) {
          TelemetryBadge(text = "كاش فوري ⚡")
        }
      }

      if (audioMode == AudioMode.AI_VOCALS && cloudVocalState is CloudVocalState.Error) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (!cloudVocalState.isTooLong) {
            TextButton(onClick = onRetryCloudVocal) {
              Text("إعادة المحاولة", color = AcousticEmerald)
            }
          }
          TextButton(onClick = onSwitchToOriginal) {
            Text("التشغيل بالصوت الأصلي", color = TelemetryCyan)
          }
        }
      }
    }
  }
}

@Composable
private fun TelemetryBadge(text: String) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = ObsidianSurfaceElevated,
    border = BorderStroke(1.dp, ObsidianBorder),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}

@Composable
private fun AnimatedEqualizerBars(isActive: Boolean) {
  val transition = rememberInfiniteTransition(label = "eq")
  val b1 by transition.animateFloat(
    initialValue = 0.25f,
    targetValue = 1.0f,
    animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
    label = "bar1",
  )
  val b2 by transition.animateFloat(
    initialValue = 0.9f,
    targetValue = 0.3f,
    animationSpec = infiniteRepeatable(tween(340, easing = LinearEasing), RepeatMode.Reverse),
    label = "bar2",
  )
  val b3 by transition.animateFloat(
    initialValue = 0.4f,
    targetValue = 0.95f,
    animationSpec = infiniteRepeatable(tween(510, easing = LinearEasing), RepeatMode.Reverse),
    label = "bar3",
  )

  Row(
    modifier = Modifier.height(18.dp),
    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
    verticalAlignment = Alignment.Bottom,
  ) {
    listOf(b1, b2, b3).forEach { frac ->
      Box(
        modifier = Modifier
          .width(3.dp)
          .fillMaxHeight(if (isActive) frac else 0.25f)
          .clip(RoundedCornerShape(2.dp))
          .background(if (isActive) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant),
      )
    }
  }
}

@Composable
private fun AudioModeCompactChip(
  audioMode: AudioMode,
  onToggle: () -> Unit,
) {
  val aiOn = audioMode == AudioMode.AI_VOCALS
  Surface(
    modifier = Modifier
      .clip(RoundedCornerShape(50))
      .clickable(onClick = onToggle),
    shape = RoundedCornerShape(50),
    color = if (aiOn) AcousticEmerald else ObsidianSurfaceElevated,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = if (aiOn) Icons.Filled.GraphicEq else Icons.Filled.MusicNote,
        contentDescription = null,
        tint = if (aiOn) AcousticEmeraldDark else Color.White,
        modifier = Modifier.size(16.dp),
      )
      Text(
        text = if (aiOn) "بدون موسيقى (AI)" else "الصوت الأصلي",
        style = MaterialTheme.typography.labelMedium,
        color = if (aiOn) AcousticEmeraldDark else Color.White,
      )
    }
  }
}

@Composable
private fun QualityOptionRow(
  option: VideoQualityOption,
  selected: Boolean,
  onSelect: () -> Unit,
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .clickable(onClick = onSelect),
    shape = RoundedCornerShape(14.dp),
    color = if (selected) AcousticEmeraldContainer else ObsidianSurfaceElevated,
    border = BorderStroke(1.dp, if (selected) AcousticEmerald else ObsidianBorder),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column {
        Text(
          text = option.label,
          style = MaterialTheme.typography.titleMedium,
          color = if (selected) AcousticEmerald else MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = if (option.isVideoOnly) "مسار فيديو H.264 صامت (مزامنة مع الصوت)" else "مسار مدمج",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (selected) {
        Icon(
          imageVector = Icons.Filled.CheckCircle,
          contentDescription = null,
          tint = AcousticEmerald,
        )
      }
    }
  }
}
