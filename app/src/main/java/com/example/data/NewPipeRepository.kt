package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream

data class VideoSearchResult(
  val videoId: String,
  val url: String,
  val title: String,
  val uploaderName: String,
  val thumbnailUrl: String,
  val durationSeconds: Long,
  val viewCount: Long,
)

data class VideoQualityOption(
  val label: String,
  val resolutionHeight: Int,
  val url: String,
  val mimeType: String,
  val isVideoOnly: Boolean,
  val fps: Int,
  val codec: String = "",
)

data class AudioStreamCandidate(
  val url: String,
  val bitrateKbps: Int,
  val mimeType: String,
  val contentLengthBytes: Long = -1L,
  val durationMs: Long = 0L,
)

data class ExtractedStreamBundle(
  val videoId: String,
  val canonicalUrl: String,
  val title: String,
  val uploaderName: String,
  val thumbnailUrl: String,
  val durationMs: Long,
  val videoOptions: List<VideoQualityOption>,
  val selectedVideo: VideoQualityOption,
  val audioStreamUrl: String,
  val audioBitrateKbps: Int,
  val audioMimeType: String,
  val uploadAudioUrl: String = audioStreamUrl,
  val uploadAudioBitrateKbps: Int = audioBitrateKbps,
  val uploadAudioMimeType: String = audioMimeType,
  val uploadAudioSizeBytes: Long = -1L,
  val customUserAgent: String? = null,
  val attachCookies: Boolean = false,
  val sendOriginHeaders: Boolean = false,
  val originUrl: String = "https://www.youtube.com",
)

/**
 * Ad-free YouTube search & stream extractor built on NewPipeExtractor + custom OkHttpDownloader.
 * Extracts silent video-only tracks alongside independent audio-only tracks and exact durationMs
 * for 3-track MergingMediaSource synchronization.
 */
class NewPipeRepository {

  init {
    ensureInitialized()
  }

  suspend fun searchVideos(query: String): List<VideoSearchResult> = withContext(Dispatchers.IO) {
    val cleanQuery = query.trim()
    if (cleanQuery.isBlank()) return@withContext emptyList()
    ensureInitialized()

    val youtube = ServiceList.YouTube
    val queryHandler = youtube.searchQHFactory.fromQuery(cleanQuery)
    val searchInfo = SearchInfo.getInfo(youtube, queryHandler)

    searchInfo.relatedItems
      .filterIsInstance<StreamInfoItem>()
      .filter { !it.url.isNullOrBlank() && it.duration > 0 }
      .map { item ->
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
          ?: item.thumbnails.lastOrNull()?.url
          ?: ""
        VideoSearchResult(
          videoId = extractYouTubeVideoId(item.url).orEmpty(),
          url = item.url,
          title = item.name.orEmpty(),
          uploaderName = item.uploaderName.orEmpty(),
          thumbnailUrl = thumb,
          durationSeconds = item.duration,
          viewCount = item.viewCount,
        )
      }
  }

  suspend fun extractStreamBundle(urlOrId: String): ExtractedStreamBundle = withContext(Dispatchers.IO) {
    ensureInitialized()
    val canonicalUrl = normalizeYouTubeUrl(urlOrId)
    val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
    buildBundleFromStreamInfo(streamInfo, canonicalUrl, preferProgressive = false, attachCookies = false)
  }

