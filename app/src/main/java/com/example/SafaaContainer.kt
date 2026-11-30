package com.example

import android.content.Context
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
import java.io.File

/**
 * Lightweight Constructor-Injection App Container sharing extraction, Cloud HLS vocal separation,
 * 150 MB Media3 SimpleCache, SponsorBlock, settings, and playback components across Compose
 * ViewModels and [com.example.player.SafaaPlaybackService].
 */
@OptIn(UnstableApi::class)
class SafaaContainer private constructor(appContext: Context) {

  init {
    OkHttpDownloader.getInstance().cookieProvider = { targetUrl ->
      runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull()
    }
  }

  val mediaCache: SimpleCache = SimpleCache(
    File(appContext.cacheDir, MEDIA_CACHE_DIR_NAME).apply { mkdirs() },
    LeastRecentlyUsedCacheEvictor(MAX_MEDIA_CACHE_BYTES),
    StandaloneDatabaseProvider(appContext),
  )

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
    mediaCache = mediaCache,
  )

  companion object {
    private const val MEDIA_CACHE_DIR_NAME = "safaa_media_cache"
    const val MAX_MEDIA_CACHE_BYTES = 150L * 1024L * 1024L // 150 MB disk LRU cache

    @Volatile
    private var instance: SafaaContainer? = null

    fun get(context: Context): SafaaContainer {
      return instance ?: synchronized(this) {
        instance ?: SafaaContainer(context.applicationContext).also { instance = it }
      }
    }
  }
}
