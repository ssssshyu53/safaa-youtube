package com.example.ui.hybrid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.SafaaContainer
import com.example.data.AppSettings
import com.example.data.NewPipeRepository
import com.example.player.AudioMode
import com.example.player.PlaybackUiSnapshot
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.shorts.ShortsScreen
import com.example.ui.shorts.ShortsViewModel
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.vision.SafaaVisualShieldEngine
import com.example.web.HybridWebViewController
import com.example.web.WebViewUserAgentMode
import com.example.web.YouTubeHybridWebView
import kotlinx.coroutines.launch

enum class SafaaBottomTab(
  val routeTag: String,
  val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
) {
  HOME("home", R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home),
  SHORTS("shorts", R.string.nav_shorts, Icons.Filled.PlayCircle, Icons.Outlined.PlayCircle),
  WEB("web", R.string.nav_web, Icons.Filled.Explore, Icons.Outlined.Explore),
  SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
}

/**
 * V4 4-Tab Root Shell:
 * - Preserves WebView live in memory (with Bundle + scrollY snapshot backup) across tab switches
 *   and Watch/Shorts transitions so `m.youtube.com` NEVER reloads or loses channel/search scroll!
 * - Kills WebView HTML5 media + calls `webView.onPause()` whenever switching away or opening
 *   native ExoPlayer so Chromium releases MediaCodec decoders immediately.
 * - Integrates Safaa Visual Shield (On-Device Blur-First) across Home, Web, Mini-Player & Shorts.
 */
