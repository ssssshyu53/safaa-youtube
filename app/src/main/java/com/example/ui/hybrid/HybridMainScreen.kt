package com.example.ui.hybrid

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.NewPipeRepository
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.web.HybridWebViewController
import com.example.web.YouTubeHybridWebView
import kotlinx.coroutines.launch

@Composable
fun HybridMainScreen(
  hybridViewModel: HybridViewModel,
  homeViewModel: HomeViewModel,
  isModelBundled: Boolean,
  modelPrecision: String,
  incomingExternalUrl: String?,
  onExternalUrlConsumed: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  val browseMode by hybridViewModel.browseMode.collectAsStateWithLifecycle()
  val presentation by hybridViewModel.presentation.collectAsStateWithLifecycle()
  val streamState by hybridViewModel.streamState.collectAsStateWithLifecycle()
  val snapshot by hybridViewModel.playbackSnapshot.collectAsStateWithLifecycle()
  val telemetry by hybridViewModel.separationTelemetry.collectAsStateWithLifecycle()
  val settings by hybridViewModel.settings.collectAsStateWithLifecycle()
  val webVocalIsolationEnabled by hybridViewModel.webVocalIsolationEnabled.collectAsStateWithLifecycle()

  val webViewController = remember { HybridWebViewController() }
  val snackbarHostState = remember { SnackbarHostState() }
  val clipboardManager = LocalClipboardManager.current
  val coroutineScope = rememberCoroutineScope()
  val context = LocalContext.current
  val activity = context as? Activity

  var showQualitySheet by remember { mutableStateOf(false) }

  val isFullscreen = presentation == PlayerPresentation.FULLSCREEN
  val isDocked = presentation == PlayerPresentation.DOCKED
  val isMini = presentation == PlayerPresentation.MINI
  val isWebFallback = presentation == PlayerPresentation.WEB_FALLBACK

  // Request POST_NOTIFICATIONS runtime permission on Android 13+ when a video starts playing
  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
    onResult = {},
  )
  LaunchedEffect(presentation) {
    if (presentation == PlayerPresentation.DOCKED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
      ) == PackageManager.PERMISSION_GRANTED
      if (!granted) {
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }

  // Handle incoming ACTION_VIEW / ACTION_SEND YouTube URLs immediately in Hybrid Dock
  LaunchedEffect(incomingExternalUrl) {
    if (!incomingExternalUrl.isNullOrBlank()) {
      hybridViewModel.setBrowseMode(BrowseMode.HYBRID_YOUTUBE)
      hybridViewModel.openVideoDirectly(
        urlOrId = incomingExternalUrl,
        syncWebViewWatch = { vid -> webViewController.loadWatchPage(vid) },
      )
      onExternalUrlConsumed()
    }
  }

  // Sync WebView playback ownership: kill WebView video when native ExoPlayer succeeds,
  // or seamlessly reveal ad-free WebView playback if YouTube blocked native extraction (403 / LOGIN_REQUIRED).
  LaunchedEffect(presentation, streamState) {
    when {
      streamState is HybridStreamState.Ready -> {
        webViewController.stopWebVideo((streamState as HybridStreamState.Ready).bundle.videoId)
      }
      presentation == PlayerPresentation.WEB_FALLBACK && streamState is HybridStreamState.Error -> {
        val fallbackVid = (streamState as HybridStreamState.Error).videoId
        webViewController.enableWebFallbackForVideo(fallbackVid)
      }
      presentation == PlayerPresentation.DOCKED -> {
        webViewController.clearWebFallback()
      }
    }
  }

  // Manage immersive fullscreen + landscape rotation cleanly
  DisposableEffect(isFullscreen) {
    val window = activity?.window
    if (window != null) {
      val insetsController = WindowCompat.getInsetsController(window, window.decorView)
      if (isFullscreen) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        insetsController.systemBarsBehavior =
          WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
      } else {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        insetsController.show(WindowInsetsCompat.Type.systemBars())
      }
    }
    onDispose {
      if (isFullscreen && activity != null) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val w = activity.window
        WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  // SponsorBlock Auto-Skip Snackbar with Undo ("تراجع")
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
      hybridViewModel.undoSponsorSkip()
    } else {
      hybridViewModel.dismissSponsorSkipBanner()
    }
  }

  // Smart Android Back Button Handler:
  // 1) Exit Fullscreen -> 2) webView.goBack() -> 3) Minimize Docked Player -> 4) Return from Search tab
  val interceptBack = isFullscreen ||
    (browseMode == BrowseMode.HYBRID_YOUTUBE && webViewController.canGoBack) ||
    isDocked ||
    browseMode == BrowseMode.DIRECT_SEARCH

  BackHandler(enabled = interceptBack) {
    when {
      isFullscreen -> hybridViewModel.setFullscreen(false)
      browseMode == BrowseMode.HYBRID_YOUTUBE && webViewController.goBack() -> Unit
      isDocked -> hybridViewModel.minimizeDockedPlayer()
      browseMode == BrowseMode.DIRECT_SEARCH -> hybridViewModel.setBrowseMode(BrowseMode.HYBRID_YOUTUBE)
    }
  }

  val invalidPasteText = stringResource(R.string.quick_paste_invalid)

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = ObsidianBackground,
    contentWindowInsets = if (isFullscreen) WindowInsets(0) else WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    bottomBar = {
      AnimatedVisibility(visible = isMini && !isFullscreen) {
        HybridMiniPlayerBar(
          snapshot = snapshot,
          isLoading = streamState is HybridStreamState.Loading,
          onTogglePlayPause = hybridViewModel::togglePlayPause,
          onExpand = {
            hybridViewModel.expandMiniPlayer()
            snapshot.currentBundle?.videoId?.let { vid ->
              if (browseMode == BrowseMode.HYBRID_YOUTUBE) {
                webViewController.loadWatchPage(vid)
              }
            }
          },
          onClose = hybridViewModel::closeMiniPlayer,
        )
      }
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      // 1. Compact Top Mode Switcher Bar (hidden in Fullscreen)
      if (!isFullscreen) {
        HybridTopNavigationBar(
          browseMode = browseMode,
          onSelectBrowseMode = hybridViewModel::setBrowseMode,
          onReloadWeb = { webViewController.reload() },
          onQuickPasteLink = {
            val clip = clipboardManager.getText()?.text?.trim().orEmpty()
            if (NewPipeRepository.isYouTubeUrlOrId(clip)) {
              hybridViewModel.openVideoDirectly(
                urlOrId = clip,
                syncWebViewWatch = { vid -> webViewController.loadWatchPage(vid) },
              )
            } else {
              coroutineScope.launch { snackbarHostState.showSnackbar(invalidPasteText) }
            }
          },
          onOpenSettings = onOpenSettings,
        )
      }

      // 2. Docked 16:9 Native ExoPlayer + Studio AI Vocal Control Strip (or Fullscreen)
      if (isDocked || isFullscreen) {
        DockedExoPlayerSection(
          player = hybridViewModel.playbackController.player,
          streamState = streamState,
          snapshot = snapshot,
          telemetry = telemetry,
          isFullscreen = isFullscreen,
          onTogglePlayPause = hybridViewModel::togglePlayPause,
          onSeekTo = hybridViewModel::seekTo,
          onSeekBy = hybridViewModel::seekBy,
          onSelectAudioMode = hybridViewModel::setAudioMode,
          onOpenQualityPicker = { showQualitySheet = true },
          onToggleFullscreen = { hybridViewModel.setFullscreen(!isFullscreen) },
          onMinimize = hybridViewModel::minimizeDockedPlayer,
          onRetry = hybridViewModel::retryCurrentVideo,
          onFallbackToWebPlayer = {
            hybridViewModel.setBrowseMode(BrowseMode.HYBRID_YOUTUBE)
            hybridViewModel.minimizeDockedPlayer()
            webViewController.allowWebPlayback()
          },
          onSignInInWebView = {
            hybridViewModel.setBrowseMode(BrowseMode.HYBRID_YOUTUBE)
            hybridViewModel.minimizeDockedPlayer()
            webViewController.loadGoogleSignIn()
          },
          modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
        )
        if (!isFullscreen) {
          HorizontalDivider(color = ObsidianBorder, thickness = 1.dp)
        }
      }

      // 2b. Compact Ad-Free Web Fallback Studio Bar with live Vocal Isolation ("بدون موسيقى") toggle
      if (isWebFallback && !isFullscreen) {
        WebFallbackStatusBanner(
          isVocalIsolationEnabled = webVocalIsolationEnabled,
          onToggleVocalIsolation = { enabled ->
            hybridViewModel.setWebVocalIsolationEnabled(enabled)
            webViewController.setWebVocalIsolationEnabled(enabled)
          },
          onRetryNative = {
            webViewController.clearWebFallback()
            hybridViewModel.retryCurrentVideo()
          },
          onSignIn = {
            hybridViewModel.dismissWebFallbackBanner()
            webViewController.loadGoogleSignIn()
          },
          onDismiss = hybridViewModel::dismissWebFallbackBanner,
        )
        HorizontalDivider(color = ObsidianBorder, thickness = 1.dp)
      }

      // 4. Main Content Viewport: Persistent YouTubeHybridWebView + Direct Search Tab
      if (!isFullscreen) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        ) {
          // Keep YouTubeHybridWebView at full opacity (avoid alpha(0f) blanking hardware layers)
          Box(
            modifier = Modifier
              .fillMaxSize()
              .zIndex(if (browseMode == BrowseMode.HYBRID_YOUTUBE) 2f else 1f),
          ) {
            YouTubeHybridWebView(
              controller = webViewController,
              userAgentMode = settings.userAgentMode,
              onVideoSelected = hybridViewModel::onWebViewVideoSelected,
              onNonWatchPage = { hybridViewModel.onWebViewNonWatchPage() },
              onPlayerResponseExtracted = hybridViewModel::onWebViewPlayerResponse,
              onSniffedPlaybackUrl = hybridViewModel::onWebViewSniffedPlaybackUrl,
              onSearchOverlayOpened = hybridViewModel::onWebViewSearchOverlayOpened,
            )
          }

          // Existing Direct Search / Paste Link screen preserved intact as secondary tab
          if (browseMode == BrowseMode.DIRECT_SEARCH) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .background(ObsidianBackground)
                .zIndex(3f),
            ) {
              HomeScreen(
                viewModel = homeViewModel,
                playbackSnapshot = snapshot,
                isModelBundled = isModelBundled,
                modelPrecision = modelPrecision,
                onOpenVideo = { url ->
                  hybridViewModel.openVideoDirectly(
                    urlOrId = url,
                    syncWebViewWatch = { vid -> webViewController.loadWatchPage(vid) },
                  )
                },
                onOpenSettings = onOpenSettings,
                onToggleMiniPlayPause = hybridViewModel::togglePlayPause,
                showEmbeddedMode = true,
              )
            }
          }
        }
      }
    }
  }

  if (showQualitySheet) {
    QualitySelectionBottomSheet(
      options = snapshot.currentBundle?.videoOptions.orEmpty(),
      selectedUrl = snapshot.selectedVideoQuality?.url,
      onSelect = hybridViewModel::selectVideoQuality,
      onDismiss = { showQualitySheet = false },
    )
  }
}

