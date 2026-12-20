package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppSettings
import com.example.data.NewPipeRepository
import com.example.ui.components.MandatoryUpdateOverlay
import com.example.ui.navigation.SafaaNavHost
import com.example.ui.theme.SafaaTheme
import com.example.ui.theme.resolveIsDarkTheme

class MainActivity : ComponentActivity() {

  private var pendingExternalYouTubeUrl by mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    handleIncomingIntent(intent)

    val container = SafaaContainer.get(applicationContext)

    setContent {
      val settings by container.settingsRepository.settingsFlow
        .collectAsStateWithLifecycle(initialValue = AppSettings())
      val updateState by container.updateManager.state.collectAsStateWithLifecycle()
      val isDarkTheme = resolveIsDarkTheme(settings.themeMode)

      LaunchedEffect(isDarkTheme) {
        enableEdgeToEdge(
          statusBarStyle = if (isDarkTheme) {
            SystemBarStyle.dark(Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          },
          navigationBarStyle = if (isDarkTheme) {
            SystemBarStyle.dark(Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          },
        )
      }

      LaunchedEffect(settings.autoUpdateEnabled, settings.mandatoryUpdateEnforced) {
        container.updateManager.checkOnLaunchIfNeeded(
          autoUpdateEnabled = settings.autoUpdateEnabled,
          mandatory = settings.mandatoryUpdateEnforced,
        )
      }

      val lifecycleOwner = LocalLifecycleOwner.current
      DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
          if (event == Lifecycle.Event.ON_RESUME) {
            container.updateManager.resumePendingInstall(this@MainActivity)
          }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
      }

      SafaaTheme(themeMode = settings.themeMode) {
        Box(modifier = Modifier.fillMaxSize()) {
          SafaaNavHost(
            container = container,
            sharedYouTubeUrl = pendingExternalYouTubeUrl,
            onSharedUrlConsumed = { pendingExternalYouTubeUrl = null },
          )
          MandatoryUpdateOverlay(
            state = updateState,
            updateManager = container.updateManager,
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent == null) return
    val rawCandidate: String? = when (intent.action) {
      Intent.ACTION_VIEW -> intent.dataString
      Intent.ACTION_SEND -> if (intent.type?.startsWith("text/plain", ignoreCase = true) == true) {
        intent.getStringExtra(Intent.EXTRA_TEXT)
      } else {
        null
      }
      else -> null
    }

    if (!rawCandidate.isNullOrBlank() && NewPipeRepository.isYouTubeUrlOrId(rawCandidate)) {
      pendingExternalYouTubeUrl = NewPipeRepository.normalizePreservingShorts(rawCandidate)
    }
  }
}