@Composable
fun HybridMainScreen(
  container: SafaaContainer,
  homeViewModel: HomeViewModel,
  settingsViewModel: SettingsViewModel,
  onOpenWatchScreen: (videoUrl: String) -> Unit,
  onOpenStandaloneShorts: (videoId: String) -> Unit,
) {
  var selectedTab by rememberSaveable { mutableStateOf(SafaaBottomTab.HOME) }
  var hasMountedWebTab by rememberSaveable { mutableStateOf(false) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
  val playbackSnapshot by container.playbackController.snapshot.collectAsStateWithLifecycle()
  val webController = remember(container.webSessionPersistence) {
    HybridWebViewController(container.webSessionPersistence)
  }

  fun showToast(message: String) {
    scope.launch {
      snackbarHostState.currentSnackbarData?.dismiss()
      snackbarHostState.showSnackbar(message)
    }
  }

  // Mount Web tab lazily on first visit, and pause/resume WebView cleanly across tab switches
  LaunchedEffect(selectedTab) {
    if (selectedTab == SafaaBottomTab.WEB) {
      hasMountedWebTab = true
      webController.resumeWebView()
    } else if (hasMountedWebTab) {
      webController.pauseAllMediaAndWebView()
    }
  }

  // Also resume WebView cleanly when returning from PlayerScreen/ShortsScreen back to WEB tab
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner, selectedTab, hasMountedWebTab) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          if (selectedTab == SafaaBottomTab.WEB && hasMountedWebTab) {
            webController.resumeWebView()
          }
        }
        Lifecycle.Event.ON_PAUSE -> {
          if (hasMountedWebTab) {
            webController.pauseAllMediaAndWebView()
          }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  // Back button: navigate back inside WebView history first without reloading home
  BackHandler(enabled = selectedTab == SafaaBottomTab.WEB && webController.canGoBack) {
    webController.goBack()
  }

  BackHandler(enabled = selectedTab != SafaaBottomTab.HOME) {
    selectedTab = SafaaBottomTab.HOME
  }

  val showMiniPlayer = selectedTab != SafaaBottomTab.SHORTS &&
    playbackSnapshot.currentBundle != null &&
    !playbackSnapshot.isShortsMode

  Scaffold(
    containerColor = ObsidianBackground,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    bottomBar = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(ObsidianBackground),
      ) {
        if (showMiniPlayer) {
          SafaaMiniPlayerBar(
            snapshot = playbackSnapshot,
            visualShieldEngine = container.visualShieldEngine,
            settings = settings,
            onExpand = {
              val url = playbackSnapshot.currentBundle?.canonicalUrl ?: return@SafaaMiniPlayerBar
              webController.pauseAllMediaAndWebView()
              onOpenWatchScreen(url)
            },
            onTogglePlayPause = { container.playbackController.togglePlayPause() },
            onClose = { container.playbackController.stopAndClear() },
          )
        }

        HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.7f))

        NavigationBar(
          containerColor = ObsidianBackground,
          contentColor = TextPrimary,
          windowInsets = WindowInsets.navigationBars,
          tonalElevation = 0.dp,
          modifier = Modifier.testTag("safaa_bottom_nav_bar"),
        ) {
          SafaaBottomTab.entries.forEach { tab ->
            val selected = selectedTab == tab
            NavigationBarItem(
              selected = selected,
              onClick = { selectedTab = tab },
              icon = {
                Icon(
                  imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                  contentDescription = stringResource(tab.labelRes),
                )
              },
              label = {
                Text(
                  text = stringResource(tab.labelRes),
                  fontSize = 11.sp,
                  fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                  maxLines = 1,
                )
              },
              colors = NavigationBarItemDefaults.colors(
                selectedIconColor = AcousticEmerald,
                selectedTextColor = AcousticEmerald,
                indicatorColor = AcousticEmerald.copy(alpha = 0.14f),
                unselectedIconColor = TextSecondary,
                unselectedTextColor = TextSecondary,
              ),
              modifier = Modifier.testTag("bottom_tab_${tab.routeTag}"),
            )
          }
        }
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .background(ObsidianBackground),
    ) {
      // Keep WebView mounted once visited so switching tabs NEVER reloads m.youtube.com or loses scroll!
      if (hasMountedWebTab) {
        val isWebActive = selectedTab == SafaaBottomTab.WEB
        val activeChannelLabel = webController.activeChannelName.ifBlank { webController.activeChannelHandle }
        val isChannelWhitelisted = activeChannelLabel.isNotBlank() && (
          settings.isChannelWhitelisted(webController.activeChannelName) ||
            settings.isChannelWhitelisted(webController.activeChannelHandle)
          )

        Box(
          modifier = Modifier
            .fillMaxSize()
            .zIndex(if (isWebActive) 1f else 0f)
            .alpha(if (isWebActive) 1f else 0f),
        ) {
          WebBrowseTabContent(
            controller = webController,
            userAgentMode = settings.userAgentMode,
            visualShieldMode = settings.visualShieldMode,
            visualShieldStrictness = settings.visualShieldStrictness,
            visualShieldEngine = container.visualShieldEngine,
            activeChannelLabel = activeChannelLabel,
            isCurrentChannelWhitelisted = isChannelWhitelisted,
            onToggleWhitelistChannel = { channel ->
              if (isChannelWhitelisted) {
                if (webController.activeChannelName.isNotBlank()) {
                  settingsViewModel.removeWhitelistedChannel(webController.activeChannelName)
                }
                if (webController.activeChannelHandle.isNotBlank()) {
                  settingsViewModel.removeWhitelistedChannel(webController.activeChannelHandle)
                }
              } else {
                settingsViewModel.addWhitelistedChannel(channel)
              }
            },
            onToggleUserAgent = {
              val nextMode = settings.userAgentMode.toggled()
              settingsViewModel.setUserAgentMode(nextMode)
              webController.applyUserAgentAndReload(nextMode)
            },
            onVideoIntercepted = { videoId ->
              webController.pauseAllMediaAndWebView()
              onOpenWatchScreen(NewPipeRepository.normalizeYouTubeUrl(videoId))
            },
            onShortsIntercepted = { videoId ->
              webController.pauseAllMediaAndWebView()
              onOpenStandaloneShorts(videoId)
            },
          )
        }
      }

      if (selectedTab != SafaaBottomTab.WEB) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .zIndex(2f)
            .background(ObsidianBackground),
        ) {
          when (selectedTab) {
            SafaaBottomTab.HOME -> {
              HomeScreen(
                viewModel = homeViewModel,
                visualShieldEngine = container.visualShieldEngine,
                settings = settings,
                onOpenVideo = onOpenWatchScreen,
                onOpenShorts = onOpenStandaloneShorts,
                onShowToast = ::showToast,
              )
            }

            SafaaBottomTab.SHORTS -> {
              val shortsViewModel: ShortsViewModel = viewModel(
                key = "shorts_tab_feed",
                factory = ShortsViewModel.Factory(
                  initialVideoId = null,
                  newPipeRepository = container.newPipeRepository,
                  cloudVocalRepository = container.cloudVocalRepository,
                  settingsRepository = container.settingsRepository,
                  playbackController = container.playbackController,
                  visualShieldEngine = container.visualShieldEngine,
                  isOnMeteredNetwork = { container.isOnMeteredMobileNetwork() },
                ),
              )
              ShortsScreen(
                viewModel = shortsViewModel,
                showBackButton = false,
              )
            }

            SafaaBottomTab.SETTINGS -> {
              SettingsScreen(
                viewModel = settingsViewModel,
                onShowToast = ::showToast,
              )
            }

            SafaaBottomTab.WEB -> Unit
          }
        }
      }
    }
  }
}

