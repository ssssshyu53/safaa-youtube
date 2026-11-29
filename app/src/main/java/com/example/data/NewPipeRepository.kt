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
  val customUserAgent: String? = null,
  val attachCookies: Boolean = false,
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

    val durationMs = (streamInfo.duration * 1000L).coerceAtLeast(1000L)
    val videoId = streamInfo.id.ifBlank { extractYouTubeVideoId(canonicalUrl).orEmpty() }
    val thumbnailUrl = streamInfo.thumbnails.maxByOrNull { it.width }?.url
      ?: streamInfo.thumbnails.lastOrNull()?.url
      ?: ""

    // Prefer silent video-only streams (H.264/MP4 preferred over VP9/AV1 for universal HW decoding)
    val videoOnlyOptions = mapVideoStreams(streamInfo.videoOnlyStreams, isVideoOnly = true)
    val progressiveFallback = mapVideoStreams(streamInfo.videoStreams, isVideoOnly = false)
    val allVideoOptions = if (videoOnlyOptions.isNotEmpty()) videoOnlyOptions else progressiveFallback

    require(allVideoOptions.isNotEmpty()) {
      "تعذّر العثور على مسارات فيديو قابلة للتشغيل لهذا الرابط"
    }

    // Pick best balanced default quality (720p preferred, else highest <= 1080p, else first)
    val defaultVideo = allVideoOptions.firstOrNull { it.resolutionHeight == 720 }
      ?: allVideoOptions.firstOrNull { it.resolutionHeight in 480..1080 }
      ?: allVideoOptions.first()

    val bestAudio = selectBestAudioStream(streamInfo.audioStreams)
      ?: throw IllegalStateException("تعذّر استخراج مسار الصوت الأصلي للفيديو")

    ExtractedStreamBundle(
      videoId = videoId,
      canonicalUrl = canonicalUrl,
      title = streamInfo.name.orEmpty(),
      uploaderName = streamInfo.uploaderName.orEmpty(),
      thumbnailUrl = thumbnailUrl,
      durationMs = durationMs,
      videoOptions = allVideoOptions,
      selectedVideo = defaultVideo,
      audioStreamUrl = bestAudio.content,
      audioBitrateKbps = bestAudio.averageBitrate.coerceAtLeast(128),
      audioMimeType = bestAudio.format?.mimeType ?: "audio/mp4",
    )
  }

  /**
   * Resilient multi-layer stream extraction that automatically recovers from YouTube's
   * `LOGIN_REQUIRED` (bot-check on cloud/datacenter IPs) and `UNPLAYABLE` (Made-for-Kids /
   * restricted) errors:
   * 1. Uses a live WebView-captured stream bundle immediately if available.
   * 2. Tries NewPipeExtractor.
   * 3. Falls back to multi-client InnerTube (`IOS`, `ANDROID_VR`, `TV_EMBEDDED`, `MWEB_AUTH` with `SAPISIDHASH`).
   * 4. Retries NewPipeExtractor once with the signed-in WebView session cookie + `SAPISIDHASH` if available.
   */
  suspend fun extractStreamBundleResilient(
    urlOrId: String,
    capturedWebBundle: ExtractedStreamBundle? = null,
  ): ExtractedStreamBundle = withContext(Dispatchers.IO) {
    if (capturedWebBundle != null) {
      return@withContext capturedWebBundle
    }

    val videoId = extractYouTubeVideoId(urlOrId)
    val primaryAttempt = runCatching { extractStreamBundle(urlOrId) }
    primaryAttempt.getOrNull()?.let { return@withContext it }

    val primaryError = primaryAttempt.exceptionOrNull()
    val downloader = OkHttpDownloader.getInstance()
    val webCookie = runCatching {
      downloader.cookieProvider?.invoke("https://www.youtube.com/youtubei/v1/player")
        ?.takeIf { it.isNotBlank() }
        ?: downloader.cookieProvider?.invoke("https://m.youtube.com/watch")
    }.getOrNull()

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

    // If user is already signed in inside the WebView, retry NewPipe once with SAPISIDHASH-signed session
    if (InnerTubeFallbackExtractor.hasSignedInSessionCookie(webCookie)) {
      val authRetry = runCatching {
        downloader.withTemporaryAccountAuth {
          ensureInitialized()
          val canonicalUrl = normalizeYouTubeUrl(urlOrId)
          val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
          val durationMs = (streamInfo.duration * 1000L).coerceAtLeast(1000L)
          val resolvedId = streamInfo.id.ifBlank { extractYouTubeVideoId(canonicalUrl).orEmpty() }
          val thumbnailUrl = streamInfo.thumbnails.maxByOrNull { it.width }?.url
            ?: streamInfo.thumbnails.lastOrNull()?.url
            ?: ""
          val videoOnlyOptions = mapVideoStreams(streamInfo.videoOnlyStreams, isVideoOnly = true)
          val progressiveFallback = mapVideoStreams(streamInfo.videoStreams, isVideoOnly = false)
          val allVideoOptions = if (videoOnlyOptions.isNotEmpty()) videoOnlyOptions else progressiveFallback
          require(allVideoOptions.isNotEmpty())
          val defaultVideo = allVideoOptions.firstOrNull { it.resolutionHeight == 720 }
            ?: allVideoOptions.firstOrNull { it.resolutionHeight in 480..1080 }
            ?: allVideoOptions.first()
          val bestAudio = selectBestAudioStream(streamInfo.audioStreams)
            ?: throw IllegalStateException("تعذّر استخراج مسار الصوت الأصلي للفيديو")

          ExtractedStreamBundle(
            videoId = resolvedId,
            canonicalUrl = canonicalUrl,
            title = streamInfo.name.orEmpty(),
            uploaderName = streamInfo.uploaderName.orEmpty(),
            thumbnailUrl = thumbnailUrl,
            durationMs = durationMs,
            videoOptions = allVideoOptions,
            selectedVideo = defaultVideo,
            audioStreamUrl = bestAudio.content,
            audioBitrateKbps = bestAudio.averageBitrate.coerceAtLeast(128),
            audioMimeType = bestAudio.format?.mimeType ?: "audio/mp4",
            attachCookies = true,
          )
        }
      }
      authRetry.getOrNull()?.let { return@withContext it }
    }

    val rawMsg = primaryError?.localizedMessage.orEmpty()
    val friendlyMessage = when {
      rawMsg.contains("LOGIN_REQUIRED", ignoreCase = true) ||
        rawMsg.contains("not a bot", ignoreCase = true) ->
        "يوتيوب طلب التحقق من الحساب لهذا الاتصال. سجّل دخولك داخل المتصفح بالأسفل أو أعد المحاولة."
      rawMsg.contains("UNPLAYABLE", ignoreCase = true) ->
        "هذا الفيديو مقيد مؤقتاً من يوتيوب. جاري انتظار التقاط البث أو أعد المحاولة."
      else -> rawMsg.takeIf { it.isNotBlank() }
        ?: "تعذّر تشغيل الفيديو حالياً. يرجى إعادة المحاولة."
    }
    throw IllegalStateException(friendlyMessage, primaryError)
  }

  private fun mapVideoStreams(
    streams: List<VideoStream>,
    isVideoOnly: Boolean,
  ): List<VideoQualityOption> {
    return streams
      .filter { !it.content.isNullOrBlank() }
      .sortedWith(
        compareByDescending<VideoStream> { parseResolutionHeight(it.resolution) }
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
  }
}
