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
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.hls.HlsMediaSource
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
  val audioMode: AudioMode = AudioMode.ORIGINAL,
  val currentBundle: ExtractedStreamBundle? = null,
  val selectedVideoQuality: VideoQualityOption? = null,
  val sponsorSegments: List<SponsorSegment> = emptyList(),
  val lastSkippedSegment: SkippedSegmentEvent? = null,
)

/**
 * Central Playback Engine managing ExoPlayer, 3-track MergingMediaSource synchronization,
 * instant Original <-> AI Vocals track switching (with automatic battery-saving pause of ONNX
 * inference), and SponsorBlock auto-skip scheduling via ExoPlayer PlayerMessage.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
  private val context: Context,
  val pipeline: AudioChunkPipeline,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  private val okHttpDataSourceFactory = OkHttpDataSource.Factory(OkHttpDownloader.getInstance().client)
    .setUserAgent(OkHttpDownloader.USER_AGENT)

  val player: ExoPlayer = ExoPlayer.Builder(context)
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
          /* bufferForPlaybackMs = */ 1_500,
          /* bufferForPlaybackAfterRebufferMs = */ 2_500,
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
          chunkSamples = pipeline.config.chunkSamples,
        )
        pipeline.onSeekToChunk(targetChunk)
      }
      _snapshot.update { it.copy(currentPositionMs = newPosition.positionMs) }
    }

    override fun onPlayerError(error: PlaybackException) {
      val videoId = _snapshot.value.currentBundle?.videoId ?: return
      val httpCode = findHttpStatusCode(error)
      val msg = error.localizedMessage ?: "Playback source error"
      mainHandler.post {
        onPlaybackSourceError?.invoke(videoId, httpCode, msg)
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
   * Loads an [ExtractedStreamBundle] into a 3-track [MergingMediaSource]:
   *  1. Silent Video-only track (chosen resolution)
   *  2. Original Audio-only track (language tag "und")
   *  3. Virtual AI Vocals WAV track (language tag "ar", backed by VirtualVocalWavDataSource)
   */
  fun loadStreamBundle(
    bundle: ExtractedStreamBundle,
    qualityOption: VideoQualityOption = bundle.selectedVideo,
    separationQuality: SeparationQuality = SeparationQuality.HIGH_OVERLAP,
    startPositionMs: Long = 0L,
    preserveAudioMode: Boolean = false,
  ) {
    startBackgroundService()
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

    val bundleDataSourceFactory = OkHttpDataSource.Factory(downloader.client)
      .setUserAgent(effectiveUserAgent)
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

    tracksAppliedForCurrentMedia = false

    val metadata = MediaMetadata.Builder()
      .setTitle(bundle.title)
      .setArtist(bundle.uploaderName)
      .setArtworkUri(bundle.thumbnailUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
      .build()

    val isHlsStream = InnerTubeFallbackExtractor.isHlsUrl(qualityOption.url, qualityOption.mimeType)

    val finalMediaSource = if (isHlsStream) {
      val hlsMediaItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMimeType(MimeTypes.APPLICATION_M3U8)
        .setMediaId("${bundle.videoId}_hls")
        .setMediaMetadata(metadata)
        .build()
      HlsMediaSource.Factory(bundleDataSourceFactory)
        .setAllowChunklessPreparation(true)
        .createMediaSource(hlsMediaItem)
    } else {
      // Track 1: Silent Video-only stream (or progressive fallback if video-only unavailable)
      val videoMediaItem = MediaItem.Builder()
        .setUri(qualityOption.url)
        .setMediaId("${bundle.videoId}_video")
        .setMediaMetadata(metadata)
        .build()
      val videoSource = ProgressiveMediaSource.Factory(bundleDataSourceFactory)
        .createMediaSource(videoMediaItem)

      // Track 2: Original Audio-only stream
      val originalAudioItem = MediaItem.Builder()
        .setUri(bundle.audioStreamUrl)
        .setMediaId("${bundle.videoId}_original_audio")
        .build()
      val originalAudioSource = ProgressiveMediaSource.Factory(bundleDataSourceFactory)
        .createMediaSource(originalAudioItem)

      // Track 3: Studio AI Vocals virtual seekable WAV track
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

      if (!qualityOption.isVideoOnly && qualityOption.url == bundle.audioStreamUrl) {
        MergingMediaSource(
          /* adjustPeriodTimeOffsets = */ true,
          /* clipDurations = */ true,
          videoSource,
          aiVocalSource,
        )
      } else {
        MergingMediaSource(
          /* adjustPeriodTimeOffsets = */ true,
          /* clipDurations = */ true,
          videoSource,
          originalAudioSource,
          aiVocalSource,
        )
      }
    }

    _snapshot.update {
      it.copy(
        currentBundle = bundle,
        selectedVideoQuality = qualityOption,
        durationMs = bundle.durationMs,
        currentPositionMs = startPositionMs,
        audioMode = desiredAudioMode,
        lastSkippedSegment = null,
      )
    }

    player.setMediaSource(finalMediaSource, startPositionMs)
    player.prepare()
    player.playWhenReady = true

    if (desiredAudioMode == AudioMode.AI_VOCALS) {
      pipeline.resumeProcessing(startPositionMs)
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
   * Instant seamless toggle between Original Audio and Studio AI Vocals via ExoPlayer
   * TrackSelectionParameters. Selecting Original Audio immediately halts MDX-Net inference to save
   * battery and CPU.
   */
  fun setAudioMode(mode: AudioMode) {
    desiredAudioMode = mode
    _snapshot.update { it.copy(audioMode = mode) }

    when (mode) {
      AudioMode.ORIGINAL -> {
        pipeline.pauseProcessing()
        applyAudioTrackSelection(AudioMode.ORIGINAL)
      }
      AudioMode.AI_VOCALS -> {
        val posMs = player.currentPosition.coerceAtLeast(0L)
        pipeline.resumeProcessing(posMs)
        applyAudioTrackSelection(AudioMode.AI_VOCALS)
      }
    }
  }

  private fun applyAudioTrackSelection(mode: AudioMode) {
    val audioGroups = player.currentTracks.groups
      .filter { it.type == C.TRACK_TYPE_AUDIO }
    if (audioGroups.isEmpty()) return

    // Identify the virtual AI Vocals WAV track (PCM 44100Hz audio/raw from WAV extractor)
    // vs Original compressed audio stream (AAC / Opus).
    val aiGroup = audioGroups.firstOrNull { group ->
      (0 until group.length).any { idx ->
        val fmt = group.getTrackFormat(idx)
        val mime = fmt.sampleMimeType.orEmpty()
        mime == MimeTypes.AUDIO_RAW || mime == MimeTypes.AUDIO_WAV
      }
    } ?: audioGroups.lastOrNull()

    val originalGroup = audioGroups.firstOrNull { it != aiGroup } ?: audioGroups.firstOrNull()

    val chosenGroup = if (mode == AudioMode.AI_VOCALS) aiGroup else originalGroup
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
    clearSponsorMessages()
    ignoredSponsorUuids.clear()
    desiredAudioMode = AudioMode.ORIGINAL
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
