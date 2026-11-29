package com.example.ui.hybrid

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.SeparationTelemetry
import com.example.data.AppSettings
import com.example.data.ExtractedStreamBundle
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.NewPipeRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.data.VideoQualityOption
import com.example.data.WebViewStreamCaptureCache
import com.example.player.AudioMode
import com.example.player.PlaybackController
import com.example.player.PlaybackUiSnapshot
import com.example.web.WebViewUserAgentMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class BrowseMode {
  HYBRID_YOUTUBE,
  DIRECT_SEARCH,
}

enum class PlayerPresentation {
  HIDDEN,
  DOCKED,
  MINI,
  FULLSCREEN,
}

sealed interface HybridStreamState {
  data object Idle : HybridStreamState
  data class Loading(val videoId: String) : HybridStreamState
  data class Ready(val bundle: ExtractedStreamBundle) : HybridStreamState
  data class Error(val videoId: String, val message: String) : HybridStreamState
}

class HybridViewModel(
  private val newPipeRepository: NewPipeRepository,
  private val sponsorBlockManager: SponsorBlockManager,
  private val settingsRepository: SettingsRepository,
  val playbackController: PlaybackController,
) : ViewModel() {

  private val _browseMode = MutableStateFlow(BrowseMode.HYBRID_YOUTUBE)
  val browseMode: StateFlow<BrowseMode> = _browseMode.asStateFlow()

  private val _presentation = MutableStateFlow(PlayerPresentation.HIDDEN)
  val presentation: StateFlow<PlayerPresentation> = _presentation.asStateFlow()

  private val _streamState = MutableStateFlow<HybridStreamState>(HybridStreamState.Idle)
  val streamState: StateFlow<HybridStreamState> = _streamState.asStateFlow()

  val playbackSnapshot: StateFlow<PlaybackUiSnapshot> = playbackController.snapshot
  val separationTelemetry: StateFlow<SeparationTelemetry> = playbackController.telemetry

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  private val captureCache = WebViewStreamCaptureCache()
  private val metadataJson = Json { ignoreUnknownKeys = true; isLenient = true }

  private var loadJob: Job? = null
  private var activeRequestedVideoId: String? = null

  init {
    // Keep account cookie safety flag in OkHttpDownloader strictly synced with Settings (default OFF)
    viewModelScope.launch {
      settingsRepository.settingsFlow.collect { appSettings ->
        OkHttpDownloader.getInstance().enableAccountCookies = appSettings.passCookiesToExtractor
      }
    }

    // Restore presentation if audio is already playing when returning to main screen
    playbackController.snapshot.value.currentBundle?.let { existing ->
      activeRequestedVideoId = existing.videoId
      _streamState.value = HybridStreamState.Ready(existing)
      _presentation.value = PlayerPresentation.MINI
    }

    // Poll ExoPlayer progress smoothly for SeekBar & SponsorBlock markers
    viewModelScope.launch {
      while (isActive) {
        if (_presentation.value != PlayerPresentation.HIDDEN) {
          playbackController.pollPlaybackProgress()
        }
        delay(250L)
      }
    }
  }

  fun setBrowseMode(mode: BrowseMode) {
    _browseMode.value = mode
  }

  /**
   * Called by AndroidBridge.onVideoSelected(videoId) when user taps any video in YouTubeHybridWebView.
   * Docks the 16:9 Native ExoPlayer above the WebView and starts ad-free extraction + playback.
   */
  fun onWebViewVideoSelected(videoId: String) {
    if (videoId.isBlank()) return
    _presentation.value = PlayerPresentation.DOCKED
    val currentlyLoadedId = playbackController.snapshot.value.currentBundle?.videoId
    if (currentlyLoadedId == videoId && _streamState.value is HybridStreamState.Ready) {
      return
    }
    if (activeRequestedVideoId == videoId && _streamState.value is HybridStreamState.Loading) {
      return
    }
    loadVideoByUrlOrId(videoId)
  }

  /**
   * Called when YouTubeHybridWebView captures `ytInitialPlayerResponse` or `/youtubei/v1/player`
   * JSON directly from the user's live browser session.
   */
  fun onWebViewPlayerResponse(videoId: String, rawJson: String, userAgent: String) {
    // Always extract title/author/duration metadata even when formats are ciphered
    runCatching {
      val root = metadataJson.parseToJsonElement(rawJson).jsonObject
      val vd = root["videoDetails"] as? JsonObject
      if (vd != null) {
        captureCache.updateMetadata(
          videoId = videoId,
          title = vd["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
          author = vd["author"]?.jsonPrimitive?.contentOrNull.orEmpty(),
          durationMs = (vd["lengthSeconds"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
        )
      }
    }

    val parsed = InnerTubeFallbackExtractor.parsePlayerResponseJson(
      rawJson = rawJson,
      expectedVideoId = videoId,
      customUserAgent = userAgent,
      attachCookies = true,
    ) ?: return

    captureCache.putFullBundle(parsed)
    maybeRecoverActiveVideoWithCapturedBundle(parsed)
  }

  /**
   * Called on WebView background thread from `shouldInterceptRequest` when YouTube's web player
   * requests a deciphered `googlevideo.com/videoplayback` stream.
   * Returns true once we already have playable streams so redundant WebView bytes are dropped.
   */
  fun onWebViewSniffedPlaybackUrl(
    videoId: String,
    playbackUrl: String,
    userAgent: String,
  ): Boolean {
    val currentState = _streamState.value
    if (currentState is HybridStreamState.Ready && currentState.bundle.videoId == videoId) {
      return true
    }
    if (captureCache.hasCompleteCapture(videoId)) {
      return true
    }

    val completedBundle = captureCache.recordSniffedPlaybackUrl(
      videoId = videoId,
      rawPlaybackUrl = playbackUrl,
      userAgent = userAgent,
    )
    if (completedBundle != null) {
      viewModelScope.launch {
        maybeRecoverActiveVideoWithCapturedBundle(completedBundle)
      }
      return true
    }
    return false
  }

  private fun maybeRecoverActiveVideoWithCapturedBundle(bundle: ExtractedStreamBundle) {
    if (activeRequestedVideoId != bundle.videoId) return
    val state = _streamState.value
    if (state is HybridStreamState.Error || state is HybridStreamState.Loading) {
      loadJob?.cancel()
      viewModelScope.launch {
        val currentSettings = settingsRepository.settingsFlow.first()
        startBundlePlayback(bundle, currentSettings, preserveAudioMode = false)
      }
    }
  }

  /**
   * Called when user taps the Search icon inside m.youtube.com, giving them clean viewport space.
   */
  fun onWebViewSearchOverlayOpened() {
    if (_presentation.value == PlayerPresentation.DOCKED) {
      if (_streamState.value is HybridStreamState.Error) {
        _streamState.value = HybridStreamState.Idle
        _presentation.value = PlayerPresentation.HIDDEN
      } else if (playbackController.snapshot.value.currentBundle != null) {
        _presentation.value = PlayerPresentation.MINI
      } else {
        _presentation.value = PlayerPresentation.HIDDEN
      }
    }
  }

  /**
   * Called by AndroidBridge.onNonWatchPage(url) when user navigates in WebView back to Home,
   * Subscriptions, Search, or Library. Automatically collapses the Docked player into the Mini-Player
   * (or hides it completely if an error was showing).
   */
  fun onWebViewNonWatchPage() {
    if (_presentation.value == PlayerPresentation.DOCKED) {
      if (_streamState.value is HybridStreamState.Error) {
        _streamState.value = HybridStreamState.Idle
        _presentation.value = PlayerPresentation.HIDDEN
        return
      }
      val hasActiveMedia = playbackController.snapshot.value.currentBundle != null ||
        _streamState.value is HybridStreamState.Loading
      _presentation.value = if (hasActiveMedia) PlayerPresentation.MINI else PlayerPresentation.HIDDEN
    }
  }

  /**
   * Opens a YouTube URL or ID from Direct Search, Clipboard Paste, or external ACTION_VIEW / ACTION_SEND.
   */
  fun openVideoDirectly(urlOrId: String, syncWebViewWatch: (String) -> Unit) {
    val videoId = NewPipeRepository.extractYouTubeVideoId(urlOrId) ?: return
    _presentation.value = PlayerPresentation.DOCKED
    syncWebViewWatch(videoId)
    loadVideoByUrlOrId(videoId)
  }

  fun retryCurrentVideo() {
    val target = activeRequestedVideoId
      ?: playbackController.snapshot.value.currentBundle?.videoId
      ?: return
    loadVideoByUrlOrId(target, forceReload = true)
  }

  private fun loadVideoByUrlOrId(urlOrId: String, forceReload: Boolean = false) {
    val videoId = NewPipeRepository.extractYouTubeVideoId(urlOrId) ?: urlOrId
    activeRequestedVideoId = videoId
    loadJob?.cancel()
    loadJob = viewModelScope.launch {
      _streamState.value = HybridStreamState.Loading(videoId)
      val currentSettings = settingsRepository.settingsFlow.first()
      OkHttpDownloader.getInstance().enableAccountCookies = currentSettings.passCookiesToExtractor

      val cachedWebBundle = if (forceReload) null else captureCache.getFreshBundle(videoId)
      val result = runCatching {
        newPipeRepository.extractStreamBundleResilient(
          urlOrId = videoId,
          capturedWebBundle = cachedWebBundle,
        )
      }

      val resolvedBundle = result.getOrNull() ?: captureCache.getFreshBundle(videoId)
      if (resolvedBundle != null) {
        startBundlePlayback(
          bundle = resolvedBundle,
          currentSettings = currentSettings,
          preserveAudioMode = forceReload && playbackController.snapshot.value.audioMode == AudioMode.AI_VOCALS,
        )
      } else {
        val err = result.exceptionOrNull()
        _streamState.value = HybridStreamState.Error(
          videoId = videoId,
          message = err?.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "تعذّر تشغيل الفيديو حالياً. يرجى إعادة المحاولة.",
        )
      }
    }
  }

  private fun startBundlePlayback(
    bundle: ExtractedStreamBundle,
    currentSettings: AppSettings,
    preserveAudioMode: Boolean,
  ) {
    _streamState.value = HybridStreamState.Ready(bundle)
    playbackController.loadStreamBundle(
      bundle = bundle,
      qualityOption = bundle.selectedVideo,
      separationQuality = currentSettings.separationQuality,
      preserveAudioMode = preserveAudioMode,
    )

    viewModelScope.launch {
      val categories = currentSettings.enabledSponsorCategories()
      val segments = sponsorBlockManager.fetchSegments(bundle.videoId, categories)
      playbackController.applySponsorSegments(segments)
    }
  }

  fun expandMiniPlayer() {
    if (playbackController.snapshot.value.currentBundle != null || _streamState.value is HybridStreamState.Loading) {
      _presentation.value = PlayerPresentation.DOCKED
    }
  }

  fun minimizeDockedPlayer() {
    if (_streamState.value is HybridStreamState.Error) {
      _streamState.value = HybridStreamState.Idle
      _presentation.value = PlayerPresentation.HIDDEN
      return
    }
    if (playbackController.snapshot.value.currentBundle != null) {
      _presentation.value = PlayerPresentation.MINI
    } else {
      _presentation.value = PlayerPresentation.HIDDEN
    }
  }

  fun closeMiniPlayer() {
    loadJob?.cancel()
    activeRequestedVideoId = null
    playbackController.stopAndClear()
    _streamState.value = HybridStreamState.Idle
    _presentation.value = PlayerPresentation.HIDDEN
  }

  fun setFullscreen(enabled: Boolean) {
    _presentation.value = if (enabled) {
      PlayerPresentation.FULLSCREEN
    } else {
      PlayerPresentation.DOCKED
    }
  }

  fun toggleUserAgentMode() {
    viewModelScope.launch {
      val next = settings.value.userAgentMode.toggled()
      settingsRepository.setUserAgentMode(next)
    }
  }

  fun setUserAgentMode(mode: WebViewUserAgentMode) {
    viewModelScope.launch {
      settingsRepository.setUserAgentMode(mode)
    }
  }

  fun setAudioMode(mode: AudioMode) = playbackController.setAudioMode(mode)

  fun selectVideoQuality(option: VideoQualityOption) {
    playbackController.selectVideoQuality(option, settings.value.separationQuality)
  }

  fun togglePlayPause() = playbackController.togglePlayPause()
  fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
  fun seekBy(deltaMs: Long) = playbackController.seekBy(deltaMs)
  fun undoSponsorSkip() = playbackController.undoLastSponsorSkip()
  fun dismissSponsorSkipBanner() = playbackController.dismissSponsorUndoBanner()

  class Factory(
    private val newPipeRepository: NewPipeRepository,
    private val sponsorBlockManager: SponsorBlockManager,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return HybridViewModel(
        newPipeRepository = newPipeRepository,
        sponsorBlockManager = sponsorBlockManager,
        settingsRepository = settingsRepository,
        playbackController = playbackController,
      ) as T
    }
  }
}