@Composable
private fun HybridTopNavigationBar(
  browseMode: BrowseMode,
  onSelectBrowseMode: (BrowseMode) -> Unit,
  onReloadWeb: () -> Unit,
  onQuickPasteLink: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  Surface(
    modifier = Modifier.fillMaxWidth(),
    color = ObsidianSurface,
  ) {
    Column {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        // Mode Switcher Pill: Hybrid YouTube vs Direct Search
        Row(
          modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianSurfaceElevated)
            .padding(3.dp),
          horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
          val isHybrid = browseMode == BrowseMode.HYBRID_YOUTUBE
          ModeTabChip(
            label = stringResource(R.string.tab_hybrid_youtube),
            icon = Icons.Filled.Language,
            selected = isHybrid,
            testTag = "tab_hybrid_youtube",
            onClick = { onSelectBrowseMode(BrowseMode.HYBRID_YOUTUBE) },
            modifier = Modifier.weight(1.1f),
          )
          ModeTabChip(
            label = stringResource(R.string.tab_direct_search),
            icon = Icons.Filled.Search,
            selected = !isHybrid,
            testTag = "tab_direct_search",
            onClick = { onSelectBrowseMode(BrowseMode.DIRECT_SEARCH) },
            modifier = Modifier.weight(0.95f),
          )
        }

        if (browseMode == BrowseMode.HYBRID_YOUTUBE) {
          IconButton(
            onClick = onReloadWeb,
            modifier = Modifier
              .size(40.dp)
              .testTag("webview_reload_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Refresh,
              contentDescription = stringResource(R.string.reload_webview_desc),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(20.dp),
            )
          }
        }

        IconButton(
          onClick = onQuickPasteLink,
          modifier = Modifier
            .size(40.dp)
            .testTag("top_quick_paste_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.ContentPaste,
            contentDescription = stringResource(R.string.paste_link_action),
            tint = AcousticEmerald,
            modifier = Modifier.size(20.dp),
          )
        }

        IconButton(
          onClick = onOpenSettings,
          modifier = Modifier
            .size(40.dp)
            .testTag("top_settings_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Settings,
            contentDescription = stringResource(R.string.settings_title),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
          )
        }
      }
      HorizontalDivider(color = ObsidianBorder, thickness = 1.dp)
    }
  }
}

