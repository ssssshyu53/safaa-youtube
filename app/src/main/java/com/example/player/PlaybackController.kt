package com.example.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeAdaptiveDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubePostLiveStreamDvrDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import com.example.data.asCancellationException
import com.example.data.isCoroutineCancellation
import com.example.audio.MusiclessDownloadGate
import com.example.audio.MusiclessHold
import com.example.audio.MusiclessModelHolder
import com.example.audio.MusiclessSeparationException
import com.example.audio.MusiclessSource
import com.example.audio.SafaaRenderersFactory
import com.example.data.AppSettings
import com.example.data.AudioSeparationEngine
import com.example.data.AudioTrackOption
import com.example.data.CloudVocalRepository
import com.example.data.CloudVocalState
import com.example.data.ExtractedStreamBundle
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.NewPipeRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorCategory
import com.example.data.SponsorSegment
import com.example.data.VideoQualityOption
import com.example.data.VisualShieldMode
import com.example.vision.modesty.ModelStoreState
import com.example.vision.modesty.ModestySource
import com.example.vision.modesty.SafaaModelStores
import com.example.vision.modesty.SafaaModestyManager
import com.example.vision.modesty.SafaaThumbnailsCensor
import com.example.vision.modesty.VerifiedModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AudioMode {
  ORIGINAL,
  AI_VOCALS,
}

sealed interface OnDeviceVocalState {
  data object Idle : OnDeviceVocalState
  data class DownloadingModels(val progressPercent: Int) : OnDeviceVocalState
  data object PreparingAudio : OnDeviceVocalState
  data object Active : OnDeviceVocalState
  data class Error(val message: String) : OnDeviceVocalState
}

data class SkippedSegmentEvent(
  val segment: SponsorSegment,
  val timestampMs: Long = System.currentTimeMillis(),
)

data class PlaybackUiSnapshot(
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val currentPositionMs: Long = 0L,
  val durationMs: Long = 0L,
  val bufferedPositionMs: Long = 0L,
  val audioMode: AudioMode = AudioMode.AI_VOCALS,
  val audioEngine: AudioSeparationEngine = AudioSeparationEngine.ON_DEVICE,
  val currentBundle: ExtractedStreamBundle? = null,
  val selectedVideoQuality: VideoQualityOption? = null,
  val sponsorSegments: List<SponsorSegment> = emptyList(),
  val lastSkippedSegment: SkippedSegmentEvent? = null,
  val playerErrorMessage: String? = null,
  val isShortsMode: Boolean = false,
  val videoWidth: Int = 0,
  val videoHeight: Int = 0,
  val hasDashModestyAnalysis: Boolean = false,
)

