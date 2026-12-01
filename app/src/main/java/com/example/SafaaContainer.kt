package com.example

import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.webkit.CookieManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.example.data.CloudVocalRepository
import com.example.data.NewPipeRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.player.PlaybackController
import com.example.vision.SafaaVisualShieldEngine
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Process-scoped state holder for the embedded YouTube WebView so navigating to the native
 * Player/Shorts screen or rotating the device restores the exact page, history, and scrollY
 * without reloading `m.youtube.com`.
 */
class WebSessionPersistence {
  var savedWebViewState: Bundle? = null
  var lastUrl: String = "https://m.youtube.com"
  var lastScrollY: Int = 0
}

/**
 * Lightweight Constructor-Injection App Container sharing extraction, Cloud HLS vocal separation,
 * 150 MB Media3 SimpleCache, On-Device Safaa Visual Shield, SponsorBlock, settings, WebView state,
 * and single shared ExoPlayer across Compose ViewModels and [com.example.player.SafaaPlaybackService].
 */
@OptIn(UnstableApi::class)
class SafaaContainer private constructor(appContext: Context) {

  private val applicationContext: Context = appContext.applicationContext
  private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  val mediaCache: SimpleCache = SimpleCache(
    File(appContext.cacheDir, MEDIA_CACHE_DIR_NAME).apply { mkdirs() },
    LeastRecentlyUsedCacheEvictor(MAX_MEDIA_CACHE_BYTES),
    StandaloneDatabaseProvider(appContext),
  )

  val newPipeRepository: NewPipeRepository = NewPipeRepository(cacheDir = appContext.cacheDir)

  val sponsorBlockManager: SponsorBlockManager = SponsorBlockManager()

  val settingsRepository: SettingsRepository = SettingsRepository(appContext)

  /** Returns true when the active network is metered (cellular / mobile hotspot). */
  fun isOnMeteredMobileNetwork(): Boolean {
    return runCatching {
      val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      cm?.isActiveNetworkMetered ?: false
    }.getOrDefault(false)
  }

  init {
    val downloader = OkHttpDownloader.getInstance()
    downloader.cookieProvider = { targetUrl ->
      runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull()
    }
    containerScope.launch {
      settingsRepository.settingsFlow
        .map { it.passCookiesToExtractor }
        .distinctUntilChanged()
        .collect { enabled ->
          downloader.enableAccountCookies = enabled
        }
    }
  }

  val cloudVocalRepository: CloudVocalRepository = CloudVocalRepository(
    cacheDir = appContext.cacheDir,
    youtubeHttpClient = OkHttpDownloader.getInstance().client,
  )

  val visualShieldEngine: SafaaVisualShieldEngine = SafaaVisualShieldEngine(
    context = appContext,
    httpClient = OkHttpDownloader.getInstance().client,
  )

  val webSessionPersistence: WebSessionPersistence = WebSessionPersistence()

  val playbackController: PlaybackController = PlaybackController(
    context = appContext,
    cloudVocalRepository = cloudVocalRepository,
    settingsRepository = settingsRepository,
    mediaCache = mediaCache,
  )

  companion object {
    private const val MEDIA_CACHE_DIR_NAME = "safaa_media_cache"
    const val MAX_MEDIA_CACHE_BYTES = 150L * 1024L * 1024L

    @Volatile
    private var instance: SafaaContainer? = null

    fun get(context: Context): SafaaContainer {
      return instance ?: synchronized(this) {
        instance ?: SafaaContainer(context.applicationContext).also { instance = it }
      }
    }
  }
}
