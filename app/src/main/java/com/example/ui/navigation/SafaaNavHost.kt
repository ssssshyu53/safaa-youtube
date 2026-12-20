package com.example.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.SafaaContainer
import com.example.data.NewPipeRepository
import com.example.ui.channel.ChannelScreen
import com.example.ui.channel.ChannelViewModel
import com.example.ui.home.HomeViewModel
import com.example.ui.hybrid.HybridMainScreen
import com.example.ui.player.PlayerScreen
import com.example.ui.player.PlayerViewModel
import com.example.ui.settings.SettingsViewModel
import com.example.ui.shorts.ShortsScreen
import com.example.ui.shorts.ShortsViewModel
import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data class PlayerRoute(val videoUrl: String)

@Serializable
data class ShortsRoute(val videoId: String)

@Serializable
data class ChannelRoute(val channelUrl: String, val channelName: String = "")

@Composable
fun SafaaNavHost(
  container: SafaaContainer,
  sharedYouTubeUrl: String? = null,
  onSharedUrlConsumed: () -> Unit = {},
) {
  val navController = rememberNavController()

  // Route incoming external YouTube / Shorts links directly to the appropriate native screen
  LaunchedEffect(sharedYouTubeUrl) {
    val incoming = sharedYouTubeUrl?.trim().orEmpty()
    if (incoming.isBlank()) return@LaunchedEffect
    onSharedUrlConsumed()

    val videoId = NewPipeRepository.extractYouTubeVideoId(incoming)
    if (videoId != null && NewPipeRepository.isShortsUrl(incoming)) {
      navController.navigate(ShortsRoute(videoId = videoId)) {
        launchSingleTop = true
      }
    } else if (videoId != null) {
      navController.navigate(PlayerRoute(videoUrl = NewPipeRepository.normalizeYouTubeUrl(incoming))) {
        launchSingleTop = true
      }
    }
  }

  NavHost(
    navController = navController,
    startDestination = HomeRoute,
  ) {
    composable<HomeRoute> {
      val homeViewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.Factory(
          repository = container.newPipeRepository,
          settingsRepository = container.settingsRepository,
        )
      )
      val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.Factory(
          settingsRepository = container.settingsRepository,
          cloudVocalRepository = container.cloudVocalRepository,
          playbackController = container.playbackController,
          visualShieldEngine = container.visualShieldEngine,
          updateManager = container.updateManager,
        )
      )
      HybridMainScreen(
        container = container,
        homeViewModel = homeViewModel,
        settingsViewModel = settingsViewModel,
        onOpenWatchScreen = { videoUrl ->
          navController.navigate(PlayerRoute(videoUrl = videoUrl)) {
            launchSingleTop = true
          }
        },
        onOpenStandaloneShorts = { videoId ->
          navController.navigate(ShortsRoute(videoId = videoId)) {
            launchSingleTop = true
          }
        },
        onOpenChannel = { channelUrl, channelName ->
          if (channelUrl.isNotBlank() || channelName.isNotBlank()) {
            navController.navigate(ChannelRoute(channelUrl = channelUrl, channelName = channelName)) {
              launchSingleTop = true
            }
          }
        },
      )
    }

    composable<PlayerRoute> { backStackEntry ->
      val route = backStackEntry.toRoute<PlayerRoute>()
      val playerViewModel: PlayerViewModel = viewModel(
        key = route.videoUrl,
        factory = PlayerViewModel.Factory(
          videoUrl = route.videoUrl,
          newPipeRepository = container.newPipeRepository,
          sponsorBlockManager = container.sponsorBlockManager,
          settingsRepository = container.settingsRepository,
          playbackController = container.playbackController,
          visualShieldEngine = container.visualShieldEngine,
        )
      )
      PlayerScreen(
        viewModel = playerViewModel,
        downloadManager = container.downloadManager,
        onNavigateBack = { navController.popBackStack() },
        onOpenShorts = { videoId ->
          navController.navigate(ShortsRoute(videoId = videoId)) {
            launchSingleTop = true
          }
        },
        onOpenChannel = { channelUrl, channelName ->
          if (channelUrl.isNotBlank() || channelName.isNotBlank()) {
            navController.navigate(ChannelRoute(channelUrl = channelUrl, channelName = channelName)) {
              launchSingleTop = true
            }
          }
        },
      )
    }

    composable<ShortsRoute> { backStackEntry ->
      val route = backStackEntry.toRoute<ShortsRoute>()
      val shortsViewModel: ShortsViewModel = viewModel(
        key = "standalone_short_${route.videoId}",
        factory = ShortsViewModel.Factory(
          initialVideoId = route.videoId,
          newPipeRepository = container.newPipeRepository,
          cloudVocalRepository = container.cloudVocalRepository,
          settingsRepository = container.settingsRepository,
          playbackController = container.playbackController,
          visualShieldEngine = container.visualShieldEngine,
          isOnMeteredNetwork = { container.isOnMeteredMobileNetwork() },
        )
      )
      ShortsScreen(
        viewModel = shortsViewModel,
        downloadManager = container.downloadManager,
        showBackButton = true,
        onNavigateBack = { navController.popBackStack() },
        onOpenChannel = { channelUrl, channelName ->
          if (channelUrl.isNotBlank() || channelName.isNotBlank()) {
            navController.navigate(ChannelRoute(channelUrl = channelUrl, channelName = channelName)) {
              launchSingleTop = true
            }
          }
        },
      )
    }

    composable<ChannelRoute> { backStackEntry ->
      val route = backStackEntry.toRoute<ChannelRoute>()
      val channelViewModel: ChannelViewModel = viewModel(
        key = "channel_${route.channelUrl}_${route.channelName}",
        factory = ChannelViewModel.Factory(
          channelUrl = route.channelUrl,
          initialChannelName = route.channelName,
          repository = container.newPipeRepository,
          settingsRepository = container.settingsRepository,
          visualShieldEngine = container.visualShieldEngine,
        ),
      )
      ChannelScreen(
        viewModel = channelViewModel,
        initialChannelName = route.channelName,
        onNavigateBack = { navController.popBackStack() },
        onOpenVideo = { videoUrl ->
          navController.navigate(PlayerRoute(videoUrl = videoUrl)) {
            launchSingleTop = true
          }
        },
        onOpenShorts = { videoId ->
          navController.navigate(ShortsRoute(videoId = videoId)) {
            launchSingleTop = true
          }
        },
      )
    }
  }
}
