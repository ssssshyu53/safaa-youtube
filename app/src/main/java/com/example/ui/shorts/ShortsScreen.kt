package com.example.ui.shorts

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.material.icons.filled.Download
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.AppSettings
import com.example.data.AudioSeparationEngine
import com.example.data.CloudVocalState
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.data.VisualShieldMode
import com.example.download.DownloadStatus
import com.example.download.SafaaDownloadManager
import com.example.player.AudioMode
import com.example.player.OnDeviceVocalState
import com.example.player.PlaybackUiSnapshot
import com.example.ui.components.ManualVisualOverride
import com.example.ui.components.SafaaVideoViewport
import com.example.ui.components.VideoVisualShieldEffect
import com.example.ui.components.VideoVisualShieldVeil
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.downloads.DownloadOptionsSheet
import com.example.ui.downloads.DownloadsManagerSheet
import com.example.vision.ShieldTriggerReason
import com.example.vision.modesty.ModelStoreState
import com.example.vision.modesty.VerifiedModelStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(UnstableApi::class)
@Composable
fun ShortsScreen(
  viewModel: ShortsViewModel,
  downloadManager: SafaaDownloadManager? = null,
  showBackButton: Boolean = false,
  onNavigateBack: () -> Unit = {},
  onOpenChannel: (channelUrl: String, channelName: String) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val colors = MaterialTheme.colorScheme
  val feed by viewModel.feed.collectAsStateWithLifecycle()
  val isFeedLoading by viewModel.isFeedLoading.collectAsStateWithLifecycle()
  val feedError by viewModel.feedError.collectAsStateWithLifecycle()
  val activeIndex by viewModel.activeIndex.collectAsStateWithLifecycle()
  val activeItemState by viewModel.activeItemState.collectAsStateWithLifecycle()
  val playbackSnapshot by viewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val cloudVocalState by viewModel.cloudVocalState.collectAsStateWithLifecycle()
  val onDeviceVocalState by viewModel.onDeviceVocalState.collectAsStateWithLifecycle()
  val modestyModelState by viewModel.modestyModelState.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()

  var showQualitySheet by remember { mutableStateOf(false) }
  var showDownloadSheet by remember { mutableStateOf(false) }
  var showDownloadsManagerSheet by remember { mutableStateOf(false) }
  val emptyDownloadsFlow = remember { MutableStateFlow(emptyList<com.example.download.SafaaDownloadTask>()) }
  val downloadTasks by (downloadManager?.tasksFlow ?: emptyDownloadsFlow).collectAsStateWithLifecycle()
  val activeDownloadTasks = remember(downloadTasks) {
    downloadTasks.filter {
      it.status == DownloadStatus.QUEUED ||
        it.status == DownloadStatus.DOWNLOADING ||
        it.status == DownloadStatus.SEPARATING_MUSIC ||
        it.status == DownloadStatus.MUXING
    }
  }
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
          CircularProgressIndicator(color = colors.primary)
          Spacer(modifier = Modifier.height(14.dp))
          Text(
            text = "جاري تحميل مقاطع الريلز...",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.8f),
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
            tint = colors.error,
            modifier = Modifier.size(44.dp),
          )
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = feedError ?: stringResource(R.string.shorts_empty_title),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(16.dp))
          Button(
            onClick = { viewModel.bootstrapFeed() },
            colors = ButtonDefaults.buttonColors(
              containerColor = colors.primary,
              contentColor = colors.onPrimary,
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
            onDeviceVocalState = onDeviceVocalState,
            modestyModelState = modestyModelState,
            onOpenQualitySheet = { showQualitySheet = true },
            onOpenDownloadSheet = if (downloadManager != null) ({ showDownloadSheet = true }) else null,
            onOpenChannel = {
              val url = ((activeItemState as? ShortsItemLoadState.Ready)?.bundle?.channelUrl ?: item.channelUrl)
              onOpenChannel(url, item.uploaderName)
            },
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
              tint = colors.primary,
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

      if (downloadTasks.isNotEmpty() && downloadManager != null) {
        val activeTask = activeDownloadTasks.firstOrNull()
        Surface(
          onClick = { showDownloadsManagerSheet = true },
          shape = RoundedCornerShape(999.dp),
          color = if (activeTask != null) colors.primary.copy(alpha = 0.9f) else Color.Black.copy(alpha = 0.52f),
          border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.7f)),
          modifier = Modifier.testTag("shorts_downloads_manager_pill"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.Download,
              contentDescription = "التحميلات",
              tint = if (activeTask != null) colors.onPrimary else Color.White,
              modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
              text = if (activeTask != null) {
                "جاري التحميل ${activeTask.progressPercent}%"
              } else {
                "التحميلات (${downloadTasks.size})"
              },
              color = if (activeTask != null) colors.onPrimary else Color.White,
              fontSize = 11.sp,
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

  if (showDownloadSheet && activeBundle != null && downloadManager != null) {
    DownloadOptionsSheet(
      bundle = activeBundle,
      initialRemoveMusic = playbackSnapshot.audioMode == AudioMode.AI_VOCALS,
      onStartDownload = { chosenVideo, chosenAudio, audioOnly, removeMusic ->
        requestNotificationPermissionIfNeeded()
        downloadManager.enqueueDownload(
          bundle = activeBundle,
          selectedVideo = chosenVideo,
          selectedAudio = chosenAudio,
          audioOnly = audioOnly,
          removeMusic = removeMusic,
        )
        showDownloadsManagerSheet = true
        android.widget.Toast.makeText(
          context,
          if (removeMusic) "بدأ التحميل وعزل الموسيقى في الخلفية..." else "بدأ التحميل...",
          android.widget.Toast.LENGTH_SHORT,
        ).show()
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
}

@OptIn(UnstableApi::class)
@Composable
private fun ShortsPageItem(
  item: VideoSearchResult,
  isActivePage: Boolean,
  viewModel: ShortsViewModel,
  settings: AppSettings,
  activeItemState: ShortsItemLoadState,
  playbackSnapshot: PlaybackUiSnapshot,
  cloudVocalState: CloudVocalState,
  onDeviceVocalState: OnDeviceVocalState,
  modestyModelState: ModelStoreState,
  onOpenQualitySheet: () -> Unit,
  onOpenDownloadSheet: (() -> Unit)? = null,
  onOpenChannel: () -> Unit = {},
  onShare: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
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
  val activeEngine = playbackSnapshot.audioEngine
  val isVideoReadyOnThisItem = isActivePage &&
    activeItemState is ShortsItemLoadState.Ready &&
    playbackSnapshot.currentBundle?.videoId == item.videoId

  val useSawnCensorSurface = isVideoReadyOnThisItem &&
    playbackSnapshot.hasDashModestyAnalysis &&
    modestyModelState.status == VerifiedModelStore.Status.READY &&
    settings.visualShieldMode != VisualShieldMode.MANUAL_ONLY &&
    !isChannelWhitelisted &&
    manualVisualOverride != ManualVisualOverride.FORCE_SHOW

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
      disabledBySawnSurface = useSawnCensorSurface,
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
    // 1. Surgical / Blur-First Background thumbnail placeholder
    VisualShieldThumbnail(
      imageUrl = item.thumbnailUrl.ifBlank { "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg" },
      contentDescription = item.title,
      engine = viewModel.visualShieldEngine,
      mode = settings.visualShieldMode,
      strictness = settings.visualShieldStrictness,
      coverStyle = settings.visualShieldCoverStyle,
      nsfwEnabled = settings.modestyNsfwEnabled,
      channelWhitelisted = isChannelWhitelisted,
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )

    // 2. Active Shorts viewport (Sawn EGL Surgical Censor OR Fallback TextureView)
    if (isActivePage) {
      SafaaVideoViewport(
        playbackController = viewModel.playbackController,
        useSawnCensorSurface = useSawnCensorSurface,
        videoWidth = playbackSnapshot.videoWidth,
        videoHeight = playbackSnapshot.videoHeight,
        fillCropMode = true,
        onPlayerViewChanged = { pv -> playerViewRef = pv },
        modifier = Modifier.fillMaxSize(),
      )

      val showFullVeil = isVideoReadyOnThisItem && (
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
    }

    // 3. Bottom gradient scrim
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

    // 4. Center On-Device / Cloud AI / Extraction / Error overlay
    if (isActivePage) {
      ShortsStatusOverlay(
        activeItemState = activeItemState,
        cloudVocalState = cloudVocalState,
        onDeviceVocalState = onDeviceVocalState,
        activeEngine = activeEngine,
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

    // 6. Shorts vertical action rail
    Column(
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .padding(end = 12.dp, bottom = 26.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          onClick = {
            viewModel.setAudioMode(if (isAiMode) AudioMode.ORIGINAL else AudioMode.AI_VOCALS)
          },
          shape = CircleShape,
          color = if (isAiMode) colors.primary else Color.Black.copy(alpha = 0.56f),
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
              tint = if (isAiMode) colors.onPrimary else Color.White,
              modifier = Modifier.size(26.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = if (isAiMode) "بدون موسيقى" else "أصلي",
          color = if (isAiMode) colors.primary else Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
      }

      val isProtectedNow = useSawnCensorSurface || isVisualShieldActive || manualVisualOverride == ManualVisualOverride.FORCE_BLUR
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          onClick = { manualVisualOverride = manualVisualOverride.next(isProtectedNow) },
          shape = CircleShape,
          color = if (isProtectedNow) colors.primary else colors.surface.copy(alpha = 0.84f),
          border = BorderStroke(
            width = 1.dp,
            color = if (isProtectedNow) colors.primary else colors.outline.copy(alpha = 0.75f),
          ),
          modifier = Modifier
            .size(48.dp)
            .testTag("shorts_visual_eye_button"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isProtectedNow) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
              contentDescription = stringResource(R.string.visual_shield_manual_toggle_desc),
              tint = if (isProtectedNow) colors.onPrimary else colors.onSurface,
              modifier = Modifier.size(22.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = if (isProtectedNow) "مموه" else "تمويه",
          color = if (isProtectedNow) colors.primary else Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.Medium,
        )
      }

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

      if (onOpenDownloadSheet != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Surface(
            onClick = onOpenDownloadSheet,
            shape = CircleShape,
            color = colors.primary.copy(alpha = 0.28f),
            border = BorderStroke(1.dp, colors.primary),
            modifier = Modifier
              .size(48.dp)
              .testTag("shorts_download_button"),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Filled.Download,
                contentDescription = "تحميل",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
              )
            }
          }
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "تحميل",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
          )
        }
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
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
              .weight(1f, fill = false)
              .clip(RoundedCornerShape(8.dp))
              .clickable(onClick = onOpenChannel)
              .padding(vertical = 2.dp),
          ) {
            Box(
              modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.22f)),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = item.uploaderName.firstOrNull()?.toString() ?: "ص",
                color = colors.primary,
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
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          Surface(
            onClick = { viewModel.toggleWhitelistChannel(item.uploaderName) },
            shape = RoundedCornerShape(999.dp),
            color = if (isChannelWhitelisted) colors.primary.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.16f),
            border = if (isChannelWhitelisted) BorderStroke(1.dp, colors.primary) else null,
            modifier = Modifier.testTag("shorts_whitelist_channel_button"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = if (isChannelWhitelisted) colors.primary else Color.White,
                modifier = Modifier.size(13.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (isChannelWhitelisted) "موثوقة ✓" else "توثيق",
                color = if (isChannelWhitelisted) colors.primary else Color.White,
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
        color = if (isAiMode) colors.primary.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.14f),
      ) {
        Text(
          text = when {
            !isAiMode -> "♪ الصوت الأصلي"
            activeEngine == AudioSeparationEngine.ON_DEVICE -> "✨ عزل موسيقى فوري نشط"
            cloudVocalState is CloudVocalState.Ready && cloudVocalState.fromCache -> "✨ بدون موسيقى · جاهز فوراً"
            cloudVocalState is CloudVocalState.Ready -> "✨ بدون موسيقى"
            else -> "✨ جاري عزل الموسيقى..."
          },
          color = if (isAiMode) colors.primary else Color.White,
          fontSize = 11.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }

    // 8. Thin Shorts progress bar along bottom edge
    if (isVideoReadyOnThisItem && playbackSnapshot.durationMs > 0L) {
      val progress = (playbackSnapshot.currentPositionMs.toFloat() / playbackSnapshot.durationMs.toFloat())
        .coerceIn(0f, 1f)
      LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
          .fillMaxWidth()
          .height(2.5.dp)
          .align(Alignment.BottomCenter),
        color = colors.primary,
        trackColor = Color.White.copy(alpha = 0.2f),
      )
    }
  }
}

@Composable
private fun ShortsStatusOverlay(
  activeItemState: ShortsItemLoadState,
  cloudVocalState: CloudVocalState,
  onDeviceVocalState: OnDeviceVocalState,
  activeEngine: AudioSeparationEngine,
  isAiMode: Boolean,
  isBuffering: Boolean,
  onPlayOriginalNow: () -> Unit,
  onRetryShort: () -> Unit,
  onRetryCloudAi: () -> Unit,
  onConfirmFallbackUpload: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val isCloudEngine = activeEngine == AudioSeparationEngine.CLOUD_HLS
  val isOnDeviceEngine = activeEngine == AudioSeparationEngine.ON_DEVICE

  when {
    activeItemState is ShortsItemLoadState.Error -> {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
        modifier = modifier
          .padding(horizontal = 28.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(Icons.Filled.Warning, contentDescription = null, tint = colors.error)
          Spacer(modifier = Modifier.height(8.dp))
          Text(
            text = activeItemState.message,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(10.dp))
          Button(
            onClick = onRetryShort,
            colors = ButtonDefaults.buttonColors(
              containerColor = colors.primary,
              contentColor = colors.onPrimary,
            ),
          ) {
            Text(stringResource(R.string.shorts_retry), fontWeight = FontWeight.Bold)
          }
        }
      }
    }

    isAiMode && isOnDeviceEngine && (
      onDeviceVocalState is OnDeviceVocalState.DownloadingModels ||
        onDeviceVocalState is OnDeviceVocalState.PreparingAudio
      ) -> {
      val msg = when (onDeviceVocalState) {
        is OnDeviceVocalState.DownloadingModels ->
          "جاري تحميل نماذج عزل الموسيقى (${onDeviceVocalState.progressPercent}%)..."
        is OnDeviceVocalState.PreparingAudio ->
          "جاري عزل الموسيقى فورياً على جهازك..."
        else -> ""
      }
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
        modifier = modifier
          .padding(horizontal = 28.dp)
          .fillMaxWidth()
          .testTag("shorts_ondevice_status_card"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = msg,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
          )
          Spacer(modifier = Modifier.height(10.dp))
          if (onDeviceVocalState is OnDeviceVocalState.DownloadingModels) {
            LinearProgressIndicator(
              progress = { (onDeviceVocalState.progressPercent / 100f).coerceIn(0f, 1f) },
              modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
              color = colors.primary,
              trackColor = colors.surfaceVariant,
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
          Spacer(modifier = Modifier.height(12.dp))
          OutlinedButton(
            onClick = onPlayOriginalNow,
            border = BorderStroke(1.dp, colors.outline),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.testTag("shorts_play_original_now_button"),
          ) {
            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.play_original_now), color = colors.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }

    isAiMode && isOnDeviceEngine && onDeviceVocalState is OnDeviceVocalState.Error -> {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
        modifier = modifier
          .padding(horizontal = 24.dp)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = onDeviceVocalState.message,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(10.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = onPlayOriginalNow,
              colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
              ),
            ) {
              Text(stringResource(R.string.play_original_now), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
              onClick = onRetryCloudAi,
              border = BorderStroke(1.dp, colors.outline),
            ) {
              Text(stringResource(R.string.shorts_retry), color = colors.onSurface, fontSize = 12.sp)
            }
          }
        }
      }
    }

    isAiMode && isCloudEngine && cloudVocalState is CloudVocalState.FallbackUploadRequired -> {
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, colors.tertiary.copy(alpha = 0.55f)),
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
            color = colors.onSurface,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(12.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = onConfirmFallbackUpload,
              colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
              ),
            ) {
              Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("رفع (~${cloudVocalState.estimatedSizeMb} MB)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
              onClick = onPlayOriginalNow,
              border = BorderStroke(1.dp, colors.outline),
            ) {
              Text("الصوت الأصلي", color = colors.onSurface, fontSize = 12.sp)
            }
          }
        }
      }
    }

    isAiMode && isCloudEngine && (
      cloudVocalState is CloudVocalState.CheckingCache ||
        cloudVocalState is CloudVocalState.ServerProcessing ||
        cloudVocalState is CloudVocalState.QueuedLongVideo ||
        cloudVocalState is CloudVocalState.FallbackUploading
      ) -> {
      val statusText = when (cloudVocalState) {
        is CloudVocalState.CheckingCache -> cloudVocalState.message
        is CloudVocalState.ServerProcessing -> cloudVocalState.message
        is CloudVocalState.QueuedLongVideo -> cloudVocalState.message
        is CloudVocalState.FallbackUploading -> cloudVocalState.message
        else -> ""
      }
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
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
            color = colors.onSurface,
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
              color = colors.primary,
              trackColor = colors.surfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = "${cloudVocalState.progressPercent}%",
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
          Spacer(modifier = Modifier.height(12.dp))
          OutlinedButton(
            onClick = onPlayOriginalNow,
            border = BorderStroke(1.dp, colors.outline),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.testTag("shorts_play_original_now_button"),
          ) {
            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.play_original_now), color = colors.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }

    isAiMode && isCloudEngine && cloudVocalState is CloudVocalState.Error -> {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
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
            color = Color.White,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(10.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = onPlayOriginalNow,
              colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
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
        color = colors.primary,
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
  val colors = MaterialTheme.colorScheme
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = colors.surface,
    contentColor = colors.onSurface,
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
        color = colors.onSurface,
      )
      Spacer(modifier = Modifier.height(12.dp))
      options.forEach { option ->
        val isChosen = option.url == selected.url
        Surface(
          onClick = { onSelect(option) },
          shape = RoundedCornerShape(12.dp),
          color = if (isChosen) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant,
          border = BorderStroke(1.dp, if (isChosen) colors.primary else colors.outline),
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
              color = if (isChosen) colors.primary else colors.onSurface,
              fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Medium,
            )
            Text(
              text = if (isChosen) "مفعّلة" else option.codec.take(12),
              color = if (isChosen) colors.primary else colors.onSurfaceVariant,
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(24.dp))
    }
  }
}