@Composable
private fun ModeTabChip(
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  selected: Boolean,
  testTag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier
      .height(38.dp)
      .clip(RoundedCornerShape(9.dp))
      .clickable(onClick = onClick)
      .testTag(testTag),
    shape = RoundedCornerShape(9.dp),
    color = if (selected) AcousticEmerald else Color.Transparent,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 6.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (selected) AcousticEmeraldDark else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(15.dp),
      )
      Spacer(Modifier.width(4.dp))
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) AcousticEmeraldDark else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun WebFallbackStatusBanner(
  isVocalIsolationEnabled: Boolean,
  onToggleVocalIsolation: (Boolean) -> Unit,
  onRetryNative: () -> Unit,
  onSignIn: () -> Unit,
  onDismiss: () -> Unit,
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("web_fallback_status_banner"),
    color = ObsidianSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 10.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      // Prominent real-time Vocal Isolation ("بدون موسيقى") toggle working directly in WebView Fallback
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(12.dp))
          .background(ObsidianSurfaceElevated)
          .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Surface(
          modifier = Modifier
            .weight(1.3f)
            .height(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onToggleVocalIsolation(true) }
            .testTag("web_fallback_vocal_isolation_on_button"),
          shape = RoundedCornerShape(10.dp),
          color = if (isVocalIsolationEnabled) AcousticEmerald else Color.Transparent,
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.GraphicEq,
              contentDescription = null,
              tint = if (isVocalIsolationEnabled) AcousticEmeraldDark else AcousticEmerald,
              modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
              text = "بدون موسيقى (عزل فوري)",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = if (isVocalIsolationEnabled) AcousticEmeraldDark else MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        Surface(
          modifier = Modifier
            .weight(0.85f)
            .height(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onToggleVocalIsolation(false) }
            .testTag("web_fallback_original_audio_button"),
          shape = RoundedCornerShape(10.dp),
          color = if (!isVocalIsolationEnabled) ObsidianSurface else Color.Transparent,
          border = if (!isVocalIsolationEnabled) BorderStroke(1.dp, ObsidianBorder) else null,
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.MusicNote,
              contentDescription = null,
              tint = if (!isVocalIsolationEnabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
              text = stringResource(R.string.mode_original_audio),
              style = MaterialTheme.typography.labelMedium,
              color = if (!isVocalIsolationEnabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(
          imageVector = if (isVocalIsolationEnabled) Icons.Filled.GraphicEq else Icons.Filled.Language,
          contentDescription = null,
          tint = AcousticEmerald,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = if (isVocalIsolationEnabled) {
            "عزل الموسيقى نشط (Web DSP) · بدون إعلانات"
          } else {
            "تشغيل بدون إعلانات (المتصفح)"
          },
          style = MaterialTheme.typography.labelSmall,
          color = if (isVocalIsolationEnabled) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        TextButton(
          onClick = onRetryNative,
          modifier = Modifier.testTag("web_fallback_retry_native_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Refresh,
            contentDescription = null,
            tint = AcousticEmerald,
            modifier = Modifier.size(14.dp),
          )
          Spacer(Modifier.width(3.dp))
          Text("مشغّل AI", color = AcousticEmerald, style = MaterialTheme.typography.labelSmall)
        }
        IconButton(
          onClick = onSignIn,
          modifier = Modifier
            .size(34.dp)
            .testTag("web_fallback_sign_in_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.AccountCircle,
            contentDescription = "تسجيل الدخول",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
          )
        }
        IconButton(
          onClick = onDismiss,
          modifier = Modifier
            .size(34.dp)
            .testTag("web_fallback_dismiss_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = stringResource(R.string.minimize_player_desc),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }
}
