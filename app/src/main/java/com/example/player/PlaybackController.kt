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
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.audio.AudioChunkPipeline
import com.example.audio.SeparationQuality
import com.example.audio.SeparationTelemetry
import com.example.audio.VirtualVocalWavDataSource
import com.example.audio.WavHeaderBuilder
import com.example.data.ExtractedStreamBundle
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.OkHttpDownloader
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
  val isPreparingAiFirstChunk: Boolean = false,
  val currentPositionMs: Long = 0L,
  val durationMs: Long = 0L,
  val bufferedPositionMs: Long = 0L,
  val audioMode: AudioMode = AudioMode.ORIGINAL,
  val currentBundle: ExtractedStreamBundle? = null,
  val selectedVideoQuality: VideoQualityOption? = null,
  val sponsorSegments: List<SponsorSegment> = emptyList(),
  val lastSkippedSegment: SkippedSegmentEvent? = null,
  val playerErrorMessage: String? = null,
)

/**
 * Central Playback Engine managing ExoPlayer with:
 * - Zero-latency Original Audio playback (never attaches [VirtualVocalWavDataSource] in ORIGINAL mode,
 *   preventing ONNX/WAV preparation from blocking video rendering).
 * - Progressive first-chunk AI preparation in AI_VOCALS mode: prepares ONLY the 1st vocal chunk
 *   with live percentage progress before swapping to the virtual AI WAV track and starting immediately.
 * - [DefaultHttpDataSource.Factory] configured with valid per-client User-Agent, cross-protocol
 *   redirects, and origin/cookie headers when required to prevent HTTP 403 rejections.
 * - Visible ExoPlayer error diagnostics in [PlaybackUiSnapshot.playerErrorMessage].
 */
