package com.example.data

import android.util.Log
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Multi-client InnerTube & WebView Stream Extractor fallback.
 *
 * Solves YouTube's `LOGIN_REQUIRED` (cloud/datacenter bot-check) and `UNPLAYABLE` (Made-for-Kids /
 * restricted) failures by:
 * 1. Parsing authenticated `ytInitialPlayerResponse` / `/youtubei/v1/player` JSON captured live
 *    inside [com.example.web.YouTubeHybridWebView].
 * 2. Cleaning and combining sniffed `googlevideo.com/videoplayback` streams captured from the
 *    user's signed-in WebView session.
 * 3. Calling YouTube InnerTube `/youtubei/v1/player` across resilient client profiles (`IOS`,
 *    `ANDROID_VR`, `TVHTML5_SIMPLY_EMBEDDED_PLAYER`, and `SAPISIDHASH`-authenticated `MWEB`).
 */
object InnerTubeFallbackExtractor {

  private const val TAG = "InnerTubeFallback"
  private const val MAX_JSON_CHARS = 512_000
  private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  private val TRANSIENT_PLAYBACK_PARAMS = setOf("range", "rn", "rbuf", "ump", "srfvp", "alr")

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  private data class InnerTubeClientProfile(
    val name: String,
    val endpoint: String,
    val origin: String,
    val userAgent: String,
    val clientNameHeaderId: String,
    val clientVersion: String,
    val requiresAuthCookies: Boolean,
    val buildContextJson: (videoId: String) -> String,
  )