@Composable
private fun WebBrowseTabContent(
  controller: HybridWebViewController,
  userAgentMode: WebViewUserAgentMode,
  visualShieldMode: com.example.data.VisualShieldMode,
  visualShieldStrictness: com.example.data.VisualShieldStrictness,
  visualShieldEngine: SafaaVisualShieldEngine,
  activeChannelLabel: String,
  isCurrentChannelWhitelisted: Boolean,
  onToggleWhitelistChannel: (String) -> Unit,
  onToggleUserAgent: () -> Unit,
  onVideoIntercepted: (String) -> Unit,
  onShortsIntercepted: (String) -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBackground)
      .statusBarsPadding()
      .testTag("web_browse_tab_root"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = if (activeChannelLabel.isNotBlank()) activeChannelLabel else "تصفح يوتيوب بدون إعلانات",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )

      Row(verticalAlignment = Alignment.CenterVertically) {
        if (activeChannelLabel.isNotBlank()) {
          Surface(
            onClick = { onToggleWhitelistChannel(activeChannelLabel) },
            shape = RoundedCornerShape(999.dp),
            color = if (isCurrentChannelWhitelisted) AcousticEmerald.copy(alpha = 0.18f) else ObsidianSurfaceElevated,
            border = BorderStroke(1.dp, if (isCurrentChannelWhitelisted) AcousticEmerald else ObsidianBorder),
            modifier = Modifier.testTag("web_whitelist_channel_button"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = if (isCurrentChannelWhitelisted) AcousticEmerald else TextSecondary,
                modifier = Modifier.size(14.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (isCurrentChannelWhitelisted) "موثوقة ✓" else "توثيق القناة",
                color = if (isCurrentChannelWhitelisted) AcousticEmerald else TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          }
          Spacer(modifier = Modifier.width(4.dp))
        }

        IconButton(
          onClick = { controller.reload() },
          modifier = Modifier
            .size(44.dp)
            .testTag("web_reload_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Refresh,
            contentDescription = stringResource(R.string.reload_webview_desc),
            tint = TextPrimary,
          )
        }
      }
    }

    if (controller.isOnGoogleAuthPage) {
      Surface(
        color = ObsidianSurfaceElevated,
        border = BorderStroke(1.dp, SponsorAmber.copy(alpha = 0.5f)),
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "في حال ظهور خطأ 403 أثناء تسجيل الدخول:",
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = onToggleUserAgent) {
            Text(
              text = if (userAgentMode == WebViewUserAgentMode.CHROME_MOBILE) {
                stringResource(R.string.switch_to_firefox_ua)
              } else {
                stringResource(R.string.switch_to_chrome_ua)
              },
              color = AcousticEmerald,
              fontWeight = FontWeight.Bold,
              fontSize = 12.sp,
            )
          }
        }
      }
    }

    HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))

    YouTubeHybridWebView(
      controller = controller,
      userAgentMode = userAgentMode,
      visualShieldMode = visualShieldMode,
      visualShieldStrictness = visualShieldStrictness,
      visualShieldEngine = visualShieldEngine,
      isCurrentChannelWhitelisted = isCurrentChannelWhitelisted,
      onVideoSelected = onVideoIntercepted,
      onShortsSelected = onShortsIntercepted,
      onNonWatchPage = {},
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f),
    )
  }
}

@Composable
private fun SafaaMiniPlayerBar(
  snapshot: PlaybackUiSnapshot,
  visualShieldEngine: SafaaVisualShieldEngine,
  settings: AppSettings,
  onExpand: () -> Unit,
  onTogglePlayPause: () -> Unit,
  onClose: () -> Unit,
) {
  val bundle = snapshot.currentBundle ?: return
  Surface(
    color = ObsidianSurface,
    tonalElevation = 4.dp,
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onExpand)
      .testTag("safaa_mini_player_bar"),
  ) {
    Column {
      HorizontalDivider(color = ObsidianBorder)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        VisualShieldThumbnail(
          imageUrl = bundle.thumbnailUrl,
          contentDescription = bundle.title,
          engine = visualShieldEngine,
          mode = settings.visualShieldMode,
          strictness = settings.visualShieldStrictness,
          channelWhitelisted = settings.isChannelWhitelisted(bundle.uploaderName),
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .width(68.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = bundle.title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = if (snapshot.audioMode == AudioMode.AI_VOCALS) {
              "✨ صفاء AI · ${bundle.uploaderName}"
            } else {
              "♪ الأصلي · ${bundle.uploaderName}"
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (snapshot.audioMode == AudioMode.AI_VOCALS) AcousticEmerald else TextSecondary,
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
            tint = TextPrimary,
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
            tint = TextSecondary,
          )
        }
      }
    }
  }
}