/**
 * Single Shared Media3 ExoPlayer Controller (Singleton via SafaaContainer):
 * - Integrates Sawn's real-time on-device Spleeter ONNX vocal isolation via [SafaaRenderersFactory]
 *   ([MusiclessAudioSink] + [MusiclessAudioProcessor] + [MusiclessDownloadGate]) as the primary engine,
 *   preserving Cloud BS-RoFormer HLS as an optional fallback.
 * - Integrates Sawn's ahead-of-playback [SafaaModestyManager] + [ModestySource] + OpenGL ES 2.0
 *   [CensorRenderer] with zero unfiltered frame leaks on startup and seek.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
  private val context: Context,
  val cloudVocalRepository: CloudVocalRepository,
  private val settingsRepository: SettingsRepository,
  val modestyManager: SafaaModestyManager = SafaaModestyManager(context),
  private val mediaCache: SimpleCache? = null,
) {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val renderersFactory = SafaaRenderersFactory(context)

  val player: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
    .setAudioAttributes(
      AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .setUsage(C.USAGE_MEDIA)
        .build(),
      /* handleAudioFocus = */ true,
    )
    .setHandleAudioBecomingNoisy(true)
    .setLoadControl(
      DefaultLoadControl.Builder()
        .setBufferDurationsMs(
          /* minBufferMs = */ 15_000,
          /* maxBufferMs = */ 35_000,
          /* bufferForPlaybackMs = */ 500,
          /* bufferForPlaybackAfterRebufferMs = */ 1_000,
        )
        .build()
    )
    .build()

  private val musiclessModels: VerifiedModelStore = SafaaModelStores.musicless(context)
  private val mdxNetModels: VerifiedModelStore = SafaaModelStores.mdxNet(context)
  val musiclessModelState: StateFlow<ModelStoreState> = musiclessModels.stateFlow
  val mdxNetModelState: StateFlow<ModelStoreState> = mdxNetModels.stateFlow
  val modestyModelState: StateFlow<ModelStoreState> = modestyManager.modelStore.stateFlow

  private fun activeVocalModelStore(): VerifiedModelStore = musiclessModels

  private val _snapshot = MutableStateFlow(PlaybackUiSnapshot())
  val snapshot: StateFlow<PlaybackUiSnapshot> = _snapshot.asStateFlow()

  private val _cloudVocalState = MutableStateFlow<CloudVocalState>(CloudVocalState.Idle)
  val cloudVocalState: StateFlow<CloudVocalState> = _cloudVocalState.asStateFlow()

  private val _onDeviceVocalState = MutableStateFlow<OnDeviceVocalState>(OnDeviceVocalState.Idle)
  val onDeviceVocalState: StateFlow<OnDeviceVocalState> = _onDeviceVocalState.asStateFlow()

  private val activeSponsorMessages = mutableListOf<PlayerMessage>()
  private val ignoredSponsorUuids = mutableSetOf<String>()
  private var rawFetchedSponsorSegments: List<SponsorSegment> = emptyList()
  private val resolvedHlsStreams = mutableMapOf<String, String>()
  private var lastObservedSettings: AppSettings? = null

  private val downloadGate = MusiclessDownloadGate()
  private var separationWaiting = false
  private var modestyWaiting = false
  private var activeAudioEngine: AudioSeparationEngine = AudioSeparationEngine.ON_DEVICE
  private var desiredAudioMode: AudioMode = AudioMode.AI_VOCALS

  private var activeBundle: ExtractedStreamBundle? = null
  private var activeQualityOption: VideoQualityOption? = null
  private var activeYoutubeDataSourceFactory: DataSource.Factory? = null
  private var activeYoutubeDashDataSourceFactory: DataSource.Factory? = null
  private var activeYoutubeHlsDataSourceFactory: DataSource.Factory? = null
  private var activeRawHttpFactory: DataSource.Factory? = null
  private var activeRequestHeaders: Map<String, String> = emptyMap()
  private var activeMetadata: MediaMetadata = MediaMetadata.EMPTY
  private var activeModestyToken: ModestySource.Token? = null
  private var cloudPrepJob: Job? = null
  private var loadBundleJob: Job? = null
  private var modestyHoldJob: Job? = null

  @Volatile
  var onPlaybackSourceError: ((videoId: String, httpStatusCode: Int?, errorMessage: String) -> Unit)? = null

  private val holdListener = MusiclessHold.Listener { holding ->
    separationWaiting = holding
    updateOnDeviceHoldAndState()
  }

  private val musiclessStoreListener = VerifiedModelStore.Listener {
    updateOnDeviceHoldAndState()
  }

  private val playerListener = object : Player.Listener {
    override fun onIsPlayingChanged(isPlaying: Boolean) {
      _snapshot.update { it.copy(isPlaying = isPlaying) }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
      _snapshot.update {
        it.copy(
          isBuffering = playbackState == Player.STATE_BUFFERING,
          durationMs = player.duration.takeIf { d -> d > 0 } ?: it.durationMs,
          playerErrorMessage = if (playbackState == Player.STATE_READY) null else it.playerErrorMessage,
        )
      }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
      if (videoSize.width > 0 && videoSize.height > 0) {
        _snapshot.update {
          it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height)
        }
      }
    }

    override fun onTracksChanged(tracks: Tracks) {
      if (activeAudioEngine == AudioSeparationEngine.CLOUD_HLS &&
        desiredAudioMode == AudioMode.AI_VOCALS &&
        tracks.groups.isNotEmpty()
      ) {
        applyAudioTrackSelection(desiredAudioMode)
      }
    }

    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      _snapshot.update { it.copy(currentPositionMs = newPosition.positionMs) }
      if (reason == Player.DISCONTINUITY_REASON_SEEK ||
        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
      ) {
        val seekUs = newPosition.positionMs.coerceAtLeast(0L) * 1_000L
        modestyManager.observeSeek(seekUs)
        beginModestyHold(positionUs = seekUs, isSeek = true)
      }
    }

    override fun onPlayerError(error: PlaybackException) {
      val videoId = _snapshot.value.currentBundle?.videoId
      val musiclessFailure = findMusiclessSeparationException(error)
      if (musiclessFailure != null) {
        val msg = "تعذّر عزل الموسيقى محلياً لهذا المقطع. يمكنك التبديل إلى الصوت الأصلي فوراً."
        _onDeviceVocalState.value = OnDeviceVocalState.Error(msg)
        _snapshot.update {
          it.copy(
            isBuffering = false,
            playerErrorMessage = msg,
          )
        }
        return
      }

      val httpCode = findHttpStatusCode(error)
      if (httpCode != null && httpCode >= 400) {
        invalidateYoutubeManifestCaches()
      }
      val causeMsg = error.cause?.localizedMessage ?: error.localizedMessage
      val friendlyMessage = sanitizePlaybackErrorMessage(httpCode, causeMsg)
      _snapshot.update {
        it.copy(
          isBuffering = false,
          playerErrorMessage = friendlyMessage,
        )
      }
      if (videoId != null) {
        mainHandler.post {
          onPlaybackSourceError?.invoke(videoId, httpCode, causeMsg ?: friendlyMessage)
        }
      }
    }
  }

  private fun findHttpStatusCode(throwable: Throwable?): Int? {
    var cursor = throwable
    var depth = 0
    while (cursor != null && depth < 6) {
      if (cursor is HttpDataSource.InvalidResponseCodeException) {
        return cursor.responseCode
      }
      cursor = cursor.cause
      depth++
    }
    return null
  }

  private fun findMusiclessSeparationException(throwable: Throwable?): MusiclessSeparationException? {
    var cursor = throwable
    var depth = 0
    while (cursor != null && depth < 8) {
      if (cursor is MusiclessSeparationException) {
        return cursor
      }
      cursor = cursor.cause
      depth++
    }
    return null
  }

  init {
    YoutubeProgressiveDashManifestCreator.getCache().setMaximumSize(MAX_MANIFEST_CACHE_SIZE)
    YoutubeAdaptiveDashManifestCreator.getCache().setMaximumSize(MAX_MANIFEST_CACHE_SIZE)
    YoutubeOtfDashManifestCreator.getCache().setMaximumSize(MAX_MANIFEST_CACHE_SIZE)
    YoutubePostLiveStreamDvrDashManifestCreator.getCache().setMaximumSize(MAX_MANIFEST_CACHE_SIZE)
    player.addListener(playerListener)
    MusiclessHold.addListener(holdListener)
    musiclessModels.addListener(musiclessStoreListener)
    mdxNetModels.addListener(musiclessStoreListener)
    observeSettingsLive()
  }

  private fun observeSettingsLive() {
    controllerScope.launch {
      settingsRepository.settingsFlow.collect { next ->
        MusiclessModelHolder.setMusicWeight(next.musicSuppressionStrength.exponent)
        val prev = lastObservedSettings
        lastObservedSettings = next
        if (prev == null) return@collect

        val bundle = activeBundle ?: return@collect
        val visualChanged = prev.visualShieldMode != next.visualShieldMode ||
          prev.visualShieldCoverStyle != next.visualShieldCoverStyle ||
          prev.visualShieldStrictness != next.visualShieldStrictness ||
          prev.modestyNsfwEnabled != next.modestyNsfwEnabled ||
          prev.whitelistedChannels != next.whitelistedChannels

        if (visualChanged) {
          SafaaThumbnailsCensor.clearCache()
          restartModestyAnalysisForSettings(next)
        }

        val sponsorChanged = prev.skipSponsor != next.skipSponsor ||
          prev.skipSelfPromo != next.skipSelfPromo ||
          prev.skipInteraction != next.skipInteraction
        if (sponsorChanged && rawFetchedSponsorSegments.isNotEmpty()) {
          val enabled = next.enabledSponsorCategories()
          applySponsorSegments(rawFetchedSponsorSegments.filter { it.category in enabled })
        }

        if (prev.disableAutoDubbing != next.disableAutoDubbing && bundle.audioTracks.size > 1) {
          val preferred = NewPipeRepository.selectPreferredAudioTrack(
            tracks = bundle.audioTracks,
            disableAutoDubbing = next.disableAutoDubbing,
          )
          if (preferred != null && preferred.url != bundle.audioStreamUrl) {
            selectAudioTrack(preferred)
            return@collect
          }
        }

        val qualitySettingChanged = prev.defaultVideoQualityHeight != next.defaultVideoQualityHeight ||
          (prev.dataSaverEnabled != next.dataSaverEnabled && next.defaultVideoQualityHeight == 0)
        if (qualitySettingChanged && bundle.videoOptions.isNotEmpty()) {
          val targetHeight = when {
            next.defaultVideoQualityHeight > 0 -> next.defaultVideoQualityHeight
            next.dataSaverEnabled -> 360
            else -> 720
          }
          val chosen = NewPipeRepository.selectVideoForPreferredHeight(
            options = bundle.videoOptions,
            preferredHeight = targetHeight,
          )
          if (chosen.url != activeQualityOption?.url) {
            selectVideoQuality(chosen)
          }
        }
      }
    }
  }

  private fun restartModestyAnalysisForSettings(settings: AppSettings) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    val dashFactory = activeYoutubeDashDataSourceFactory ?: activeRawHttpFactory ?: return
    val posMs = player.currentPosition.coerceAtLeast(0L)
    val shouldPlay = downloadGate.playIntent(player.playWhenReady)
    val isWhitelisted = settings.isChannelWhitelisted(bundle.uploaderName)
    val nextToken = if (!isWhitelisted && settings.visualShieldMode != VisualShieldMode.MANUAL_ONLY) {
      modestyManager.startAnalysis(
        bundle = bundle,
        youtubeHttpFactory = dashFactory,
        mode = settings.visualShieldMode,
        coverStyle = settings.visualShieldCoverStyle,
        strictness = settings.visualShieldStrictness,
        nsfwEnabled = settings.modestyNsfwEnabled,
        requestHeaders = activeRequestHeaders,
      )
    } else {
      modestyManager.stopAnalysis()
      null
    }
    val hadToken = activeModestyToken != null
    activeModestyToken = nextToken
    _snapshot.update { it.copy(hasDashModestyAnalysis = nextToken != null) }
    if (nextToken != null || hadToken) {
      if (desiredAudioMode == AudioMode.AI_VOCALS) {
        attachOnDeviceAiMediaSourceAndPlay(positionMs = posMs, shouldAutoPlay = shouldPlay)
      } else {
        attachOriginalMediaSourceAndPlay(positionMs = posMs, shouldAutoPlay = shouldPlay)
      }
    }
  }

  private fun updateOnDeviceHoldAndState() {
    val isOnDeviceAi = desiredAudioMode == AudioMode.AI_VOCALS &&
      activeAudioEngine == AudioSeparationEngine.ON_DEVICE &&
      activeBundle != null

    val store = activeVocalModelStore()
    val modelStatus = store.status
    val waitingModels = isOnDeviceAi && modelStatus != VerifiedModelStore.Status.READY
    val shouldHold = waitingModels || (isOnDeviceAi && separationWaiting) || modestyWaiting

    if (player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE) {
      val nextPlay = downloadGate.update(shouldHold, player.playWhenReady)
      if (player.playWhenReady != nextPlay) {
        player.playWhenReady = nextPlay
      }
    }

    if (!isOnDeviceAi) {
      _onDeviceVocalState.value = OnDeviceVocalState.Idle
      return
    }

    _onDeviceVocalState.value = when {
      modelStatus == VerifiedModelStore.Status.FAILED ->
        OnDeviceVocalState.Error(
          store.error ?: "فشل تحميل نموذج عزل الموسيقى المحلي. أعد المحاولة.",
        )
      waitingModels -> OnDeviceVocalState.DownloadingModels(store.progress)
      separationWaiting -> OnDeviceVocalState.PreparingAudio
      else -> OnDeviceVocalState.Active
    }
  }

  private fun beginModestyHold(positionUs: Long, isSeek: Boolean) {
    modestyHoldJob?.cancel()
    if (activeModestyToken == null || modestyManager.isReadyForPlayback(positionUs, isSeek)) {
      if (modestyWaiting) {
        modestyWaiting = false
        updateOnDeviceHoldAndState()
      }
      return
    }
    modestyWaiting = true
    updateOnDeviceHoldAndState()
    modestyHoldJob = controllerScope.launch {
      val deadline = android.os.SystemClock.uptimeMillis() + 2_400L
      while (android.os.SystemClock.uptimeMillis() < deadline) {
        val currentPosUs = player.currentPosition.coerceAtLeast(0L) * 1_000L
        if (activeModestyToken == null || modestyManager.isReadyForPlayback(currentPosUs, isSeek)) {
          break
        }
        delay(40L)
      }
      modestyWaiting = false
      updateOnDeviceHoldAndState()
    }
  }

  fun retryOnDeviceVocalModels() {
    activeVocalModelStore().retry()
    updateOnDeviceHoldAndState()
  }

  fun resetOnDeviceVocalModels() {
    MusiclessModelHolder.closeSessions()
    controllerScope.launch(Dispatchers.IO) {
      musiclessModels.deleteAllModels()
      musiclessModels.start()
      mainHandler.post { updateOnDeviceHoldAndState() }
    }
  }

  fun retryModestyModels() {
    modestyManager.modelStore.retry()
  }

  fun resetModestyModels() {
    SafaaThumbnailsCensor.clearCache()
    SafaaThumbnailsCensor.closeAll()
    modestyManager.stopAnalysis()
    controllerScope.launch(Dispatchers.IO) {
      modestyManager.modelStore.deleteAllModels()
      modestyManager.modelStore.start()
    }
  }

  fun vocalModelsDiskBytes(): Long = musiclessModels.totalDiskBytes()

  fun modestyModelsDiskBytes(): Long = modestyManager.modelStore.totalDiskBytes()

  fun startBackgroundService() {
    runCatching {
      context.startService(Intent(context, SafaaPlaybackService::class.java))
    }
  }

  fun setLooping(enabled: Boolean) {
    player.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
  }

  private fun wrapWithDiskCache(upstream: DataSource.Factory): DataSource.Factory {
    val cache = mediaCache ?: return upstream
    return CacheDataSource.Factory()
      .setCache(cache)
      .setUpstreamDataSourceFactory(upstream)
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
  }

  /**
   * Stops and clears any currently loaded media before preparing the next video or Short so
   * codecs, Modesty analyzers, and audio buffers never overlap or freeze.
   */
  fun resetForNewMedia() {
    loadBundleJob?.cancel()
    loadBundleJob = null
    modestyHoldJob?.cancel()
    modestyHoldJob = null
    cloudPrepJob?.cancel()
    cloudPrepJob = null
    clearSponsorMessages()
    modestyManager.stopAnalysis()
    activeModestyToken = null
    downloadGate.reset()
    separationWaiting = false
    modestyWaiting = false
    player.stop()
    player.clearMediaItems()
  }

  fun isReadyOrPreparing(): Boolean =
    player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE

  fun loadStreamBundle(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption = bundle.selectedVideo,
    startPositionMs: Long = 0L,
    preserveAudioMode: Boolean = false,
    defaultAudioMode: AudioMode = AudioMode.AI_VOCALS,
    isShortsMode: Boolean = false,
    preserveIgnoredSponsors: Boolean = false,
  ) {
    startBackgroundService()
    resetForNewMedia()
    if (!preserveIgnoredSponsors) {
      ignoredSponsorUuids.clear()
    }
    setLooping(isShortsMode)

    if (!preserveAudioMode) {
      desiredAudioMode = defaultAudioMode
      _cloudVocalState.value = CloudVocalState.Idle
    }

    val downloader = OkHttpDownloader.getInstance()
    val effectiveUserAgent = bundle.customUserAgent?.takeIf { it.isNotBlank() }
      ?: OkHttpDownloader.USER_AGENT
    val effectiveCookie = if (bundle.attachCookies && downloader.enableAccountCookies) {
      runCatching {
        downloader.cookieProvider?.invoke(qualityOption.url)?.takeIf { it.isNotBlank() }
          ?: downloader.cookieProvider?.invoke("https://www.youtube.com/watch")
      }.getOrNull()
    } else {
      null
    }

    val defaultProps = mutableMapOf<String, String>()
    if (bundle.sendOriginHeaders) {
      val cleanOrigin = bundle.originUrl.trimEnd('/')
      defaultProps["Origin"] = cleanOrigin
      defaultProps["Referer"] = "$cleanOrigin/"
    }
    if (!effectiveCookie.isNullOrBlank() && OkHttpDownloader.isEligibleForYouTubeCookie(qualityOption.url)) {
      defaultProps["Cookie"] = effectiveCookie
    }

    // Sawn's YoutubeHttpDataSource protocol: POST {0x78, 0} + rn= + matched UA on /videoplayback
    val youtubeHttpFactory = SafaaYoutubeHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .setRnParameterEnabled(true)
      .setRangeParameterEnabled(false)
      .apply {
        if (defaultProps.isNotEmpty()) {
          setDefaultRequestProperties(defaultProps)
        }
      }

    val dashHttpFactory = SafaaYoutubeHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .setRnParameterEnabled(true)
      .setRangeParameterEnabled(true)
      .apply {
        if (defaultProps.isNotEmpty()) {
          setDefaultRequestProperties(defaultProps)
        }
      }

    val hlsHttpFactory = SafaaYoutubeHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .setRnParameterEnabled(false)
      .setRangeParameterEnabled(false)
      .apply {
        if (defaultProps.isNotEmpty()) {
          setDefaultRequestProperties(defaultProps)
        }
      }

    val cachedYoutubeFactory = wrapWithDiskCache(youtubeHttpFactory)
    val cachedDashFactory = wrapWithDiskCache(dashHttpFactory)
    val cachedHlsFactory = wrapWithDiskCache(hlsHttpFactory)

    val metadata = MediaMetadata.Builder()
      .setTitle(bundle.title)
      .setArtist(bundle.uploaderName)
      .setArtworkUri(bundle.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
      .build()

    activeBundle = bundle
    activeQualityOption = qualityOption
    activeYoutubeDataSourceFactory = cachedYoutubeFactory
    activeYoutubeDashDataSourceFactory = cachedDashFactory
    activeYoutubeHlsDataSourceFactory = cachedHlsFactory
    activeRawHttpFactory = youtubeHttpFactory
    activeRequestHeaders = defaultProps.toMap()
    activeMetadata = metadata

    loadBundleJob = controllerScope.launch {
      val currentSettings = settingsRepository.settingsFlow.first()
      if (activeBundle?.videoId != bundle.videoId) return@launch

      // Honor user's auto-dubbing preference unless bundle already carries a user-pinned track
      val resolvedTrack = bundle.selectedAudioTrack ?: NewPipeRepository.selectPreferredAudioTrack(
        tracks = bundle.audioTracks,
        disableAutoDubbing = currentSettings.disableAutoDubbing,
      )
      val effectiveBundle = if (resolvedTrack != null && qualityOption.isVideoOnly &&
        resolvedTrack.url != bundle.audioStreamUrl
      ) {
        bundle.copy(
          audioStreamUrl = resolvedTrack.url,
          audioBitrateKbps = resolvedTrack.bitrateKbps,
          audioMimeType = resolvedTrack.mimeType,
          selectedAudioTrack = resolvedTrack,
          audioItagItem = resolvedTrack.itagItem,
          audioDeliveryMethod = resolvedTrack.deliveryMethod,
        )
      } else if (resolvedTrack != null && bundle.selectedAudioTrack == null) {
        bundle.copy(
          selectedAudioTrack = resolvedTrack,
          audioItagItem = resolvedTrack.itagItem ?: bundle.audioItagItem,
          audioDeliveryMethod = resolvedTrack.deliveryMethod,
        )
      } else {
        bundle
      }
      activeBundle = effectiveBundle

      activeAudioEngine = AudioSeparationEngine.ON_DEVICE
      val isWhitelisted = currentSettings.isChannelWhitelisted(effectiveBundle.uploaderName)
      val modestyToken = if (!isWhitelisted &&
        currentSettings.visualShieldMode != VisualShieldMode.MANUAL_ONLY
      ) {
        modestyManager.startAnalysis(
          bundle = effectiveBundle,
          youtubeHttpFactory = dashHttpFactory,
          mode = currentSettings.visualShieldMode,
          coverStyle = currentSettings.visualShieldCoverStyle,
          strictness = currentSettings.visualShieldStrictness,
          nsfwEnabled = currentSettings.modestyNsfwEnabled,
          requestHeaders = activeRequestHeaders,
        )
      } else {
        null
      }
      activeModestyToken = modestyToken

      _snapshot.update {
        it.copy(
          currentBundle = effectiveBundle,
          selectedVideoQuality = qualityOption,
          durationMs = effectiveBundle.durationMs,
          currentPositionMs = startPositionMs,
          audioMode = desiredAudioMode,
          audioEngine = activeAudioEngine,
          lastSkippedSegment = null,
          playerErrorMessage = null,
          isShortsMode = isShortsMode,
          videoWidth = 0,
          videoHeight = 0,
          hasDashModestyAnalysis = modestyToken != null,
        )
      }

      if (modestyToken != null) {
        beginModestyHold(positionUs = startPositionMs.coerceAtLeast(0L) * 1_000L, isSeek = false)
      }

      if (desiredAudioMode == AudioMode.AI_VOCALS) {
        attachOnDeviceAiMediaSourceAndPlay(
          positionMs = startPositionMs,
          shouldAutoPlay = true,
        )
      } else {
        attachOriginalMediaSourceAndPlay(
          positionMs = startPositionMs,
          shouldAutoPlay = true,
        )
      }
    }
  }

  private fun buildYoutubeStreamMediaSource(
    url: String,
    mimeType: String,
    itagItem: ItagItem?,
    deliveryMethod: DeliveryMethod,
    isAdaptiveSingleStream: Boolean,
    durationSeconds: Long,
    cacheKey: String,
    taggedItem: MediaItem,
    progressiveFactory: DataSource.Factory,
    dashFactory: DataSource.Factory,
    hlsFactory: DataSource.Factory,
  ): MediaSource {
    if (InnerTubeFallbackExtractor.isHlsUrl(url, mimeType) || deliveryMethod == DeliveryMethod.HLS) {
      val hlsItem = taggedItem.buildUpon()
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setCustomCacheKey(cacheKey)
        .build()
      return HlsMediaSource.Factory(hlsFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(hlsItem)
    }

    val itemWithCacheKey = taggedItem.buildUpon()
      .setCustomCacheKey(cacheKey)
      .build()

    if (deliveryMethod == DeliveryMethod.DASH && itagItem != null) {
      val otfManifest = runCatching {
        val manifestString = YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(
          url,
          itagItem,
          durationSeconds,
        )
        DashManifestParser().parse(
          Uri.parse(url),
          ByteArrayInputStream(manifestString.toByteArray(StandardCharsets.UTF_8)),
        )
      }.getOrNull()
      if (otfManifest != null) {
        return DashMediaSource.Factory(
          DefaultDashChunkSource.Factory(dashFactory),
          dashFactory,
        ).createMediaSource(otfManifest, itemWithCacheKey)
      }
    }

    if (isAdaptiveSingleStream && itagItem != null) {
      val manualDashManifest = runCatching {
        val manifestString = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
          url,
          itagItem,
          durationSeconds,
        )
        DashManifestParser().parse(
          Uri.parse(url),
          ByteArrayInputStream(manifestString.toByteArray(StandardCharsets.UTF_8)),
        )
      }.getOrNull()
      if (manualDashManifest != null) {
        return DashMediaSource.Factory(
          DefaultDashChunkSource.Factory(dashFactory),
          dashFactory,
        ).createMediaSource(manualDashManifest, itemWithCacheKey)
      }
    }

    return ProgressiveMediaSource.Factory(progressiveFactory)
      .createMediaSource(itemWithCacheKey)
  }

  private fun buildStandardYouTubeMediaSource(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption,
    youtubeFactory: DataSource.Factory,
    metadata: MediaMetadata,
    separateOnDevice: Boolean,
    modestyToken: ModestySource.Token?,
  ): MediaSource {
    val dashFactory = activeYoutubeDashDataSourceFactory ?: youtubeFactory
    val hlsFactory = activeYoutubeHlsDataSourceFactory ?: youtubeFactory
    val durationSeconds = (bundle.durationMs / 1000L).coerceAtLeast(1L)

    val taggedVideoItem = MusiclessSource.mark(
      MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMediaId("${bundle.videoId}_video")
        .setMediaMetadata(metadata)
        .build(),
      separateOnDevice,
    )
    val rawVideoSource: MediaSource = buildYoutubeStreamMediaSource(
      url = qualityOption.url,
      mimeType = qualityOption.mimeType,
      itagItem = qualityOption.itagItem,
      deliveryMethod = qualityOption.deliveryMethod,
      isAdaptiveSingleStream = qualityOption.isVideoOnly,
      durationSeconds = durationSeconds,
      cacheKey = "${bundle.videoId}_v_${qualityOption.resolutionHeight}",
      taggedItem = taggedVideoItem,
      progressiveFactory = youtubeFactory,
      dashFactory = dashFactory,
      hlsFactory = hlsFactory,
    )
    val videoSource = if (modestyToken != null) ModestySource(rawVideoSource, modestyToken) else rawVideoSource

    val isHlsStream = InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType) ||
      qualityOption.deliveryMethod == DeliveryMethod.HLS
    if (isHlsStream || (!qualityOption.isVideoOnly && qualityOption.url == bundle.audioStreamUrl)) {
      return videoSource
    }

    val originalAudioItem = MusiclessSource.mark(
      MediaItem.Builder()
        .setUri(bundle.audioStreamUrl)
        .setMediaId("${bundle.videoId}_original_audio")
        .setMediaMetadata(metadata)
        .build(),
      separateOnDevice,
    )
    val originalAudioSource = buildYoutubeStreamMediaSource(
      url = bundle.audioStreamUrl,
      mimeType = bundle.audioMimeType,
      itagItem = bundle.audioItagItem,
      deliveryMethod = bundle.audioDeliveryMethod,
      isAdaptiveSingleStream = true,
      durationSeconds = durationSeconds,
      cacheKey = "${bundle.videoId}_a_${bundle.audioBitrateKbps}",
      taggedItem = originalAudioItem,
      progressiveFactory = youtubeFactory,
      dashFactory = dashFactory,
      hlsFactory = hlsFactory,
    )

    return MergingMediaSource(
      /* adjustPeriodTimeOffsets = */ true,
      /* clipDurations = */ true,
      videoSource,
      originalAudioSource,
    )
  }

  private fun buildCloudAiMergedMediaSource(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption,
    youtubeFactory: DataSource.Factory,
    metadata: MediaMetadata,
    hlsVocalStreamUrl: String,
    workerBaseUrl: String,
    apiKey: String,
    modestyToken: ModestySource.Token?,
  ): MediaSource {
    val dashFactory = activeYoutubeDashDataSourceFactory ?: youtubeFactory
    val hlsFactory = activeYoutubeHlsDataSourceFactory ?: youtubeFactory
    val durationSeconds = (bundle.durationMs / 1000L).coerceAtLeast(1L)
    val videoMediaItem = MediaItem.Builder()
      .setUri(qualityOption.url)
      .setMediaId("${bundle.videoId}_video")
      .setMediaMetadata(metadata)
      .build()
    val rawVideoSource: MediaSource = buildYoutubeStreamMediaSource(
      url = qualityOption.url,
      mimeType = qualityOption.mimeType,
      itagItem = qualityOption.itagItem,
      deliveryMethod = qualityOption.deliveryMethod,
      isAdaptiveSingleStream = qualityOption.isVideoOnly,
      durationSeconds = durationSeconds,
      cacheKey = "${bundle.videoId}_v_${qualityOption.resolutionHeight}",
      taggedItem = videoMediaItem,
      progressiveFactory = youtubeFactory,
      dashFactory = dashFactory,
      hlsFactory = hlsFactory,
    )

    val filteredVideo = FilteringMediaSource(rawVideoSource, C.TRACK_TYPE_VIDEO)
    val videoOnlySource: MediaSource = if (modestyToken != null) {
      ModestySource(filteredVideo, modestyToken)
    } else {
      filteredVideo
    }

    val cloudHeaders = mutableMapOf<String, String>()
    if (apiKey.isNotBlank() && CloudVocalRepository.isSameOriginHost(hlsVocalStreamUrl, workerBaseUrl)) {
      cloudHeaders[CloudVocalRepository.HEADER_API_KEY] = apiKey
    }

    val cloudHttpFactory = DefaultHttpDataSource.Factory()
      .setUserAgent(OkHttpDownloader.USER_AGENT)
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(20_000)
      .setReadTimeoutMs(30_000)
      .apply {
        if (cloudHeaders.isNotEmpty()) {
          setDefaultRequestProperties(cloudHeaders)
        }
      }

    val hlsAudioItem = MusiclessSource.mark(
      MediaItem.Builder()
        .setUri(hlsVocalStreamUrl)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaId("${bundle.videoId}_cloud_hls_vocals")
        .setMediaMetadata(metadata)
        .build(),
      /* separateOnDevice = */ false,
    )
    val hlsAudioSource = HlsMediaSource.Factory(cloudHttpFactory)
      .setAllowChunklessPreparation(true)
      .createMediaSource(hlsAudioItem)

    return MergingMediaSource(
      /* adjustPeriodTimeOffsets = */ true,
      /* clipDurations = */ true,
      videoOnlySource,
      hlsAudioSource,
    )
  }

  private fun attachOriginalMediaSourceAndPlay(
    positionMs: Long,
    shouldAutoPlay: Boolean,
  ) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    val factory = activeYoutubeDataSourceFactory ?: return

    downloadGate.reset()
    _onDeviceVocalState.value = OnDeviceVocalState.Idle
    modestyManager.observeSeek(positionMs.coerceAtLeast(0L) * 1_000L)

    val source = buildStandardYouTubeMediaSource(
      bundle = bundle,
      qualityOption = quality,
      youtubeFactory = factory,
      metadata = activeMetadata,
      separateOnDevice = false,
      modestyToken = activeModestyToken,
    )
    player.setMediaSource(source, positionMs.coerceAtLeast(0L))
    player.prepare()
    val holdNow = modestyWaiting
    player.playWhenReady = if (holdNow) downloadGate.update(true, shouldAutoPlay) else shouldAutoPlay
    if (holdNow) updateOnDeviceHoldAndState()

    val segments = _snapshot.value.sponsorSegments
    if (segments.isNotEmpty()) {
      applySponsorSegments(segments)
    }
  }

  private fun attachOnDeviceAiMediaSourceAndPlay(
    positionMs: Long,
    shouldAutoPlay: Boolean,
  ) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    val factory = activeYoutubeDataSourceFactory ?: return

    _cloudVocalState.value = CloudVocalState.Idle
    val store = activeVocalModelStore()
    store.start()
    modestyManager.observeSeek(positionMs.coerceAtLeast(0L) * 1_000L)

    val source = buildStandardYouTubeMediaSource(
      bundle = bundle,
      qualityOption = quality,
      youtubeFactory = factory,
      metadata = activeMetadata,
      separateOnDevice = true,
      modestyToken = activeModestyToken,
    )
    downloadGate.reset()
    val waitingModels = store.status != VerifiedModelStore.Status.READY
    val initialPlay = downloadGate.update(waitingModels || separationWaiting || modestyWaiting, shouldAutoPlay)
    player.setMediaSource(source, positionMs.coerceAtLeast(0L))
    player.prepare()
    player.playWhenReady = initialPlay
    updateOnDeviceHoldAndState()

    val segments = _snapshot.value.sponsorSegments
    if (segments.isNotEmpty()) {
      applySponsorSegments(segments)
    }
  }

  private fun attachCloudAiMediaSourceAndPlay(
    hlsVocalStreamUrl: String,
    workerBaseUrl: String,
    apiKey: String,
    positionMs: Long,
    shouldAutoPlay: Boolean,
  ) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    val factory = activeYoutubeDataSourceFactory ?: return

    downloadGate.reset()
    _onDeviceVocalState.value = OnDeviceVocalState.Idle
    modestyManager.observeSeek(positionMs.coerceAtLeast(0L) * 1_000L)

    val mergedSource = buildCloudAiMergedMediaSource(
      bundle = bundle,
      qualityOption = quality,
      youtubeFactory = factory,
      metadata = activeMetadata,
      hlsVocalStreamUrl = hlsVocalStreamUrl,
      workerBaseUrl = workerBaseUrl,
      apiKey = apiKey,
      modestyToken = activeModestyToken,
    )
    player.setMediaSource(mergedSource, positionMs.coerceAtLeast(0L))
    player.prepare()
    player.playWhenReady = shouldAutoPlay

    val segments = _snapshot.value.sponsorSegments
    if (segments.isNotEmpty()) {
      applySponsorSegments(segments)
    }
  }

  private fun activateCloudAiVocalsMode(
    targetPositionMs: Long,
    forceRetry: Boolean,
    allowLargeFallbackUpload: Boolean,
  ) {
    val bundle = activeBundle ?: return

    cloudPrepJob?.cancel()
    player.playWhenReady = false
    downloadGate.reset()
    _onDeviceVocalState.value = OnDeviceVocalState.Idle
    _snapshot.update { it.copy(audioMode = AudioMode.AI_VOCALS, playerErrorMessage = null) }

    cloudPrepJob = controllerScope.launch {
      try {
        val currentSettings = settingsRepository.settingsFlow.first()
        val baseUrl = currentSettings.cloudApiBaseUrl
        val apiKey = currentSettings.cloudApiKey

        val cachedHlsUrl = if (forceRetry || allowLargeFallbackUpload) null else resolvedHlsStreams[bundle.videoId]
        if (!cachedHlsUrl.isNullOrBlank()) {
          _cloudVocalState.value = CloudVocalState.Ready(
            videoId = bundle.videoId,
            streamUrl = cachedHlsUrl,
            fromCache = true,
          )
          attachCloudAiMediaSourceAndPlay(
            hlsVocalStreamUrl = cachedHlsUrl,
            workerBaseUrl = baseUrl,
            apiKey = apiKey,
            positionMs = targetPositionMs,
            shouldAutoPlay = true,
          )
          return@launch
        }

        val result = cloudVocalRepository.resolveCloudVocalStream(
          bundle = bundle,
          baseUrl = baseUrl,
          apiKey = apiKey,
          allowLargeFallbackUpload = allowLargeFallbackUpload,
          onState = { state ->
            if (desiredAudioMode == AudioMode.AI_VOCALS &&
              activeAudioEngine == AudioSeparationEngine.CLOUD_HLS &&
              activeBundle?.videoId == bundle.videoId
            ) {
              _cloudVocalState.value = state
            }
          },
        )

        if (desiredAudioMode != AudioMode.AI_VOCALS ||
          activeAudioEngine != AudioSeparationEngine.CLOUD_HLS ||
          activeBundle?.videoId != bundle.videoId
        ) {
          return@launch
        }

        val ready = result.getOrNull()
        if (ready != null) {
          resolvedHlsStreams[bundle.videoId] = ready.streamUrl
          _cloudVocalState.value = ready
          attachCloudAiMediaSourceAndPlay(
            hlsVocalStreamUrl = ready.streamUrl,
            workerBaseUrl = baseUrl,
            apiKey = apiKey,
            positionMs = targetPositionMs,
            shouldAutoPlay = true,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        if (t.isCoroutineCancellation()) throw t.asCancellationException()
        if (activeBundle?.videoId == bundle.videoId &&
          _cloudVocalState.value !is CloudVocalState.FallbackUploadRequired
        ) {
          _cloudVocalState.value = CloudVocalState.Error(
            videoId = bundle.videoId,
            message = t.localizedMessage ?: "تعذّر تجهيز العزل السحابي.",
          )
        }
      }
    }
  }

  fun selectVideoQuality(option: VideoQualityOption) {
    val bundle = _snapshot.value.currentBundle ?: return
    if (option.url == _snapshot.value.selectedVideoQuality?.url) return
    val currentPos = player.currentPosition.coerceAtLeast(0L)
    val segments = _snapshot.value.sponsorSegments
    loadStreamBundle(
      bundle = bundle,
      qualityOption = option,
      startPositionMs = currentPos,
      preserveAudioMode = true,
      isShortsMode = _snapshot.value.isShortsMode,
      preserveIgnoredSponsors = true,
    )
    applySponsorSegments(segments)
  }

  /** Switches active audio track (e.g. Original vs Dubbed) while preserving current playback second. */
  fun selectAudioTrack(track: AudioTrackOption) {
    val bundle = _snapshot.value.currentBundle ?: return
    if (track.url == bundle.audioStreamUrl) return
    val currentPos = player.currentPosition.coerceAtLeast(0L)
    val segments = _snapshot.value.sponsorSegments
    val updatedBundle = bundle.copy(
      audioStreamUrl = track.url,
      audioBitrateKbps = track.bitrateKbps,
      audioMimeType = track.mimeType,
      selectedAudioTrack = track,
      audioItagItem = track.itagItem,
      audioDeliveryMethod = track.deliveryMethod,
    )
    val adaptiveQuality = if (activeQualityOption?.isVideoOnly == false) {
      updatedBundle.videoOptions.firstOrNull { it.isVideoOnly }
        ?: activeQualityOption
        ?: updatedBundle.selectedVideo
    } else {
      activeQualityOption ?: updatedBundle.selectedVideo
    }
    loadStreamBundle(
      bundle = updatedBundle,
      qualityOption = adaptiveQuality,
      startPositionMs = currentPos,
      preserveAudioMode = true,
      isShortsMode = _snapshot.value.isShortsMode,
      preserveIgnoredSponsors = true,
    )
    applySponsorSegments(segments)
  }

  fun retryCloudVocalSeparation() {
    val posMs = player.currentPosition.coerceAtLeast(0L)
    desiredAudioMode = AudioMode.AI_VOCALS
    activeAudioEngine = AudioSeparationEngine.ON_DEVICE
    retryOnDeviceVocalModels()
    attachOnDeviceAiMediaSourceAndPlay(positionMs = posMs, shouldAutoPlay = true)
  }

  /** User explicitly confirmed uploading a large (> 12 MB) audio file after HTTP 422. */
  fun confirmLargeFallbackUpload() {
    val posMs = player.currentPosition.coerceAtLeast(0L)
    desiredAudioMode = AudioMode.AI_VOCALS
    activateCloudAiVocalsMode(
      targetPositionMs = posMs,
      forceRetry = true,
      allowLargeFallbackUpload = true,
    )
  }

  fun setAudioMode(mode: AudioMode) {
    val previousMode = desiredAudioMode
    desiredAudioMode = mode
    _snapshot.update { it.copy(audioMode = mode, playerErrorMessage = null) }

    val posMs = player.currentPosition.coerceAtLeast(0L)
    val hasActiveStream = activeBundle != null &&
      activeQualityOption != null &&
      activeYoutubeDataSourceFactory != null

    when (mode) {
      AudioMode.ORIGINAL -> {
        cloudPrepJob?.cancel()
        cloudPrepJob = null
        downloadGate.reset()
        _cloudVocalState.value = CloudVocalState.Idle
        _onDeviceVocalState.value = OnDeviceVocalState.Idle
        if (hasActiveStream && (previousMode != AudioMode.ORIGINAL || player.playbackState == Player.STATE_IDLE)) {
          attachOriginalMediaSourceAndPlay(
            positionMs = posMs,
            shouldAutoPlay = true,
          )
        }
      }

      AudioMode.AI_VOCALS -> {
        if (!hasActiveStream) return
        activeAudioEngine = AudioSeparationEngine.ON_DEVICE
        _snapshot.update { it.copy(audioEngine = AudioSeparationEngine.ON_DEVICE) }
        attachOnDeviceAiMediaSourceAndPlay(
          positionMs = posMs,
          shouldAutoPlay = true,
        )
      }
    }
  }

  private fun applyAudioTrackSelection(mode: AudioMode) {
    val audioGroups = player.currentTracks.groups
      .filter { it.type == C.TRACK_TYPE_AUDIO }
    if (audioGroups.isEmpty()) return

    val chosenGroup = if (mode == AudioMode.AI_VOCALS) {
      audioGroups.lastOrNull()
    } else {
      audioGroups.firstOrNull()
    }

    if (chosenGroup != null) {
      val params = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .addOverride(TrackSelectionOverride(chosenGroup.mediaTrackGroup, listOf(0)))
        .build()
      player.trackSelectionParameters = params
    }
  }

  fun setFetchedSponsorSegments(
    allSegments: List<SponsorSegment>,
    enabledCategories: Set<SponsorCategory>,
  ) {
    rawFetchedSponsorSegments = allSegments
    applySponsorSegments(allSegments.filter { it.category in enabledCategories })
  }

  fun applySponsorSegments(segments: List<SponsorSegment>) {
    clearSponsorMessages()
    _snapshot.update { it.copy(sponsorSegments = segments) }

    for (segment in segments) {
      val message = player.createMessage { _, _ ->
        if (segment.uuid in ignoredSponsorUuids) return@createMessage
        if (player.currentPosition in (segment.startMs - 400)..(segment.endMs - 200)) {
          player.seekTo(segment.endMs)
          _snapshot.update {
            it.copy(lastSkippedSegment = SkippedSegmentEvent(segment = segment))
          }
        }
      }
        .setLooper(Looper.getMainLooper())
        .setPosition(segment.startMs)
        .setDeleteAfterDelivery(false)
        .send()
      activeSponsorMessages.add(message)
    }
  }

  fun undoLastSponsorSkip() {
    val event = _snapshot.value.lastSkippedSegment ?: return
    ignoredSponsorUuids.add(event.segment.uuid)
    player.seekTo(event.segment.startMs)
    _snapshot.update { it.copy(lastSkippedSegment = null) }
  }

  fun dismissSponsorUndoBanner() {
    _snapshot.update { it.copy(lastSkippedSegment = null) }
  }

  fun togglePlayPause() {
    if (downloadGate.isBlocked) {
      val nextIntent = !downloadGate.playIntent(player.playWhenReady)
      player.playWhenReady = downloadGate.request(nextIntent)
    } else {
      if (player.isPlaying) player.pause() else player.play()
    }
  }

  fun pause() {
    if (downloadGate.isBlocked) {
      downloadGate.request(false)
    }
    player.pause()
  }

  fun seekTo(positionMs: Long) {
    val clamped = positionMs.coerceIn(0L, _snapshot.value.durationMs.coerceAtLeast(1L))
    modestyManager.observeSeek(clamped * 1_000L)
    player.seekTo(clamped)
    _snapshot.update { it.copy(currentPositionMs = clamped) }
  }

  fun seekBy(deltaMs: Long) {
    seekTo(player.currentPosition + deltaMs)
  }

  fun pollPlaybackProgress() {
    val current = _snapshot.value
    val pos = player.currentPosition.coerceAtLeast(0L)
    val buf = player.bufferedPosition.coerceAtLeast(0L)
    val dur = player.duration.takeIf { it > 0 } ?: current.durationMs
    val playing = player.isPlaying
    val buffering = player.playbackState == Player.STATE_BUFFERING

    if (pos == current.currentPositionMs &&
      buf == current.bufferedPositionMs &&
      dur == current.durationMs &&
      playing == current.isPlaying &&
      buffering == current.isBuffering
    ) {
      return
    }

    _snapshot.update {
      it.copy(
        currentPositionMs = pos,
        bufferedPositionMs = buf,
        durationMs = dur,
        isPlaying = playing,
        isBuffering = buffering,
      )
    }
  }

  fun cancelPendingCloudJob() {
    cloudPrepJob?.cancel()
    cloudPrepJob = null
  }

  fun mediaCacheSizeBytes(): Long = runCatching { mediaCache?.cacheSpace ?: 0L }.getOrDefault(0L)

  fun clearMediaCache(): Long {
    val cache = mediaCache ?: return 0L
    val before = runCatching { cache.cacheSpace }.getOrDefault(0L)
    runCatching {
      val keys = cache.keys.toList()
      for (key in keys) {
        cache.removeResource(key)
      }
    }
    val after = runCatching { cache.cacheSpace }.getOrDefault(0L)
    return (before - after).coerceAtLeast(0L)
  }

  fun stopAndClear() {
    resetForNewMedia()
    ignoredSponsorUuids.clear()
    rawFetchedSponsorSegments = emptyList()
    desiredAudioMode = AudioMode.AI_VOCALS
    activeBundle = null
    activeQualityOption = null
    activeYoutubeDataSourceFactory = null
    activeYoutubeDashDataSourceFactory = null
    activeYoutubeHlsDataSourceFactory = null
    activeRawHttpFactory = null
    activeRequestHeaders = emptyMap()
    activeMetadata = MediaMetadata.EMPTY
    _cloudVocalState.value = CloudVocalState.Idle
    _onDeviceVocalState.value = OnDeviceVocalState.Idle
    _snapshot.value = PlaybackUiSnapshot()
  }

  private fun clearSponsorMessages() {
    activeSponsorMessages.forEach { msg -> runCatching { msg.cancel() } }
    activeSponsorMessages.clear()
  }

  companion object {
    private const val MAX_MANIFEST_CACHE_SIZE = 500
    private val ARABIC_CHAR_REGEX = Regex("[\\u0600-\\u06FF]")
    private val RAW_TECH_TOKENS = listOf(
      "ERROR_CODE",
      "Exception",
      "Coroutine",
      "StandaloneCoroutine",
      "cancelled",
      "length=",
      "index=",
      "java.",
      "kotlin.",
      "androidx.",
      "com.",
      "at ",
    )

    fun invalidateYoutubeManifestCaches() {
      runCatching { YoutubeProgressiveDashManifestCreator.getCache().clear() }
      runCatching { YoutubeAdaptiveDashManifestCreator.getCache().clear() }
      runCatching { YoutubeOtfDashManifestCreator.getCache().clear() }
      runCatching { YoutubePostLiveStreamDvrDashManifestCreator.getCache().clear() }
    }

    fun sanitizePlaybackErrorMessage(httpCode: Int?, rawMessage: String?): String {
      return when (httpCode) {
        403, 410 -> "انتهت صلاحية رابط البث مؤقتاً — جاري التحديث أو اضغط إعادة المحاولة"
        404 -> "المقطع غير متاح حالياً"
        else -> {
          val candidate = rawMessage?.trim()
          val isSafeArabic = !candidate.isNullOrBlank() &&
            ARABIC_CHAR_REGEX.containsMatchIn(candidate) &&
            RAW_TECH_TOKENS.none { token -> candidate.contains(token, ignoreCase = true) }
          if (isSafeArabic) candidate!! else "تعذّر تشغيل الفيديو حالياً، يرجى إعادة المحاولة"
        }
      }
    }
  }
}
