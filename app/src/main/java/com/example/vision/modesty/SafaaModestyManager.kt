package com.example.vision.modesty

import android.content.Context
import android.net.Uri
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.ExtractedStreamBundle
import com.example.data.NewPipeRepository
import com.example.data.VideoQualityOption
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import java.util.UUID
import java.util.function.Function

/**
 * Coordinates Sawn's on-device surgical Modesty pipeline for Safaa:
 * - [SafaaModelStores.modesty] verified model store
 * - Ahead-of-playback 360p DASH range analysis (`DashSource` + `FaceAnalyzer` -> `FaceTimeline`)
 * - Hardware OpenGL ES 2.0 `CensorRenderer` bound between ExoPlayer's video decoder & `SurfaceView`
 */
@OptIn(UnstableApi::class)
class SafaaModestyManager(private val appContext: Context) {

  private val lock = Any()

  @Volatile
  private var timeline: FaceTimeline = FaceTimeline()

  private var analyzer: FaceAnalyzer? = null

  // Main-thread only
  private var renderer: CensorRenderer? = null
  private var activeInputSurface: Surface? = null
  @Volatile private var manualOverrideMode: Int = CensorRenderer.OVERRIDE_AUTO
  @Volatile private var activeStrictness: VisualShieldStrictness = VisualShieldStrictness.STRICT

  val modelStore: VerifiedModelStore
    get() = SafaaModelStores.modesty(appContext)

  fun hasAnalyzableDashFormat(bundle: ExtractedStreamBundle?): Boolean =
    analysisFormat(bundle) != null

  /** Selects the indexed video-only MP4 (`avc1`) DASH rendition nearest 360p for fast scan. */
  fun analysisFormat(bundle: ExtractedStreamBundle?): VideoQualityOption? {
    if (bundle == null) return null
    val pool = (bundle.analysisVideoOptions + bundle.videoOptions)
      .distinctBy { "${it.resolutionHeight}|${it.url}" }
    return selectBestDashAnalysisOption(pool)
  }

  /**
   * Starts ahead-of-playback Modesty analysis for [bundle] when protection is active and an
   * indexed DASH MP4 `avc1` rendition exists. Returns a [ModestySource.Token] to wrap the
   * playback video source, or `null` when analysis cannot run for this stream (e.g., HLS/progressive).
   */
  fun startAnalysis(
    bundle: ExtractedStreamBundle,
    youtubeHttpFactory: DataSource.Factory,
    mode: VisualShieldMode,
    coverStyle: VisualShieldCoverStyle,
    strictness: VisualShieldStrictness,
    nsfwEnabled: Boolean,
    requestHeaders: Map<String, String> = emptyMap(),
  ): ModestySource.Token? {
    synchronized(lock) {
      stopAnalysisLocked()
      if (mode == VisualShieldMode.MANUAL_ONLY) {
        return null
      }
      val who = mapWho(mode)
      val style = mapStyle(coverStyle)
      val nsfwStrict = mapNsfwStrictness(strictness)
      val format = analysisFormat(bundle) ?: return null

      modelStore.start()

      val tokenId = UUID.randomUUID().toString()
      activeStrictness = strictness
      val nextTimeline = FaceTimeline(who, style, nsfwEnabled, tokenId, VIDEO_MALE_VOTE_CAP)
      val uri = Uri.parse(format.url)
      val source = DashSource(
        DashSource.Ranges { start, end ->
          DashRanges.read(youtubeHttpFactory, uri, requestHeaders, start, end)
        },
        format.indexEnd,
      )
      val nextAnalyzer = FaceAnalyzer(appContext, source, nextTimeline, nsfwStrict, strictness)
      timeline = nextTimeline
      analyzer = nextAnalyzer
      nextAnalyzer.start()
      return ModestySource.Token(tokenId)
    }
  }

  fun observeSeek(targetUs: Long) {
    timeline.observeSeek(targetUs)
  }

  fun isReadyForPlayback(positionUs: Long, seek: Boolean): Boolean {
    val active = synchronized(lock) {
      analyzer != null && analyzer?.available() == true
    }
    if (!active) return true
    return timeline.readyForPlayback(positionUs, seek)
  }

