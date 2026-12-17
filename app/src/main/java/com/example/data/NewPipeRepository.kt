package com.example.data

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream

@Serializable
data class VideoSearchResult(
  val videoId: String,
  val url: String,
  val title: String,
  val uploaderName: String,
  val thumbnailUrl: String,
  val durationSeconds: Long,
  val viewCount: Long,
  val isShort: Boolean = false,
  val channelUrl: String = "",
  val channelAvatarUrl: String = "",
)

data class AudioTrackOption(
  val id: String,
  val displayName: String,
  val locale: String = "",
  val isOriginal: Boolean = true,
  val isDubbed: Boolean = false,
  val url: String,
  val bitrateKbps: Int = 128,
  val mimeType: String = "audio/mp4",
)

data class ChannelDetails(
  val channelUrl: String,
  val name: String,
  val handle: String = "",
  val avatarUrl: String = "",
  val bannerUrl: String = "",
  val subscriberCount: Long = -1L,
  val description: String = "",
  val videos: List<VideoSearchResult> = emptyList(),
  val shorts: List<VideoSearchResult> = emptyList(),
)

data class VideoQualityOption(
  val label: String,
  val resolutionHeight: Int,
  val url: String,
  val mimeType: String,
  val isVideoOnly: Boolean,
  val fps: Int,
  val codec: String = "",
  val indexEnd: Long = 0L,
)

data class AudioStreamCandidate(
  val url: String,
  val bitrateKbps: Int,
  val mimeType: String,
  val contentLengthBytes: Long = -1L,
  val durationMs: Long = 0L,
  val itag: Int = NewPipeRepository.extractItagFromUrl(url),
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
  val relatedVideos: List<VideoSearchResult> = emptyList(),
  val analysisVideoOptions: List<VideoQualityOption> = videoOptions,
  val channelUrl: String = "",
  val channelAvatarUrl: String = "",
  val audioTracks: List<AudioTrackOption> = emptyList(),
  val selectedAudioTrack: AudioTrackOption? = null,
)

/**
 * Ad-free YouTube search, native Home/Shorts discovery, related videos, and resilient stream
 * extractor built on InnerTube JSON + NewPipeExtractor + persistent last-successful Home cache +
 * in-memory Shorts stream pre-extraction cache (< 1s swipe start).
 */
