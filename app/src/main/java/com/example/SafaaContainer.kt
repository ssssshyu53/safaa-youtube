package com.example

import android.content.Context
import android.webkit.CookieManager
import com.example.data.CloudVocalRepository
import com.example.data.NewPipeRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.player.PlaybackController

/**
 * Lightweight Constructor-Injection App Container sharing extraction, Cloud HLS vocal separation,
 * SponsorBlock, settings, and playback components across Compose ViewModels and
 * [com.example.player.SafaaPlaybackService].
 */
class SafaaContainer private constructor(appContext: Context) {

  init {
    // Wire opt-in cookie provider (enableAccountCookies stays FALSE by default for account safety)
    OkHttpDownloader.getInstance().cookieProvider = { targetUrl ->
      runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull()
    }
  }

  val newPipeRepository: NewPipeRepository = NewPipeRepository()

  val sponsorBlockManager: SponsorBlockManager = SponsorBlockManager()

  val settingsRepository: SettingsRepository = SettingsRepository(appContext)

  val cloudVocalRepository: CloudVocalRepository = CloudVocalRepository(
    cacheDir = appContext.cacheDir,
    youtubeHttpClient = OkHttpDownloader.getInstance().client,
  )

  val playbackController: PlaybackController = PlaybackController(
    context = appContext,
    cloudVocalRepository = cloudVocalRepository,
    settingsRepository = settingsRepository,
  )

  companion object {
    @Volatile
    private var instance: SafaaContainer? = null

    fun get(context: Context): SafaaContainer {
      return instance ?: synchronized(this) {
        instance ?: SafaaContainer(context.applicationContext).also { instance = it }
      }
    }
  }
}
