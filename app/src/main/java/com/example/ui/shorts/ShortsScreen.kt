package com.example.ui.shorts

import android.content.Intent
import android.os.Build
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.AppSettings
import com.example.data.CloudVocalState
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.player.AudioMode
import com.example.ui.components.ManualVisualOverride
import com.example.ui.components.VideoVisualShieldEffect
import com.example.ui.components.VideoVisualShieldVeil
import com.example.ui.components.VisualShieldThumbnail
import com.example.vision.ShieldTriggerReason
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun ShortsScreen(
  viewModel: ShortsViewModel,
  showBackButton: Boolean = false,
  onNavigateBack: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val feed by viewModel.feed.collectAsStateWithLifecycle()
  val isFeedLoading by viewModel.isFeedLoading.collectAsStateWithLifecycle()
  val feedError by viewModel.feedError.collectAsStateWithLifecycle()
  val activeIndex by viewModel.activeIndex.collectAsStateWithLifecycle()
  val activeItemState by viewModel.activeItemState.collectAsStateWithLifecycle()
  val playbackSnapshot by viewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val cloudVocalState by viewModel.cloudVocalState.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()

  var showQualitySheet by remember { mutableStateOf(false) }

  DisposableEffect(Unit) {
    onDispose {
      viewModel.onLeaveShorts()
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Color.Black)
      .testTag("shorts_screen_root"),
  ) {
    when {
      isFeedLoading && feed.isEmpty() -> {
        Column(
          modifier = Modifier.align(Alignment.Center),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          CircularProgressIndicator(color = AcousticEmerald)
          Spacer(modifier = Modifier.height(14.dp))
          Text(
            text = "جاري تحميل مقاطع الريلز...",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
          )
        }
      }

      feedError != null && feed.isEmpty() -> {
        Column(
          modifier = Modifier
            .align(Alignment.Center)
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = StudioCoral,
            modifier = Modifier.size(44.dp),
          )
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = feedError ?: stringResource(R.string.shorts_empty_title),
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(16.dp))
          Button(
            onClick = { viewModel.bootstrapFeed() },
            colors = ButtonDefaults.buttonColors(
              containerColor = AcousticEmerald,
              contentColor = AcousticEmeraldDark,
            ),
            modifier = Modifier.testTag("shorts_retry_feed_button"),
          ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.shorts_retry), fontWeight = FontWeight.Bold)
          }
        }
      }

      feed.isNotEmpty() -> {
        val pagerState = rememberPagerState(
          initialPage = activeIndex.coerceIn(0, (feed.size - 1).coerceAtLeast(0)),
          pageCount = { feed.size },
        )

        LaunchedEffect(pagerState.settledPage, feed.size) {
          viewModel.onPageSettled(pagerState.settledPage)
        }

        VerticalPager(
          state = pagerState,
          beyondViewportPageCount = 1,
          modifier = Modifier
            .fillMaxSize()
            .testTag("shorts_vertical_pager"),
        ) { page ->
          val item = feed[page]
          val isCurrentPage = page == pagerState.currentPage

          ShortsPageItem(
            item = item,
            isActivePage = isCurrentPage,
            viewModel = viewModel,
            settings = settings,
            activeItemState = if (isCurrentPage) activeItemState else ShortsItemLoadState.Loading,
            playbackSnapshot = playbackSnapshot,
            cloudVocalState = cloudVocalState,
            onOpenQualitySheet = { showQualitySheet = true },
            onShare = {
              val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, item.title)
                putExtra(
                  Intent.EXTRA_TEXT,
                  "${item.title}\nhttps://www.youtube.com/shorts/${item.videoId}",
                )
              }
              runCatching {
                context.startActivity(Intent.createChooser(shareIntent, "مشاركة المقطع"))
              }
            },
          )
        }
      }
    }

    // Floating top bar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(horizontal = 12.dp, vertical = 10.dp)
        .align(Alignment.TopCenter),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (showBackButton) {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.48f))
              .testTag("shorts_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.back_content_desc),
              tint = Color.White,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
        }
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = Color.Black.copy(alpha = 0.45f),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.GraphicEq,
              contentDescription = null,
              tint = AcousticEmerald,
              modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.shorts_title),
              style = MaterialTheme.typography.labelLarge,
              color = Color.White,
              fontWeight = FontWeight.Bold,
            )
          }
        }
      }
    }
  }

  val activeBundle = (activeItemState as? ShortsItemLoadState.Ready)?.bundle
  if (showQualitySheet && activeBundle != null) {
    ShortsQualitySheet(
      options = activeBundle.videoOptions,
      selected = playbackSnapshot.selectedVideoQuality ?: activeBundle.selectedVideo,
      onSelect = { opt ->
        viewModel.selectVideoQuality(opt)
        showQualitySheet = false
      },
      onDismiss = { showQualitySheet = false },
    )
  }
}