class NewPipeRepository(
  private val cacheDir: File? = null,
) {

  private data class CachedBundleEntry(
    val cachedAtMs: Long,
    val bundle: ExtractedStreamBundle,
  )

  private val preExtractedBundles = ConcurrentHashMap<String, CachedBundleEntry>()
  private val homeCategoryCache = ConcurrentHashMap<String, List<VideoSearchResult>>()
  private val diskCacheLock = Any()
  private val cacheJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  private val homeCacheFile: File?
    get() = cacheDir?.let { File(it, "safaa_home_feed_cache.json") }

  init {
    ensureInitialized()
    loadHomeCacheFromDisk()
  }

  private fun cacheKeyForCategory(categoryQuery: String?): String =
    categoryQuery?.trim()?.lowercase()?.ifBlank { "all" } ?: "all"

  private fun loadHomeCacheFromDisk() {
    val file = homeCacheFile ?: return
    if (!file.exists()) return
    runCatching {
      val text = file.readText()
      if (text.isBlank()) return
      val decoded = cacheJson.decodeFromString<Map<String, List<VideoSearchResult>>>(text)
      decoded.forEach { (key, list) ->
        if (list.isNotEmpty()) homeCategoryCache[key] = list
      }
    }
  }

  private fun persistHomeCacheToDisk() {
    val file = homeCacheFile ?: return
    synchronized(diskCacheLock) {
      runCatching {
        val snapshot = homeCategoryCache.toMap()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(cacheJson.encodeToString(snapshot))
        if (file.exists()) file.delete()
        tmp.renameTo(file)
      }
    }
  }

  /** Returns cached videos for [categoryQuery] (or empty if never fetched yet). */
  fun getCachedHomeFeed(categoryQuery: String? = null): List<VideoSearchResult> {
    val key = cacheKeyForCategory(categoryQuery)
    return homeCategoryCache[key].orEmpty()
  }

  /**
   * Fetches the native YouTube Home feed using reliable InnerTube JSON search/discovery first,
   * falling back to NewPipeExtractor, and finally returning the last successful cached results so
   * Home tabs (`الكل`, `قرآن وتلاوات`, `بودكاست`, `تقنية`, `وثائقيات`, `محاضرات`) stay populated.
   */
  suspend fun fetchHomeFeed(categoryQuery: String? = null): List<VideoSearchResult> = withContext(Dispatchers.IO) {
    ensureInitialized()
    val cacheKey = cacheKeyForCategory(categoryQuery)

    val fetched: List<VideoSearchResult> = if (!categoryQuery.isNullOrBlank()) {
      runCatching { searchVideos(categoryQuery) }.getOrDefault(emptyList())
    } else {
      // Primary: InnerTube JSON Arabic discovery feed (immune to NewPipe Kiosk HTML breakages)
      val discoveryQueries = listOf(
        "بودكاست عربي وثائقيات تلاوات تقنية",
        "محاضرات وثائقيات عربية هادفة",
      )
      var found = emptyList<VideoSearchResult>()
      for (q in discoveryQueries) {
        val items = runCatching { searchVideos(q) }.getOrDefault(emptyList())
        if (items.isNotEmpty()) {
          found = items
          break
        }
      }
      if (found.isEmpty()) {
        found = runCatching {
          val youtube = ServiceList.YouTube
          val kioskLink = youtube.kioskList.defaultKioskExtractor.linkHandler
          val info = KioskInfo.getInfo(youtube, kioskLink.url)
          mapStreamInfoItems(info.relatedItems.filterIsInstance<StreamInfoItem>())
        }.getOrDefault(emptyList())
      }
      found
    }

    if (fetched.isNotEmpty()) {
      homeCategoryCache[cacheKey] = fetched
      persistHomeCacheToDisk()
      return@withContext fetched
    }

    // Fallback to last successful cached results for this category (or general "all" cache)
    homeCategoryCache[cacheKey]?.takeIf { it.isNotEmpty() }
      ?: homeCategoryCache["all"]?.takeIf { it.isNotEmpty() }
      ?: emptyList()
  }

  /**
   * Fetches native vertical YouTube Shorts candidates (`duration in 1..70` seconds) using resilient
   * InnerTube JSON search (with NewPipe fallback) for seamless infinite `VerticalPager` pagination.
   */
  suspend fun fetchShortsFeed(
    pageIndex: Int = 0,
    excludeIds: Set<String> = emptySet(),
  ): List<VideoSearchResult> = withContext(Dispatchers.IO) {
    ensureInitialized()
    val queries = listOf(
      "#shorts مقاطع قصيرة هادفة",
      "#shorts معلومات ثقافية سريعة",
      "#shorts تلاوات خاشعة ومواعظ",
      "#shorts تقنية وذكاء اصطناعي",
      "#shorts وثائقيات قصيرة وتاريخ",
      "#shorts نصائح وتطوير الذات",
    )
    val query = queries[pageIndex.mod(queries.size)]
    val allItems = searchVideos(query)
    val shortsOnly = allItems
      .filter { item ->
        item.videoId.isNotBlank() &&
          item.videoId !in excludeIds &&
          (item.isShort || item.durationSeconds in 1L..70L)
      }
      .map { it.copy(isShort = true, url = "https://www.youtube.com/shorts/${it.videoId}") }
      .distinctBy { it.videoId }

    if (shortsOnly.isNotEmpty()) {
      shortsOnly
    } else {
      allItems
        .filter { it.videoId.isNotBlank() && it.videoId !in excludeIds }
        .take(10)
        .map { it.copy(isShort = true, url = "https://www.youtube.com/shorts/${it.videoId}") }
        .distinctBy { it.videoId }
    }
  }

  suspend fun searchVideos(query: String): List<VideoSearchResult> = withContext(Dispatchers.IO) {
    val cleanQuery = query.trim()
    if (cleanQuery.isBlank()) return@withContext emptyList()
    ensureInitialized()

    // 1. Primary: direct InnerTube JSON API (/youtubei/v1/search) — fast & reliable on mobile IPs
    val innerTubeItems = runCatching {
      InnerTubeFallbackExtractor.searchVideosViaInnerTube(
        query = cleanQuery,
        client = OkHttpDownloader.getInstance().client,
      )
    }.getOrDefault(emptyList())
    if (innerTubeItems.isNotEmpty()) {
      return@withContext innerTubeItems
    }

    // 2. Fallback: NewPipeExtractor SearchInfo
    val youtube = ServiceList.YouTube
    val queryHandler = youtube.searchQHFactory.fromQuery(cleanQuery)
    val searchInfo = SearchInfo.getInfo(youtube, queryHandler)

    mapStreamInfoItems(searchInfo.relatedItems.filterIsInstance<StreamInfoItem>())
  }

  /**
   * Pre-extracts the next Short's H.264 stream bundle into memory so swiping up starts playback
   * in under 1 second. Safe to call fire-and-forget.
   */
  suspend fun prefetchStreamBundle(videoId: String) {
    prefetchAndReturnStreamBundle(videoId)
  }

  /**
   * Pre-extracts and returns the [ExtractedStreamBundle] for [videoId] (reusing fresh memory cache
   * when available) so Shorts client-assisted Prefetch can immediately upload the tiny Opus track.
   */
  suspend fun prefetchAndReturnStreamBundle(videoId: String): ExtractedStreamBundle? = withContext(Dispatchers.IO) {
    val cleanId = extractYouTubeVideoId(videoId) ?: return@withContext null
    getFreshCachedBundle(cleanId)?.let { return@withContext it }
    runCatching {
      val extracted = extractStreamBundleResilient(cleanId)
      cacheBundle(extracted)
      extracted
    }.getOrNull()
  }

  fun getFreshCachedBundle(videoId: String): ExtractedStreamBundle? {
    val entry = preExtractedBundles[videoId] ?: return null
    val ageMs = System.currentTimeMillis() - entry.cachedAtMs
    return if (ageMs <= BUNDLE_CACHE_TTL_MS) {
      entry.bundle
    } else {
      preExtractedBundles.remove(videoId)
      null
    }
  }

  fun invalidateCachedBundle(videoId: String) {
    if (videoId.isNotBlank()) {
      preExtractedBundles.remove(videoId)
    }
  }

  private fun cacheBundle(bundle: ExtractedStreamBundle) {
    if (bundle.videoId.isBlank()) return
    // Keep memory cache bounded to 12 most recent bundles
    if (preExtractedBundles.size >= 12) {
      val oldestKey = preExtractedBundles.entries.minByOrNull { it.value.cachedAtMs }?.key
      if (oldestKey != null) preExtractedBundles.remove(oldestKey)
    }
    preExtractedBundles[bundle.videoId] = CachedBundleEntry(
      cachedAtMs = System.currentTimeMillis(),
      bundle = bundle,
    )
  }

  private fun mapStreamInfoItems(items: List<StreamInfoItem>): List<VideoSearchResult> {
    return items
      .filter { !it.url.isNullOrBlank() && it.duration > 0 }
      .mapNotNull { item ->
        val vid = extractYouTubeVideoId(item.url).orEmpty()
        if (vid.isBlank()) return@mapNotNull null
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
          ?: item.thumbnails.lastOrNull()?.url
          ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
        VideoSearchResult(
          videoId = vid,
          url = item.url,
          title = item.name.orEmpty(),
          uploaderName = item.uploaderName.orEmpty(),
          thumbnailUrl = thumb,
          durationSeconds = item.duration,
          viewCount = item.viewCount,
          isShort = isShortsUrl(item.url) || item.isShortFormContent,
          channelUrl = runCatching { item.uploaderUrl.orEmpty() }.getOrDefault(""),
          channelAvatarUrl = runCatching {
            item.uploaderAvatars.maxByOrNull { it.width }?.url.orEmpty()
          }.getOrDefault(""),
        )
      }
      .distinctBy { it.videoId }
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
      ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    val videoOnlyOptions = mapVideoStreams(streamInfo.videoOnlyStreams, isVideoOnly = true)
    val progressiveFallback = mapVideoStreams(streamInfo.videoStreams, isVideoOnly = false)
    val audioTracks = mapAudioTrackOptions(streamInfo.audioStreams)
    val preferredTrack = selectPreferredAudioTrack(audioTracks, disableAutoDubbing = true)
    val bestAudio = selectBestAudioStream(streamInfo.audioStreams)
    val lightestUploadAudio = selectLightestUploadAudioStream(streamInfo.audioStreams, durationMs)

    val allVideoOptions = if (preferProgressive || (bestAudio == null && progressiveFallback.isNotEmpty())) {
      if (progressiveFallback.isNotEmpty()) progressiveFallback else videoOnlyOptions
    } else {
      if (videoOnlyOptions.isNotEmpty()) videoOnlyOptions else progressiveFallback
    }

    require(allVideoOptions.isNotEmpty()) {
      "تعذّر العثور على مسارات فيديو قابلة للتشغيل لهذا الرابط"
    }

    val defaultVideo = selectPreferredH264Default(allVideoOptions)

    val audioUrl = if (!defaultVideo.isVideoOnly) {
      defaultVideo.url
    } else {
      preferredTrack?.url ?: bestAudio?.content ?: progressiveFallback.firstOrNull()?.url ?: defaultVideo.url
    }

    val inferredUserAgent = InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(defaultVideo.url)
    val inferredSendOrigin = InnerTubeFallbackExtractor.shouldSendOriginHeadersForStreamUrl(defaultVideo.url)
    val related = runCatching {
      mapStreamInfoItems(streamInfo.relatedItems.filterIsInstance<StreamInfoItem>()).take(20)
    }.getOrDefault(emptyList())
    val channelUrl = runCatching { streamInfo.uploaderUrl.orEmpty() }.getOrDefault("")
    val channelAvatar = runCatching {
      streamInfo.uploaderAvatars.maxByOrNull { it.width }?.url.orEmpty()
    }.getOrDefault("")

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
      audioBitrateKbps = preferredTrack?.bitrateKbps ?: (bestAudio?.averageBitrate ?: 128).coerceAtLeast(48),
      audioMimeType = preferredTrack?.mimeType ?: bestAudio?.format?.mimeType ?: "audio/mp4",
      uploadAudioUrl = lightestUploadAudio?.url ?: audioUrl,
      uploadAudioBitrateKbps = lightestUploadAudio?.bitrateKbps ?: (bestAudio?.averageBitrate ?: 128).coerceAtLeast(48),
      uploadAudioMimeType = lightestUploadAudio?.mimeType ?: (bestAudio?.format?.mimeType ?: "audio/mp4"),
      uploadAudioSizeBytes = lightestUploadAudio?.contentLengthBytes ?: -1L,
      customUserAgent = inferredUserAgent,
      attachCookies = attachCookies,
      sendOriginHeaders = inferredSendOrigin,
      relatedVideos = related,
      analysisVideoOptions = videoOnlyOptions.ifEmpty { allVideoOptions },
      channelUrl = channelUrl,
      channelAvatarUrl = channelAvatar,
      audioTracks = audioTracks,
      selectedAudioTrack = preferredTrack,
    )
  }

  /**
   * Resilient multi-layer stream extraction that automatically recovers from YouTube's
   * `LOGIN_REQUIRED`, `UNPLAYABLE`, and HTTP `403` errors, and leverages pre-extracted memory cache.
   */
  suspend fun extractStreamBundleResilient(
    urlOrId: String,
    capturedWebBundle: ExtractedStreamBundle? = null,
    skipNewPipe: Boolean = false,
    forceFresh: Boolean = false,
  ): ExtractedStreamBundle = withContext(Dispatchers.IO) {
    val videoId = extractYouTubeVideoId(urlOrId)

    // 0. Instant in-memory pre-extracted Shorts/video cache (< 1s swipe playback)
    if (!forceFresh && videoId != null && capturedWebBundle == null) {
      getFreshCachedBundle(videoId)?.let { cached ->
        return@withContext cached
      }
    }

    val downloader = OkHttpDownloader.getInstance()
    val webCookie = if (downloader.enableAccountCookies) {
      runCatching {
        downloader.cookieProvider?.invoke("https://www.youtube.com/youtubei/v1/player")
          ?.takeIf { it.isNotBlank() }
          ?: downloader.cookieProvider?.invoke("https://m.youtube.com/watch")
      }.getOrNull()
    } else {
      null
    }

    suspend fun isBundleVerifiedPlayable(bundle: ExtractedStreamBundle): Boolean = coroutineScope {
      val ua = bundle.customUserAgent?.takeIf { it.isNotBlank() } ?: OkHttpDownloader.USER_AGENT
      val cookie = if (bundle.attachCookies) webCookie else null
      val needsAudioProbe = bundle.audioStreamUrl != bundle.selectedVideo.url &&
        !InnerTubeFallbackExtractor.isHlsUrl(bundle.selectedVideo.url, bundle.selectedVideo.mimeType)

      val videoCheck = async {
        InnerTubeFallbackExtractor.verifyStreamPlayable(
          streamUrl = bundle.selectedVideo.url,
          userAgent = ua,
          cookieHeader = cookie,
          sendOriginHeaders = bundle.sendOriginHeaders,
          originUrl = bundle.originUrl,
          client = downloader.client,
        )
      }
      val audioCheck = if (needsAudioProbe) {
        async {
          InnerTubeFallbackExtractor.verifyStreamPlayable(
            streamUrl = bundle.audioStreamUrl,
            userAgent = ua,
            cookieHeader = cookie,
            sendOriginHeaders = bundle.sendOriginHeaders,
            originUrl = bundle.originUrl,
            client = downloader.client,
          )
        }
      } else {
        null
      }

      val vOk = videoCheck.await()
      val aOk = audioCheck?.await() ?: true
      vOk && aOk
    }

    // 1. Live WebView-captured bundle (verified playable)
    if (capturedWebBundle != null && isBundleVerifiedPlayable(capturedWebBundle)) {
      cacheBundle(capturedWebBundle)
      return@withContext capturedWebBundle
    }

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
          cacheBundle(adaptive)
          return@withContext adaptive
        }
        val progressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = false)
        }.getOrNull()
        if (progressive != null && isBundleVerifiedPlayable(progressive)) {
          cacheBundle(progressive)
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
        cacheBundle(innerTubeResult)
        return@withContext innerTubeResult
      }
    }

    // 4. Signed-in NewPipeExtractor retry with SAPISIDHASH cookies if user is logged in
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
          cacheBundle(authAdaptive)
          return@withContext authAdaptive
        }
        val authProgressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = true)
        }.getOrNull()
        if (authProgressive != null && isBundleVerifiedPlayable(authProgressive)) {
          cacheBundle(authProgressive)
          return@withContext authProgressive
        }
      }
    }

    val rawMsg = primaryError?.localizedMessage.orEmpty()
    val friendlyMessage = when {
      rawMsg.contains("LOGIN_REQUIRED", ignoreCase = true) ||
        rawMsg.contains("not a bot", ignoreCase = true) ->
        "يوتيوب طلب التحقق من الحساب لهذا الاتصال. سجّل دخولك داخل تبويب التصفح أو أعد المحاولة."
      rawMsg.contains("UNPLAYABLE", ignoreCase = true) ->
        "هذا الفيديو مقيد مؤقتاً من يوتيوب. يرجى إعادة المحاولة."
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

    // Avoid AV1 (av01) streams whenever H.264/VP9 alternatives exist — AV1 frequently causes black screen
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
        val parsedIndexEnd = if (isVideoOnly) {
          runCatching { vs.indexEnd.toLong() }.getOrDefault(0L)
            .let { if (it > 0L) it else runCatching { vs.itagItem?.indexEnd?.toLong() ?: 0L }.getOrDefault(0L) }
        } else {
          0L
        }
        VideoQualityOption(
          label = if (h > 0) "${h}p$fpsTag" else vs.resolution.ifBlank { "Auto" },
          resolutionHeight = h,
          url = vs.content,
          mimeType = vs.format?.mimeType ?: "video/mp4",
          isVideoOnly = isVideoOnly,
          fps = vs.fps,
          codec = vs.codec.orEmpty(),
          indexEnd = parsedIndexEnd.coerceAtLeast(0L),
        )
      }
  }

  private fun mapAudioTrackOptions(streams: List<AudioStream>): List<AudioTrackOption> {
    val valid = streams.filter { !it.content.isNullOrBlank() }
    if (valid.isEmpty()) return emptyList()

    // Group distinct audio tracks (original vs dubbed languages) and keep best m4a/aac per track
    return valid
      .groupBy { stream ->
        val tid = runCatching { stream.audioTrackId.orEmpty() }.getOrDefault("")
        val locale = runCatching { stream.audioLocale?.toString().orEmpty() }.getOrDefault("")
        val typeName = runCatching { stream.audioTrackType?.name.orEmpty() }.getOrDefault("")
        "$tid|$locale|$typeName"
      }
      .values
      .mapNotNull { group ->
        val m4a = group.filter {
          val mime = it.format?.mimeType.orEmpty()
          mime.contains("mp4", ignoreCase = true) || mime.contains("m4a", ignoreCase = true)
        }
        val chosen = (if (m4a.isNotEmpty()) m4a else group).maxByOrNull { it.averageBitrate } ?: return@mapNotNull null
        val trackType = runCatching { chosen.audioTrackType }.getOrNull()
        val isDubbed = trackType == AudioTrackType.DUBBED
        val isOriginal = trackType == AudioTrackType.ORIGINAL || trackType == null
        val locale = runCatching { chosen.audioLocale?.toString().orEmpty() }.getOrDefault("")
        val rawName = runCatching { chosen.audioTrackName.orEmpty() }.getOrDefault("")
        val label = buildString {
          when {
            rawName.isNotBlank() -> append(rawName)
            locale.isNotBlank() -> append(locale.uppercase())
            else -> append("الصوت الأصلي")
          }
          if (isDubbed && !contains("مدبلج") && !contains("dub", ignoreCase = true)) {
            append(" (مدبلج)")
          } else if (isOriginal && rawName.isNotBlank() && !contains("أصلي") && !contains("original", ignoreCase = true)) {
            append(" (أصلي)")
          }
        }
        AudioTrackOption(
          id = runCatching { chosen.audioTrackId }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: (if (isDubbed) "dubbed_$locale" else "original"),
          displayName = label,
          locale = locale,
          isOriginal = isOriginal && !isDubbed,
          isDubbed = isDubbed,
          url = chosen.content,
          bitrateKbps = chosen.averageBitrate.coerceAtLeast(48),
          mimeType = chosen.format?.mimeType ?: "audio/mp4",
        )
      }
      .sortedWith(
        compareByDescending<AudioTrackOption> { it.isOriginal }
          .thenBy { it.isDubbed }
          .thenBy { it.displayName }
      )
  }

  /** Fetches native channel profile, videos tab, and shorts tab with search fallback. */
  suspend fun fetchChannelDetails(
    channelUrl: String,
    channelName: String = "",
  ): ChannelDetails = withContext(Dispatchers.IO) {
    ensureInitialized()
    val normalizedUrl = normalizeChannelUrl(channelUrl)
    if (normalizedUrl.isNotBlank()) {
      val info = runCatching {
        ChannelInfo.getInfo(ServiceList.YouTube, normalizedUrl)
      }.onFailure { err ->
        if (err is CancellationException) throw err
      }.getOrNull()

      if (info != null) {
        val youtube = ServiceList.YouTube
        val videos = mutableListOf<VideoSearchResult>()
        val shorts = mutableListOf<VideoSearchResult>()

        for (tab in info.tabs) {
          val tabUrl = tab.url.orEmpty().lowercase()
          val filterName = runCatching {
            tab.contentFilters.firstOrNull()?.toString().orEmpty().lowercase()
          }.getOrDefault("")
          val isShortsTab = tabUrl.endsWith("/shorts") || filterName.contains("shorts")
          val isVideosTab = tabUrl.endsWith("/videos") || filterName.contains("videos") || (!isShortsTab && videos.isEmpty())

          if (isShortsTab && shorts.isEmpty()) {
            val tabInfo = runCatching { ChannelTabInfo.getInfo(youtube, tab) }.getOrNull()
            val items = tabInfo?.relatedItems?.filterIsInstance<StreamInfoItem>().orEmpty()
            shorts += mapStreamInfoItems(items).map {
              it.copy(
                isShort = true,
                channelUrl = normalizedUrl,
                uploaderName = it.uploaderName.ifBlank { info.name.orEmpty() },
              )
            }
          } else if (isVideosTab && videos.isEmpty()) {
            val tabInfo = runCatching { ChannelTabInfo.getInfo(youtube, tab) }.getOrNull()
            val items = tabInfo?.relatedItems?.filterIsInstance<StreamInfoItem>().orEmpty()
            videos += mapStreamInfoItems(items).map {
              it.copy(
                channelUrl = normalizedUrl,
                uploaderName = it.uploaderName.ifBlank { info.name.orEmpty() },
              )
            }
          }
        }

        val avatar = runCatching {
          info.avatars.maxByOrNull { it.width }?.url.orEmpty()
        }.getOrDefault("")
        val banner = runCatching {
          info.banners.maxByOrNull { it.width }?.url.orEmpty()
        }.getOrDefault("")
        val resolvedUrl = info.url.orEmpty().ifBlank { normalizedUrl }
        val resolvedHandle = resolvedUrl
          .substringAfter("youtube.com/", "")
          .substringBefore('/')
          .substringBefore('?')
          .takeIf { it.startsWith("@") }
          .orEmpty()

        if (videos.isNotEmpty() || shorts.isNotEmpty()) {
          return@withContext ChannelDetails(
            channelUrl = resolvedUrl,
            name = info.name.orEmpty().ifBlank { channelName },
            handle = resolvedHandle,
            avatarUrl = avatar,
            bannerUrl = banner,
            subscriberCount = info.subscriberCount,
            description = info.description.orEmpty(),
            videos = videos.distinctBy { it.videoId },
            shorts = shorts.distinctBy { it.videoId },
          )
        }
      }
    }

    // Fallback: search by channel name so clicking any channel always displays content
    val fallbackQuery = channelName.ifBlank {
      normalizedUrl.substringAfterLast('/').removePrefix("@")
    }.trim()
    val found = if (fallbackQuery.isNotBlank()) {
      runCatching { searchVideos(fallbackQuery) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
    } else {
      emptyList()
    }
    ChannelDetails(
      channelUrl = normalizedUrl,
      name = channelName.ifBlank { fallbackQuery.ifBlank { "القناة" } },
      videos = found.filterNot { it.isShort },
      shorts = found.filter { it.isShort },
    )
  }

  private fun normalizeChannelUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return ""
    if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
      return trimmed.replace("m.youtube.com", "www.youtube.com")
    }
    val cleaned = trimmed.trimStart('/')
    return if (cleaned.startsWith("@") || cleaned.startsWith("channel/") || cleaned.startsWith("c/") || cleaned.startsWith("user/")) {
      "https://www.youtube.com/$cleaned"
    } else {
      "https://www.youtube.com/@$cleaned"
    }
  }

  private fun selectBestAudioStream(streams: List<AudioStream>): AudioStream? {
    val valid = streams.filter { !it.content.isNullOrBlank() }
    if (valid.isEmpty()) return null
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
        val itag = stream.itag.takeIf { it > 0 } ?: extractItagFromUrl(stream.content)
        AudioStreamCandidate(
          url = stream.content,
          bitrateKbps = rawKbps,
          mimeType = stream.format?.mimeType ?: "audio/mp4",
          contentLengthBytes = estBytes,
          durationMs = durationMs,
          itag = itag,
        )
      }
    return selectLightestAudioCandidate(candidates)
  }

  companion object {
    private const val BUNDLE_CACHE_TTL_MS = 12L * 60L * 1000L // 12 minutes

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
    private val SHORTS_URL_REGEX = Regex(
      """youtube\.com/shorts/([A-Za-z0-9_-]{11})""",
      RegexOption.IGNORE_CASE,
    )
    private val RAW_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")

    fun extractYouTubeVideoId(input: String): String? {
      val trimmed = input.trim()
      if (RAW_ID_REGEX.matches(trimmed)) return trimmed
      return YOUTUBE_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    }

    fun isShortsUrl(input: String): Boolean = SHORTS_URL_REGEX.containsMatchIn(input.trim())

    fun isYouTubeUrlOrId(input: String): Boolean = extractYouTubeVideoId(input) != null

    fun normalizeYouTubeUrl(urlOrId: String): String {
      val id = extractYouTubeVideoId(urlOrId)
      return if (id != null) "https://www.youtube.com/watch?v=$id" else urlOrId.trim()
    }

    /** Preserves `/shorts/{id}` routing intent for deep-links and clipboard paste. */
    fun normalizePreservingShorts(urlOrId: String): String {
      val id = extractYouTubeVideoId(urlOrId) ?: return urlOrId.trim()
      return if (isShortsUrl(urlOrId)) {
        "https://www.youtube.com/shorts/$id"
      } else {
        "https://www.youtube.com/watch?v=$id"
      }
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

    /** Selects the best H.264 stream matching user's preferred default resolution (0 = Auto/720p). */
    fun selectVideoForPreferredHeight(
      options: List<VideoQualityOption>,
      preferredHeight: Int,
    ): VideoQualityOption {
      if (options.isEmpty()) error("No video options available")
      if (preferredHeight <= 0) return selectPreferredH264Default(options)

      val h264 = options.filter { isH264AvcCodec(it.codec, it.mimeType) }
      val pool = if (h264.isNotEmpty()) h264 else options
      return pool.firstOrNull { it.resolutionHeight == preferredHeight }
        ?: pool.filter { it.resolutionHeight in 1..preferredHeight }.maxByOrNull { it.resolutionHeight }
        ?: selectPreferredH264Default(options)
    }

    private val ITAG_QUERY_REGEX = Regex("""[?&]itag=(\d+)""", RegexOption.IGNORE_CASE)

    fun extractItagFromUrl(url: String?): Int {
      if (url.isNullOrBlank()) return -1
      return ITAG_QUERY_REGEX.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
    }

    /**
     * Selects the preferred audio track honoring [disableAutoDubbing]:
     * - When `true`: strictly selects original creator audio (never YouTube's AI auto-dubbed tracks).
     * - When `false`: prefers Arabic dubbed track if available, otherwise original audio.
     */
    fun selectPreferredAudioTrack(
      tracks: List<AudioTrackOption>,
      disableAutoDubbing: Boolean,
    ): AudioTrackOption? {
      if (tracks.isEmpty()) return null
      if (disableAutoDubbing) {
        return tracks.firstOrNull { it.isOriginal && !it.isDubbed }
          ?: tracks.firstOrNull { !it.isDubbed }
          ?: tracks.first()
      }
      return tracks.firstOrNull { it.isDubbed && it.locale.startsWith("ar", ignoreCase = true) }
        ?: tracks.firstOrNull { it.isDubbed }
        ?: tracks.firstOrNull { it.isOriginal }
        ?: tracks.first()
    }

    /**
     * Selects the lightest pure audio-only stream optimized for vocal separation uploads & prefetch:
     * 1. `itag 249` (Opus ~50kbps)
     * 2. `itag 250` (Opus ~70kbps)
     * 3. Lowest bitrate `audio/webm` (Opus) or `audio/mp4` stream strictly `< 96kbps` (preferring Opus on tie)
     * 4. Lowest bitrate audio-only fallback (never picking video tracks or heavy 128k/256k when `< 96kbps` exists).
     */
    fun selectLightestAudioCandidate(candidates: List<AudioStreamCandidate>): AudioStreamCandidate? {
      if (candidates.isEmpty()) return null
      val audioOnly = candidates.filter { it.mimeType.startsWith("audio/", ignoreCase = true) }
      if (audioOnly.isEmpty()) return null

      fun isOpusWebm(c: AudioStreamCandidate): Boolean =
        c.mimeType.contains("webm", ignoreCase = true) || c.mimeType.contains("opus", ignoreCase = true)

      fun isMp4Audio(c: AudioStreamCandidate): Boolean =
        c.mimeType.contains("mp4", ignoreCase = true) || c.mimeType.contains("m4a", ignoreCase = true)

      // 1. Strict priority: itag 249 (Opus ~50kbps)
      audioOnly.firstOrNull { it.itag == 249 }?.let { return it }

      // 2. Strict priority: itag 250 (Opus ~70kbps)
      audioOnly.firstOrNull { it.itag == 250 }?.let { return it }

      // 3. Lightest audio/webm (Opus) or audio/mp4 strictly < 96kbps
      val lightPreferred = audioOnly.filter {
        it.bitrateKbps in 1..95 && (isOpusWebm(it) || isMp4Audio(it))
      }
      if (lightPreferred.isNotEmpty()) {
        return lightPreferred.sortedWith(
          compareBy<AudioStreamCandidate> { it.bitrateKbps }
            .thenByDescending { if (isOpusWebm(it)) 1 else 0 }
        ).first()
      }

      // 4. Any other audio-only stream < 96kbps
      val anyUnder96 = audioOnly.filter { it.bitrateKbps in 1..95 }
      if (anyUnder96.isNotEmpty()) {
        return anyUnder96.minByOrNull { it.bitrateKbps }
      }

      // 5. Last resort: lowest bitrate pure audio stream available
      return audioOnly.sortedWith(
        compareBy<AudioStreamCandidate> { it.bitrateKbps }
          .thenByDescending { if (isOpusWebm(it)) 1 else 0 }
      ).first()
    }
  }
}