  private val CLIENT_PROFILES = listOf(
    InnerTubeClientProfile(
      name = "IOS",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
      clientNameHeaderId = "5",
      clientVersion = "20.10.4",
      requiresAuthCookies = false,
      buildContextJson = { videoId ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              "clientName": "IOS",
              "clientVersion": "20.10.4",
              "deviceMake": "Apple",
              "deviceModel": "iPhone16,2",
              "osName": "iPhone",
              "osVersion": "18.3.2.22D82",
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent()
      },
    ),
    InnerTubeClientProfile(
      name = "ANDROID_VR",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
      clientNameHeaderId = "28",
      clientVersion = "1.60.19",
      requiresAuthCookies = false,
      buildContextJson = { videoId ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              "clientName": "ANDROID_VR",
              "clientVersion": "1.60.19",
              "deviceMake": "Oculus",
              "deviceModel": "Quest 3",
              "osName": "Android",
              "osVersion": "12L",
              "androidSdkVersion": 32,
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent()
      },
    ),
    InnerTubeClientProfile(
      name = "ANDROID_VR_AUTH",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
      clientNameHeaderId = "28",
      clientVersion = "1.60.19",
      requiresAuthCookies = true,
      buildContextJson = { videoId ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              "clientName": "ANDROID_VR",
              "clientVersion": "1.60.19",
              "deviceMake": "Oculus",
              "deviceModel": "Quest 3",
              "osName": "Android",
              "osVersion": "12L",
              "androidSdkVersion": 32,
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent()
      },
    ),
    InnerTubeClientProfile(
      name = "TV_EMBEDDED",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
      clientNameHeaderId = "85",
      clientVersion = "2.0",
      requiresAuthCookies = false,
      buildContextJson = { videoId ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              "clientName": "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
              "clientVersion": "2.0",
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            },
            "thirdParty": {
              "embedUrl": "https://www.youtube.com/"
            }
          }
        }
        """.trimIndent()
      },
    ),
    InnerTubeClientProfile(
      name = "MWEB_AUTH",
      endpoint = "https://m.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://m.youtube.com",
      userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
      clientNameHeaderId = "2",
      clientVersion = "2.20250311.01.00",
      requiresAuthCookies = true,
      buildContextJson = { videoId ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              "clientName": "MWEB",
              "clientVersion": "2.20250311.01.00",
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent()
      },
    ),
  )

  /**
   * Computes YouTube's required `Authorization: SAPISIDHASH <ts>_<sha1>` header from a Cookie
   * header containing `SAPISID`, `__Secure-3PAPISID`, or `__Secure-1PAPISID`.
   * Never logs cookie values or generated hashes.
   */
  fun computeSapisidHashHeader(
    cookieHeader: String?,
    origin: String = "https://www.youtube.com",
    timestampSec: Long = System.currentTimeMillis() / 1000L,
  ): String? {
    if (cookieHeader.isNullOrBlank()) return null
    val sapisid = extractCookieValue(cookieHeader, "SAPISID")
      ?: extractCookieValue(cookieHeader, "__Secure-3PAPISID")
      ?: extractCookieValue(cookieHeader, "__Secure-1PAPISID")
      ?: return null

    val payload = "$timestampSec $sapisid $origin"
    val digest = MessageDigest.getInstance("SHA-1")
      .digest(payload.toByteArray(StandardCharsets.UTF_8))
    val hex = buildString(digest.size * 2) {
      for (b in digest) {
        append(String.format("%02x", b.toInt() and 0xFF))
      }
    }
    return "SAPISIDHASH ${timestampSec}_$hex"
  }

  fun hasSignedInSessionCookie(cookieHeader: String?): Boolean =
    computeSapisidHashHeader(cookieHeader) != null

  private fun extractCookieValue(cookieHeader: String, targetName: String): String? {
    val parts = cookieHeader.split(';')
    for (part in parts) {
      val trimmed = part.trim()
      val eqIdx = trimmed.indexOf('=')
      if (eqIdx <= 0) continue
      val name = trimmed.substring(0, eqIdx).trim()
      if (name == targetName) {
        val value = trimmed.substring(eqIdx + 1).trim()
        if (value.isNotEmpty()) return value
      }
    }
    return null
  }

  /** Strict allowlist ensuring extracted media streams only point to HTTPS YouTube/GoogleVideo. */
  fun isAllowedStreamUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "googlevideo.com" ||
      host.endsWith(".googlevideo.com") ||
      host == "youtube.com" ||
      host.endsWith(".youtube.com")
  }

  /**
   * Strips transient WebView chunk-range query parameters (`range`, `rn`, `rbuf`, `ump`, `srfvp`,
   * `alr`) from a sniffed `googlevideo.com/videoplayback` URL so ExoPlayer can seek the full stream.
   */
  fun stripVideoPlaybackRangeParams(rawUrl: String): String? {
    if (!isAllowedStreamUrl(rawUrl)) return null
    val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
    if (uri.path?.contains("videoplayback") != true) return null
    val rawQuery = uri.rawQuery ?: return null

    val filteredParams = rawQuery
      .split('&')
      .filter { pair ->
        val key = pair.substringBefore('=').lowercase()
        key.isNotEmpty() && key !in TRANSIENT_PLAYBACK_PARAMS
      }

    if (filteredParams.isEmpty()) return null
    val base = rawUrl.substringBefore('?')
    return "$base?${filteredParams.joinToString("&")}"
  }

  /** Extracts decoded `mime` query parameter (e.g. `video/mp4` or `audio/mp4`) from a videoplayback URL. */
  fun extractMimeFromPlaybackUrl(url: String): String? {
    val rawQuery = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
    for (pair in rawQuery.split('&')) {
      val eq = pair.indexOf('=')
      if (eq <= 0) continue
      if (pair.substring(0, eq).equals("mime", ignoreCase = true)) {
        return runCatching {
          URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
        }.getOrNull()
      }
    }
    return null
  }

  /**
   * Attempts direct InnerTube `/youtubei/v1/player` extraction across multiple resilient client
   * profiles, automatically signing authenticated profiles with `SAPISIDHASH` when WebView cookies
   * are present.
   */
  fun extractViaInnerTube(
    videoId: String,
    cookieHeader: String?,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): ExtractedStreamBundle? {
    if (!VIDEO_ID_REGEX.matches(videoId)) return null
    val hasAuth = hasSignedInSessionCookie(cookieHeader)

    for (profile in CLIENT_PROFILES) {
      if (profile.requiresAuthCookies && !hasAuth) continue

      val body = profile.buildContextJson(videoId).toRequestBody(JSON_MEDIA_TYPE)
      val reqBuilder = Request.Builder()
        .url(profile.endpoint)
        .post(body)
        .header("User-Agent", profile.userAgent)
        .header("Content-Type", "application/json")
        .header("X-YouTube-Client-Name", profile.clientNameHeaderId)
        .header("X-YouTube-Client-Version", profile.clientVersion)
        .header("Origin", profile.origin)

      val attachCookies = profile.requiresAuthCookies && hasAuth
      if (attachCookies && !cookieHeader.isNullOrBlank()) {
        val sapisidHash = computeSapisidHashHeader(cookieHeader, profile.origin)
        if (sapisidHash != null) {
          reqBuilder.header("Cookie", cookieHeader)
          reqBuilder.header("Authorization", sapisidHash)
          reqBuilder.header("X-Origin", profile.origin)
          reqBuilder.header("X-Goog-AuthUser", "0")
        }
      }

      val bundle = runCatching {
        client.newCall(reqBuilder.build()).execute().use { response ->
          if (!response.isSuccessful) {
            Log.d(TAG, "Profile ${profile.name} returned HTTP ${response.code}")
            return@use null
          }
          val responseBody = response.body?.string() ?: return@use null
          parsePlayerResponseJson(
            rawJson = responseBody,
            expectedVideoId = videoId,
            customUserAgent = profile.userAgent,
            attachCookies = attachCookies,
          )
        }
      }.getOrNull()

      if (bundle != null) {
        Log.i(TAG, "Extracted playable streams for $videoId via InnerTube profile ${profile.name}")
        return bundle
      }
    }
    return null
  }

  /**
   * Parses an InnerTube `/youtubei/v1/player` or WebView `ytInitialPlayerResponse` JSON string
   * into an [ExtractedStreamBundle]. Enforces strict URL allowlist and size caps.
   */
  fun parsePlayerResponseJson(
    rawJson: String,
    expectedVideoId: String,
    customUserAgent: String? = null,
    attachCookies: Boolean = false,
  ): ExtractedStreamBundle? {
    if (!VIDEO_ID_REGEX.matches(expectedVideoId)) return null
    if (rawJson.isBlank() || rawJson.length > MAX_JSON_CHARS) return null

    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null

    val playabilityStatus = root["playabilityStatus"]?.let { it as? JsonObject }
      ?.get("status")?.jsonPrimitive?.contentOrNull
    val streamingData = root["streamingData"]?.let { it as? JsonObject } ?: return null

    if (playabilityStatus != null && playabilityStatus != "OK") {
      // Allow only if streamingData still provides usable direct formats
      val hasAnyFormats = (streamingData["adaptiveFormats"] as? JsonArray)?.isNotEmpty() == true ||
        (streamingData["formats"] as? JsonArray)?.isNotEmpty() == true
      if (!hasAnyFormats) return null
    }

    val videoDetails = root["videoDetails"]?.let { it as? JsonObject }
    val detailsVideoId = videoDetails?.get("videoId")?.jsonPrimitive?.contentOrNull
    if (!detailsVideoId.isNullOrBlank() && detailsVideoId != expectedVideoId) {
      return null
    }

    val title = videoDetails?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
    val author = videoDetails?.get("author")?.jsonPrimitive?.contentOrNull.orEmpty()
    val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.longOrNull ?: 0L
    val thumbnailUrl = extractBestThumbnailUrl(videoDetails)
      ?: "https://i.ytimg.com/vi/$expectedVideoId/hqdefault.jpg"

    val adaptiveFormats = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
    val progressiveFormats = (streamingData["formats"] as? JsonArray).orEmpty()

    val videoOnlyOptions = parseVideoOptions(adaptiveFormats, isVideoOnly = true)
    val progressiveOptions = parseVideoOptions(progressiveFormats, isVideoOnly = false)
    val allVideoOptions = if (videoOnlyOptions.isNotEmpty()) videoOnlyOptions else progressiveOptions

    if (allVideoOptions.isEmpty()) return null

    val defaultVideo = allVideoOptions.firstOrNull { it.resolutionHeight == 720 }
      ?: allVideoOptions.firstOrNull { it.resolutionHeight in 480..1080 }
      ?: allVideoOptions.first()

    val bestAudio = parseBestAudioFormat(adaptiveFormats)
      ?: parseBestAudioFormat(progressiveFormats)
      ?: AudioFormatSelection(
        url = defaultVideo.url,
        bitrateKbps = 128,
        mimeType = "audio/mp4",
        durationMs = 0L,
      )

    val durationMs = when {
      lengthSeconds > 0L -> lengthSeconds * 1000L
      bestAudio.durationMs > 0L -> bestAudio.durationMs
      else -> 60_000L
    }.coerceAtLeast(1000L)

    return ExtractedStreamBundle(
      videoId = expectedVideoId,
      canonicalUrl = "https://www.youtube.com/watch?v=$expectedVideoId",
      title = title.ifBlank { "فيديو يوتيوب" },
      uploaderName = author,
      thumbnailUrl = thumbnailUrl,
      durationMs = durationMs,
      videoOptions = allVideoOptions,
      selectedVideo = defaultVideo,
      audioStreamUrl = bestAudio.url,
      audioBitrateKbps = bestAudio.bitrateKbps.coerceAtLeast(128),
      audioMimeType = bestAudio.mimeType,
      customUserAgent = customUserAgent,
      attachCookies = attachCookies,
    )
  }

  private fun extractBestThumbnailUrl(videoDetails: JsonObject?): String? {
    val thumbnails = videoDetails
      ?.get("thumbnail")?.let { it as? JsonObject }
      ?.get("thumbnails")?.let { it as? JsonArray }
      ?: return null

    return thumbnails
      .mapNotNull { it as? JsonObject }
      .maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
  }

  private fun parseVideoOptions(
    formats: List<kotlinx.serialization.json.JsonElement>,
    isVideoOnly: Boolean,
  ): List<VideoQualityOption> {
    data class RawVideo(
      val height: Int,
      val fps: Int,
      val url: String,
      val mimeType: String,
      val isAvcMp4: Boolean,
      val bitrate: Int,
    )

    val parsed = formats.mapNotNull { elem ->
      val obj = elem as? JsonObject ?: return@mapNotNull null
      val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
      if (!isAllowedStreamUrl(url)) return@mapNotNull null
      val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
      if (!mimeFull.startsWith("video/", ignoreCase = true)) return@mapNotNull null
      val height = obj["height"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
      if (height <= 0) return@mapNotNull null
      val fps = obj["fps"]?.jsonPrimitive?.intOrNull ?: 30
      val bitrate = obj["bitrate"]?.jsonPrimitive?.intOrNull ?: 0
      val baseMime = mimeFull.substringBefore(';').trim()
      val isAvc = mimeFull.contains("mp4", ignoreCase = true) &&
        (mimeFull.contains("avc1", ignoreCase = true) || !mimeFull.contains("av01", ignoreCase = true))
      RawVideo(height, fps, url, baseMime, isAvc, bitrate)
    }

    return parsed
      .sortedWith(
        compareByDescending<RawVideo> { it.height }
          .thenByDescending { if (it.isAvcMp4) 1 else 0 }
          .thenByDescending { it.fps }
          .thenByDescending { it.bitrate }
      )
      .distinctBy { it.height }
      .map { rv ->
        val fpsTag = if (rv.fps >= 50) " ${rv.fps}fps" else ""
        VideoQualityOption(
          label = "${rv.height}p$fpsTag",
          resolutionHeight = rv.height,
          url = rv.url,
          mimeType = rv.mimeType,
          isVideoOnly = isVideoOnly,
          fps = rv.fps,
        )
      }
  }

  private data class AudioFormatSelection(
    val url: String,
    val bitrateKbps: Int,
    val mimeType: String,
    val durationMs: Long,
  )

  private fun parseBestAudioFormat(
    formats: List<kotlinx.serialization.json.JsonElement>,
  ): AudioFormatSelection? {
    data class RawAudio(
      val url: String,
      val mimeFull: String,
      val baseMime: String,
      val bitrate: Int,
      val durationMs: Long,
    )

    val valid = formats.mapNotNull { elem ->
      val obj = elem as? JsonObject ?: return@mapNotNull null
      val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
      if (!isAllowedStreamUrl(url)) return@mapNotNull null
      val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
      if (!mimeFull.startsWith("audio/", ignoreCase = true)) return@mapNotNull null
      val bitrate = obj["averageBitrate"]?.jsonPrimitive?.intOrNull
        ?: obj["bitrate"]?.jsonPrimitive?.intOrNull
        ?: 128_000
      val durMs = obj["approxDurationMs"]?.jsonPrimitive?.longOrNull ?: 0L
      RawAudio(url, mimeFull, mimeFull.substringBefore(';').trim(), bitrate, durMs)
    }

    if (valid.isEmpty()) return null
    val m4a = valid.filter {
      it.mimeFull.contains("mp4", ignoreCase = true) || it.mimeFull.contains("m4a", ignoreCase = true)
    }
    val chosen = (if (m4a.isNotEmpty()) m4a else valid).maxByOrNull { it.bitrate } ?: return null
    return AudioFormatSelection(
      url = chosen.url,
      bitrateKbps = (chosen.bitrate / 1000).coerceAtLeast(128),
      mimeType = chosen.baseMime,
      durationMs = chosen.durationMs,
    )
  }
}

/**
 * Thread-safe short-lived cache holding streams and metadata captured directly from the live
 * authenticated [com.example.web.YouTubeHybridWebView] session (both parsed player JSON and
 * sniffed `googlevideo.com/videoplayback` video+audio stream pairs).
 */
class WebViewStreamCaptureCache {

  data class PartialCapture(
    val videoId: String,
    val title: String = "",
    val author: String = "",
    val durationMs: Long = 0L,
    val videoUrl: String? = null,
    val videoMime: String = "video/mp4",
    val audioUrl: String? = null,
    val audioMime: String = "audio/mp4",
    val userAgent: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
  )

  private val fullBundles = ConcurrentHashMap<String, Pair<Long, ExtractedStreamBundle>>()
  private val partials = ConcurrentHashMap<String, PartialCapture>()

  fun putFullBundle(bundle: ExtractedStreamBundle) {
    fullBundles[bundle.videoId] = System.currentTimeMillis() to bundle
  }

  fun updateMetadata(videoId: String, title: String, author: String, durationMs: Long) {
    if (!NewPipeRepository.isYouTubeUrlOrId(videoId)) return
    partials.compute(videoId) { _, existing ->
      (existing ?: PartialCapture(videoId = videoId)).copy(
        title = title.ifBlank { existing?.title.orEmpty() },
        author = author.ifBlank { existing?.author.orEmpty() },
        durationMs = durationMs.takeIf { it > 0L } ?: (existing?.durationMs ?: 0L),
        updatedAtMs = System.currentTimeMillis(),
      )
    }
  }

  /**
   * Records a sniffed `googlevideo.com/videoplayback` URL for [videoId].
   * Returns a ready [ExtractedStreamBundle] once both video and audio streams are captured.
   */
  fun recordSniffedPlaybackUrl(
    videoId: String,
    rawPlaybackUrl: String,
    userAgent: String?,
  ): ExtractedStreamBundle? {
    val cleanUrl = InnerTubeFallbackExtractor.stripVideoPlaybackRangeParams(rawPlaybackUrl) ?: return null
    val mime = InnerTubeFallbackExtractor.extractMimeFromPlaybackUrl(cleanUrl)?.lowercase() ?: return null

    val updated = partials.compute(videoId) { _, existing ->
      val base = existing ?: PartialCapture(videoId = videoId)
      when {
        mime.startsWith("video/") -> base.copy(
          videoUrl = cleanUrl,
          videoMime = mime,
          userAgent = userAgent ?: base.userAgent,
          updatedAtMs = System.currentTimeMillis(),
        )
        mime.startsWith("audio/") -> base.copy(
          audioUrl = cleanUrl,
          audioMime = mime,
          userAgent = userAgent ?: base.userAgent,
          updatedAtMs = System.currentTimeMillis(),
        )
        else -> base
      }
    } ?: return null

    val vUrl = updated.videoUrl ?: return null
    val aUrl = updated.audioUrl ?: return null

    val option = VideoQualityOption(
      label = "Auto",
      resolutionHeight = 720,
      url = vUrl,
      mimeType = updated.videoMime,
      isVideoOnly = true,
      fps = 30,
    )
    val bundle = ExtractedStreamBundle(
      videoId = videoId,
      canonicalUrl = "https://www.youtube.com/watch?v=$videoId",
      title = updated.title.ifBlank { "فيديو يوتيوب" },
      uploaderName = updated.author,
      thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
      durationMs = updated.durationMs.coerceAtLeast(1000L),
      videoOptions = listOf(option),
      selectedVideo = option,
      audioStreamUrl = aUrl,
      audioBitrateKbps = 128,
      audioMimeType = updated.audioMime,
      customUserAgent = updated.userAgent,
      attachCookies = true,
    )
    putFullBundle(bundle)
    return bundle
  }

  fun getFreshBundle(videoId: String): ExtractedStreamBundle? {
    val entry = fullBundles[videoId] ?: return null
    if (System.currentTimeMillis() - entry.first > CACHE_TTL_MS) {
      fullBundles.remove(videoId)
      return null
    }
    return entry.second
  }

  fun hasCompleteCapture(videoId: String): Boolean = getFreshBundle(videoId) != null

  companion object {
    private const val CACHE_TTL_MS = 20 * 60 * 1000L // 20 minutes
  }
}