  fun activeTimeline(): FaceTimeline? {
    val a = synchronized(lock) { analyzer }
    return if (a != null && a.available()) timeline else null
  }

  fun stopAnalysis() {
    synchronized(lock) {
      stopAnalysisLocked()
    }
  }

  private fun stopAnalysisLocked() {
    analyzer?.stop()
    analyzer = null
    timeline = FaceTimeline()
  }

  fun setManualOverrideMode(mode: Int) {
    manualOverrideMode = mode
    renderer?.setOverrideMode(mode)
  }

  fun connectSurface(
    player: ExoPlayer,
    output: Surface,
    onFailure: () -> Unit,
    onReady: () -> Unit,
  ) {
    val existing = renderer
    if (existing != null && existing.output() === output) {
      existing.setOverrideMode(manualOverrideMode)
      val owned = activeInputSurface ?: existing.inputSurface()
      if (owned != null && owned.isValid) {
        activeInputSurface = owned
        player.setVideoFrameMetadataListener(existing)
        player.setVideoSurface(owned)
      }
      onReady()
      return
    }
    releaseRenderer(player)
    val next = CensorRenderer(
      output,
      Function { token ->
        val current = timeline
        if (current.matches(token)) current else null
      },
      onFailure,
    )
    next.setOverrideMode(manualOverrideMode)
    renderer = next
    next.connect { inputSurface ->
      if (renderer !== next || !output.isValid) return@connect
      activeInputSurface = inputSurface
      player.setVideoFrameMetadataListener(next)
      player.setVideoSurface(inputSurface)
      onReady()
    }
  }

  fun releaseRenderer(player: ExoPlayer) {
    val active = renderer ?: return
    val ownedSurface = activeInputSurface ?: active.inputSurface()
    renderer = null
    activeInputSurface = null
    player.clearVideoFrameMetadataListener(active)
    if (ownedSurface != null) {
      player.clearVideoSurface(ownedSurface)
    }
    active.release()
  }

  companion object {
    const val OVERRIDE_AUTO = CensorRenderer.OVERRIDE_AUTO
    const val OVERRIDE_FORCE_SHOW = CensorRenderer.OVERRIDE_FORCE_SHOW
    const val OVERRIDE_FORCE_BLUR = CensorRenderer.OVERRIDE_FORCE_BLUR
    const val VIDEO_MALE_VOTE_CAP = 2
    fun mapWho(mode: VisualShieldMode): Int = when (mode) {
      VisualShieldMode.WOMEN_ONLY -> FaceTimeline.WOMEN
      VisualShieldMode.ALL_FACES -> FaceTimeline.EVERYONE
      VisualShieldMode.MANUAL_ONLY -> 0
    }

    fun mapStyle(style: VisualShieldCoverStyle): Int = when (style) {
      VisualShieldCoverStyle.FACE -> FaceTimeline.FACE
      VisualShieldCoverStyle.BODY -> FaceTimeline.BODY
      VisualShieldCoverStyle.OUTLINE -> FaceTimeline.OUTLINE
      VisualShieldCoverStyle.FRAME -> FaceTimeline.FRAME
    }

    fun mapNsfwStrictness(strictness: VisualShieldStrictness): Int = when (strictness) {
      VisualShieldStrictness.BALANCED -> 35
      VisualShieldStrictness.STRICT -> 55
      VisualShieldStrictness.ULTRA -> 75
    }

    /** Pure JVM-testable selector for indexed DASH MP4 `avc1` rendition nearest 360p. */
    fun selectBestDashAnalysisOption(options: List<VideoQualityOption>): VideoQualityOption? {
      var best: VideoQualityOption? = null
      for (opt in options) {
        if (!opt.isVideoOnly) continue
        if (opt.indexEnd <= 0L) continue
        if (opt.resolutionHeight <= 0) continue
        if (!opt.mimeType.contains("mp4", ignoreCase = true)) continue
        if (!NewPipeRepository.isH264AvcCodec(opt.codec, opt.mimeType)) continue
        if (best == null ||
          kotlin.math.abs(opt.resolutionHeight - 360) < kotlin.math.abs(best.resolutionHeight - 360)
        ) {
          best = opt
        }
      }
      return best
    }
  }
}