@OptIn(UnstableApi::class)
@Composable
private fun ShortsPageItem(
  item: VideoSearchResult,
  isActivePage: Boolean,
  viewModel: ShortsViewModel,
  settings: AppSettings,
  activeItemState: ShortsItemLoadState,
  playbackSnapshot: com.example.player.PlaybackUiSnapshot,
  cloudVocalState: CloudVocalState,
  onOpenQualitySheet: () -> Unit,
  onShare: () -> Unit,
) {
  var showCenterPlayIcon by remember { mutableStateOf(false) }
  var playerViewRef by remember(item.videoId) { mutableStateOf<PlayerView?>(null) }
  var manualVisualOverride by remember(item.videoId) { mutableStateOf(ManualVisualOverride.AUTO) }
  var isVisualShieldActive by remember(item.videoId) { mutableStateOf(false) }
  var shieldTriggerReason by remember(item.videoId) { mutableStateOf(ShieldTriggerReason.NONE) }

  val isChannelWhitelisted = settings.isChannelWhitelisted(item.uploaderName)

  LaunchedEffect(showCenterPlayIcon) {
    if (showCenterPlayIcon) {
      delay(650L)
      showCenterPlayIcon = false
    }
  }

  val isAiMode = playbackSnapshot.audioMode == AudioMode.AI_VOCALS
  val isVideoReadyOnThisItem = isActivePage &&
    activeItemState is ShortsItemLoadState.Ready &&
    playbackSnapshot.currentBundle?.videoId == item.videoId

  // Attach Real-Time 250ms TextureView Dual-Model HaramBlur Shield on the active Short
  if (isActivePage) {
    VideoVisualShieldEffect(
      playerViewRef = playerViewRef,
      isPlaying = playbackSnapshot.isPlaying && isVideoReadyOnThisItem,
      mode = settings.visualShieldMode,
      strictness = settings.visualShieldStrictness,
      isChannelWhitelisted = isChannelWhitelisted,
      manualOverride = manualVisualOverride,
      engine = viewModel.visualShieldEngine,
      videoKey = item.videoId,
      onShieldActiveChanged = { isVisualShieldActive = it },
      onTriggerReasonChanged = { shieldTriggerReason = it },
    )
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
      ) {
        if (isActivePage) {
          viewModel.togglePlayPause()
          showCenterPlayIcon = true
        }
      },
  ) {
    // 1. Blur-First Background thumbnail placeholder (prevents flash while swiping/preparing)
    VisualShieldThumbnail(
      imageUrl = item.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg" },
      contentDescription = item.title,
      engine = viewModel.visualShieldEngine,
      mode = settings.visualShieldMode,
      strictness = settings.visualShieldStrictness,
      channelWhitelisted = isChannelWhitelisted,
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )

    // 2. Single live TextureView PlayerView ONLY on the active page with RESIZE_MODE_ZOOM
    if (isActivePage) {
      AndroidView(
        factory = { ctx ->
          val pv = LayoutInflater.from(ctx)
            .inflate(R.layout.view_safaa_player, null, false) as PlayerView
          pv.apply {
            useController = false
            keepScreenOn = true
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            player = viewModel.playbackController.player
          }.also { playerViewRef = it }
        },
        update = { pv ->
          if (playerViewRef !== pv) playerViewRef = pv
          pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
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
          .testTag("shorts_texture_player_view"),
      )

      // Real-Time Visual Shield Veil over Shorts video (audio continues uninterrupted)
      VideoVisualShieldVeil(
        visible = isVisualShieldActive && isVideoReadyOnThisItem,
        isManualBlur = manualVisualOverride == ManualVisualOverride.FORCE_BLUR,
        triggerReason = shieldTriggerReason,
        onTemporaryReveal = { manualVisualOverride = ManualVisualOverride.FORCE_SHOW },
        modifier = Modifier.fillMaxSize(),
      )
    }

    // 3. Bottom gradient scrim for readable Arabic metadata
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(270.dp)
        .align(Alignment.BottomCenter)
        .background(
          Brush.verticalGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f)),
          )
        ),
    )

    // 4. Center Cloud AI / Extraction / Fallback / Error overlay
    if (isActivePage) {
      ShortsStatusOverlay(
        activeItemState = activeItemState,
        cloudVocalState = cloudVocalState,
        isAiMode = isAiMode,
        isBuffering = playbackSnapshot.isBuffering && isVideoReadyOnThisItem,
        onPlayOriginalNow = { viewModel.setAudioMode(AudioMode.ORIGINAL) },
        onRetryShort = { viewModel.retryCurrentShort() },
        onRetryCloudAi = { viewModel.retryCloudVocalSeparation() },
        onConfirmFallbackUpload = { viewModel.confirmLargeFallbackUpload() },
        modifier = Modifier.align(Alignment.Center),
      )
    }

    // 5. Transient Play/Pause center tap feedback
    AnimatedVisibility(
      visible = showCenterPlayIcon,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.Center),
    ) {
      Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.6f),
        modifier = Modifier.size(68.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = if (playbackSnapshot.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = stringResource(R.string.play_pause_desc),
            tint = Color.White,
            modifier = Modifier.size(36.dp),
          )
        }
      }
    }

    // 6. Authentic YouTube Shorts vertical action rail (end side)
    Column(
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .padding(end = 12.dp, bottom = 26.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // Glowing Safaa AI / Original quick toggle
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          onClick = {
            viewModel.setAudioMode(if (isAiMode) AudioMode.ORIGINAL else AudioMode.AI_VOCALS)
          },
          shape = CircleShape,
          color = if (isAiMode) AcousticEmerald else Color.Black.copy(alpha = 0.56f),
          border = BorderStroke(
            width = if (isAiMode) 2.dp else 1.dp,
            color = if (isAiMode) Color.White.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.3f),
          ),
          modifier = Modifier
            .size(52.dp)
            .testTag("shorts_ai_toggle_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isAiMode) Icons.Filled.GraphicEq else Icons.Filled.MusicNote,
              contentDescription = stringResource(R.string.mode_ai_vocals),
              tint = if (isAiMode) AcousticEmeraldDark else Color.White,
              modifier = Modifier.size(26.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = if (isAiMode) "صفاء AI" else "أصلي",
          color = if (isAiMode) AcousticEmerald else Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
      }

      // Quick-Touch Visual Shield Eye button (manual blur / reveal — harmonized dark theme)
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val eyeScheme = MaterialTheme.colorScheme
        Surface(
          onClick = { manualVisualOverride = manualVisualOverride.next(isVisualShieldActive) },
          shape = CircleShape,
          color = if (isVisualShieldActive) {
            eyeScheme.primary
          } else {
            eyeScheme.surface.copy(alpha = 0.82f)
          },
          border = BorderStroke(
            width = 1.dp,
            color = if (isVisualShieldActive) {
              eyeScheme.primary
            } else {
              eyeScheme.outline.copy(alpha = 0.75f)
            },
          ),
          modifier = Modifier
            .size(48.dp)
            .testTag("shorts_visual_eye_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isVisualShieldActive) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
              contentDescription = stringResource(R.string.visual_shield_manual_toggle_desc),
              tint = if (isVisualShieldActive) eyeScheme.onPrimary else eyeScheme.onSurface,
              modifier = Modifier.size(22.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = if (isVisualShieldActive) "مموه" else "تمويه",
          color = if (isVisualShieldActive) eyeScheme.primary else eyeScheme.onSurface,
          fontSize = 11.sp,
          fontWeight = FontWeight.Medium,
        )
      }

      // Quality selector
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          onClick = onOpenQualitySheet,
          shape = CircleShape,
          color = Color.Black.copy(alpha = 0.52f),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
          modifier = Modifier
            .size(48.dp)
            .testTag("shorts_quality_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Filled.HighQuality,
              contentDescription = stringResource(R.string.video_quality_title),
              tint = Color.White,
              modifier = Modifier.size(24.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = playbackSnapshot.selectedVideoQuality?.label ?: "HD",
          color = Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.Medium,
        )
      }

      // Share action
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          onClick = onShare,
          shape = CircleShape,
          color = Color.Black.copy(alpha = 0.52f),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
          modifier = Modifier
            .size(48.dp)
            .testTag("shorts_share_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Filled.Share,
              contentDescription = stringResource(R.string.share_video_action),
              tint = Color.White,
              modifier = Modifier.size(22.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = stringResource(R.string.share_video_action),
          color = Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.Medium,
        )
      }
    }

    // 7. Bottom channel name + Direct Whitelist Channel Pill + title + audio badge
    Column(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .fillMaxWidth()
        .padding(start = 16.dp, end = 82.dp, bottom = 22.dp),
    ) {
      if (item.uploaderName.isNotBlank()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(
            modifier = Modifier
              .size(28.dp)
              .clip(CircleShape)
              .background(AcousticEmerald.copy(alpha = 0.22f)),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = item.uploaderName.firstOrNull()?.toString() ?: "ص",
              color = AcousticEmerald,
              fontWeight = FontWeight.Bold,
              fontSize = 13.sp,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "@${item.uploaderName}",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Surface(
            onClick = { viewModel.toggleWhitelistChannel(item.uploaderName) },
            shape = RoundedCornerShape(999.dp),
            color = if (isChannelWhitelisted) AcousticEmerald.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.16f),
            border = if (isChannelWhitelisted) BorderStroke(1.dp, AcousticEmerald) else null,
            modifier = Modifier.testTag("shorts_whitelist_channel_button"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = if (isChannelWhitelisted) AcousticEmerald else Color.White,
                modifier = Modifier.size(13.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (isChannelWhitelisted) "موثوقة ✓" else "توثيق",
                color = if (isChannelWhitelisted) AcousticEmerald else Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
        Spacer(modifier = Modifier.height(6.dp))
      }

      Text(
        text = item.title,
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White.copy(alpha = 0.94f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )

      Spacer(modifier = Modifier.height(8.dp))

      Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (isAiMode) AcousticEmerald.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.14f),
      ) {
        Text(
          text = when {
            !isAiMode -> "♪ الصوت الأصلي"
            cloudVocalState is CloudVocalState.Ready && cloudVocalState.fromCache -> "✨ صفاء AI · تشغيل فوري من الكاش"
            cloudVocalState is CloudVocalState.Ready -> "✨ صفاء AI · بدون موسيقى"
            else -> "✨ صفاء AI · عزل سحابي نشط"
          },
          color = if (isAiMode) AcousticEmerald else Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }

    // 8. Thin Shorts progress bar along very bottom edge
    if (isVideoReadyOnThisItem && playbackSnapshot.durationMs > 0L) {
      val progress = (playbackSnapshot.currentPositionMs.toFloat() / playbackSnapshot.durationMs.toFloat())
        .coerceIn(0f, 1f)
      LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
          .fillMaxWidth()
          .height(2.5.dp)
          .align(Alignment.BottomCenter),
        color = AcousticEmerald,
        trackColor = Color.White.copy(alpha = 0.2f),
      )
    }
  }
}

@Composable
private fun ShortsStatusOverlay(
  activeItemState: ShortsItemLoadState,
  cloudVocalState: CloudVocalState,
  isAiMode: Boolean,
  isBuffering: Boolean,
  onPlayOriginalNow: () -> Unit,
  onRetryShort: () -> Unit,
  onRetryCloudAi: () -> Unit,
  onConfirmFallbackUpload: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when {
    activeItemState is ShortsItemLoadState.Error -> {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, StudioCoral.copy(alpha = 0.5f)),
        modifier = modifier
          .padding(horizontal = 28.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(Icons.Filled.Warning, contentDescription = null, tint = StudioCoral)
          Spacer(modifier = Modifier.height(8.dp))
          Text(
            text = activeItemState.message,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(10.dp))
          Button(
            onClick = onRetryShort,
            colors = ButtonDefaults.buttonColors(
              containerColor = AcousticEmerald,
              contentColor = AcousticEmeraldDark,
            ),
          ) {
            Text(stringResource(R.string.shorts_retry), fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    isAiMode && cloudVocalState is CloudVocalState.FallbackUploadRequired -> {
      val colorScheme = MaterialTheme.colorScheme
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colorScheme.tertiary.copy(alpha = 0.55f)),
        modifier = modifier
          .padding(horizontal = 24.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = cloudVocalState.message,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(12.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = onConfirmFallbackUpload,
              colors = ButtonDefaults.buttonColors(
                containerColor = colorScheme.primary,
                contentColor = colorScheme.onPrimary,
              ),
            ) {
              Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("رفع (~${cloudVocalState.estimatedSizeMb} MB)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
              onClick = onPlayOriginalNow,
              border = BorderStroke(1.dp, colorScheme.outline),
            ) {
              Text("الصوت الأصلي", color = colorScheme.onSurface, fontSize = 12.sp)
            }
          }
        }
      }
    }

    isAiMode && (
      cloudVocalState is CloudVocalState.CheckingCache ||
        cloudVocalState is CloudVocalState.ServerProcessing ||
        cloudVocalState is CloudVocalState.QueuedLongVideo ||
        cloudVocalState is CloudVocalState.FallbackUploading
      ) -> {
      val colorScheme = MaterialTheme.colorScheme
      val statusText = when (cloudVocalState) {
        is CloudVocalState.CheckingCache -> cloudVocalState.message
        is CloudVocalState.ServerProcessing -> cloudVocalState.message
        is CloudVocalState.QueuedLongVideo -> cloudVocalState.message
        is CloudVocalState.FallbackUploading -> cloudVocalState.message
        else -> ""
      }
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = colorScheme.surface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
        modifier = modifier
          .padding(horizontal = 28.dp)
          .fillMaxWidth()
          .testTag("shorts_cloud_status_card"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
          )
          Spacer(modifier = Modifier.height(10.dp))
          if (cloudVocalState is CloudVocalState.FallbackUploading) {
            LinearProgressIndicator(
              progress = { (cloudVocalState.progressPercent / 100f).coerceIn(0f, 1f) },
              modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
              color = colorScheme.primary,
              trackColor = colorScheme.surfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = "${cloudVocalState.progressPercent}%",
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
          Spacer(modifier = Modifier.height(12.dp))
          OutlinedButton(
            onClick = onPlayOriginalNow,
            border = BorderStroke(1.dp, colorScheme.outline),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.testTag("shorts_play_original_now_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.MusicNote,
              contentDescription = null,
              tint = colorScheme.onSurface,
              modifier = Modifier.size(16.dp),
            )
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

    isAiMode && cloudVocalState is CloudVocalState.Error -> {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, StudioCoral.copy(alpha = 0.5f)),
        modifier = modifier
          .padding(horizontal = 24.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = cloudVocalState.message,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(10.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = onPlayOriginalNow,
              colors = ButtonDefaults.buttonColors(
                containerColor = AcousticEmerald,
                contentColor = AcousticEmeraldDark,
              ),
            ) {
              Text(stringResource(R.string.play_original_now), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
              onClick = onRetryCloudAi,
              border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
            ) {
              Text(stringResource(R.string.shorts_retry), color = Color.White, fontSize = 12.sp)
            }
          }
        }
      }
    }

    activeItemState is ShortsItemLoadState.Loading || isBuffering -> {
      CircularProgressIndicator(
        color = AcousticEmerald,
        strokeWidth = 3.dp,
        modifier = modifier.size(40.dp),
      )
    }
  }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShortsQualitySheet(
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
        val isChosen = option.url == selected.url
        Surface(
          onClick = { onSelect(option) },
          shape = RoundedCornerShape(12.dp),
          color = if (isChosen) AcousticEmerald.copy(alpha = 0.16f) else ObsidianSurfaceElevated,
          border = BorderStroke(1.dp, if (isChosen) AcousticEmerald else ObsidianBorder),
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
              color = if (isChosen) AcousticEmerald else TextPrimary,
              fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Medium,
            )
            Text(
              text = if (isChosen) "مفعّلة" else option.codec.take(12),
              color = if (isChosen) AcousticEmerald else TextSecondary,
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(24.dp))
    }
  }
}