  private fun buildBundleFromStreamInfo(
    streamInfo: StreamInfo,
    canonicalUrl: String,
    preferProgressive: Boolean,
    attachCookies: Boolean,
  ): ExtractedStreamBundle {
    val durationMs = (streamInfo.duration * 1000L).coerceAtLeast(1000L)
    val videoId = streamInfo.id.ifBlank { extractYouTubeVideoId(canonicalUrl).orEmpty() }
    val thumbnailUrl = streamInfo.thumbnails.maxByOrNull { it.width }?.url
      ?: streamInfo.thumbnails.lastOrNull()?.url
      ?: ""

    val videoOnlyOptions = mapVideoStreams(streamInfo.videoOnlyStreams, isVideoOnly = true)
    val progressiveFallback = mapVideoStreams(streamInfo.videoStreams, isVideoOnly = false)
    val allVideoOptions = if (preferProgressive) {
      if (progressiveFallback.isNotEmpty()) progressiveFallback else videoOnlyOptions
    } else {
      if (videoOnlyOptions.isNotEmpty()) videoOnlyOptions else progressiveFallback
    }

    require(allVideoOptions.isNotEmpty()) {
      "تعذّر العثور على مسارات فيديو قابلة للتشغيل لهذا الرابط"
    }

    val defaultVideo = selectPreferredH264Default(allVideoOptions)

    val bestAudio = selectBestAudioStream(streamInfo.audioStreams)
    val lightestUploadAudio = selectLightestUploadAudioStream(streamInfo.audioStreams, durationMs)
    val audioUrl = if (preferProgressive && !defaultVideo.isVideoOnly) {
      defaultVideo.url
    } else {
      bestAudio?.content ?: defaultVideo.url
    }

    val inferredUserAgent = InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(defaultVideo.url)
    val inferredSendOrigin = InnerTubeFallbackExtractor.shouldSendOriginHeadersForStreamUrl(defaultVideo.url)

    return ExtractedStreamBundle(
      videoId = videoId,
      canonicalUrl = canonicalUrl,
      title = streamInfo.name.orEmpty(),
      uploaderName = streamInfo.uploaderName.orEmpty(),
      thumbnailUrl = thumbnailUrl,
      durationMs = durationMs,
      videoOptions = allVideoOptions,
      selectedVideo = defaultVideo,
      audioStreamUrl = audioUrl,
      audioBitrateKbps = (bestAudio?.averageBitrate ?: 128).coerceAtLeast(48),
      audioMimeType = bestAudio?.format?.mimeType ?: "audio/mp4",
      uploadAudioUrl = lightestUploadAudio?.url ?: audioUrl,
      uploadAudioBitrateKbps = lightestUploadAudio?.bitrateKbps ?: (bestAudio?.averageBitrate ?: 128).coerceAtLeast(48),
      uploadAudioMimeType = lightestUploadAudio?.mimeType ?: (bestAudio?.format?.mimeType ?: "audio/mp4"),
      uploadAudioSizeBytes = lightestUploadAudio?.contentLengthBytes ?: -1L,
      customUserAgent = inferredUserAgent,
      attachCookies = attachCookies,
      sendOriginHeaders = inferredSendOrigin,
    )
  }