@OptIn(UnstableApi::class)
class PlaybackController(
  private val context: Context,
  val pipeline: AudioChunkPipeline,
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
          /* minBufferMs = */ 6_000,
          /* maxBufferMs = */ 25_000,
          /* bufferForPlaybackMs = */ 1_200,
          /* bufferForPlaybackAfterRebufferMs = */ 2_000,
        )
        .build()
    )
    .build()

  private val _snapshot = MutableStateFlow(PlaybackUiSnapshot())
  val snapshot: StateFlow<PlaybackUiSnapshot> = _snapshot.asStateFlow()

  val telemetry: StateFlow<SeparationTelemetry> = pipeline.telemetry

  private val activeSponsorMessages = mutableListOf<PlayerMessage>()
  private val ignoredSponsorUuids = mutableSetOf<String>()

  private var desiredAudioMode: AudioMode = AudioMode.ORIGINAL
  private var tracksAppliedForCurrentMedia = false

  private var activeBundle: ExtractedStreamBundle? = null
  private var activeQualityOption: VideoQualityOption? = null
  private var activeDataSourceFactory: DataSource.Factory? = null
  private var activeMetadata: MediaMetadata = MediaMetadata.EMPTY
  private var aiPrepJob: Job? = null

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
      if (!tracksAppliedForCurrentMedia && tracks.groups.isNotEmpty()) {
        tracksAppliedForCurrentMedia = true
        applyAudioTrackSelection(desiredAudioMode)
      }
    }

    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      if (reason == Player.DISCONTINUITY_REASON_SEEK && desiredAudioMode == AudioMode.AI_VOCALS) {
        val targetChunk = WavHeaderBuilder.positionMsToChunkIndex(
          positionMs = newPosition.positionMs,
          chunkSamples = pipeline.activeStepSamples,
        )
        pipeline.onSeekToChunk(targetChunk)
      }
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
          isPreparingAiFirstChunk = false,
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

  /**
   * Loads an [ExtractedStreamBundle].
   * - In [AudioMode.ORIGINAL]: attaches ONLY the direct video (+ original audio) tracks — never
   *   [VirtualVocalWavDataSource] — so video starts playing instantly with zero AI overhead.
   * - In [AudioMode.AI_VOCALS]: prepares ONLY the first vocal chunk with live progress updates
   *   and starts playback immediately once chunk #1 completes.
   */
  fun loadStreamBundle(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption = bundle.selectedVideo,
    separationQuality: SeparationQuality = SeparationQuality.ULTRA_FAST,
    startPositionMs: Long = 0L,
    preserveAudioMode: Boolean = false,
  ) {
    startBackgroundService()
    aiPrepJob?.cancel()
    aiPrepJob = null
    clearSponsorMessages()
    ignoredSponsorUuids.clear()

    if (!preserveAudioMode) {
      desiredAudioMode = AudioMode.ORIGINAL
      pipeline.pauseProcessing()
    }

    val downloader = OkHttpDownloader.getInstance()
    val effectiveUserAgent = bundle.customUserAgent?.takeIf { it.isNotBlank() }
      ?: OkHttpDownloader.USER_AGENT
    val effectiveCookie = if (bundle.attachCookies) {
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

    // DefaultHttpDataSource with explicit valid User-Agent & cross-protocol redirects
    val httpFactory = DefaultHttpDataSource.Factory()
      .setUserAgent(effectiveUserAgent)
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .apply {
        if (defaultProps.isNotEmpty()) {
          setDefaultRequestProperties(defaultProps)
        }
      }

    pipeline.configureTrack(
      videoId = bundle.videoId,
      audioStreamUrl = bundle.audioStreamUrl,
      durationMs = bundle.durationMs,
      quality = separationQuality,
      customUserAgent = effectiveUserAgent,
      cookieHeader = effectiveCookie,
      sendOriginHeaders = bundle.sendOriginHeaders,
      originUrl = bundle.originUrl,
    )

    val metadata = MediaMetadata.Builder()
      .setTitle(bundle.title)
      .setArtist(bundle.uploaderName)
      .setArtworkUri(bundle.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
      .build()

    activeBundle = bundle
    activeQualityOption = qualityOption
    activeDataSourceFactory = httpFactory
    activeMetadata = metadata

    _snapshot.update {
      it.copy(
        currentBundle = bundle,
        selectedVideoQuality = qualityOption,
        durationMs = bundle.durationMs,
        currentPositionMs = startPositionMs,
        audioMode = desiredAudioMode,
        isPreparingAiFirstChunk = false,
        lastSkippedSegment = null,
        playerErrorMessage = null,
      )
    }

    if (desiredAudioMode == AudioMode.AI_VOCALS &&
      !InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType)
    ) {
      activateAiVocalsMode(startPositionMs, shouldAutoPlay = true)
    } else {
      attachMediaSourceAndPlay(
        mode = AudioMode.ORIGINAL,
        positionMs = startPositionMs,
        shouldAutoPlay = true,
      )
    }
  }

  private fun buildMediaSourceForMode(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption,
    dataSourceFactory: DataSource.Factory,
    metadata: MediaMetadata,
    mode: AudioMode,
  ): MediaSource {
    val isHlsStream = InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType)
    if (isHlsStream) {
      val hlsMediaItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaId("${bundle.videoId}_hls")
        .setMediaMetadata(metadata)
        .build()
      return HlsMediaSource.Factory(dataSourceFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(hlsMediaItem)
    }

    val videoMediaItem = MediaItem.Builder()
      .setUri(qualityOption.url)
      .setMediaId("${bundle.videoId}_video")
      .setMediaMetadata(metadata)
      .build()
    val videoSource = ProgressiveMediaSource.Factory(dataSourceFactory)
      .createMediaSource(videoMediaItem)

    return when (mode) {
      AudioMode.ORIGINAL -> {
        // Pure Original playback: ZERO VirtualVocalWavDataSource involvement -> instant video render
        if (!qualityOption.isVideoOnly && qualityOption.url == bundle.audioStreamUrl) {
          videoSource
        } else {
          val originalAudioItem = MediaItem.Builder()
            .setUri(bundle.audioStreamUrl)
            .setMediaId("${bundle.videoId}_original_audio")
            .build()
          val originalAudioSource = ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(originalAudioItem)
          MergingMediaSource(
            /* adjustPeriodTimeOffsets = */ true,
            /* clipDurations = */ true,
            videoSource,
            originalAudioSource,
          )
        }
      }

      AudioMode.AI_VOCALS -> {
        val aiVocalItem = MediaItem.Builder()
          .setUri(VirtualVocalWavDataSource.buildUri(bundle.videoId))
          .setMimeType(MimeTypes.AUDIO_WAV)
          .setMediaId("${bundle.videoId}_ai_vocals")
          .build()
        val aiVocalFactory = VirtualVocalWavDataSource.Factory(
          pipeline = pipeline,
          durationMs = bundle.durationMs,
        )
        val aiVocalSource = ProgressiveMediaSource.Factory(aiVocalFactory)
          .createMediaSource(aiVocalItem)

        MergingMediaSource(
          /* adjustPeriodTimeOffsets = */ true,
          /* clipDurations = */ true,
          videoSource,
          aiVocalSource,
        )
      }
    }
  }

  private fun attachMediaSourceAndPlay(
    mode: AudioMode,
    positionMs: Long,
    shouldAutoPlay: Boolean,
  ) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    val factory = activeDataSourceFactory ?: return

    tracksAppliedForCurrentMedia = false
    val source = buildMediaSourceForMode(bundle, quality, factory, activeMetadata, mode)
    player.setMediaSource(source, positionMs.coerceAtLeast(0L))
    player.prepare()
    player.playWhenReady = shouldAutoPlay

    val segments = _snapshot.value.sponsorSegments
    if (segments.isNotEmpty()) {
      applySponsorSegments(segments)
    }
  }

  private fun activateAiVocalsMode(targetPositionMs: Long, shouldAutoPlay: Boolean) {
    val bundle = activeBundle ?: return
    val quality = activeQualityOption ?: return
    if (InnerTubeFallbackExtractor.isHlsUrl(quality.url, quality.mimeType)) {
      _snapshot.update {
        it.copy(
          audioMode = AudioMode.ORIGINAL,
          isPreparingAiFirstChunk = false,
          playerErrorMessage = "هذا البث بصيغة HLS لا يدعم العزل الصوتي المحلي المباشر.",
        )
      }
      return
    }

    aiPrepJob?.cancel()
    player.playWhenReady = false
    _snapshot.update {
      it.copy(
        audioMode = AudioMode.AI_VOCALS,
        isPreparingAiFirstChunk = true,
        playerErrorMessage = null,
      )
    }

    aiPrepJob = controllerScope.launch {
      try {
        val firstChunkReady = pipeline.prepareFirstChunkAt(targetPositionMs)
        if (desiredAudioMode != AudioMode.AI_VOCALS || activeBundle?.videoId != bundle.videoId) {
          return@launch
        }
        _snapshot.update { it.copy(isPreparingAiFirstChunk = false) }
        if (firstChunkReady) {
          attachMediaSourceAndPlay(
            mode = AudioMode.AI_VOCALS,
            positionMs = targetPositionMs,
            shouldAutoPlay = shouldAutoPlay,
          )
        } else {
          // Graceful fallback to original audio with visible diagnostic message
          desiredAudioMode = AudioMode.ORIGINAL
          _snapshot.update {
            it.copy(
              audioMode = AudioMode.ORIGINAL,
              playerErrorMessage = "تعذّر تجهيز المقطع الصوتي الأول للعزل. تم العودة للصوت الأصلي.",
            )
          }
          attachMediaSourceAndPlay(
            mode = AudioMode.ORIGINAL,
            positionMs = targetPositionMs,
            shouldAutoPlay = shouldAutoPlay,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        _snapshot.update {
          it.copy(
            isPreparingAiFirstChunk = false,
            playerErrorMessage = "خطأ أثناء تجهيز العزل الصوتي: ${t.localizedMessage ?: "خطأ غير متوقع"}",
          )
        }
      }
    }
  }

  /**
   * Switches video resolution seamlessly while retaining playback position and active audio mode.
   */
  fun selectVideoQuality(option: VideoQualityOption, separationQuality: SeparationQuality) {
    val bundle = _snapshot.value.currentBundle ?: return
    if (option.url == _snapshot.value.selectedVideoQuality?.url) return
    val currentPos = player.currentPosition.coerceAtLeast(0L)
    val segments = _snapshot.value.sponsorSegments
    loadStreamBundle(
      bundle = bundle,
      qualityOption = option,
      separationQuality = separationQuality,
      startPositionMs = currentPos,
      preserveAudioMode = true,
    )
    applySponsorSegments(segments)
  }

  /**
   * Switches between Original Audio (direct, zero-AI playback) and AI Vocals (first-chunk
   * progress preparation followed by immediate virtual WAV playback).
   */
  fun setAudioMode(mode: AudioMode) {
    val previousMode = desiredAudioMode
    desiredAudioMode = mode
    _snapshot.update { it.copy(audioMode = mode, playerErrorMessage = null) }

    val posMs = player.currentPosition.coerceAtLeast(0L)
    val hasActiveStream = activeBundle != null && activeQualityOption != null && activeDataSourceFactory != null

    when (mode) {
      AudioMode.ORIGINAL -> {
        aiPrepJob?.cancel()
        aiPrepJob = null
        pipeline.pauseProcessing()
        _snapshot.update { it.copy(isPreparingAiFirstChunk = false) }
        if (hasActiveStream && previousMode != AudioMode.ORIGINAL) {
          attachMediaSourceAndPlay(
            mode = AudioMode.ORIGINAL,
            positionMs = posMs,
            shouldAutoPlay = true,
          )
        } else {
          applyAudioTrackSelection(AudioMode.ORIGINAL)
        }
      }

      AudioMode.AI_VOCALS -> {
        if (hasActiveStream) {
          activateAiVocalsMode(targetPositionMs = posMs, shouldAutoPlay = true)
        } else {
          pipeline.resumeProcessing(posMs)
        }
      }
    }
  }

  private fun applyAudioTrackSelection(mode: AudioMode) {
    val audioGroups = player.currentTracks.groups
      .filter { it.type == C.TRACK_TYPE_AUDIO }
    if (audioGroups.isEmpty()) return

    val aiGroup = audioGroups.firstOrNull { group ->
      (0 until group.length).any { idx ->
        val fmt = group.getTrackFormat(idx)
        val mime = fmt.sampleMimeType.orEmpty()
        mime == MimeTypes.AUDIO_RAW || mime == MimeTypes.AUDIO_WAV
      }
    }

    val originalGroup = audioGroups.firstOrNull { it != aiGroup } ?: audioGroups.firstOrNull()
    val chosenGroup = if (mode == AudioMode.AI_VOCALS) (aiGroup ?: audioGroups.lastOrNull()) else originalGroup

    if (chosenGroup != null) {
      val params = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .addOverride(TrackSelectionOverride(chosenGroup.mediaTrackGroup, listOf(0)))
        .build()
      player.trackSelectionParameters = params
    }
  }

  /**
   * Schedules automatic SponsorBlock segment skipping using ExoPlayer's precise
   * `player.createMessage(...)` API.
   */
  fun applySponsorSegments(segments: List<SponsorSegment>) {
    clearSponsorMessages()
    _snapshot.update { it.copy(sponsorSegments = segments) }

    for (segment in segments) {
      val message = player.createMessage { _, _ ->
        if (segment.uuid in ignoredSponsorUuids) return@createMessage
        mainHandler.post {
          if (player.currentPosition in (segment.startMs - 400)..(segment.endMs - 200)) {
            player.seekTo(segment.endMs)
            _snapshot.update {
              it.copy(lastSkippedSegment = SkippedSegmentEvent(segment = segment))
            }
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

  /** Reverts the last automatic SponsorBlock skip and prevents re-skipping that segment. */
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

  fun seekTo(positionMs: Long) {
    val clamped = positionMs.coerceIn(0L, _snapshot.value.durationMs.coerceAtLeast(1L))
    player.seekTo(clamped)
    _snapshot.update { it.copy(currentPositionMs = clamped) }
  }

  fun seekBy(deltaMs: Long) {
    seekTo(player.currentPosition + deltaMs)
  }

  fun pollPlaybackProgress() {
    val dur = player.duration.takeIf { it > 0 } ?: _snapshot.value.durationMs
    _snapshot.update {
      it.copy(
        currentPositionMs = player.currentPosition.coerceAtLeast(0L),
        bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L),
        durationMs = dur,
        isPlaying = player.isPlaying,
        isBuffering = player.playbackState == Player.STATE_BUFFERING,
      )
    }
  }

  fun stopAndClear() {
    aiPrepJob?.cancel()
    aiPrepJob = null
    clearSponsorMessages()
    ignoredSponsorUuids.clear()
    desiredAudioMode = AudioMode.ORIGINAL
    activeBundle = null
    activeQualityOption = null
    activeDataSourceFactory = null
    activeMetadata = MediaMetadata.EMPTY
    pipeline.pauseProcessing()
    player.stop()
    player.clearMediaItems()
    _snapshot.value = PlaybackUiSnapshot()
  }

  private fun clearSponsorMessages() {
    activeSponsorMessages.forEach { msg -> runCatching { msg.cancel() } }
    activeSponsorMessages.clear()
  }
}
