package com.example.ui.hybrid

import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.R
import com.example.data.CloudVocalState
import com.example.data.VideoQualityOption
import com.example.player.AudioMode
import com.example.player.PlaybackUiSnapshot
import com.example.ui.components.SponsorSeekBar
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldContainer
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TelemetryCyan

/**
 * Fixed 16:9 Native ExoPlayer Dock (or Immersive Fullscreen) paired directly with the Cloud AI
 * Vocal Separation control strip (BS-RoFormer HLS), quality picker, and SponsorBlock SeekBar.
 */
@OptIn(UnstableApi::class)
@Composable
fun DockedExoPlayerSection(
  player: ExoPlayer,
  streamState: HybridStreamState,
  snapshot: PlaybackUiSnapshot,
  cloudVocalState: CloudVocalState,
  isFullscreen: Boolean,
  onTogglePlayPause: () -> Unit,
  onSeekTo: (Long) -> Unit,
  onSeekBy: (Long) -> Unit,
  onSelectAudioMode: (AudioMode) -> Unit,
  onRetryCloudVocal: () -> Unit = {},
  onOpenQualityPicker: () -> Unit,
  onToggleFullscreen: () -> Unit,
  onMinimize: () -> Unit,
  onRetry: () -> Unit,
  onFallbackToWebPlayer: () -> Unit = {},
  onSignInInWebView: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var showOverlayControls by remember { mutableStateOf(true) }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .background(ObsidianSurface),
  ) {
    // 1. Native ExoPlayer Video Viewport (16:9 Docked or Fullscreen, TextureView-backed for Compose + WebView harmony)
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
      }
        .clickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = null,
        ) {
          showOverlayControls = !showOverlayControls
        }
        .testTag("hybrid_dock_video_container"),
      contentAlignment = Alignment.Center,
    ) {
      AndroidView(
        factory = { ctx ->
          (LayoutInflater.from(ctx).inflate(R.layout.view_safaa_player, null) as PlayerView).apply {
            this.player = player
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            keepScreenOn = true
          }
        },
        update = { pv ->
          if (pv.player !== player) {
            pv.player = player
          }
        },
        onRelease = { pv ->
          pv.player = null
        },
        modifier = Modifier.fillMaxSize(),
      )

      val visibleErrorMessage = (streamState as? HybridStreamState.Error)?.message
        ?: snapshot.playerErrorMessage
      val isCloudBusy = snapshot.audioMode == AudioMode.AI_VOCALS && (
        cloudVocalState is CloudVocalState.CheckingCache ||
          cloudVocalState is CloudVocalState.PreparingAndUploading ||
          cloudVocalState is CloudVocalState.ProcessingAi
        )
      val cloudErrorState = if (snapshot.audioMode == AudioMode.AI_VOCALS) {
        cloudVocalState as? CloudVocalState.Error
      } else {
        null
      }

      // Dedicated Cloud BS-RoFormer AI Progress Overlay with quick switch to Original Audio
      if (isCloudBusy && visibleErrorMessage == null) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.82f))
            .testTag("dock_cloud_preparing_overlay"),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 20.dp),
          ) {
            when (cloudVocalState) {
              is CloudVocalState.PreparingAndUploading -> {
                Text(
                  text = cloudVocalState.message,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = AcousticEmerald,
                )
                LinearProgressIndicator(
                  progress = { (cloudVocalState.progressPercent / 100f).coerceIn(0f, 1f) },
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
                  modifier = Modifier.size(32.dp),
                )
                Text(
                  text = cloudVocalState.message,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = AcousticEmerald,
                )
              }
              is CloudVocalState.ProcessingAi -> {
                CircularProgressIndicator(
                  color = AcousticEmerald,
                  strokeWidth = 3.dp,
                  modifier = Modifier.size(32.dp),
                )
                Text(
                  text = cloudVocalState.message,
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = AcousticEmerald,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              is CloudVocalState.Idle,
              is CloudVocalState.Ready,
              is CloudVocalState.Error -> Unit
            }
            TextButton(
              onClick = { onSelectAudioMode(AudioMode.ORIGINAL) },
              modifier = Modifier.testTag("dock_quick_original_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(4.dp))
              Text(
                text = "التشغيل بالصوت الأصلي الآن",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
              )
            }
          }
        }
      } else if (cloudErrorState != null && visibleErrorMessage == null) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f))
            .padding(14.dp)
            .testTag("dock_cloud_error_overlay"),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 12.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.Warning,
              contentDescription = null,
              tint = SponsorAmber,
              modifier = Modifier.size(28.dp),
            )
            Text(
              text = cloudErrorState.message,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              maxLines = 4,
              overflow = TextOverflow.Ellipsis,
            )
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              if (!cloudErrorState.isTooLong) {
                TextButton(
                  onClick = onRetryCloudVocal,
                  modifier = Modifier.testTag("dock_cloud_retry_button"),
                ) {
                  Icon(Icons.Filled.Refresh, contentDescription = null, tint = AcousticEmerald, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("إعادة المحاولة", color = AcousticEmerald, style = MaterialTheme.typography.labelMedium)
                }
              }
              TextButton(
                onClick = { onSelectAudioMode(AudioMode.ORIGINAL) },
                modifier = Modifier.testTag("dock_cloud_fallback_original_button"),
              ) {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = TelemetryCyan, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("التشغيل بالصوت الأصلي", color = TelemetryCyan, style = MaterialTheme.typography.labelMedium)
              }
            }
          }
        }
      } else if ((streamState is HybridStreamState.Loading || snapshot.isBuffering) && visibleErrorMessage == null) {
        // Loading / Buffering indicator
        Box(
          modifier = Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.65f)),
          contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator(
            color = AcousticEmerald,
            strokeWidth = 3.dp,
            modifier = Modifier.size(30.dp),
          )
        }
      }

      // Extraction or ExoPlayer Playback Error Overlay (never leave a silent black screen)
      if (visibleErrorMessage != null) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f))
            .padding(12.dp)
            .testTag("dock_error_overlay"),
        ) {
          IconButton(
            onClick = onMinimize,
            modifier = Modifier
              .align(Alignment.TopEnd)
              .size(40.dp)
              .testTag("dock_error_close_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Close,
              contentDescription = stringResource(R.string.minimize_player_desc),
              tint = Color.White.copy(alpha = 0.85f),
            )
          }

          Column(
            modifier = Modifier
              .align(Alignment.Center)
              .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
          ) {
            Icon(
              imageVector = Icons.Filled.Warning,
              contentDescription = null,
              tint = StudioCoral,
              modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
              text = visibleErrorMessage,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              maxLines = 4,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              TextButton(
                onClick = onRetry,
                modifier = Modifier.testTag("dock_error_retry_button"),
              ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = AcousticEmerald, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("إعادة المحاولة", color = AcousticEmerald, style = MaterialTheme.typography.labelMedium)
              }

              TextButton(
                onClick = onFallbackToWebPlayer,
                modifier = Modifier.testTag("dock_error_web_fallback_button"),
              ) {
                Icon(Icons.Filled.Language, contentDescription = null, tint = TelemetryCyan, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("تشغيل بالمتصفح", color = TelemetryCyan, style = MaterialTheme.typography.labelMedium)
              }

              if (visibleErrorMessage.contains("التحقق") || visibleErrorMessage.contains("دخول")) {
                TextButton(
                  onClick = onSignInInWebView,
                  modifier = Modifier.testTag("dock_error_sign_in_button"),
                ) {
                  Icon(Icons.Filled.AccountCircle, contentDescription = null, tint = SponsorAmber, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("تسجيل الدخول", color = SponsorAmber, style = MaterialTheme.typography.labelMedium)
                }
              }
            }
          }
        }
      }

      // Tap-to-toggle transport overlay (Play/Pause, ±10s, Fullscreen, Minimize, SponsorSeekBar)
      androidx.compose.animation.AnimatedVisibility(
        visible = showOverlayControls && visibleErrorMessage == null && !isCloudBusy && cloudErrorState == null,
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
                  Color.Black.copy(alpha = 0.55f),
                  Color.Black.copy(alpha = 0.20f),
                  Color.Black.copy(alpha = 0.78f),
                )
              )
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
          // Top bar inside video viewport
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(
              onClick = if (isFullscreen) onToggleFullscreen else onMinimize,
              modifier = Modifier
                .size(44.dp)
                .testTag("dock_minimize_button"),
            ) {
              Icon(
                imageVector = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.minimize_player_desc),
                tint = Color.White,
              )
            }

            if (isFullscreen) {
              Text(
                text = snapshot.currentBundle?.title.orEmpty(),
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                  .weight(1f)
                  .padding(horizontal = 8.dp),
              )
            } else {
              Spacer(Modifier.weight(1f))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
              if (isFullscreen) {
                CompactFullscreenAiChip(
                  audioMode = snapshot.audioMode,
                  onToggle = {
                    val next = if (snapshot.audioMode == AudioMode.AI_VOCALS) {
                      AudioMode.ORIGINAL
                    } else {
                      AudioMode.AI_VOCALS
                    }
                    onSelectAudioMode(next)
                  },
                )
              }
              IconButton(
                onClick = onToggleFullscreen,
                modifier = Modifier
                  .size(44.dp)
                  .testTag("dock_fullscreen_button"),
              ) {
                Icon(
                  imageVector = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                  contentDescription = stringResource(R.string.fullscreen_toggle_desc),
                  tint = Color.White,
                )
              }
            }
          }

          // Center transport buttons
          Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
          ) {
            IconButton(
              onClick = { onSeekBy(-10_000L) },
              modifier = Modifier.size(48.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Replay10,
                contentDescription = stringResource(R.string.seek_back_desc),
                tint = Color.White,
                modifier = Modifier.size(28.dp),
              )
            }

            Surface(
              modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .clickable(onClick = onTogglePlayPause)
                .testTag("dock_play_pause_button"),
              shape = CircleShape,
              color = AcousticEmerald,
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                  contentDescription = stringResource(R.string.play_pause_desc),
                  tint = AcousticEmeraldDark,
                  modifier = Modifier.size(28.dp),
                )
              }
            }

            IconButton(
              onClick = { onSeekBy(10_000L) },
              modifier = Modifier.size(48.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Forward10,
                contentDescription = stringResource(R.string.seek_forward_desc),
                tint = Color.White,
                modifier = Modifier.size(28.dp),
              )
            }
          }

          // Bottom SponsorBlock SeekBar inside video viewport
          SponsorSeekBar(
            currentPositionMs = snapshot.currentPositionMs,
            bufferedPositionMs = snapshot.bufferedPositionMs,
            durationMs = snapshot.durationMs,
            sponsorSegments = snapshot.sponsorSegments,
            onSeekTo = onSeekTo,
            modifier = Modifier.align(Alignment.BottomCenter),
          )
        }
      }
    }

    // 2. Dedicated Cloud AI Vocal Separation Control Strip directly below 16:9 video (when not fullscreen)
    if (!isFullscreen) {
      HybridAiControlStrip(
        audioMode = snapshot.audioMode,
        cloudVocalState = cloudVocalState,
        selectedQualityLabel = snapshot.selectedVideoQuality?.label ?: "Auto",
        hasBundle = snapshot.currentBundle != null,
        sponsorCount = snapshot.sponsorSegments.size,
        onSelectAudioMode = onSelectAudioMode,
        onOpenQualityPicker = onOpenQualityPicker,
        onToggleFullscreen = onToggleFullscreen,
      )
    }
  }
}

