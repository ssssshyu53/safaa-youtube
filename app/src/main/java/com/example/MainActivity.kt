package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppSettings
import com.example.data.NewPipeRepository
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

      SafaaTheme(themeMode = settings.themeMode) {
        SafaaNavHost(
          container = container,
          sharedYouTubeUrl = pendingExternalYouTubeUrl,
          onSharedUrlConsumed = { pendingExternalYouTubeUrl = null },
        )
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