  /**
   * Resilient multi-layer stream extraction that automatically recovers from YouTube's
   * `LOGIN_REQUIRED` (bot-check on cloud/datacenter IPs), `UNPLAYABLE`, and HTTP `403` errors:
   * 1. Live WebView-captured stream bundle (verified HTTP 200/206).
   * 2. NewPipeExtractor (tries adaptive first, then muxed progressive MP4 if adaptive returns 403).
   * 3. Multi-client InnerTube (`ANDROID_VR` -> `TVHTML5_AUTH` -> `TV_EMBEDDED` -> `IOS` incl. HLS -> `WEB_EMBEDDED` -> `MWEB_AUTH`).
   * 4. Signed-in NewPipeExtractor retry with `SAPISIDHASH` cookies if user is logged in.
   */
  suspend fun extractStreamBundleResilient(
    urlOrId: String,
    capturedWebBundle: ExtractedStreamBundle? = null,
    skipNewPipe: Boolean = false,
  ): ExtractedStreamBundle = withContext(Dispatchers.IO) {
    val downloader = OkHttpDownloader.getInstance()
    val webCookie = runCatching {
      downloader.cookieProvider?.invoke("https://www.youtube.com/youtubei/v1/player")
        ?.takeIf { it.isNotBlank() }
        ?: downloader.cookieProvider?.invoke("https://m.youtube.com/watch")
    }.getOrNull()

    fun isBundleVerifiedPlayable(bundle: ExtractedStreamBundle): Boolean {
      val ua = bundle.customUserAgent?.takeIf { it.isNotBlank() } ?: OkHttpDownloader.USER_AGENT
      val cookie = if (bundle.attachCookies) webCookie else null
      val vOk = InnerTubeFallbackExtractor.verifyStreamPlayable(
        streamUrl = bundle.selectedVideo.url,
        userAgent = ua,
        cookieHeader = cookie,
        sendOriginHeaders = bundle.sendOriginHeaders,
        originUrl = bundle.originUrl,
        client = downloader.client,
      )
      if (!vOk) return false
      if (bundle.audioStreamUrl == bundle.selectedVideo.url ||
        InnerTubeFallbackExtractor.isHlsUrl(bundle.selectedVideo.url, bundle.selectedVideo.mimeType)
      ) {
        return true
      }
      return InnerTubeFallbackExtractor.verifyStreamPlayable(
        streamUrl = bundle.audioStreamUrl,
        userAgent = ua,
        cookieHeader = cookie,
        sendOriginHeaders = bundle.sendOriginHeaders,
        originUrl = bundle.originUrl,
        client = downloader.client,
      )
    }

    // 1. Live WebView-captured bundle (verified playable)
    if (capturedWebBundle != null && isBundleVerifiedPlayable(capturedWebBundle)) {
      return@withContext capturedWebBundle
    }

    val videoId = extractYouTubeVideoId(urlOrId)
    var primaryError: Throwable? = null

    // 2. Standard NewPipeExtractor (tries adaptive, then progressive MP4 fallback on same StreamInfo)
    if (!skipNewPipe) {
      val infoAttempt = runCatching {
        ensureInitialized()
        val canonicalUrl = normalizeYouTubeUrl(urlOrId)
        canonicalUrl to StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
      }
      val pair = infoAttempt.getOrNull()
      if (pair != null) {
        val (canonicalUrl, info) = pair
        val adaptive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = false, attachCookies = false)
        }.getOrNull()
        if (adaptive != null && isBundleVerifiedPlayable(adaptive)) {
          return@withContext adaptive
        }
        val progressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = false)
        }.getOrNull()
        if (progressive != null && isBundleVerifiedPlayable(progressive)) {
          return@withContext progressive
        }
      }
      primaryError = infoAttempt.exceptionOrNull()
    }

    // 3. Multi-client InnerTube (ANDROID_VR -> ANDROID_VR_AUTH -> TV_EMBEDDED -> MWEB_AUTH -> IOS, each probed)
    if (videoId != null) {
      val innerTubeResult = InnerTubeFallbackExtractor.extractViaInnerTube(
        videoId = videoId,
        cookieHeader = webCookie,
        client = downloader.client,
      )
      if (innerTubeResult != null) {
        return@withContext innerTubeResult
      }
    }

    // 4. If user is already signed in inside the WebView, retry NewPipe once with SAPISIDHASH-signed session
    if (!skipNewPipe && InnerTubeFallbackExtractor.hasSignedInSessionCookie(webCookie)) {
      val authPair = runCatching {
        downloader.withTemporaryAccountAuth {
          ensureInitialized()
          val canonicalUrl = normalizeYouTubeUrl(urlOrId)
          canonicalUrl to StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
        }
      }.getOrNull()
      if (authPair != null) {
        val (canonicalUrl, info) = authPair
        val authAdaptive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = false, attachCookies = true)
        }.getOrNull()
        if (authAdaptive != null && isBundleVerifiedPlayable(authAdaptive)) {
          return@withContext authAdaptive
        }
        val authProgressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = true)
        }.getOrNull()
        if (authProgressive != null && isBundleVerifiedPlayable(authProgressive)) {
          return@withContext authProgressive
        }
      }
    }

    val rawMsg = primaryError?.localizedMessage.orEmpty()
    val friendlyMessage = when {
      rawMsg.contains("LOGIN_REQUIRED", ignoreCase = true) ||
        rawMsg.contains("not a bot", ignoreCase = true) ->
        "يوتيوب طلب التحقق من الحساب لهذا الاتصال. سجّل دخولك داخل المتصفح بالأسفل أو أعد المحاولة."
      rawMsg.contains("UNPLAYABLE", ignoreCase = true) ->
        "هذا الفيديو مقيد مؤقتاً من يوتيوب. جاري انتظار التقاط البث أو أعد المحاولة."
      else -> rawMsg.takeIf { it.isNotBlank() }
        ?: "تعذّر تشغيل الفيديو حالياً (رفض الخادم 403). يرجى إعادة المحاولة."
    }
    throw IllegalStateException(friendlyMessage, primaryError)
  }

  private fun mapVideoStreams(
    streams: List<VideoStream>,
    isVideoOnly: Boolean,
  ): List<VideoQualityOption> {
    val valid = streams.filter { !it.content.isNullOrBlank() }
    if (valid.isEmpty()) return emptyList()

    // Avoid AV1 (av01) streams whenever H.264/VP9 alternatives exist — AV1 lacks hardware
    // decoding on many Android phones and frequently causes black video playback.
    val nonAv1 = valid.filterNot { isAv1Codec(it.codec, it.format?.mimeType) }
    val pool = if (nonAv1.isNotEmpty()) nonAv1 else valid

    return pool
      .sortedWith(
        compareByDescending<VideoStream> { parseResolutionHeight(it.resolution) }
          .thenByDescending { codecCompatibilityRank(it.codec, it.format?.mimeType) }
          .thenByDescending { if (it.format?.mimeType?.contains("mp4", true) == true) 1 else 0 }
          .thenByDescending { it.fps }
      )
      .distinctBy { parseResolutionHeight(it.resolution) }
      .map { vs ->
        val h = parseResolutionHeight(vs.resolution)
        val fpsTag = if (vs.fps >= 50) " ${vs.fps}fps" else ""
        VideoQualityOption(
          label = if (h > 0) "${h}p$fpsTag" else vs.resolution.ifBlank { "Auto" },
          resolutionHeight = h,
          url = vs.content,
          mimeType = vs.format?.mimeType ?: "video/mp4",
          isVideoOnly = isVideoOnly,
          fps = vs.fps,
          codec = vs.codec.orEmpty(),
        )
      }
  }

  private fun selectBestAudioStream(streams: List<AudioStream>): AudioStream? {
    val valid = streams.filter { !it.content.isNullOrBlank() }
    if (valid.isEmpty()) return null
    // Prefer M4A/AAC (highest MediaExtractor/MediaCodec compatibility across Android devices)
    val m4a = valid.filter {
      val mime = it.format?.mimeType.orEmpty()
      mime.contains("mp4", ignoreCase = true) || mime.contains("m4a", ignoreCase = true)
    }
    val pool = if (m4a.isNotEmpty()) m4a else valid
    return pool.maxByOrNull { it.averageBitrate }
  }

  private fun selectLightestUploadAudioStream(
    streams: List<AudioStream>,
    durationMs: Long,
  ): AudioStreamCandidate? {
    val candidates = streams
      .filter { !it.content.isNullOrBlank() }
      .map { stream ->
        val rawKbps = stream.averageBitrate.takeIf { it > 0 } ?: 128
        val estBytes = if (durationMs > 0L) (durationMs * rawKbps) / 8L else -1L
        AudioStreamCandidate(
          url = stream.content,
          bitrateKbps = rawKbps,
          mimeType = stream.format?.mimeType ?: "audio/mp4",
          contentLengthBytes = estBytes,
          durationMs = durationMs,
        )
      }
    return selectLightestAudioCandidate(candidates)
  }

  companion object {
    @Volatile
    private var initialized = false

    fun ensureInitialized() {
      if (!initialized) {
        synchronized(this) {
          if (!initialized) {
            NewPipe.init(OkHttpDownloader.getInstance(), Localization("ar", "SA"))
            initialized = true
          }
        }
      }
    }

    private val YOUTUBE_ID_REGEX = Regex(
      """(?:youtube\.com/(?:watch\?.*v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})"""
    )
    private val RAW_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")

    fun extractYouTubeVideoId(input: String): String? {
      val trimmed = input.trim()
      if (RAW_ID_REGEX.matches(trimmed)) return trimmed
      return YOUTUBE_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    }

    fun isYouTubeUrlOrId(input: String): Boolean = extractYouTubeVideoId(input) != null

    fun normalizeYouTubeUrl(urlOrId: String): String {
      val id = extractYouTubeVideoId(urlOrId)
      return if (id != null) "https://www.youtube.com/watch?v=$id" else urlOrId.trim()
    }

    private fun parseResolutionHeight(res: String?): Int {
      if (res.isNullOrBlank()) return 0
      val digits = res.takeWhile { it.isDigit() }
      return digits.toIntOrNull() ?: 0
    }

    fun isAv1Codec(codec: String?, mimeType: String?): Boolean {
      val c = codec.orEmpty().lowercase()
      val m = mimeType.orEmpty().lowercase()
      return c.contains("av01") || c.startsWith("av1") || m.contains("av01") || m.contains("av1")
    }

    fun isH264AvcCodec(codec: String?, mimeType: String?): Boolean {
      val c = codec.orEmpty().lowercase()
      val m = mimeType.orEmpty().lowercase()
      if (isAv1Codec(c, m)) return false
      if (c.contains("avc1") || c.contains("h264") || m.contains("avc1") || m.contains("h264")) {
        return true
      }
      val isVp = c.contains("vp9") || c.contains("vp09") || c.contains("vp8") || m.contains("webm")
      return m.contains("mp4") && !isVp
    }

    fun codecCompatibilityRank(codec: String?, mimeType: String?): Int = when {
      isH264AvcCodec(codec, mimeType) -> 2
      !isAv1Codec(codec, mimeType) -> 1
      else -> 0
    }

    fun selectPreferredH264Default(options: List<VideoQualityOption>): VideoQualityOption {
      val h264 = options.filter { isH264AvcCodec(it.codec, it.mimeType) }
      return h264.firstOrNull { it.resolutionHeight == 720 }
        ?: h264.firstOrNull { it.resolutionHeight == 480 }
        ?: h264.firstOrNull { it.resolutionHeight == 360 }
        ?: h264.firstOrNull { it.resolutionHeight in 360..1080 }
        ?: h264.firstOrNull()
        ?: options.firstOrNull { it.resolutionHeight == 720 }
        ?: options.firstOrNull { it.resolutionHeight == 480 }
        ?: options.firstOrNull { it.resolutionHeight == 360 }
        ?: options.firstOrNull { it.resolutionHeight in 360..1080 }
        ?: options.first()
    }

    /**
     * Selects the lightest pure audio track suitable for fast cloud vocal upload (<= 44 MB):
     * 1. Sweet-spot 48–70 kbps (M4A ~48k or Opus/WebM 50–70k) — smallest upload with clean vocals.
     * 2. Fallback to lowest bitrate <= 128 kbps if no 48–70k track exists.
     * 3. Fallback to lowest bitrate available.
     */
    fun selectLightestAudioCandidate(candidates: List<AudioStreamCandidate>): AudioStreamCandidate? {
      if (candidates.isEmpty()) return null
      val idealBand = candidates.filter { it.bitrateKbps in 40..75 }
      if (idealBand.isNotEmpty()) {
        return idealBand.sortedWith(
          compareBy<AudioStreamCandidate> { it.bitrateKbps }
            .thenByDescending { if (it.mimeType.contains("mp4", true) || it.mimeType.contains("m4a", true)) 1 else 0 }
        ).first()
      }
      val under128 = candidates.filter { it.bitrateKbps in 1..128 }
      if (under128.isNotEmpty()) {
        return under128.minByOrNull { it.bitrateKbps }
      }
      return candidates.minByOrNull { it.bitrateKbps }
    }
  }
}
