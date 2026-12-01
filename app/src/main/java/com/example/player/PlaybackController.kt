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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.data.CloudVocalRepository
import com.example.data.CloudVocalState
import com.example.data.ExtractedStreamBundle
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorSegment
import com.example.data.VideoQualityOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
  val currentBundle: ExtractedStreamBundle? = null,
  val selectedVideoQuality: VideoQualityOption? = null,
  val sponsorSegments: List<SponsorSegment> = emptyList(),
  val lastSkippedSegment: SkippedSegmentEvent? = null,
  val playerErrorMessage: String? = null,
  val isShortsMode: Boolean = false,
)

/**
 * Single Shared Media3 ExoPlayer Controller (Singleton via SafaaContainer):
 * - Fast 1500ms initial buffer (`DefaultLoadControl`) with bounded 30s memory ceiling.
 * - Cleanly executes `stop()` + `clearMediaItems()` and cancels all previous video network/polling
 *   jobs before switching videos or Shorts so zero audio/video overlap or codec stalls occur.
 * - Supports V4 Disband + ZeroGPU + Kaggle (`progress_stage` + smart polling + 422 fallback confirm).
 */
@OptIn(UnstableApi::class)
class PlaybackController(
  private val context: Context,
  val cloudVocalRepository: CloudVocalRepository,
  private val settingsRepository: SettingsRepository,
  private val mediaCache: SimpleCache? = null,
) {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val renderersFactory = DefaultRenderersFactory(context)
    .setEnableDecoderFallback(true)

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
          /* maxBufferMs = */ 30_000,
          /* bufferForPlaybackMs = */ 1_500,
          /* bufferForPlaybackAfterRebufferMs = */ 2_000,
        )
        .build()
    )
    .build()

  private val _snapshot = MutableStateFlow(PlaybackUiSnapshot())
  val snapshot: StateFlow<PlaybackUiSnapshot> = _snapshot.asStateFlow()

  private val _cloudVocalState = MutableStateFlow<CloudVocalState>(CloudVocalState.Idle)
  val cloudVocalState: StateFlow<CloudVocalState> = _cloudVocalState.asStateFlow()

  private val activeSponsorMessages = mutableListOf<PlayerMessage>()
  private val ignoredSponsorUuids = mutableSetOf<String>()
  private val resolvedHlsStreams = mutableMapOf<String, String>()

  private var desiredAudioMode: AudioMode = AudioMode.AI_VOCALS

  private var activeBundle: ExtractedStreamBundle? = null
  private var activeQualityOption: VideoQualityOption? = null
  private var activeYoutubeDataSourceFactory: DataSource.Factory? = null
  private var activeMetadata: MediaMetadata = MediaMetadata.EMPTY
  private var cloudPrepJob: Job? = null

  @Volatile
  var onPlaybackSourceError: ((videoId: String, httpStatusCode: Int?, errorMessage: String) -> Unit)? = null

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

    override fun onTracksChanged(tracks: Tracks) {
      if (tracks.groups.isNotEmpty()) {
        applyAudioTrackSelection(desiredAudioMode)
      }
    }

    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      _snapshot.update { it.copy(currentPositionMs = newPosition.positionMs) }
    }

    override fun onPlayerError(error: PlaybackException) {
      val videoId = _snapshot.value.currentBundle?.videoId
      val httpCode = findHttpStatusCode(error)
      val causeMsg = error.cause?.localizedMessage ?: error.localizedMessage ?: "تعذّر تشغيل الفيديو"
      val detailedMessage = buildString {
        append("خطأ المشغل (")
        append(error.errorCodeName)
        if (httpCode != null) {
          append(" · HTTP ")
          append(httpCode)
        }
        append("): ")
        append(causeMsg)
      }
      _snapshot.update {
        it.copy(
          isBuffering = false,
          playerErrorMessage = detailedMessage,
        )
      }
      if (videoId != null) {
        mainHandler.post {
          onPlaybackSourceError?.invoke(videoId, httpCode, causeMsg)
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

  init {
    player.addListener(playerListener)
  }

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
   * codecs and audio buffers never overlap or freeze.
   */
  fun resetForNewMedia() {
    cloudPrepJob?.cancel()
    cloudPrepJob = null
    clearSponsorMessages()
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

    val youtubeHttpFactory = DefaultHttpDataSource.Factory()
      .setUserAgent(effectiveUserAgent)
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .apply {
        if (defaultProps.isNotEmpty()) {
          setDefaultRequestProperties(defaultProps)
        }
      }

    val cachedYoutubeFactory = wrapWithDiskCache(youtubeHttpFactory)

    val metadata = MediaMetadata.Builder()
      .setTitle(bundle.title)
      .setArtist(bundle.uploaderName)
      .setArtworkUri(bundle.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
      .build()

    activeBundle = bundle
    activeQualityOption = qualityOption
    activeYoutubeDataSourceFactory = cachedYoutubeFactory
    activeMetadata = metadata

    _snapshot.update {
      it.copy(
        currentBundle = bundle,
        selectedVideoQuality = qualityOption,
        durationMs = bundle.durationMs,
        currentPositionMs = startPositionMs,
        audioMode = desiredAudioMode,
        lastSkippedSegment = null,
        playerErrorMessage = null,
        isShortsMode = isShortsMode,
      )
    }

    if (desiredAudioMode == AudioMode.AI_VOCALS) {
      activateCloudAiVocalsMode(
        targetPositionMs = startPositionMs,
        forceRetry = false,
        allowLargeFallbackUpload = false,
      )
    } else {
      attachOriginalMediaSourceAndPlay(
        positionMs = startPositionMs,
        shouldAutoPlay = true,
      )
    }
  }

  private fun buildOriginalMediaSource(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption,
    youtubeFactory: DataSource.Factory,
    metadata: MediaMetadata,
  ): MediaSource {
    val isHlsStream = InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType)
    if (isHlsStream) {
      val hlsMediaItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaId("${bundle.videoId}_hls")
        .setMediaMetadata(metadata)
        .build()
      return HlsMediaSource.Factory(youtubeFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(hlsMediaItem)
    }

    val videoMediaItem = MediaItem.Builder()
      .setUri(qualityOption.url)
      .setMediaId("${bundle.videoId}_video")
      .setMediaMetadata(metadata)
      .build()
    val videoSource = ProgressiveMediaSource.Factory(youtubeFactory)
      .createMediaSource(videoMediaItem)

    if (!qualityOption.isVideoOnly && qualityOption.url == bundle.audioStreamUrl) {
      return videoSource
    }

    val originalAudioItem = MediaItem.Builder()
      .setUri(bundle.audioStreamUrl)
      .setMediaId("${bundle.videoId}_original_audio")
      .build()
    val originalAudioSource = ProgressiveMediaSource.Factory(youtubeFactory)
      .createMediaSource(originalAudioItem)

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
  ): MediaSource {
    val rawVideoSource: MediaSource = if (InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType)) {
      val hlsVideoItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaId("${bundle.videoId}_hls_video")
        .setMediaMetadata(metadata)
        .build()
      HlsMediaSource.Factory(youtubeFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(hlsVideoItem)
    } else {
      val videoMediaItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMediaId("${bundle.videoId}_video")
        .setMediaMetadata(metadata)
        .build()
      ProgressiveMediaSource.Factory(youtubeFactory)
        .createMediaSource(videoMediaItem)
    }

    // Strip any muxed original audio track from progressive/HLS video so zero music can leak into AI_VOCALS
    val videoOnlySource = FilteringMediaSource(rawVideoSource, C.TRACK_TYPE_VIDEO)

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

    val hlsAudioItem = MediaItem.Builder()
      .setUri(hlsVocalStreamUrl)
      .setMimeType(MimeTypes.APPLICATION_M3U8)
      .setMediaId("${bundle.videoId}_cloud_hls_vocals")
      .build()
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

    val source = buildOriginalMediaSource(bundle, quality, factory, activeMetadata)
    player.setMediaSource(source, positionMs.coerceAtLeast(0L))
    player.prepare()
    player.playWhenReady = shouldAutoPlay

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

    val mergedSource = buildCloudAiMergedMediaSource(
      bundle = bundle,
      qualityOption = quality,
      youtubeFactory = factory,
      metadata = activeMetadata,
      hlsVocalStreamUrl = hlsVocalStreamUrl,
      workerBaseUrl = workerBaseUrl,
      apiKey = apiKey,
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
            if (desiredAudioMode == AudioMode.AI_VOCALS && activeBundle?.videoId == bundle.videoId) {
              _cloudVocalState.value = state
            }
          },
        )

        if (desiredAudioMode != AudioMode.AI_VOCALS || activeBundle?.videoId != bundle.videoId) {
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

  fun retryCloudVocalSeparation() {
    val posMs = player.currentPosition.coerceAtLeast(0L)
    desiredAudioMode = AudioMode.AI_VOCALS
    activateCloudAiVocalsMode(
      targetPositionMs = posMs,
      forceRetry = true,
      allowLargeFallbackUpload = false,
    )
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
    val hasActiveStream = activeBundle != null && activeQualityOption != null && activeYoutubeDataSourceFactory != null

    when (mode) {
      AudioMode.ORIGINAL -> {
        cloudPrepJob?.cancel()
        cloudPrepJob = null
        _cloudVocalState.value = CloudVocalState.Idle
        if (hasActiveStream && (previousMode != AudioMode.ORIGINAL || player.playbackState == Player.STATE_IDLE)) {
          attachOriginalMediaSourceAndPlay(
            positionMs = posMs,
            shouldAutoPlay = true,
          )
        } else {
          applyAudioTrackSelection(AudioMode.ORIGINAL)
        }
      }

      AudioMode.AI_VOCALS -> {
        if (hasActiveStream) {
          activateCloudAiVocalsMode(
            targetPositionMs = posMs,
            forceRetry = false,
            allowLargeFallbackUpload = false,
          )
        }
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
    if (player.isPlaying) player.pause() else player.play()
  }

  fun pause() {
    player.pause()
  }

  fun seekTo(positionMs: Long) {
    val clamped = positionMs.coerceIn(0L, _snapshot.value.durationMs.coerceAtLeast(1L))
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
    desiredAudioMode = AudioMode.AI_VOCALS
    activeBundle = null
    activeQualityOption = null
    activeYoutubeDataSourceFactory = null
    activeMetadata = MediaMetadata.EMPTY
    _cloudVocalState.value = CloudVocalState.Idle
    _snapshot.value = PlaybackUiSnapshot()
  }

  private fun clearSponsorMessages() {
    activeSponsorMessages.forEach { msg -> runCatching { msg.cancel() } }
    activeSponsorMessages.clear()
  }
}