@Composable
private fun HybridAiControlStrip(
  audioMode: AudioMode,
  cloudVocalState: CloudVocalState,
  selectedQualityLabel: String,
  hasBundle: Boolean,
  sponsorCount: Int,
  onSelectAudioMode: (AudioMode) -> Unit,
  onOpenQualityPicker: () -> Unit,
  onToggleFullscreen: () -> Unit,
) {
  val aiActive = audioMode == AudioMode.AI_VOCALS
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(ObsidianSurface)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Prominent AI Vocals vs Original Audio Segmented Switcher
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(ObsidianSurfaceElevated)
        .padding(4.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Surface(
        modifier = Modifier
          .weight(1.3f)
          .height(44.dp)
          .clip(RoundedCornerShape(11.dp))
          .clickable { onSelectAudioMode(AudioMode.AI_VOCALS) }
          .testTag("dock_ai_vocals_button"),
        shape = RoundedCornerShape(11.dp),
        color = if (aiActive) AcousticEmerald else Color.Transparent,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp),
          horizontalArrangement = Arrangement.Center,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.GraphicEq,
            contentDescription = null,
            tint = if (aiActive) AcousticEmeraldDark else AcousticEmerald,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(5.dp))
          Text(
            text = stringResource(R.string.mode_ai_vocals),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (aiActive) AcousticEmeraldDark else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Surface(
        modifier = Modifier
          .weight(0.85f)
          .height(44.dp)
          .clip(RoundedCornerShape(11.dp))
          .clickable { onSelectAudioMode(AudioMode.ORIGINAL) }
          .testTag("dock_original_audio_button"),
        shape = RoundedCornerShape(11.dp),
        color = if (!aiActive) ObsidianSurface else Color.Transparent,
        border = if (!aiActive) BorderStroke(1.dp, ObsidianBorder) else null,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp),
          horizontalArrangement = Arrangement.Center,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = if (!aiActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
          Spacer(Modifier.width(4.dp))
          Text(
            text = stringResource(R.string.mode_original_audio),
            style = MaterialTheme.typography.labelMedium,
            color = if (!aiActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    // Compact Live Telemetry + Quality + Fullscreen Bar
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        MiniEqualizerIndicator(active = aiActive && cloudVocalState is CloudVocalState.Ready)
        val statusText = when {
          !aiActive -> "الصوت الأصلي نشط · تشغيل فوري"
          cloudVocalState is CloudVocalState.CheckingCache -> cloudVocalState.message
          cloudVocalState is CloudVocalState.PreparingAndUploading -> cloudVocalState.message
          cloudVocalState is CloudVocalState.ProcessingAi -> cloudVocalState.message
          cloudVocalState is CloudVocalState.Ready -> if (cloudVocalState.fromCache) {
            "${cloudVocalState.message} · كاش فوري"
          } else {
            cloudVocalState.message
          }
          cloudVocalState is CloudVocalState.Error -> "تعذّر العزل السحابي"
          else -> "جاهز للعزل السحابي (BS-RoFormer HLS)"
        }
        Text(
          text = if (sponsorCount > 0) "$statusText · $sponsorCount تخطي" else statusText,
          style = MaterialTheme.typography.bodySmall,
          color = when {
            !aiActive -> MaterialTheme.colorScheme.onSurfaceVariant
            cloudVocalState is CloudVocalState.Error -> SponsorAmber
            else -> AcousticEmerald
          },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = hasBundle, onClick = onOpenQualityPicker)
            .testTag("dock_quality_pill"),
          shape = RoundedCornerShape(8.dp),
          color = ObsidianSurfaceElevated,
          border = BorderStroke(1.dp, ObsidianBorder),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.HighQuality,
              contentDescription = stringResource(R.string.video_quality_title),
              tint = TelemetryCyan,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = selectedQualityLabel,
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            )
          }
        }

        Surface(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggleFullscreen),
          shape = RoundedCornerShape(8.dp),
          color = ObsidianSurfaceElevated,
          border = BorderStroke(1.dp, ObsidianBorder),
        ) {
          Box(modifier = Modifier.padding(6.dp)) {
            Icon(
              imageVector = Icons.Filled.Fullscreen,
              contentDescription = stringResource(R.string.fullscreen_toggle_desc),
              tint = Color.White,
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MiniEqualizerIndicator(active: Boolean) {
  val transition = rememberInfiniteTransition(label = "mini_eq")
  val b1 by transition.animateFloat(
    initialValue = 0.25f,
    targetValue = 1.0f,
    animationSpec = infiniteRepeatable(tween(400, easing = LinearEasing), RepeatMode.Reverse),
    label = "b1",
  )
  val b2 by transition.animateFloat(
    initialValue = 0.9f,
    targetValue = 0.3f,
    animationSpec = infiniteRepeatable(tween(320, easing = LinearEasing), RepeatMode.Reverse),
    label = "b2",
  )
  val b3 by transition.animateFloat(
    initialValue = 0.4f,
    targetValue = 0.95f,
    animationSpec = infiniteRepeatable(tween(480, easing = LinearEasing), RepeatMode.Reverse),
    label = "b3",
  )
  Row(
    modifier = Modifier.height(14.dp),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalAlignment = Alignment.Bottom,
  ) {
    listOf(b1, b2, b3).forEach { frac ->
      Box(
        modifier = Modifier
          .width(2.5.dp)
          .fillMaxHeight(if (active) frac else 0.25f)
          .clip(RoundedCornerShape(2.dp))
          .background(if (active) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant),
      )
    }
  }
}

@Composable
private fun CompactFullscreenAiChip(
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
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Icon(
        imageVector = if (aiOn) Icons.Filled.GraphicEq else Icons.Filled.MusicNote,
        contentDescription = null,
        tint = if (aiOn) AcousticEmeraldDark else Color.White,
        modifier = Modifier.size(15.dp),
      )
      Text(
        text = if (aiOn) "بدون موسيقى (AI)" else "الصوت الأصلي",
        style = MaterialTheme.typography.labelMedium,
        color = if (aiOn) AcousticEmeraldDark else Color.White,
      )
    }
  }
}

/**
 * Floating Mini-Player anchored above the system navigation bar when browsing Home/Subscriptions/Search,
 * keeping AI separated audio playing smoothly like the official YouTube app.
 */
@Composable
fun HybridMiniPlayerBar(
  snapshot: PlaybackUiSnapshot,
  isLoading: Boolean,
  onTogglePlayPause: () -> Unit,
  onExpand: () -> Unit,
  onClose: () -> Unit,
) {
  val bundle = snapshot.currentBundle
  val isAi = snapshot.audioMode == AudioMode.AI_VOCALS

  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .navigationBarsPadding()
      .padding(horizontal = 10.dp, vertical = 6.dp)
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onExpand)
      .testTag("hybrid_mini_player_bar"),
    shape = RoundedCornerShape(16.dp),
    color = ObsidianSurfaceElevated,
    border = BorderStroke(
      width = 1.dp,
      color = if (isAi) AcousticEmerald.copy(alpha = 0.7f) else ObsidianBorder,
    ),
    tonalElevation = 8.dp,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
        modifier = Modifier
          .size(width = 64.dp, height = 40.dp)
          .clip(RoundedCornerShape(8.dp))
          .background(ObsidianSurface),
        contentAlignment = Alignment.Center,
      ) {
        if (bundle != null && bundle.thumbnailUrl.isNotBlank()) {
          AsyncImage(
            model = bundle.thumbnailUrl,
            contentDescription = bundle.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else if (isLoading) {
          CircularProgressIndicator(
            color = AcousticEmerald,
            strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = bundle?.title ?: "جاري تجهيز الفيديو…",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = if (isAi) {
            "بدون موسيقى (AI) · ${bundle?.uploaderName.orEmpty()}"
          } else {
            bundle?.uploaderName ?: "الصوت الأصلي"
          },
          style = MaterialTheme.typography.bodySmall,
          color = if (isAi) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      IconButton(
        onClick = onTogglePlayPause,
        modifier = Modifier
          .size(44.dp)
          .testTag("mini_player_play_pause_button"),
      ) {
        Icon(
          imageVector = if (snapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
          contentDescription = stringResource(R.string.play_pause_desc),
          tint = AcousticEmerald,
        )
      }

      IconButton(
        onClick = onClose,
        modifier = Modifier
          .size(44.dp)
          .testTag("mini_player_close_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = stringResource(R.string.close_mini_player_desc),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualitySelectionBottomSheet(
  options: List<VideoQualityOption>,
  selectedUrl: String?,
  onSelect: (VideoQualityOption) -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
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
        val selected = opt.url == selectedUrl
        Surface(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable {
              onSelect(opt)
              onDismiss()
            },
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
                text = opt.label,
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) AcousticEmerald else MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = if (opt.isVideoOnly) "مسار فيديو H.264 صامت (مزامنة مع الصوت)" else "مسار مدمج",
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
    }
  }
}
