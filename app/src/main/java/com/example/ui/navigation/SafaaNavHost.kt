package com.example.ui.navigation

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.SafaaContainer
import com.example.ui.home.HomeViewModel
import com.example.ui.hybrid.HybridMainScreen
import com.example.ui.hybrid.HybridViewModel
import com.example.ui.player.PlayerScreen
import com.example.ui.player.PlayerViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data class PlayerRoute(val videoUrl: String)

@Serializable
data object SettingsRoute

@Composable
fun SafaaNavHost(
  container: SafaaContainer,
  sharedYouTubeUrl: String? = null,
  onSharedUrlConsumed: () -> Unit = {},
) {
  val navController = rememberNavController()

  NavHost(
    navController = navController,
    startDestination = HomeRoute,
  ) {
    composable<HomeRoute> {
      val hybridViewModel: HybridViewModel = viewModel(
        factory = HybridViewModel.Factory(
          newPipeRepository = container.newPipeRepository,
          sponsorBlockManager = container.sponsorBlockManager,
          settingsRepository = container.settingsRepository,
          playbackController = container.playbackController,
        )
      )
      val homeViewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.Factory(
          repository = container.newPipeRepository,
          settingsRepository = container.settingsRepository,
        )
      )
      HybridMainScreen(
        hybridViewModel = hybridViewModel,
        homeViewModel = homeViewModel,
        isModelBundled = container.vocalSeparator.isModelBundled,
        modelPrecision = container.vocalSeparator.config.precision,
        incomingExternalUrl = sharedYouTubeUrl,
        onExternalUrlConsumed = onSharedUrlConsumed,
        onOpenSettings = { navController.navigate(SettingsRoute) },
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
        )
      )
      PlayerScreen(
        viewModel = playerViewModel,
        onNavigateBack = { navController.popBackStack() },
        onOpenSettings = { navController.navigate(SettingsRoute) },
      )
    }

    composable<SettingsRoute> {
      val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.Factory(
          settingsRepository = container.settingsRepository,
          diskCache = container.diskCache,
          pipeline = container.audioPipeline,
          separator = container.vocalSeparator,
        )
      )
      SettingsScreen(
        viewModel = settingsViewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }
  }
}
