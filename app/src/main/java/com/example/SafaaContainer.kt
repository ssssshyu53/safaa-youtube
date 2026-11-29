package com.example

import android.content.Context
import android.webkit.CookieManager
import com.example.audio.AudioChunkPipeline
import com.example.audio.AudioDiskLruCache
import com.example.audio.MdxNetVocalSeparator
import com.example.data.NewPipeRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.player.PlaybackController
import java.io.File

/**
 * Lightweight Constructor-Injection App Container sharing core audio, extraction, cache, and
 * playback components across Compose ViewModels and [com.example.player.SafaaPlaybackService].
 */
class SafaaContainer private constructor(appContext: Context) {

  init {
    // Wire opt-in cookie provider (enableAccountCookies stays FALSE by default for account safety)
    OkHttpDownloader.getInstance().cookieProvider = { targetUrl ->
      runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull()
    }
  }

  val diskCache: AudioDiskLruCache = AudioDiskLruCache(
    cacheDir = File(appContext.cacheDir, "vocal_chunks"),
    maxBytes = AudioDiskLruCache.DEFAULT_MAX_BYTES,
  )

  val vocalSeparator: MdxNetVocalSeparator = MdxNetVocalSeparator(appContext)

  val audioPipeline: AudioChunkPipeline = AudioChunkPipeline(
    separator = vocalSeparator,
    diskCache = diskCache,
  )

  val newPipeRepository: NewPipeRepository = NewPipeRepository()

  val sponsorBlockManager: SponsorBlockManager = SponsorBlockManager()

  val settingsRepository: SettingsRepository = SettingsRepository(appContext)

  val playbackController: PlaybackController = PlaybackController(
    context = appContext,
    pipeline = audioPipeline,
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
