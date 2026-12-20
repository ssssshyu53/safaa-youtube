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
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelTabInfo
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * Returns `true` when [this] or any nested cause represents coroutine cancellation
 * (including wrapped `IllegalStateException("StandaloneCoroutine was cancelled")`).
 */
fun Throwable.isCoroutineCancellation(): Boolean {
  var cursor: Throwable? = this
  var depth = 0
  while (cursor != null && depth < 8) {
    if (cursor is CancellationException) return true
    val msg = cursor.message
    if (msg != null && (
      msg.contains("Coroutine was cancelled", ignoreCase = true) ||
        msg.contains("StandaloneCoroutine", ignoreCase = true) ||
        msg.contains("Job was cancelled", ignoreCase = true)
      )
    ) {
      return true
    }
    cursor = cursor.cause
    depth++
  }
  return false
}

fun Throwable.asCancellationException(): CancellationException =
  this as? CancellationException ?: CancellationException(this.message ?: "Cancelled", this)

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
  val itagItem: ItagItem? = null,
  val deliveryMethod: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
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
  val hasMoreVideos: Boolean = false,
  val hasMoreShorts: Boolean = false,
)

data class ChannelTabPage(
  val items: List<VideoSearchResult>,
  val hasMore: Boolean,
)

data class FeedPageResult(
  val videos: List<VideoSearchResult>,
  val hasMore: Boolean,
  val isPersonalized: Boolean = false,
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
  val itagItem: ItagItem? = null,
  val deliveryMethod: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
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
  val audioItagItem: ItagItem? = null,
  val audioDeliveryMethod: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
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

  private data class ChannelPaginationCursor(
    val tabHandler: ListLinkHandler? = null,
    val nextPage: Page? = null,
    val innerTubeBrowseId: String? = null,
    val innerTubeContinuation: String? = null,
    val channelName: String = "",
    val canonicalChannelUrl: String = "",
  ) {
    fun hasMore(): Boolean =
      (tabHandler != null && Page.isValid(nextPage)) || !innerTubeContinuation.isNullOrBlank()
  }

  private val preExtractedBundles = ConcurrentHashMap<String, CachedBundleEntry>()
  private val homeCategoryCache = ConcurrentHashMap<String, List<VideoSearchResult>>()
  private val homeContinuationTokens = ConcurrentHashMap<String, String>()
  private val homeGuestTopicIndex = ConcurrentHashMap<String, Int>()
  private val channelPaginationCache = ConcurrentHashMap<String, ChannelPaginationCursor>()
  @Volatile private var shortsSequenceContinuation: String? = null
  @Volatile private var shortsDiscoveryOffset: Int = (System.currentTimeMillis() % 14L).toInt()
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

  private fun mergedAccountCookies(): String? {
    val provider = OkHttpDownloader.getInstance().cookieProvider ?: return null
    val www = runCatching { provider("https://www.youtube.com") }.getOrNull().orEmpty()
    val m = runCatching { provider("https://m.youtube.com") }.getOrNull().orEmpty()
    val cookieMap = LinkedHashMap<String, String>()
    for (raw in listOf(www, m)) {
      if (raw.isBlank()) continue
      for (part in raw.split(';')) {
        val trimmed = part.trim()
        val eq = trimmed.indexOf('=')
        if (eq <= 0) continue
        val key = trimmed.substring(0, eq).trim()
        val value = trimmed.substring(eq + 1).trim()
        if (key.isNotEmpty() && value.isNotEmpty()) {
          cookieMap[key] = value
        }
      }
    }
    if (cookieMap.isEmpty()) return null
    return cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
  }

  /** True when the embedded browser session currently holds valid signed-in Google/YouTube cookies. */
  fun isUserSignedIn(): Boolean =
    InnerTubeFallbackExtractor.hasSignedInSessionCookie(mergedAccountCookies())

  /** Clears stale Home/Feed continuations after sign-in/sign-out changes so account feeds load immediately. */
  fun invalidateFeedStateForAuthChange() {
    homeContinuationTokens.clear()
    homeCategoryCache.remove("all_auth")
    homeCategoryCache.remove("subscriptions")
    homeCategoryCache.remove("history")
    shortsSequenceContinuation = null
  }

  private fun effectiveHomeCacheKey(categoryId: String, categoryQuery: String?, signedIn: Boolean): String =
    when (categoryId) {
      "all" -> if (signedIn) "all_auth" else "all"
      "subscriptions" -> "subscriptions"
      "history" -> "history"
      else -> cacheKeyForCategory(categoryQuery ?: categoryId)
    }

  /** Returns cached videos for [categoryQuery] / [categoryId] (or empty if never fetched yet). */
  fun getCachedHomeFeed(categoryQuery: String? = null, categoryId: String = "all"): List<VideoSearchResult> {
    val key = effectiveHomeCacheKey(categoryId, categoryQuery, isUserSignedIn())
    return homeCategoryCache[key].orEmpty()
  }

  /** Backward-compatible single-list Home feed fetcher. */
  suspend fun fetchHomeFeed(categoryQuery: String? = null): List<VideoSearchResult> =
    fetchHomeFeedPage(categoryId = if (categoryQuery.isNullOrBlank()) "all" else cacheKeyForCategory(categoryQuery), categoryQuery = categoryQuery).videos

  /**
   * Fetches a dynamic Home / Subscriptions / History / Topic feed page:
   * - Signed-in users receive their real YouTube personalized `FEwhat_to_watch`, `FEsubscriptions`,
   *   and `FEhistory` feeds via InnerTube (`SAPISIDHASH`) with true continuation pagination.
   * - Guests receive rotated, shuffled multi-topic Arabic & global discovery + YouTube Trending so
   *   pull-to-refresh and reopen never stay stuck on the same static videos.
   */
  suspend fun fetchHomeFeedPage(
    categoryId: String = "all",
    categoryQuery: String? = null,
    forceRefresh: Boolean = false,
    loadMore: Boolean = false,
    excludeIds: Set<String> = emptySet(),
  ): FeedPageResult = withContext(Dispatchers.IO) {
    ensureInitialized()
    val cookies = mergedAccountCookies()
    val signedIn = InnerTubeFallbackExtractor.hasSignedInSessionCookie(cookies)
    val cacheKey = effectiveHomeCacheKey(categoryId, categoryQuery, signedIn)
    val httpClient = OkHttpDownloader.getInstance().client

    if (forceRefresh && !loadMore) {
      homeContinuationTokens.remove(cacheKey)
      homeCategoryCache.remove(cacheKey)
    }

    // 1. Account-specific feeds: Subscriptions & Watch History
    if (categoryId == "subscriptions" || categoryId == "history") {
      if (!signedIn || cookies.isNullOrBlank()) {
        return@withContext FeedPageResult(videos = emptyList(), hasMore = false, isPersonalized = false)
      }
      val browseId = if (categoryId == "subscriptions") "FEsubscriptions" else "FEhistory"
      val token = if (loadMore) homeContinuationTokens[cacheKey] else null
      if (loadMore && token.isNullOrBlank()) {
        return@withContext FeedPageResult(videos = emptyList(), hasMore = false, isPersonalized = true)
      }
      val page = runCatching {
        InnerTubeFallbackExtractor.browseInnerTubeFeed(
          browseId = if (token == null) browseId else null,
          continuation = token,
          cookieHeader = cookies,
          client = httpClient,
        )
      }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrDefault(InnerTubeBrowsePage(isPersonalized = true))

      if (!page.continuationToken.isNullOrBlank()) {
        homeContinuationTokens[cacheKey] = page.continuationToken
      } else {
        homeContinuationTokens.remove(cacheKey)
      }
      val filtered = page.videos.filter { it.videoId !in excludeIds }.distinctBy { it.videoId }
      if (!loadMore && filtered.isNotEmpty()) {
        homeCategoryCache[cacheKey] = filtered
        persistHomeCacheToDisk()
      }
      return@withContext FeedPageResult(
        videos = filtered,
        hasMore = !page.continuationToken.isNullOrBlank(),
        isPersonalized = true,
      )
    }

    // 2. Main "All" / Home Feed
    if (categoryId == "all" && categoryQuery.isNullOrBlank()) {
      if (signedIn && !cookies.isNullOrBlank()) {
        val token = if (loadMore) homeContinuationTokens[cacheKey] else null
        if (!loadMore || !token.isNullOrBlank()) {
          val page = runCatching {
            InnerTubeFallbackExtractor.browseInnerTubeFeed(
              browseId = if (token == null) "FEwhat_to_watch" else null,
              continuation = token,
              cookieHeader = cookies,
              client = httpClient,
            )
          }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
            .getOrNull()
          val combined = page?.videos.orEmpty().filter { it.videoId !in excludeIds }.distinctBy { it.videoId }
          if (combined.isNotEmpty()) {
            val nextCont = page?.continuationToken
            if (!nextCont.isNullOrBlank()) {
              homeContinuationTokens[cacheKey] = nextCont
            } else {
              homeContinuationTokens.remove(cacheKey)
            }
            if (!loadMore) {
              homeCategoryCache[cacheKey] = combined
              persistHomeCacheToDisk()
            }
            return@withContext FeedPageResult(
              videos = combined,
              hasMore = !nextCont.isNullOrBlank(),
              isPersonalized = true,
            )
          }
        }
      }

      // Guest rotating discovery pool + Trending mix so feeds always vary
      val discoveryPool = listOf(
        "بودكاست عربي وثائقيات تلاوات",
        "تقنية ذكاء اصطناعي مراجعات 2026",
        "أفلام وثائقية تاريخ وعلوم",
        "محاضرات مؤثرة وتزكية النفس",
        "اقتصاد ومشاريع وريادة أعمال",
        "مراجعة هواتف وأحدث الأجهزة",
        "ملخصات كتب وتطوير الذات",
        "قصص من التاريخ الإسلامي",
        "برمجة وتصميم مواقع وتطبيقات",
        "طبيعة وفضاء وأسرار الكون",
      )
      val currentStep = homeGuestTopicIndex.compute(cacheKey) { _, prev ->
        val seed = prev ?: (System.currentTimeMillis() % discoveryPool.size).toInt()
        if (forceRefresh || loadMore) (seed + 1) % discoveryPool.size else seed
      } ?: 0

      val collected = mutableListOf<VideoSearchResult>()
      val trendingItems = if (!loadMore || forceRefresh) {
        runCatching {
          val youtube = ServiceList.YouTube
          val kioskLink = youtube.kioskList.defaultKioskExtractor.linkHandler
          val info = KioskInfo.getInfo(youtube, kioskLink.url)
          mapStreamInfoItems(info.relatedItems.filterIsInstance<StreamInfoItem>())
        }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
          .getOrDefault(emptyList())
      } else {
        emptyList()
      }

      val queryA = discoveryPool[currentStep]
      val queryB = discoveryPool[(currentStep + 3) % discoveryPool.size]
      val itemsA = runCatching { searchVideos(queryA) }
        .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrDefault(emptyList())
      val itemsB = runCatching { searchVideos(queryB) }
        .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrDefault(emptyList())
      collected += itemsA.shuffled()
      collected += itemsB.shuffled()
      collected += trendingItems.shuffled()

      val fresh = collected
        .filter { it.videoId !in excludeIds }
        .distinctBy { it.videoId }
        .take(30)

      if (fresh.isNotEmpty()) {
        if (!loadMore) {
          homeCategoryCache[cacheKey] = fresh
          persistHomeCacheToDisk()
        }
        return@withContext FeedPageResult(videos = fresh, hasMore = true, isPersonalized = false)
      }

      val fallback = if (!loadMore) homeCategoryCache[cacheKey].orEmpty() else emptyList()
      return@withContext FeedPageResult(videos = fallback, hasMore = false, isPersonalized = false)
    }

    // 3. Topic Category Chips ("quran", "podcast", "tech", "docs", "lectures")
    val baseQuery = categoryQuery.orEmpty().trim()
    val topicModifiers = listOf("", " جديد", " كامل", " مختارات", " الأفضل")
    val modStep = if (loadMore || forceRefresh) {
      homeGuestTopicIndex.compute(cacheKey) { _, prev -> ((prev ?: 0) + 1) % topicModifiers.size } ?: 0
    } else {
      0
    }
    val effectiveQuery = (baseQuery + topicModifiers[modStep]).trim()
    val fetched = runCatching { searchVideos(effectiveQuery) }
      .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
      .getOrDefault(emptyList())
      .filter { it.videoId !in excludeIds }
      .let { list -> if (forceRefresh) list.shuffled() else list }
      .distinctBy { it.videoId }

    if (fetched.isNotEmpty()) {
      if (!loadMore) {
        homeCategoryCache[cacheKey] = fetched
        persistHomeCacheToDisk()
      }
      return@withContext FeedPageResult(videos = fetched, hasMore = true, isPersonalized = false)
    }

    val cachedFallback = if (!loadMore) {
      homeCategoryCache[cacheKey]?.takeIf { it.isNotEmpty() } ?: emptyList()
    } else {
      emptyList()
    }
    FeedPageResult(videos = cachedFallback, hasMore = false, isPersonalized = false)
  }

  /**
   * Fetches native vertical YouTube Shorts using signed-in `FEwhat_to_watch` Shorts +
   * `/reel/reel_watch_sequence` when available, otherwise randomized multi-topic Shorts discovery
   * so opening or refreshing Shorts always surfaces new clips rather than repeating the same list.
   */
  suspend fun fetchShortsFeed(
    pageIndex: Int = 0,
    excludeIds: Set<String> = emptySet(),
    seedVideoId: String? = null,
    forceRefresh: Boolean = false,
  ): List<VideoSearchResult> = withContext(Dispatchers.IO) {
    ensureInitialized()
    val cookies = mergedAccountCookies()
    val signedIn = InnerTubeFallbackExtractor.hasSignedInSessionCookie(cookies)
    val httpClient = OkHttpDownloader.getInstance().client

    if (forceRefresh) {
      shortsSequenceContinuation = null
      shortsDiscoveryOffset = (shortsDiscoveryOffset + 1 + (System.nanoTime() and 3L).toInt()).mod(14)
    }

    val prioritized = mutableListOf<VideoSearchResult>()

    // 1. Account personalized Shorts from Home shelf or reel_watch_sequence continuation
    if (signedIn && !cookies.isNullOrBlank()) {
      val token = shortsSequenceContinuation
      if (token != null || !seedVideoId.isNullOrBlank()) {
        val seqPage = runCatching {
          InnerTubeFallbackExtractor.fetchShortsSequenceViaInnerTube(
            seedVideoId = if (token == null) seedVideoId else null,
            continuation = token,
            cookieHeader = cookies,
            client = httpClient,
          )
        }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
          .getOrNull()
        if (seqPage != null) {
          shortsSequenceContinuation = seqPage.continuationToken
          prioritized += seqPage.shorts
        }
      }
      if (pageIndex == 0 || forceRefresh) {
        val homeBrowse = runCatching {
          InnerTubeFallbackExtractor.browseInnerTubeFeed(
            browseId = "FEwhat_to_watch",
            cookieHeader = cookies,
            client = httpClient,
          )
        }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
          .getOrNull()
        if (homeBrowse != null) {
          prioritized += homeBrowse.shorts
        }
      }
    } else if (!seedVideoId.isNullOrBlank() || shortsSequenceContinuation != null) {
      val seqPage = runCatching {
        InnerTubeFallbackExtractor.fetchShortsSequenceViaInnerTube(
          seedVideoId = if (shortsSequenceContinuation == null) seedVideoId else null,
          continuation = shortsSequenceContinuation,
          cookieHeader = null,
          client = httpClient,
        )
      }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrNull()
      if (seqPage != null) {
        shortsSequenceContinuation = seqPage.continuationToken
        prioritized += seqPage.shorts
      }
    }

    val cleanPrioritized = prioritized
      .filter { it.videoId.isNotBlank() && it.videoId !in excludeIds }
      .map { it.copy(isShort = true, url = "https://www.youtube.com/shorts/${it.videoId}") }
      .distinctBy { it.videoId }
    if (cleanPrioritized.size >= 8) {
      return@withContext cleanPrioritized.shuffled()
    }

    // 2. Dynamic randomized multi-topic Shorts queries (offset rotates each session & refresh)
    val queries = listOf(
      "#shorts مقاطع قصيرة هادفة",
      "#shorts معلومات ثقافية سريعة",
      "#shorts تلاوات خاشعة ومواعظ",
      "#shorts تقنية وذكاء اصطناعي",
      "#shorts وثائقيات قصيرة وتاريخ",
      "#shorts نصائح وتطوير الذات",
      "#shorts حقائق علمية مذهلة",
      "#shorts تجربة وأدوات ذكية",
      "#shorts قصص مؤثرة في دقيقة",
      "#shorts تعلم الإنجليزية بسهولة",
      "#shorts غرائب وعجائب الطبيعة",
      "#shorts برمجة وتطبيقات",
      "#shorts ملخص فكرة كتاب",
      "#shorts فنون إبداعية وتصميم",
    )
    val query = queries[(shortsDiscoveryOffset + pageIndex).mod(queries.size)]
    val allItems = runCatching { searchVideos(query) }
      .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
      .getOrDefault(emptyList())
    val shortsOnly = allItems
      .filter { item ->
        item.videoId.isNotBlank() &&
          item.videoId !in excludeIds &&
          (item.isShort || item.durationSeconds in 1L..70L)
      }
      .map { it.copy(isShort = true, url = "https://www.youtube.com/shorts/${it.videoId}") }
      .distinctBy { it.videoId }

    val merged = (cleanPrioritized + shortsOnly)
      .distinctBy { it.videoId }
      .shuffled()

    if (merged.isNotEmpty()) {
      merged
    } else {
      allItems
        .filter { it.videoId.isNotBlank() && it.videoId !in excludeIds }
        .take(10)
        .map { it.copy(isShort = true, url = "https://www.youtube.com/shorts/${it.videoId}") }
        .distinctBy { it.videoId }
        .shuffled()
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
    }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
      .getOrDefault(emptyList())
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
    }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
      .getOrNull()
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

  private fun mapStreamInfoItems(
    items: List<StreamInfoItem>,
    forceShorts: Boolean = false,
  ): List<VideoSearchResult> {
    return items
      .filter { item ->
        !item.url.isNullOrBlank() &&
          (item.duration > 0 || forceShorts || item.isShortFormContent || isShortsUrl(item.url))
      }
      .mapNotNull { item ->
        val vid = extractYouTubeVideoId(item.url).orEmpty()
        if (vid.isBlank()) return@mapNotNull null
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
          ?: item.thumbnails.lastOrNull()?.url
          ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
        val isShort = forceShorts || isShortsUrl(item.url) || item.isShortFormContent
        VideoSearchResult(
          videoId = vid,
          url = if (isShort) "https://www.youtube.com/shorts/$vid" else item.url,
          title = item.name.orEmpty(),
          uploaderName = item.uploaderName.orEmpty(),
          thumbnailUrl = thumb,
          durationSeconds = if (item.duration > 0L) item.duration else if (isShort) 45L else 0L,
          viewCount = item.viewCount,
          isShort = isShort,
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
      audioItagItem = preferredTrack?.itagItem ?: bestAudio?.itagItem,
      audioDeliveryMethod = preferredTrack?.deliveryMethod
        ?: bestAudio?.deliveryMethod
        ?: DeliveryMethod.PROGRESSIVE_HTTP,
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

    // 2. Primary: Sawn's integrated 2026 NewPipeExtractor (instant return without blocking GET probes)
    if (!skipNewPipe) {
      val infoAttempt = runCatching {
        ensureInitialized()
        val canonicalUrl = normalizeYouTubeUrl(urlOrId)
        canonicalUrl to StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
      }.onFailure { err ->
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
      }
      val pair = infoAttempt.getOrNull()
      if (pair != null) {
        val (canonicalUrl, info) = pair
        val adaptive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = false, attachCookies = false)
        }.onFailure { err ->
          if (err.isCoroutineCancellation()) throw err.asCancellationException()
        }.getOrNull()
        if (adaptive != null) {
          cacheBundle(adaptive)
          return@withContext adaptive
        }
        val progressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = false)
        }.onFailure { err ->
          if (err.isCoroutineCancellation()) throw err.asCancellationException()
        }.getOrNull()
        if (progressive != null) {
          cacheBundle(progressive)
          return@withContext progressive
        }
      }
      primaryError = infoAttempt.exceptionOrNull()
    }

    // 3. Multi-client InnerTube fallback (only when Sawn's integrated extractor fails)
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

    // 4. Signed-in Sawn extractor retry with SAPISIDHASH cookies if user is logged in
    if (!skipNewPipe && InnerTubeFallbackExtractor.hasSignedInSessionCookie(webCookie)) {
      val authPair = runCatching {
        downloader.withTemporaryAccountAuth {
          ensureInitialized()
          val canonicalUrl = normalizeYouTubeUrl(urlOrId)
          canonicalUrl to StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
        }
      }.onFailure { err ->
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
      }.getOrNull()
      if (authPair != null) {
        val (canonicalUrl, info) = authPair
        val authAdaptive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = false, attachCookies = true)
        }.onFailure { err ->
          if (err.isCoroutineCancellation()) throw err.asCancellationException()
        }.getOrNull()
        if (authAdaptive != null) {
          cacheBundle(authAdaptive)
          return@withContext authAdaptive
        }
        val authProgressive = runCatching {
          buildBundleFromStreamInfo(info, canonicalUrl, preferProgressive = true, attachCookies = true)
        }.onFailure { err ->
          if (err.isCoroutineCancellation()) throw err.asCancellationException()
        }.getOrNull()
        if (authProgressive != null) {
          cacheBundle(authProgressive)
          return@withContext authProgressive
        }
      }
    }

    if (primaryError?.isCoroutineCancellation() == true) {
      throw primaryError.asCancellationException()
    }

    val rawMsg = primaryError?.localizedMessage.orEmpty()
    val friendlyMessage = when {
      rawMsg.contains("LOGIN_REQUIRED", ignoreCase = true) ||
        rawMsg.contains("not a bot", ignoreCase = true) ->
        "يوتيوب طلب التحقق من الحساب لهذا الاتصال. سجّل دخولك داخل تبويب التصفح أو أعد المحاولة."
      rawMsg.contains("UNPLAYABLE", ignoreCase = true) ->
        "هذا الفيديو مقيد مؤقتاً من يوتيوب. يرجى إعادة المحاولة."
      else -> "تعذّر تشغيل الفيديو حالياً (رفض الخادم 403). يرجى إعادة المحاولة."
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
          itagItem = vs.itagItem,
          deliveryMethod = vs.deliveryMethod ?: DeliveryMethod.PROGRESSIVE_HTTP,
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
          itagItem = chosen.itagItem,
          deliveryMethod = chosen.deliveryMethod ?: DeliveryMethod.PROGRESSIVE_HTTP,
        )
      }
      .sortedWith(
        compareByDescending<AudioTrackOption> { it.isOriginal }
          .thenBy { it.isDubbed }
          .thenBy { it.displayName }
      )
  }

  /**
   * Fetches native channel profile, full paginated Videos tab, and full paginated Shorts tab,
   * automatically falling back to InnerTube `browse` (`EgZ2aWRlb3PyBgQKAjoA` Videos /
   * `EgZzaG9ydHPyBgUKA5oBAA%3D%3D` Shorts) whenever NewPipe omits Shorts or continuation tokens.
   */
  suspend fun fetchChannelDetails(
    channelUrl: String,
    channelName: String = "",
  ): ChannelDetails = withContext(Dispatchers.IO) {
    ensureInitialized()
    val normalizedUrl = normalizeChannelUrl(channelUrl)
    val httpClient = OkHttpDownloader.getInstance().client
    val cookies = mergedAccountCookies()

    var resolvedUrl = normalizedUrl
    var resolvedName = channelName.trim()
    var resolvedAvatar = ""
    var resolvedBanner = ""
    var resolvedSubscribers = -1L
    var resolvedDescription = ""
    var resolvedBrowseId: String? = null

    val videos = mutableListOf<VideoSearchResult>()
    val shorts = mutableListOf<VideoSearchResult>()
    var videosCursor: ChannelPaginationCursor? = null
    var shortsCursor: ChannelPaginationCursor? = null

    if (normalizedUrl.isNotBlank()) {
      val info = runCatching {
        ChannelInfo.getInfo(ServiceList.YouTube, normalizedUrl)
      }.onFailure { err ->
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
      }.getOrNull()

      if (info != null) {
        val youtube = ServiceList.YouTube
        resolvedUrl = info.url.orEmpty().ifBlank { normalizedUrl }
        resolvedName = info.name.orEmpty().ifBlank { resolvedName }
        resolvedAvatar = runCatching { info.avatars.maxByOrNull { it.width }?.url.orEmpty() }.getOrDefault("")
        resolvedBanner = runCatching { info.banners.maxByOrNull { it.width }?.url.orEmpty() }.getOrDefault("")
        resolvedSubscribers = info.subscriberCount
        resolvedDescription = info.description.orEmpty()
        resolvedBrowseId = info.id?.takeIf { it.startsWith("UC") }

        for (tab in info.tabs) {
          val tabUrl = tab.url.orEmpty().lowercase()
          val filters = runCatching {
            tab.contentFilters.map { it.toString().lowercase() }
          }.getOrDefault(emptyList())
          val isShortsTab = filters.any { it == "shorts" || it.contains("short") } ||
            tabUrl.endsWith("/shorts")
          val isVideosTab = !isShortsTab && (
            filters.any { it == "videos" || it.contains("video") } ||
              tabUrl.endsWith("/videos") ||
              videos.isEmpty()
            )

          if (isShortsTab && shorts.isEmpty()) {
            val tabInfo = runCatching { ChannelTabInfo.getInfo(youtube, tab) }
              .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
              .getOrNull()
            val items = tabInfo?.relatedItems?.filterIsInstance<StreamInfoItem>().orEmpty()
            shorts += mapStreamInfoItems(items, forceShorts = true).map {
              it.copy(
                isShort = true,
                channelUrl = resolvedUrl,
                uploaderName = it.uploaderName.ifBlank { resolvedName },
              )
            }
            if (tabInfo != null) {
              shortsCursor = ChannelPaginationCursor(
                tabHandler = tab,
                nextPage = tabInfo.nextPage,
                channelName = resolvedName,
                canonicalChannelUrl = resolvedUrl,
              )
            }
          } else if (isVideosTab && videos.isEmpty()) {
            val tabInfo = runCatching { ChannelTabInfo.getInfo(youtube, tab) }
              .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
              .getOrNull()
            val items = tabInfo?.relatedItems?.filterIsInstance<StreamInfoItem>().orEmpty()
            videos += mapStreamInfoItems(items).map {
              it.copy(
                channelUrl = resolvedUrl,
                uploaderName = it.uploaderName.ifBlank { resolvedName },
              )
            }
            if (tabInfo != null) {
              videosCursor = ChannelPaginationCursor(
                tabHandler = tab,
                nextPage = tabInfo.nextPage,
                channelName = resolvedName,
                canonicalChannelUrl = resolvedUrl,
              )
            }
          }
        }
      }

      // InnerTube Channel Tab fallback when Videos or Shorts is missing (or lacks Shorts altogether)
      if (videos.isEmpty() || shorts.isEmpty()) {
        val browseId = resolvedBrowseId
          ?: InnerTubeFallbackExtractor.resolveChannelBrowseId(normalizedUrl, cookies, httpClient)
        if (!browseId.isNullOrBlank()) {
          if (videos.isEmpty()) {
            val ytVideos = runCatching {
              InnerTubeFallbackExtractor.browseInnerTubeFeed(
                browseId = browseId,
                params = INNER_TUBE_CHANNEL_VIDEOS_PARAMS,
                cookieHeader = cookies,
                client = httpClient,
              )
            }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
              .getOrNull()
            if (ytVideos != null && ytVideos.videos.isNotEmpty()) {
              videos += ytVideos.videos.map {
                it.copy(
                  channelUrl = resolvedUrl,
                  uploaderName = it.uploaderName.ifBlank { resolvedName },
                )
              }
              videosCursor = ChannelPaginationCursor(
                innerTubeBrowseId = browseId,
                innerTubeContinuation = ytVideos.continuationToken,
                channelName = resolvedName,
                canonicalChannelUrl = resolvedUrl,
              )
            }
          }
          if (shorts.isEmpty()) {
            val ytShorts = runCatching {
              InnerTubeFallbackExtractor.browseInnerTubeFeed(
                browseId = browseId,
                params = INNER_TUBE_CHANNEL_SHORTS_PARAMS,
                cookieHeader = cookies,
                client = httpClient,
              )
            }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
              .getOrNull()
            val foundShorts = (ytShorts?.shorts.orEmpty() + ytShorts?.videos.orEmpty())
              .distinctBy { it.videoId }
            if (foundShorts.isNotEmpty()) {
              shorts += foundShorts.map {
                it.copy(
                  isShort = true,
                  url = "https://www.youtube.com/shorts/${it.videoId}",
                  channelUrl = resolvedUrl,
                  uploaderName = it.uploaderName.ifBlank { resolvedName },
                )
              }
              shortsCursor = ChannelPaginationCursor(
                innerTubeBrowseId = browseId,
                innerTubeContinuation = ytShorts?.continuationToken,
                channelName = resolvedName,
                canonicalChannelUrl = resolvedUrl,
              )
            }
          }
        }
      }
    }

    val dedupVideos = videos.distinctBy { it.videoId }
    val dedupShorts = shorts.distinctBy { it.videoId }

    fun storeCursor(suffix: String, cursor: ChannelPaginationCursor?) {
      val keys = setOf(normalizedUrl, resolvedUrl).filter { it.isNotBlank() }
      for (k in keys) {
        if (cursor != null) {
          channelPaginationCache["$k|$suffix"] = cursor
        } else {
          channelPaginationCache.remove("$k|$suffix")
        }
      }
    }
    storeCursor("videos", videosCursor)
    storeCursor("shorts", shortsCursor)

    val resolvedHandle = resolvedUrl
      .substringAfter("youtube.com/", "")
      .substringBefore('/')
      .substringBefore('?')
      .takeIf { it.startsWith("@") }
      .orEmpty()

    if (dedupVideos.isNotEmpty() || dedupShorts.isNotEmpty() || resolvedName.isNotBlank()) {
      if (dedupVideos.isNotEmpty() || dedupShorts.isNotEmpty()) {
        return@withContext ChannelDetails(
          channelUrl = resolvedUrl,
          name = resolvedName.ifBlank { "القناة" },
          handle = resolvedHandle,
          avatarUrl = resolvedAvatar,
          bannerUrl = resolvedBanner,
          subscriberCount = resolvedSubscribers,
          description = resolvedDescription,
          videos = dedupVideos,
          shorts = dedupShorts,
          hasMoreVideos = videosCursor?.hasMore() == true,
          hasMoreShorts = shortsCursor?.hasMore() == true,
        )
      }
    }

    // Last-resort fallback: search by channel name so clicking any channel always displays content
    val fallbackQuery = resolvedName.ifBlank {
      normalizedUrl.substringAfterLast('/').removePrefix("@")
    }.trim()
    val found = if (fallbackQuery.isNotBlank()) {
      runCatching { searchVideos(fallbackQuery) }
        .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrDefault(emptyList())
    } else {
      emptyList()
    }
    ChannelDetails(
      channelUrl = resolvedUrl,
      name = resolvedName.ifBlank { fallbackQuery.ifBlank { "القناة" } },
      handle = resolvedHandle,
      avatarUrl = resolvedAvatar,
      bannerUrl = resolvedBanner,
      subscriberCount = resolvedSubscribers,
      description = resolvedDescription,
      videos = found.filterNot { it.isShort },
      shorts = found.filter { it.isShort },
      hasMoreVideos = false,
      hasMoreShorts = false,
    )
  }

  /** Loads the next page of Videos or Shorts for [channelUrl] (no longer capped at 30 items). */
  suspend fun loadMoreChannelTab(
    channelUrl: String,
    isShorts: Boolean,
  ): ChannelTabPage = withContext(Dispatchers.IO) {
    ensureInitialized()
    val normalized = normalizeChannelUrl(channelUrl)
    val suffix = if (isShorts) "shorts" else "videos"
    val cacheKey = "$normalized|$suffix"
    val cursor = channelPaginationCache[cacheKey]
      ?: return@withContext ChannelTabPage(emptyList(), hasMore = false)

    val pageCursor = cursor.nextPage
    if (cursor.tabHandler != null && pageCursor != null && Page.isValid(pageCursor)) {
      val infoPage = runCatching {
        ChannelTabInfo.getMoreItems(ServiceList.YouTube, cursor.tabHandler, pageCursor)
      }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }.getOrNull()

      if (infoPage != null) {
        val nextCursor = cursor.copy(nextPage = infoPage.nextPage)
        channelPaginationCache[cacheKey] = nextCursor
        val mapped = mapStreamInfoItems(
          items = infoPage.items.filterIsInstance<StreamInfoItem>(),
          forceShorts = isShorts,
        ).map {
          it.copy(
            isShort = if (isShorts) true else it.isShort,
            channelUrl = cursor.canonicalChannelUrl.ifBlank { normalized },
            uploaderName = it.uploaderName.ifBlank { cursor.channelName },
          )
        }
        return@withContext ChannelTabPage(items = mapped, hasMore = nextCursor.hasMore())
      }
    }

    val contToken = cursor.innerTubeContinuation
    if (!contToken.isNullOrBlank()) {
      val ytPage = runCatching {
        InnerTubeFallbackExtractor.browseInnerTubeFeed(
          continuation = contToken,
          cookieHeader = mergedAccountCookies(),
          client = OkHttpDownloader.getInstance().client,
        )
      }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrNull()
      if (ytPage != null) {
        val rawItems = if (isShorts) (ytPage.shorts + ytPage.videos) else ytPage.videos
        val nextCursor = cursor.copy(innerTubeContinuation = ytPage.continuationToken)
        channelPaginationCache[cacheKey] = nextCursor
        val mapped = rawItems.distinctBy { it.videoId }.map {
          it.copy(
            isShort = if (isShorts) true else it.isShort,
            url = if (isShorts) "https://www.youtube.com/shorts/${it.videoId}" else it.url,
            channelUrl = cursor.canonicalChannelUrl.ifBlank { normalized },
            uploaderName = it.uploaderName.ifBlank { cursor.channelName },
          )
        }
        return@withContext ChannelTabPage(items = mapped, hasMore = nextCursor.hasMore())
      }
    }

    ChannelTabPage(items = emptyList(), hasMore = false)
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
    private const val INNER_TUBE_CHANNEL_VIDEOS_PARAMS = "EgZ2aWRlb3PyBgQKAjoA"
    private const val INNER_TUBE_CHANNEL_SHORTS_PARAMS = "EgZzaG9ydHPyBgUKA5oBAA%3D%3D"

    @Volatile
    private var initialized = false

    fun ensureInitialized() {
      if (!initialized) {
        synchronized(this) {
          if (!initialized) {
            NewPipe.init(
              OkHttpDownloader.getInstance(),
              Localization("ar", "SA"),
              ContentCountry("SA"),
            )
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
