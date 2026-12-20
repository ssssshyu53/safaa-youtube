package com.example.data

import android.util.Log
import com.example.player.SafaaYoutubeHttpDataSource
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class InnerTubeBrowsePage(
  val videos: List<VideoSearchResult> = emptyList(),
  val shorts: List<VideoSearchResult> = emptyList(),
  val continuationToken: String? = null,
  val isPersonalized: Boolean = false,
)

/**
 * Multi-client InnerTube & WebView Stream Extractor fallback.
 *
 * Solves YouTube's `LOGIN_REQUIRED` (cloud/datacenter bot-check), `UNPLAYABLE` (Made-for-Kids /
 * restricted), and HTTP `403` (PoToken enforcement on adaptive formats) failures by:
 * 1. Sharing genuine browser-minted `VISITOR_DATA` from WebView (or fetching via `/visitor_id`).
 * 2. Parsing authenticated `ytInitialPlayerResponse` / `/youtubei/v1/player` JSON captured live
 *    inside [com.example.web.YouTubeHybridWebView].
 * 3. Calling YouTube InnerTube `/youtubei/v1/player` across resilient client profiles
 *    (`ANDROID_VR`, `TVHTML5_AUTH`, `TV_EMBEDDED`, `IOS`, `WEB_EMBEDDED`, `MWEB_AUTH`) and testing
 *    Adaptive -> Progressive (itag 18/22) -> HLS (`.m3u8`) tiers with HTTP 200/206 verification.
 */
object InnerTubeFallbackExtractor {

  private const val TAG = "InnerTubeFallback"
  private const val MAX_JSON_CHARS = 4_000_000
  const val HLS_MIME_TYPE = "application/x-mpegURL"
  private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
  private val VISITOR_DATA_REGEX = Regex("^[A-Za-z0-9_%+=/.-]{8,200}$")
  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  private val TRANSIENT_PLAYBACK_PARAMS = setOf("range", "rn", "rbuf", "ump", "srfvp", "alr")

  @Volatile
  private var webViewVisitorData: String? = null

  @Volatile
  private var fetchedVisitorData: String? = null

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  /** Stores genuine YouTube VISITOR_DATA observed in WebView (`ytcfg.get('VISITOR_DATA')`). */
  fun updateVisitorData(rawVisitorData: String?) {
    val trimmed = rawVisitorData?.trim() ?: return
    if (VISITOR_DATA_REGEX.matches(trimmed)) {
      webViewVisitorData = trimmed
    }
  }

  private fun getOrFetchVisitorData(client: OkHttpClient): String? {
    webViewVisitorData?.let { return it }
    fetchedVisitorData?.let { return it }
    val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20250311.01.00","hl":"ar","gl":"SA"}}}"""
      .toRequestBody(JSON_MEDIA_TYPE)
    val req = Request.Builder()
      .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
      .post(body)
      .header("User-Agent", OkHttpDownloader.USER_AGENT)
      .header("Content-Type", "application/json")
      .build()
    val fetched = runCatching {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val text = resp.body?.string() ?: return@use null
        val root = json.parseToJsonElement(text).jsonObject
        val ctx = root["responseContext"] as? JsonObject
        ctx?.get("visitorData")?.jsonPrimitive?.contentOrNull
      }
    }.getOrNull()
    if (!fetched.isNullOrBlank() && VISITOR_DATA_REGEX.matches(fetched)) {
      fetchedVisitorData = fetched
      return fetched
    }
    return null
  }

  private fun escapeJsonString(input: String): String =
    input.replace("\\", "\\\\").replace("\"", "\\\"")

  private fun visitorDataJsonField(visitorData: String?): String =
    if (!visitorData.isNullOrBlank()) {
      """"visitorData": "${escapeJsonString(visitorData)}","""
    } else {
      ""
    }

  private data class InnerTubeClientProfile(
    val name: String,
    val endpoint: String,
    val origin: String,
    val userAgent: String,
    val clientNameHeaderId: String,
    val clientVersion: String,
    val requiresAuthCookies: Boolean,
    val useAuthIfAvailable: Boolean = false,
    val sendOriginHeaders: Boolean = false,
    val buildContextJson: (videoId: String, visitorData: String?) -> String,
  )

  private val CLIENT_PROFILES = listOf(
    InnerTubeClientProfile(
      name = "ANDROID_VR",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = ANDROID_VR_USER_AGENT,
      clientNameHeaderId = "28",
      clientVersion = "1.65.10",
      requiresAuthCookies = false,
      sendOriginHeaders = false,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
              "clientName": "ANDROID_VR",
              "clientVersion": "1.65.10",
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
      name = "TVHTML5_AUTH",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
      clientNameHeaderId = "7",
      clientVersion = "7.20250312.16.00",
      requiresAuthCookies = true,
      sendOriginHeaders = false,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
              "clientName": "TVHTML5",
              "clientVersion": "7.20250312.16.00",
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
      useAuthIfAvailable = true,
      sendOriginHeaders = false,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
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
      name = "IOS",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
      clientNameHeaderId = "5",
      clientVersion = "20.10.4",
      requiresAuthCookies = false,
      sendOriginHeaders = false,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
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
      name = "WEB_EMBEDDED",
      endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
      origin = "https://www.youtube.com",
      userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
      clientNameHeaderId = "56",
      clientVersion = "1.20250311.01.00",
      requiresAuthCookies = false,
      useAuthIfAvailable = true,
      sendOriginHeaders = true,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
              "clientName": "WEB_EMBEDDED_PLAYER",
              "clientVersion": "1.20250311.01.00",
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
      sendOriginHeaders = true,
      buildContextJson = { videoId, visitorData ->
        """
        {
          "videoId": "$videoId",
          "contentCheckOk": true,
          "racyCheckOk": true,
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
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
   * Strips transient WebView chunk-range and UMP framing parameters (`range`, `rn`, `rbuf`, `ump`,
   * `srfvp`, `alr`) from a sniffed `googlevideo.com/videoplayback` URL while strictly preserving
   * every parameter cryptographically signed inside `sparams` (as well as `pot`, `n`, `sig`).
   * Only rejects the URL if `ump` itself is cryptographically locked inside `sparams`.
   */
  fun stripVideoPlaybackRangeParams(rawUrl: String): String? {
    if (!isAllowedStreamUrl(rawUrl)) return null
    val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
    if (uri.path?.contains("videoplayback") != true) return null
    val rawQuery = uri.rawQuery ?: return null

    val pairs = rawQuery.split('&')
    var isUmpStream = false
    val signedParams = mutableSetOf<String>()

    for (pair in pairs) {
      val eq = pair.indexOf('=')
      val key = (if (eq >= 0) pair.substring(0, eq) else pair).lowercase()
      val value = if (eq >= 0) pair.substring(eq + 1) else ""
      if (key == "ump" && value == "1") {
        isUmpStream = true
      } else if (key == "sparams" && value.isNotEmpty()) {
        val decoded = runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
        decoded.split(',').forEach { sp ->
          if (sp.isNotBlank()) signedParams.add(sp.trim().lowercase())
        }
      }
    }

    if (isUmpStream && "ump" in signedParams) return null

    val filteredParams = pairs.filter { pair ->
      val key = pair.substringBefore('=').lowercase()
      key.isNotEmpty() && (key !in TRANSIENT_PLAYBACK_PARAMS || key in signedParams)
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

  const val ANDROID_VR_USER_AGENT =
    "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
  const val ANDROID_YOUTUBE_USER_AGENT =
    "com.google.android.youtube/20.10.38 (Linux; U; Android 14; Pixel 8 Build/UQ1A.240205.002) gzip"
  const val IOS_YOUTUBE_USER_AGENT =
    "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
  const val TV_YOUTUBE_USER_AGENT =
    "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
  const val MWEB_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

  /**
   * Infers the exact matching YouTube client User-Agent from a `googlevideo.com/videoplayback`
   * URL's `c=` query parameter (e.g., `c=ANDROID`, `c=IOS`, `c=ANDROID_VR`, `c=TVHTML5`, `c=WEB`)
   * so NewPipeExtractor URLs never suffer User-Agent mismatch HTTP 403 errors in ExoPlayer.
   */
  fun inferUserAgentForStreamUrl(url: String?): String {
    val clientParam = extractQueryParam(url, "c")?.uppercase() ?: return OkHttpDownloader.USER_AGENT
    return when {
      clientParam.startsWith("ANDROID_VR") -> ANDROID_VR_USER_AGENT
      clientParam.startsWith("ANDROID") -> ANDROID_YOUTUBE_USER_AGENT
      clientParam.startsWith("IOS") -> IOS_YOUTUBE_USER_AGENT
      clientParam.startsWith("TV") -> TV_YOUTUBE_USER_AGENT
      clientParam.startsWith("MWEB") -> MWEB_USER_AGENT
      else -> OkHttpDownloader.USER_AGENT
    }
  }

  /** Only browser-originated streams (`c=WEB`, `c=MWEB`, `c=WEB_EMBEDDED_PLAYER`) expect Origin/Referer headers. */
  fun shouldSendOriginHeadersForStreamUrl(url: String?): Boolean {
    val clientParam = extractQueryParam(url, "c")?.uppercase() ?: return false
    return clientParam.startsWith("WEB") || clientParam.startsWith("MWEB")
  }

  private fun extractQueryParam(url: String?, targetKey: String): String? {
    if (url.isNullOrBlank()) return null
    val rawQuery = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
    for (pair in rawQuery.split('&')) {
      val eq = pair.indexOf('=')
      if (eq <= 0) continue
      if (pair.substring(0, eq).equals(targetKey, ignoreCase = true)) {
        return runCatching {
          URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
        }.getOrNull()
      }
    }
    return null
  }

  fun isHlsUrl(url: String?, mimeType: String? = null): Boolean {
    if (mimeType.equals(HLS_MIME_TYPE, ignoreCase = true)) return true
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    return lower.contains(".m3u8") || lower.contains("/api/manifest/hls")
  }

  /**
   * Verifies a stream URL returns HTTP 200/206 for a real initial chunk (`bytes=0-65535`) before
   * handing it to ExoPlayer. Sends `Origin`/`Referer` ONLY for browser-type clients so native
   * Android VR / iOS / TV clients don't trigger header-mismatch 403s.
   */
  fun verifyStreamPlayable(
    streamUrl: String,
    userAgent: String,
    cookieHeader: String? = null,
    sendOriginHeaders: Boolean = false,
    originUrl: String = "https://www.youtube.com",
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): Boolean {
    if (!isAllowedStreamUrl(streamUrl)) return false
    val isHls = isHlsUrl(streamUrl)
    val isVideoPlayback = !isHls && streamUrl.contains("/videoplayback")
    val resolvedUa = if (isVideoPlayback) {
      SafaaYoutubeHttpDataSource.resolveUserAgentForUrl(streamUrl).ifBlank { userAgent }
    } else {
      userAgent
    }
    val probeUrl = if (isVideoPlayback && !streamUrl.contains("&rn=")) {
      "$streamUrl${if ('?' in streamUrl) '&' else '?'}rn=0"
    } else {
      streamUrl
    }

    val reqBuilder = Request.Builder()
      .url(probeUrl)
      .header("User-Agent", resolvedUa)
      .header("TE", "trailers")
    if (isVideoPlayback) {
      // Match Sawn's YoutubeHttpDataSource POST {0x78, 0} protocol on /videoplayback
      reqBuilder.post(byteArrayOf(0x78, 0).toRequestBody(null))
    } else {
      reqBuilder.get()
    }
    if (!isHls) {
      reqBuilder.header("Range", "bytes=0-1023")
    }
    if (sendOriginHeaders || SafaaYoutubeHttpDataSource.isWebOrTvStreamingUrl(probeUrl)) {
      val cleanOrigin = originUrl.trimEnd('/')
      reqBuilder
        .header("Origin", cleanOrigin)
        .header("Referer", "$cleanOrigin/")
        .header("Sec-Fetch-Dest", "empty")
        .header("Sec-Fetch-Mode", "cors")
        .header("Sec-Fetch-Site", "cross-site")
    }
    if (!cookieHeader.isNullOrBlank() && OkHttpDownloader.isEligibleForYouTubeCookie(probeUrl)) {
      reqBuilder.header("Cookie", cookieHeader)
    }
    return runCatching {
      client.newCall(reqBuilder.build()).execute().use { resp ->
        val ok = resp.code == 200 || resp.code == 206
        if (!ok) {
          Log.w(TAG, "Stream URL probe rejected with HTTP ${resp.code} (hls=$isHls, ua=$resolvedUa)")
        }
        ok
      }
    }.getOrDefault(false)
  }

  /**
   * Attempts direct InnerTube `/youtubei/v1/player` extraction across multiple resilient client
   * profiles, testing Adaptive -> Progressive -> HLS tiers in order and verifying each candidate
   * with a lightweight HTTP 200/206 probe to prevent ExoPlayer HTTP 403 errors.
   */
  fun extractViaInnerTube(
    videoId: String,
    cookieHeader: String?,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): ExtractedStreamBundle? {
    if (!VIDEO_ID_REGEX.matches(videoId)) return null
    val hasAuth = hasSignedInSessionCookie(cookieHeader)
    val visitorData = webViewVisitorData ?: getOrFetchVisitorData(client)

    for (profile in CLIENT_PROFILES) {
      if (profile.requiresAuthCookies && !hasAuth) continue

      val profileVisitorData = if (profile.sendOriginHeaders || profile.name.startsWith("TV")) {
        visitorData
      } else {
        // Only attach browser visitorData to native VR/iOS when explicitly captured from live WebView
        webViewVisitorData
      }

      val body = profile.buildContextJson(videoId, profileVisitorData).toRequestBody(JSON_MEDIA_TYPE)
      val reqBuilder = Request.Builder()
        .url(profile.endpoint)
        .post(body)
        .header("User-Agent", profile.userAgent)
        .header("Content-Type", "application/json")
        .header("X-YouTube-Client-Name", profile.clientNameHeaderId)
        .header("X-YouTube-Client-Version", profile.clientVersion)

      val attachCookies = (profile.requiresAuthCookies || profile.useAuthIfAvailable) && hasAuth
      if (profile.sendOriginHeaders || attachCookies) {
        reqBuilder.header("Origin", profile.origin)
      }

      if (!profileVisitorData.isNullOrBlank()) {
        reqBuilder.header("X-Goog-Visitor-Id", profileVisitorData)
      }

      if (attachCookies && !cookieHeader.isNullOrBlank()) {
        val sapisidHash = computeSapisidHashHeader(cookieHeader, profile.origin)
        if (sapisidHash != null) {
          reqBuilder.header("Cookie", cookieHeader)
          reqBuilder.header("Authorization", sapisidHash)
          reqBuilder.header("X-Origin", profile.origin)
          reqBuilder.header("X-Goog-AuthUser", "0")
        }
      }

      val candidates = runCatching {
        client.newCall(reqBuilder.build()).execute().use { response ->
          if (!response.isSuccessful) {
            Log.d(TAG, "Profile ${profile.name} returned HTTP ${response.code}")
            return@use emptyList()
          }
          val responseBody = response.body?.string() ?: return@use emptyList()
          parsePlayerResponseCandidates(
            rawJson = responseBody,
            expectedVideoId = videoId,
            customUserAgent = profile.userAgent,
            attachCookies = attachCookies,
            sendOriginHeaders = profile.sendOriginHeaders,
            originUrl = profile.origin,
          )
        }
      }.getOrDefault(emptyList())

      val probeCookie = if (attachCookies) cookieHeader else null
      for (candidate in candidates) {
        val videoOk = verifyStreamPlayable(
          streamUrl = candidate.selectedVideo.url,
          userAgent = profile.userAgent,
          cookieHeader = probeCookie,
          sendOriginHeaders = profile.sendOriginHeaders,
          originUrl = profile.origin,
          client = client,
        )
        if (!videoOk) continue
        val audioOk = if (candidate.audioStreamUrl == candidate.selectedVideo.url ||
          isHlsUrl(candidate.selectedVideo.url, candidate.selectedVideo.mimeType)
        ) {
          true
        } else {
          verifyStreamPlayable(
            streamUrl = candidate.audioStreamUrl,
            userAgent = profile.userAgent,
            cookieHeader = probeCookie,
            sendOriginHeaders = profile.sendOriginHeaders,
            originUrl = profile.origin,
            client = client,
          )
        }
        if (audioOk) {
          Log.i(TAG, "Verified playable stream for $videoId via ${profile.name} (${candidate.selectedVideo.label})")
          return candidate
        }
      }
      if (candidates.isNotEmpty()) {
        Log.w(TAG, "Profile ${profile.name} candidates failed 200/206 probe; trying next client")
      }
    }
    return null
  }

  /**
   * Parses an InnerTube `/youtubei/v1/player` or WebView `ytInitialPlayerResponse` JSON string
   * into the primary [ExtractedStreamBundle].
   */
  fun parsePlayerResponseJson(
    rawJson: String,
    expectedVideoId: String,
    customUserAgent: String? = null,
    attachCookies: Boolean = false,
    sendOriginHeaders: Boolean = false,
    originUrl: String = "https://www.youtube.com",
  ): ExtractedStreamBundle? = parsePlayerResponseCandidates(
    rawJson = rawJson,
    expectedVideoId = expectedVideoId,
    customUserAgent = customUserAgent,
    attachCookies = attachCookies,
    sendOriginHeaders = sendOriginHeaders,
    originUrl = originUrl,
  ).firstOrNull()

  /**
   * Returns ordered stream bundle candidates from a single player JSON response:
   * 1) Adaptive video-only + best audio-only (ideal for 3-track AI vocal separation)
   * 2) Muxed progressive MP4 (itag 18/22 — often playable without PoToken when adaptive returns 403)
   * 3) HLS `.m3u8` manifest (from iOS client — bypasses PoToken 403 natively in ExoPlayer)
   */
  fun parsePlayerResponseCandidates(
    rawJson: String,
    expectedVideoId: String,
    customUserAgent: String? = null,
    attachCookies: Boolean = false,
    sendOriginHeaders: Boolean = false,
    originUrl: String = "https://www.youtube.com",
  ): List<ExtractedStreamBundle> {
    if (!VIDEO_ID_REGEX.matches(expectedVideoId)) return emptyList()
    if (rawJson.isBlank() || rawJson.length > MAX_JSON_CHARS) return emptyList()

    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()

    val playabilityStatus = root["playabilityStatus"]?.let { it as? JsonObject }
      ?.get("status")?.jsonPrimitive?.contentOrNull
    val streamingData = root["streamingData"]?.let { it as? JsonObject } ?: return emptyList()

    val hlsUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull
      ?.takeIf { isAllowedStreamUrl(it) }

    if (playabilityStatus != null && playabilityStatus != "OK") {
      val hasAnyFormats = (streamingData["adaptiveFormats"] as? JsonArray)?.isNotEmpty() == true ||
        (streamingData["formats"] as? JsonArray)?.isNotEmpty() == true ||
        hlsUrl != null
      if (!hasAnyFormats) return emptyList()
    }

    val videoDetails = root["videoDetails"]?.let { it as? JsonObject }
    val detailsVideoId = videoDetails?.get("videoId")?.jsonPrimitive?.contentOrNull
    if (!detailsVideoId.isNullOrBlank() && detailsVideoId != expectedVideoId) {
      return emptyList()
    }

    val title = videoDetails?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "فيديو يوتيوب" }
    val author = videoDetails?.get("author")?.jsonPrimitive?.contentOrNull.orEmpty()
    val channelId = videoDetails?.get("channelId")?.jsonPrimitive?.contentOrNull.orEmpty()
    val channelUrl = if (channelId.isNotBlank()) "https://www.youtube.com/channel/$channelId" else ""
    val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.longOrNull ?: 0L
    val thumbnailUrl = extractBestThumbnailUrl(videoDetails)
      ?: "https://i.ytimg.com/vi/$expectedVideoId/hqdefault.jpg"

    val adaptiveFormats = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
    val progressiveFormats = (streamingData["formats"] as? JsonArray).orEmpty()

    val videoOnlyOptions = parseVideoOptions(adaptiveFormats, isVideoOnly = true)
    val progressiveOptions = parseVideoOptions(progressiveFormats, isVideoOnly = false)
    val audioTracks = parseAudioTrackOptionsFromFormats(adaptiveFormats)
    val preferredTrack = NewPipeRepository.selectPreferredAudioTrack(audioTracks, disableAutoDubbing = true)
    val bestAudioAdaptive = parseBestAudioFormat(adaptiveFormats)
    val lightestAudioAdaptive = parseLightestUploadAudioFormat(adaptiveFormats, lengthSeconds * 1000L)
    val bestAudioProgressive = parseBestAudioFormat(progressiveFormats)

    val results = mutableListOf<ExtractedStreamBundle>()

    // Tier 1: Adaptive video-only + independent audio-only
    if (videoOnlyOptions.isNotEmpty() && bestAudioAdaptive != null) {
      val defaultVideo = NewPipeRepository.selectPreferredH264Default(videoOnlyOptions)
      val durationMs = when {
        lengthSeconds > 0L -> lengthSeconds * 1000L
        bestAudioAdaptive.durationMs > 0L -> bestAudioAdaptive.durationMs
        else -> 60_000L
      }.coerceAtLeast(1000L)

      results.add(
        ExtractedStreamBundle(
          videoId = expectedVideoId,
          canonicalUrl = "https://www.youtube.com/watch?v=$expectedVideoId",
          title = title,
          uploaderName = author,
          thumbnailUrl = thumbnailUrl,
          durationMs = durationMs,
          videoOptions = videoOnlyOptions,
          selectedVideo = defaultVideo,
          audioStreamUrl = preferredTrack?.url ?: bestAudioAdaptive.url,
          audioBitrateKbps = preferredTrack?.bitrateKbps ?: bestAudioAdaptive.bitrateKbps.coerceAtLeast(48),
          audioMimeType = preferredTrack?.mimeType ?: bestAudioAdaptive.mimeType,
          uploadAudioUrl = lightestAudioAdaptive?.url ?: bestAudioAdaptive.url,
          uploadAudioBitrateKbps = lightestAudioAdaptive?.bitrateKbps ?: bestAudioAdaptive.bitrateKbps,
          uploadAudioMimeType = lightestAudioAdaptive?.mimeType ?: bestAudioAdaptive.mimeType,
          uploadAudioSizeBytes = lightestAudioAdaptive?.contentLengthBytes ?: -1L,
          customUserAgent = customUserAgent,
          attachCookies = attachCookies,
          sendOriginHeaders = sendOriginHeaders,
          originUrl = originUrl,
          analysisVideoOptions = videoOnlyOptions,
          channelUrl = channelUrl,
          audioTracks = audioTracks,
          selectedAudioTrack = preferredTrack,
        )
      )
    }

    // Tier 2: Progressive muxed MP4 (e.g., 720p / 360p — resilient when adaptive streams return 403)
    if (progressiveOptions.isNotEmpty()) {
      val defaultProg = NewPipeRepository.selectPreferredH264Default(progressiveOptions)
      val durationMs = when {
        lengthSeconds > 0L -> lengthSeconds * 1000L
        (bestAudioProgressive?.durationMs ?: 0L) > 0L -> bestAudioProgressive!!.durationMs
        else -> 60_000L
      }.coerceAtLeast(1000L)

      results.add(
        ExtractedStreamBundle(
          videoId = expectedVideoId,
          canonicalUrl = "https://www.youtube.com/watch?v=$expectedVideoId",
          title = title,
          uploaderName = author,
          thumbnailUrl = thumbnailUrl,
          durationMs = durationMs,
          videoOptions = progressiveOptions,
          selectedVideo = defaultProg,
          audioStreamUrl = defaultProg.url,
          audioBitrateKbps = 128,
          audioMimeType = "audio/mp4",
          uploadAudioUrl = lightestAudioAdaptive?.url ?: bestAudioAdaptive?.url ?: defaultProg.url,
          uploadAudioBitrateKbps = lightestAudioAdaptive?.bitrateKbps ?: bestAudioAdaptive?.bitrateKbps ?: 128,
          uploadAudioMimeType = lightestAudioAdaptive?.mimeType ?: bestAudioAdaptive?.mimeType ?: "audio/mp4",
          uploadAudioSizeBytes = lightestAudioAdaptive?.contentLengthBytes ?: -1L,
          customUserAgent = customUserAgent,
          attachCookies = attachCookies,
          sendOriginHeaders = sendOriginHeaders,
          originUrl = originUrl,
          analysisVideoOptions = videoOnlyOptions.ifEmpty { progressiveOptions },
          channelUrl = channelUrl,
          audioTracks = audioTracks,
          selectedAudioTrack = preferredTrack,
        )
      )
    }

    // Tier 3: HLS manifest (iOS client — bypasses PoToken 403 on adaptive formats)
    if (hlsUrl != null) {
      val hlsOption = VideoQualityOption(
        label = "Auto HLS",
        resolutionHeight = 720,
        url = hlsUrl,
        mimeType = HLS_MIME_TYPE,
        isVideoOnly = false,
        fps = 30,
      )
      results.add(
        ExtractedStreamBundle(
          videoId = expectedVideoId,
          canonicalUrl = "https://www.youtube.com/watch?v=$expectedVideoId",
          title = title,
          uploaderName = author,
          thumbnailUrl = thumbnailUrl,
          durationMs = (lengthSeconds * 1000L).coerceAtLeast(60_000L),
          videoOptions = listOf(hlsOption),
          selectedVideo = hlsOption,
          audioStreamUrl = hlsUrl,
          audioBitrateKbps = 128,
          audioMimeType = HLS_MIME_TYPE,
          customUserAgent = customUserAgent,
          attachCookies = attachCookies,
          sendOriginHeaders = sendOriginHeaders,
          originUrl = originUrl,
          channelUrl = channelUrl,
        )
      )
    }

    return results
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
      val codec: String,
      val isAv1: Boolean,
      val compatRank: Int,
      val bitrate: Int,
      val indexEnd: Long,
    )

    val codecRegex = Regex("""codecs\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)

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
      val indexEnd = if (isVideoOnly) {
        (obj["indexRange"] as? JsonObject)?.get("end")?.jsonPrimitive?.longOrNull ?: 0L
      } else {
        0L
      }
      val baseMime = mimeFull.substringBefore(';').trim()
      val codec = codecRegex.find(mimeFull)?.groupValues?.getOrNull(1).orEmpty()
      val isAv1 = NewPipeRepository.isAv1Codec(codec, mimeFull)
      val rank = NewPipeRepository.codecCompatibilityRank(codec, mimeFull)
      RawVideo(height, fps, url, baseMime, codec, isAv1, rank, bitrate, indexEnd.coerceAtLeast(0L))
    }

    if (parsed.isEmpty()) return emptyList()

    // Exclude AV1 streams whenever non-AV1 (H.264/VP9) alternatives exist to prevent black-screen decoding issues
    val nonAv1 = parsed.filterNot { it.isAv1 }
    val pool = if (nonAv1.isNotEmpty()) nonAv1 else parsed

    return pool
      .sortedWith(
        compareByDescending<RawVideo> { it.height }
          .thenByDescending { it.compatRank }
          .thenByDescending { if (it.mimeType.contains("mp4", ignoreCase = true)) 1 else 0 }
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
          codec = rv.codec,
          indexEnd = rv.indexEnd,
        )
      }
  }

  private data class AudioFormatSelection(
    val url: String,
    val bitrateKbps: Int,
    val mimeType: String,
    val durationMs: Long,
  )

  private fun parseAudioTrackOptionsFromFormats(
    formats: List<kotlinx.serialization.json.JsonElement>,
  ): List<AudioTrackOption> {
    data class RawAudioTrack(
      val trackId: String,
      val displayName: String,
      val locale: String,
      val isOriginal: Boolean,
      val isDubbed: Boolean,
      val url: String,
      val bitrateKbps: Int,
      val mimeType: String,
    )

    val parsed = formats.mapNotNull { elem ->
      val obj = elem as? JsonObject ?: return@mapNotNull null
      val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
      if (!isAllowedStreamUrl(url)) return@mapNotNull null
      val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
      if (!mimeFull.startsWith("audio/", ignoreCase = true)) return@mapNotNull null
      val audioTrack = obj["audioTrack"] as? JsonObject
      val rawId = audioTrack?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
      val rawName = audioTrack?.get("displayName")?.jsonPrimitive?.contentOrNull.orEmpty()
      val isDefault = audioTrack?.get("audioIsDefault")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
      val isOriginal = rawName.contains("original", ignoreCase = true) ||
        rawName.contains("أصلي") ||
        rawId.endsWith(".4") ||
        (audioTrack == null && rawId.isBlank()) ||
        (isDefault && !rawName.contains("auto", ignoreCase = true) && !rawName.contains("dubbed", ignoreCase = true))
      val isDubbed = !isOriginal && audioTrack != null && (
        rawName.contains("dubbed", ignoreCase = true) ||
          rawName.contains("auto", ignoreCase = true) ||
          rawName.contains("مدبلج") ||
          rawId.endsWith(".3") ||
          !isDefault
        )
      val bitrate = ((obj["averageBitrate"]?.jsonPrimitive?.intOrNull
        ?: obj["bitrate"]?.jsonPrimitive?.intOrNull ?: 128_000) / 1000).coerceAtLeast(48)
      val locale = rawId.substringBefore('.').takeIf { it.length in 2..6 }.orEmpty()
      RawAudioTrack(
        trackId = rawId.ifBlank { if (isDubbed) "dubbed_$locale" else "original" },
        displayName = rawName.ifBlank { if (isDubbed) "مدبلج ($locale)" else "الصوت الأصلي" },
        locale = locale,
        isOriginal = isOriginal && !isDubbed,
        isDubbed = isDubbed,
        url = url,
        bitrateKbps = bitrate,
        mimeType = mimeFull.substringBefore(';').trim(),
      )
    }

    return parsed
      .groupBy { "${it.trackId}|${it.isOriginal}|${it.isDubbed}" }
      .values
      .mapNotNull { group ->
        val m4a = group.filter { it.mimeType.contains("mp4", true) || it.mimeType.contains("m4a", true) }
        val chosen = (if (m4a.isNotEmpty()) m4a else group).maxByOrNull { it.bitrateKbps } ?: return@mapNotNull null
        AudioTrackOption(
          id = chosen.trackId,
          displayName = chosen.displayName,
          locale = chosen.locale,
          isOriginal = chosen.isOriginal,
          isDubbed = chosen.isDubbed,
          url = chosen.url,
          bitrateKbps = chosen.bitrateKbps,
          mimeType = chosen.mimeType,
        )
      }
      .sortedWith(
        compareByDescending<AudioTrackOption> { it.isOriginal }
          .thenBy { it.isDubbed }
          .thenBy { it.displayName }
      )
  }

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
      bitrateKbps = (chosen.bitrate / 1000).coerceAtLeast(48),
      mimeType = chosen.baseMime,
      durationMs = chosen.durationMs,
    )
  }

  private fun parseLightestUploadAudioFormat(
    formats: List<kotlinx.serialization.json.JsonElement>,
    fallbackDurationMs: Long,
  ): AudioStreamCandidate? {
    val candidates = formats.mapNotNull { elem ->
      val obj = elem as? JsonObject ?: return@mapNotNull null
      val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
      if (!isAllowedStreamUrl(url)) return@mapNotNull null
      val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
      if (!mimeFull.startsWith("audio/", ignoreCase = true)) return@mapNotNull null
      val bitrateBps = obj["averageBitrate"]?.jsonPrimitive?.intOrNull
        ?: obj["bitrate"]?.jsonPrimitive?.intOrNull
        ?: 128_000
      val kbps = (bitrateBps / 1000).coerceAtLeast(24)
      val durMs = obj["approxDurationMs"]?.jsonPrimitive?.longOrNull ?: fallbackDurationMs
      val contentLen = obj["contentLength"]?.jsonPrimitive?.longOrNull
        ?: if (durMs > 0L) (durMs * kbps) / 8L else -1L
      val itag = obj["itag"]?.jsonPrimitive?.intOrNull ?: NewPipeRepository.extractItagFromUrl(url)
      AudioStreamCandidate(
        url = url,
        bitrateKbps = kbps,
        mimeType = mimeFull.substringBefore(';').trim(),
        contentLengthBytes = contentLen,
        durationMs = durMs,
        itag = itag,
      )
    }
    return NewPipeRepository.selectLightestAudioCandidate(candidates)
  }

  /**
   * Direct audio-only stream candidate extracted from a native YouTube client (`ANDROID_VR`, `IOS`,
   * `TV_EMBEDDED`) whose URLs bypass YouTube's browser `n`-parameter speed throttling.
   */
  data class UnthrottledAudioSource(
    val url: String,
    val itag: Int,
    val bitrateKbps: Int,
    val mimeType: String,
    val contentLengthBytes: Long,
    val userAgent: String,
    val clientName: String,
    val attachCookies: Boolean = false,
    val sendOriginHeaders: Boolean = false,
    val originUrl: String = "https://www.youtube.com",
  )

  private val UNTHROTTLED_UPLOAD_CLIENT_NAMES = listOf("ANDROID_VR", "IOS", "TV_EMBEDDED")

  /**
   * Queries unthrottled native clients (`ANDROID_VR` -> `IOS` -> `TV_EMBEDDED`) to collect pure
   * low-bitrate audio-only streams ordered strictly: `itag 249` (Opus ~50kbps) -> `itag 250`
   * (Opus ~70kbps) -> other `< 96kbps` pure audio (`itag 139`, etc.) for fast chunked download
   * with automatic client/itag failover on speed stalls.
   */
  fun extractUnthrottledAudioSources(
    videoId: String,
    cookieHeader: String? = null,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): List<UnthrottledAudioSource> {
    if (!VIDEO_ID_REGEX.matches(videoId)) return emptyList()
    val hasAuth = hasSignedInSessionCookie(cookieHeader)
    val collected = mutableListOf<UnthrottledAudioSource>()
    val seenUrls = HashSet<String>()

    val profiles = UNTHROTTLED_UPLOAD_CLIENT_NAMES.mapNotNull { targetName ->
      CLIENT_PROFILES.firstOrNull { it.name == targetName }
    }

    for (profile in profiles) {
      val profileVisitorData = if (profile.name.startsWith("TV")) {
        webViewVisitorData ?: getOrFetchVisitorData(client)
      } else {
        webViewVisitorData
      }
      val body = profile.buildContextJson(videoId, profileVisitorData).toRequestBody(JSON_MEDIA_TYPE)
      val reqBuilder = Request.Builder()
        .url(profile.endpoint)
        .post(body)
        .header("User-Agent", profile.userAgent)
        .header("Content-Type", "application/json")
        .header("X-YouTube-Client-Name", profile.clientNameHeaderId)
        .header("X-YouTube-Client-Version", profile.clientVersion)

      val attachCookies = profile.useAuthIfAvailable && hasAuth
      if (attachCookies && !cookieHeader.isNullOrBlank()) {
        val sapisidHash = computeSapisidHashHeader(cookieHeader, profile.origin)
        if (sapisidHash != null) {
          reqBuilder.header("Origin", profile.origin)
          reqBuilder.header("Cookie", cookieHeader)
          reqBuilder.header("Authorization", sapisidHash)
          reqBuilder.header("X-Origin", profile.origin)
          reqBuilder.header("X-Goog-AuthUser", "0")
        }
      }
      if (!profileVisitorData.isNullOrBlank()) {
        reqBuilder.header("X-Goog-Visitor-Id", profileVisitorData)
      }

      val sources = runCatching {
        client.newCall(reqBuilder.build()).execute().use { resp ->
          if (!resp.isSuccessful) return@use emptyList()
          val raw = resp.body?.string() ?: return@use emptyList()
          parseOrderedUploadAudioCandidates(
            rawJson = raw,
            expectedVideoId = videoId,
            userAgent = profile.userAgent,
            clientName = profile.name,
            attachCookies = attachCookies,
            sendOriginHeaders = profile.sendOriginHeaders,
            originUrl = profile.origin,
          )
        }
      }.getOrDefault(emptyList())

      for (src in sources) {
        if (seenUrls.add(src.url)) {
          collected.add(src)
        }
      }

      // Stop early once we already have at least 2 distinct fast Opus/light sources from ANDROID_VR + IOS
      val distinctClients = collected.map { it.clientName }.toSet()
      if (distinctClients.size >= 2 && collected.any { it.itag == 249 || it.itag == 250 }) {
        break
      }
    }

    return collected.sortedWith(
      compareBy<UnthrottledAudioSource> { uploadItagPriority(it.itag, it.bitrateKbps, it.mimeType) }
        .thenBy { UNTHROTTLED_UPLOAD_CLIENT_NAMES.indexOf(it.clientName).let { idx -> if (idx < 0) 99 else idx } }
        .thenBy { it.bitrateKbps }
    )
  }

  private fun uploadItagPriority(itag: Int, bitrateKbps: Int, mimeType: String): Int = when {
    itag == 249 -> 0
    itag == 250 -> 1
    bitrateKbps in 1..95 && (mimeType.contains("webm", true) || mimeType.contains("opus", true)) -> 2
    bitrateKbps in 1..95 -> 3
    else -> 4
  }

  /**
   * Parses an InnerTube `/youtubei/v1/player` JSON payload into prioritized pure audio-only
   * upload sources (`itag 249` -> `itag 250` -> `< 96kbps` audio -> lightest fallback).
   */
  fun parseOrderedUploadAudioCandidates(
    rawJson: String,
    expectedVideoId: String,
    userAgent: String,
    clientName: String,
    attachCookies: Boolean = false,
    sendOriginHeaders: Boolean = false,
    originUrl: String = "https://www.youtube.com",
  ): List<UnthrottledAudioSource> {
    if (!VIDEO_ID_REGEX.matches(expectedVideoId) || rawJson.isBlank() || rawJson.length > MAX_JSON_CHARS) {
      return emptyList()
    }
    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
    val videoDetails = root["videoDetails"] as? JsonObject
    val detailsId = videoDetails?.get("videoId")?.jsonPrimitive?.contentOrNull
    if (!detailsId.isNullOrBlank() && detailsId != expectedVideoId) return emptyList()

    val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.longOrNull ?: 0L
    val streamingData = root["streamingData"] as? JsonObject ?: return emptyList()
    val adaptiveFormats = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()

    val parsed = adaptiveFormats.mapNotNull { elem ->
      val obj = elem as? JsonObject ?: return@mapNotNull null
      val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
      if (!isAllowedStreamUrl(url) || isHlsUrl(url)) return@mapNotNull null
      val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
      if (!mimeFull.startsWith("audio/", ignoreCase = true)) return@mapNotNull null
      val bitrateBps = obj["averageBitrate"]?.jsonPrimitive?.intOrNull
        ?: obj["bitrate"]?.jsonPrimitive?.intOrNull
        ?: 128_000
      val kbps = (bitrateBps / 1000).coerceAtLeast(24)
      val durMs = obj["approxDurationMs"]?.jsonPrimitive?.longOrNull ?: (lengthSeconds * 1000L)
      val contentLen = obj["contentLength"]?.jsonPrimitive?.longOrNull
        ?: if (durMs > 0L) (durMs * kbps) / 8L else -1L
      val itag = obj["itag"]?.jsonPrimitive?.intOrNull ?: NewPipeRepository.extractItagFromUrl(url)
      UnthrottledAudioSource(
        url = url,
        itag = itag,
        bitrateKbps = kbps,
        mimeType = mimeFull.substringBefore(';').trim(),
        contentLengthBytes = contentLen,
        userAgent = userAgent,
        clientName = clientName,
        attachCookies = attachCookies,
        sendOriginHeaders = sendOriginHeaders,
        originUrl = originUrl,
      )
    }

    return parsed
      .sortedWith(
        compareBy<UnthrottledAudioSource> { uploadItagPriority(it.itag, it.bitrateKbps, it.mimeType) }
          .thenBy { it.bitrateKbps }
      )
      .distinctBy { it.itag }
      .take(4)
  }

  // ============================================================================================
  // Resilient InnerTube JSON Search & Discovery (replaces fragile HTML/Kiosk scraping on Home)
  // ============================================================================================

  /**
   * Executes a direct YouTube InnerTube `/youtubei/v1/search` JSON request using `WEB` then
   * `ANDROID` client profiles so Home tabs, Search, and Shorts feeds reliably return real Arabic
   * videos even when NewPipeExtractor's HTML/Kiosk scraper fails on mobile IPs.
   */
  fun searchVideosViaInnerTube(
    query: String,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): List<VideoSearchResult> {
    val cleanQuery = query.trim()
    if (cleanQuery.isBlank()) return emptyList()
    val escapedQuery = escapeJsonString(cleanQuery)
    val visitorData = webViewVisitorData ?: getOrFetchVisitorData(client)

    val attempts = listOf(
      Triple(
        "WEB",
        """
        {
          "query": "$escapedQuery",
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
              "clientName": "WEB",
              "clientVersion": "2.20250311.01.00",
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent(),
        OkHttpDownloader.USER_AGENT to ("1" to "2.20250311.01.00"),
      ),
      Triple(
        "ANDROID",
        """
        {
          "query": "$escapedQuery",
          "context": {
            "client": {
              ${visitorDataJsonField(visitorData)}
              "clientName": "ANDROID",
              "clientVersion": "20.10.38",
              "osName": "Android",
              "osVersion": "14",
              "androidSdkVersion": 34,
              "hl": "ar",
              "gl": "SA",
              "utcOffsetMinutes": 0
            }
          }
        }
        """.trimIndent(),
        ANDROID_YOUTUBE_USER_AGENT to ("3" to "20.10.38"),
      ),
    )

    for ((profileName, payload, headers) in attempts) {
      val (ua, clientHeaderPair) = headers
      val reqBuilder = Request.Builder()
        .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
        .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        .header("User-Agent", ua)
        .header("Content-Type", "application/json")
        .header("X-YouTube-Client-Name", clientHeaderPair.first)
        .header("X-YouTube-Client-Version", clientHeaderPair.second)
        .header("Accept-Language", "ar-SA,ar;q=0.9,en-US;q=0.8")
      if (!visitorData.isNullOrBlank()) {
        reqBuilder.header("X-Goog-Visitor-Id", visitorData)
      }

      val results = runCatching {
        client.newCall(reqBuilder.build()).execute().use { resp ->
          if (!resp.isSuccessful) {
            Log.w(TAG, "InnerTube search ($profileName) HTTP ${resp.code}")
            return@use emptyList()
          }
          val body = resp.body?.string() ?: return@use emptyList()
          parseInnerTubeSearchResponse(body)
        }
      }.getOrDefault(emptyList())

      if (results.isNotEmpty()) {
        return results
      }
    }
    return emptyList()
  }

  /**
   * Fetches a YouTube InnerTube `/youtubei/v1/browse` page (`FEwhat_to_watch`, `FEsubscriptions`,
   * `FEhistory`, or a channel `UC...` tab with `params` such as Videos `EgZ2aWRlb3PyBgQKAjoA`
   * or Shorts `EgZzaG9ydHPyBgUKA5oBAA%3D%3D`), attaching `Cookie` + `SAPISIDHASH` when signed in.
   */
  fun browseInnerTubeFeed(
    browseId: String? = null,
    params: String? = null,
    continuation: String? = null,
    cookieHeader: String? = null,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): InnerTubeBrowsePage {
    val cleanBrowseId = browseId?.trim().orEmpty()
    val cleanCont = continuation?.trim().orEmpty()
    if (cleanBrowseId.isBlank() && cleanCont.isBlank()) return InnerTubeBrowsePage()

    val isPersonalized = hasSignedInSessionCookie(cookieHeader)
    val visitorData = getOrFetchVisitorData(client)
    val payload = buildString {
      append('{')
      if (cleanCont.isNotBlank()) {
        append("\"continuation\":\"${escapeJsonString(cleanCont)}\",")
      } else {
        append("\"browseId\":\"${escapeJsonString(cleanBrowseId)}\",")
        if (!params.isNullOrBlank()) {
          append("\"params\":\"${escapeJsonString(params)}\",")
        }
      }
      append("\"context\":{\"client\":{")
      append(visitorDataJsonField(visitorData))
      append("\"clientName\":\"WEB\",")
      append("\"clientVersion\":\"2.20250311.01.00\",")
      append("\"hl\":\"ar\",")
      append("\"gl\":\"SA\",")
      append("\"utcOffsetMinutes\":180")
      append("}}}")
    }

    val reqBuilder = Request.Builder()
      .url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
      .post(payload.toRequestBody(JSON_MEDIA_TYPE))
      .header("User-Agent", OkHttpDownloader.USER_AGENT)
      .header("Content-Type", "application/json")
      .header("X-YouTube-Client-Name", "1")
      .header("X-YouTube-Client-Version", "2.20250311.01.00")
      .header("Accept-Language", "ar-SA,ar;q=0.9,en-US;q=0.8")
    if (!visitorData.isNullOrBlank()) {
      reqBuilder.header("X-Goog-Visitor-Id", visitorData)
    }
    if (!cookieHeader.isNullOrBlank()) {
      reqBuilder.header("Cookie", cookieHeader)
      computeSapisidHashHeader(cookieHeader, "https://www.youtube.com")?.let { auth ->
        reqBuilder.header("Authorization", auth)
        reqBuilder.header("X-Origin", "https://www.youtube.com")
        reqBuilder.header("X-Goog-AuthUser", "0")
      }
    }

    return runCatching {
      client.newCall(reqBuilder.build()).execute().use { resp ->
        if (!resp.isSuccessful) {
          Log.w(TAG, "InnerTube browse ($cleanBrowseId) HTTP ${resp.code}")
          return@use InnerTubeBrowsePage(isPersonalized = isPersonalized)
        }
        val body = resp.body?.string() ?: return@use InnerTubeBrowsePage(isPersonalized = isPersonalized)
        parseInnerTubeBrowseResponse(
          rawJson = body,
          isPersonalized = isPersonalized,
          forceShorts = params?.contains("shorts", ignoreCase = true) == true ||
            params?.startsWith("EgZzaG9ydH") == true,
        )
      }
    }.getOrDefault(InnerTubeBrowsePage(isPersonalized = isPersonalized))
  }

  /**
   * Resolves a YouTube channel `@handle`, `/channel/UC...`, `/c/...`, or `/user/...` URL to its
   * canonical `UC...` browseId using `/youtubei/v1/navigation/resolve_url`.
   */
  fun resolveChannelBrowseId(
    channelUrl: String,
    cookieHeader: String? = null,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): String? {
    val cleanUrl = channelUrl.trim()
    Regex("/channel/(UC[A-Za-z0-9_-]{18,30})").find(cleanUrl)?.groupValues?.getOrNull(1)?.let {
      return it
    }
    val payload = """
      {
        "url": "${escapeJsonString(cleanUrl)}",
        "context": {
          "client": {
            "clientName": "WEB",
            "clientVersion": "2.20250311.01.00",
            "hl": "ar",
            "gl": "SA"
          }
        }
      }
    """.trimIndent()
    val reqBuilder = Request.Builder()
      .url("https://www.youtube.com/youtubei/v1/navigation/resolve_url?prettyPrint=false")
      .post(payload.toRequestBody(JSON_MEDIA_TYPE))
      .header("User-Agent", OkHttpDownloader.USER_AGENT)
      .header("Content-Type", "application/json")
      .header("X-YouTube-Client-Name", "1")
      .header("X-YouTube-Client-Version", "2.20250311.01.00")
    if (!cookieHeader.isNullOrBlank()) {
      reqBuilder.header("Cookie", cookieHeader)
      computeSapisidHashHeader(cookieHeader, "https://www.youtube.com")?.let { auth ->
        reqBuilder.header("Authorization", auth)
        reqBuilder.header("X-Origin", "https://www.youtube.com")
        reqBuilder.header("X-Goog-AuthUser", "0")
      }
    }
    return runCatching {
      client.newCall(reqBuilder.build()).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val text = resp.body?.string() ?: return@use null
        val root = json.parseToJsonElement(text) as? JsonObject ?: return@use null
        val browse = (root["endpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject
        val id = browse?.get("browseId")?.jsonPrimitive?.contentOrNull?.trim()
        id?.takeIf { it.startsWith("UC") }
      }
    }.getOrNull()
  }

  /**
   * Fetches a personalized or seeded YouTube Shorts watch sequence via
   * `/youtubei/v1/reel/reel_watch_sequence`.
   */
  fun fetchShortsSequenceViaInnerTube(
    seedVideoId: String? = null,
    continuation: String? = null,
    cookieHeader: String? = null,
    client: OkHttpClient = OkHttpDownloader.getInstance().client,
  ): InnerTubeBrowsePage {
    val cleanSeed = seedVideoId?.trim()?.takeIf { VIDEO_ID_REGEX.matches(it) }
    val cleanCont = continuation?.trim()?.takeIf { it.isNotBlank() }
    if (cleanSeed == null && cleanCont == null) return InnerTubeBrowsePage()

    val isPersonalized = hasSignedInSessionCookie(cookieHeader)
    val visitorData = getOrFetchVisitorData(client)
    val payload = buildString {
      append('{')
      if (cleanCont != null) {
        append("\"continuation\":\"${escapeJsonString(cleanCont)}\",")
      } else if (cleanSeed != null) {
        append("\"playerRequest\":{\"videoId\":\"${escapeJsonString(cleanSeed)}\"},")
      }
      append("\"context\":{\"client\":{")
      append(visitorDataJsonField(visitorData))
      append("\"clientName\":\"WEB\",")
      append("\"clientVersion\":\"2.20250311.01.00\",")
      append("\"hl\":\"ar\",")
      append("\"gl\":\"SA\",")
      append("\"utcOffsetMinutes\":180")
      append("}}}")
    }

    val reqBuilder = Request.Builder()
      .url("https://www.youtube.com/youtubei/v1/reel/reel_watch_sequence?prettyPrint=false")
      .post(payload.toRequestBody(JSON_MEDIA_TYPE))
      .header("User-Agent", OkHttpDownloader.USER_AGENT)
      .header("Content-Type", "application/json")
      .header("X-YouTube-Client-Name", "1")
      .header("X-YouTube-Client-Version", "2.20250311.01.00")
      .header("Accept-Language", "ar-SA,ar;q=0.9,en-US;q=0.8")
    if (!visitorData.isNullOrBlank()) {
      reqBuilder.header("X-Goog-Visitor-Id", visitorData)
    }
    if (!cookieHeader.isNullOrBlank()) {
      reqBuilder.header("Cookie", cookieHeader)
      computeSapisidHashHeader(cookieHeader, "https://www.youtube.com")?.let { auth ->
        reqBuilder.header("Authorization", auth)
        reqBuilder.header("X-Origin", "https://www.youtube.com")
        reqBuilder.header("X-Goog-AuthUser", "0")
      }
    }

    return runCatching {
      client.newCall(reqBuilder.build()).execute().use { resp ->
        if (!resp.isSuccessful) return@use InnerTubeBrowsePage(isPersonalized = isPersonalized)
        val body = resp.body?.string() ?: return@use InnerTubeBrowsePage(isPersonalized = isPersonalized)
        parseReelWatchSequenceResponse(body, isPersonalized)
      }
    }.getOrDefault(InnerTubeBrowsePage(isPersonalized = isPersonalized))
  }

  private fun parseReelWatchSequenceResponse(
    rawJson: String,
    isPersonalized: Boolean,
  ): InnerTubeBrowsePage {
    if (rawJson.isBlank()) return InnerTubeBrowsePage(isPersonalized = isPersonalized)
    val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
      ?: return InnerTubeBrowsePage(isPersonalized = isPersonalized)
    val entries = root["entries"] as? JsonArray ?: return InnerTubeBrowsePage(isPersonalized = isPersonalized)
    val shorts = mutableListOf<VideoSearchResult>()
    val seen = HashSet<String>()
    for (entry in entries) {
      val obj = entry as? JsonObject ?: continue
      val reelEndpoint = (obj["command"] as? JsonObject)?.get("reelWatchEndpoint") as? JsonObject ?: continue
      val vid = reelEndpoint["videoId"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
      if (!VIDEO_ID_REGEX.matches(vid) || !seen.add(vid)) continue
      val thumbs = (reelEndpoint["thumbnail"] as? JsonObject)?.get("thumbnails") as? JsonArray
      val thumb = thumbs
        ?.mapNotNull { it as? JsonObject }
        ?.maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
        ?.get("url")?.jsonPrimitive?.contentOrNull
        ?.let { if (it.startsWith("//")) "https:$it" else it }
        ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
      shorts.add(
        VideoSearchResult(
          videoId = vid,
          url = "https://www.youtube.com/shorts/$vid",
          title = "مقطع Short",
          uploaderName = "",
          thumbnailUrl = thumb,
          durationSeconds = 45L,
          viewCount = 0L,
          isShort = true,
        )
      )
    }
    val nextCont = root["continuation"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
    return InnerTubeBrowsePage(
      shorts = shorts,
      continuationToken = nextCont,
      isPersonalized = isPersonalized,
    )
  }

  /**
   * Recursively extracts [VideoSearchResult] items from an InnerTube `/youtubei/v1/search` response.
   */
  fun parseInnerTubeSearchResponse(rawJson: String): List<VideoSearchResult> {
    val page = parseInnerTubeBrowseResponse(rawJson = rawJson, isPersonalized = false, maxItems = 40)
    return (page.videos + page.shorts).distinctBy { it.videoId }
  }

  /**
   * Recursively extracts both modern (`lockupViewModel`, `shortsLockupViewModel`) and legacy
   * (`videoRenderer`, `gridVideoRenderer`, `compactVideoRenderer`, `reelItemRenderer`,
   * `playlistVideoRenderer`) items plus next-page continuation tokens from InnerTube JSON.
   */
  fun parseInnerTubeBrowseResponse(
    rawJson: String,
    isPersonalized: Boolean = false,
    forceShorts: Boolean = false,
    maxItems: Int = 120,
  ): InnerTubeBrowsePage {
    if (rawJson.isBlank()) return InnerTubeBrowsePage(isPersonalized = isPersonalized)
    val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
      ?: return InnerTubeBrowsePage(isPersonalized = isPersonalized)

    val videos = mutableListOf<VideoSearchResult>()
    val shorts = mutableListOf<VideoSearchResult>()
    val seenIds = HashSet<String>()
    var continuationToken: String? = null

    fun addItem(item: VideoSearchResult) {
      if (!seenIds.add(item.videoId)) return
      if (item.isShort) shorts.add(item) else videos.add(item)
    }

    fun walk(element: kotlinx.serialization.json.JsonElement, depth: Int) {
      if (depth > 28) return
      val totalCollected = videos.size + shorts.size
      when (element) {
        is JsonObject -> {
          if (continuationToken == null) {
            extractContinuationTokenFromObject(element)?.let { continuationToken = it }
          }
          if (totalCollected < maxItems) {
            val legacyVideo = (element["videoRenderer"] as? JsonObject)
              ?: (element["gridVideoRenderer"] as? JsonObject)
              ?: (element["videoWithContextRenderer"] as? JsonObject)
              ?: (element["compactVideoRenderer"] as? JsonObject)
              ?: (element["playlistVideoRenderer"] as? JsonObject)
            if (legacyVideo != null) {
              parseVideoRendererObject(legacyVideo, isShortRenderer = forceShorts)?.let(::addItem)
            }
            val reelRenderer = element["reelItemRenderer"] as? JsonObject
            if (reelRenderer != null) {
              parseVideoRendererObject(reelRenderer, isShortRenderer = true)?.let(::addItem)
            }
            val lockup = element["lockupViewModel"] as? JsonObject
            if (lockup != null) {
              parseLockupViewModelObject(lockup, forceShorts = forceShorts)?.let(::addItem)
            }
            val shortsLockup = element["shortsLockupViewModel"] as? JsonObject
            if (shortsLockup != null) {
              parseShortsLockupViewModelObject(shortsLockup)?.let(::addItem)
            }
          }
          for ((key, value) in element) {
            if (key == "videoRenderer" || key == "gridVideoRenderer" ||
              key == "videoWithContextRenderer" || key == "compactVideoRenderer" ||
              key == "playlistVideoRenderer" || key == "reelItemRenderer" ||
              key == "lockupViewModel" || key == "shortsLockupViewModel"
            ) {
              continue
            }
            walk(value, depth + 1)
          }
        }
        is JsonArray -> {
          for (child in element) {
            walk(child, depth + 1)
          }
        }
        else -> Unit
      }
    }

    walk(root, 0)
    return InnerTubeBrowsePage(
      videos = videos,
      shorts = shorts,
      continuationToken = continuationToken,
      isPersonalized = isPersonalized,
    )
  }

  private fun extractContinuationTokenFromObject(obj: JsonObject): String? {
    val contItem = obj["continuationItemRenderer"] as? JsonObject
    val contCmd = ((contItem?.get("continuationEndpoint") as? JsonObject)
      ?.get("continuationCommand") as? JsonObject)
      ?: ((obj["continuationEndpoint"] as? JsonObject)?.get("continuationCommand") as? JsonObject)
    contCmd?.get("token")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let {
      return it
    }
    val nextData = obj["nextContinuationData"] as? JsonObject
    nextData?.get("continuation")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let {
      return it
    }
    return null
  }

  private fun parseLockupViewModelObject(
    obj: JsonObject,
    forceShorts: Boolean,
  ): VideoSearchResult? {
    val contentType = obj["contentType"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (contentType.contains("PLAYLIST", ignoreCase = true)) return null
    val rendererContext = obj["rendererContext"] as? JsonObject
    val command = (rendererContext?.get("commandContext") as? JsonObject)
      ?.get("onTap") as? JsonObject
    val innertubeCmd = command?.get("innertubeCommand") as? JsonObject
    val watchVid = (innertubeCmd?.get("watchEndpoint") as? JsonObject)
      ?.get("videoId")?.jsonPrimitive?.contentOrNull?.trim()
    val reelVid = (innertubeCmd?.get("reelWatchEndpoint") as? JsonObject)
      ?.get("videoId")?.jsonPrimitive?.contentOrNull?.trim()
    val rawContentId = obj["contentId"]?.jsonPrimitive?.contentOrNull?.trim()
    val videoId = listOfNotNull(watchVid, reelVid, rawContentId)
      .firstOrNull { VIDEO_ID_REGEX.matches(it) } ?: return null

    val lockupMeta = (obj["metadata"] as? JsonObject)
      ?.get("lockupMetadataViewModel") as? JsonObject
    val title = (lockupMeta?.get("title") as? JsonObject)
      ?.get("content")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    if (title.isBlank()) return null

    var uploader = ""
    var channelUrl = ""
    var viewsRaw = ""
    val rows = ((lockupMeta?.get("metadata") as? JsonObject)
      ?.get("contentMetadataViewModel") as? JsonObject)
      ?.get("metadataRows") as? JsonArray
    if (rows != null) {
      for (row in rows) {
        val parts = (row as? JsonObject)?.get("metadataParts") as? JsonArray ?: continue
        for (part in parts) {
          val partObj = part as? JsonObject ?: continue
          val textObj = partObj["text"] as? JsonObject
          val partText = textObj?.get("content")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
          if (partText.isBlank()) continue
          val cmdRuns = textObj?.get("commandRuns") as? JsonArray
          val browseEndpoint = ((cmdRuns?.firstOrNull() as? JsonObject)
            ?.get("onTap") as? JsonObject)
            ?.get("innertubeCommand") as? JsonObject
          val browse = browseEndpoint?.get("browseEndpoint") as? JsonObject
          if (browse != null && uploader.isBlank()) {
            uploader = partText
            val canonical = browse["canonicalBaseUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val bid = browse["browseId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            channelUrl = when {
              canonical.startsWith("/") -> "https://www.youtube.com$canonical"
              bid.startsWith("UC") -> "https://www.youtube.com/channel/$bid"
              else -> ""
            }
          } else if (uploader.isBlank() && !partText.contains("مشاهدة") && !partText.contains("view", true)) {
            uploader = partText
          } else if (viewsRaw.isBlank() && (partText.contains("مشاهدة") || partText.contains("view", true) || partText.any { it.isDigit() })) {
            viewsRaw = partText
          }
        }
      }
    }

    val channelAvatarUrl = (((((lockupMeta?.get("image") as? JsonObject)
      ?.get("decoratedAvatarViewModel") as? JsonObject)
      ?.get("avatar") as? JsonObject)
      ?.get("avatarViewModel") as? JsonObject)
      ?.get("image") as? JsonObject)
      ?.get("sources")?.let { it as? JsonArray }
      ?.mapNotNull { it as? JsonObject }
      ?.maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
      ?.let { if (it.startsWith("//")) "https:$it" else it }
      .orEmpty()

    val thumbView = (obj["contentImage"] as? JsonObject)
      ?.get("thumbnailViewModel") as? JsonObject
    val thumbUrl = (thumbView?.get("image") as? JsonObject)
      ?.get("sources")?.let { it as? JsonArray }
      ?.mapNotNull { it as? JsonObject }
      ?.maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
      ?.let { if (it.startsWith("//")) "https:$it" else it }
      ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    var durationSec = 0L
    var isShortOverlay = false
    val overlays = thumbView?.get("overlays") as? JsonArray
    if (overlays != null) {
      for (overlay in overlays) {
        val badges = ((overlay as? JsonObject)
          ?.get("thumbnailOverlayBadgeViewModel") as? JsonObject)
          ?.get("thumbnailBadges") as? JsonArray ?: continue
        for (badge in badges) {
          val badgeText = ((badge as? JsonObject)
            ?.get("thumbnailBadgeViewModel") as? JsonObject)
            ?.get("text")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
          if (badgeText.equals("SHORTS", ignoreCase = true)) isShortOverlay = true
          if (badgeText.equals("LIVE", ignoreCase = true) || badgeText.contains("مباشر")) {
            return null // skip livestreams
          }
          val parsedDur = parseDurationTextToSeconds(badgeText)
          if (parsedDur > 0L) durationSec = parsedDur
        }
      }
    }

    val isShort = forceShorts ||
      isShortOverlay ||
      reelVid != null ||
      contentType.contains("SHORT", ignoreCase = true) ||
      (durationSec in 1L..62L && title.contains("#shorts", true))

    return VideoSearchResult(
      videoId = videoId,
      url = if (isShort) "https://www.youtube.com/shorts/$videoId" else "https://www.youtube.com/watch?v=$videoId",
      title = title,
      uploaderName = uploader,
      thumbnailUrl = thumbUrl,
      durationSeconds = if (durationSec > 0L) durationSec else if (isShort) 45L else 0L,
      viewCount = parseViewCountText(viewsRaw),
      isShort = isShort,
      channelUrl = channelUrl,
      channelAvatarUrl = channelAvatarUrl,
    )
  }

  private fun parseShortsLockupViewModelObject(obj: JsonObject): VideoSearchResult? {
    val onTap = (obj["onTap"] as? JsonObject)?.get("innertubeCommand") as? JsonObject
    val reelVid = (onTap?.get("reelWatchEndpoint") as? JsonObject)
      ?.get("videoId")?.jsonPrimitive?.contentOrNull?.trim()
    val entityIdRaw = obj["entityId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
      .removePrefix("shorts-shelf-item-")
      .removePrefix("shorts-")
    val videoId = listOfNotNull(reelVid, entityIdRaw).firstOrNull { VIDEO_ID_REGEX.matches(it) }
      ?: return null

    val overlayMeta = obj["overlayMetadata"] as? JsonObject
    val title = (overlayMeta?.get("primaryText") as? JsonObject)
      ?.get("content")?.jsonPrimitive?.contentOrNull?.trim()
      ?: obj["accessibilityText"]?.jsonPrimitive?.contentOrNull?.substringBefore(',')?.trim()
      ?: return null
    if (title.isBlank()) return null

    val viewsRaw = (overlayMeta?.get("secondaryText") as? JsonObject)
      ?.get("content")?.jsonPrimitive?.contentOrNull?.trim()
    val thumbUrl = ((obj["thumbnail"] as? JsonObject)?.get("sources") as? JsonArray)
      ?.mapNotNull { it as? JsonObject }
      ?.maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
      ?.let { if (it.startsWith("//")) "https:$it" else it }
      ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    return VideoSearchResult(
      videoId = videoId,
      url = "https://www.youtube.com/shorts/$videoId",
      title = title,
      uploaderName = "",
      thumbnailUrl = thumbUrl,
      durationSeconds = 45L,
      viewCount = parseViewCountText(viewsRaw),
      isShort = true,
    )
  }

  private fun parseVideoRendererObject(
    obj: JsonObject,
    isShortRenderer: Boolean,
  ): VideoSearchResult? {
    val videoId = obj["videoId"]?.jsonPrimitive?.contentOrNull?.trim() ?: return null
    if (!VIDEO_ID_REGEX.matches(videoId)) return null

    val title = extractInnerTubeText(obj["title"])
      .ifBlank { extractInnerTubeText(obj["headline"]) }
      .trim()
    if (title.isBlank()) return null

    val navEndpoint = obj["navigationEndpoint"] as? JsonObject
    val hasReelEndpoint = navEndpoint?.containsKey("reelWatchEndpoint") == true
    val lengthStr = extractInnerTubeText(obj["lengthText"])
    val durationSec = parseDurationTextToSeconds(lengthStr)

    // Skip active livestreams (no duration text and not a Short)
    val isLiveBadge = extractInnerTubeText(obj["badges"]).contains("LIVE", ignoreCase = true) ||
      extractInnerTubeText(obj["badges"]).contains("مباشر")
    if (durationSec <= 0L && !isShortRenderer && !hasReelEndpoint) {
      if (isLiveBadge || lengthStr.isBlank()) return null
    }

    val uploader = extractInnerTubeText(obj["ownerText"])
      .ifBlank { extractInnerTubeText(obj["longBylineText"]) }
      .ifBlank { extractInnerTubeText(obj["shortBylineText"]) }
      .substringBefore("•")
      .trim()

    val channelUrl = extractChannelUrlFromByline(obj["ownerText"])
      ?: extractChannelUrlFromByline(obj["longBylineText"])
      ?: extractChannelUrlFromByline(obj["shortBylineText"])
      ?: ""

    val channelAvatarUrl = extractChannelAvatarUrl(obj)

    val viewsRaw = extractInnerTubeText(obj["viewCountText"])
      .ifBlank { extractInnerTubeText(obj["shortViewCountText"]) }
    val viewCount = parseViewCountText(viewsRaw)

    val thumbs = (obj["thumbnail"] as? JsonObject)?.get("thumbnails") as? JsonArray
    val thumbUrl = thumbs
      ?.mapNotNull { it as? JsonObject }
      ?.maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
      ?.let { if (it.startsWith("//")) "https:$it" else it }
      ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    val isShort = isShortRenderer || hasReelEndpoint || (durationSec in 1L..62L && title.contains("#shorts", true))
    val canonicalUrl = if (isShort) {
      "https://www.youtube.com/shorts/$videoId"
    } else {
      "https://www.youtube.com/watch?v=$videoId"
    }

    return VideoSearchResult(
      videoId = videoId,
      url = canonicalUrl,
      title = title,
      uploaderName = uploader,
      thumbnailUrl = thumbUrl,
      durationSeconds = if (durationSec > 0L) durationSec else if (isShort) 45L else 0L,
      viewCount = viewCount,
      isShort = isShort,
      channelUrl = channelUrl,
      channelAvatarUrl = channelAvatarUrl,
    )
  }

  private fun extractChannelUrlFromByline(element: kotlinx.serialization.json.JsonElement?): String? {
    val obj = element as? JsonObject ?: return null
    val runs = obj["runs"] as? JsonArray ?: return null
    for (run in runs) {
      val runObj = run as? JsonObject ?: continue
      val browse = (runObj["navigationEndpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject ?: continue
      val canonicalBase = browse["canonicalBaseUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
      if (canonicalBase.startsWith("/")) {
        return "https://www.youtube.com$canonicalBase"
      }
      val browseId = browse["browseId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
      if (browseId.startsWith("UC")) {
        return "https://www.youtube.com/channel/$browseId"
      }
    }
    return null
  }

  private fun extractChannelAvatarUrl(obj: JsonObject): String {
    val avatarRenderer = ((obj["channelThumbnailSupportedRenderers"] as? JsonObject)
      ?.get("channelThumbnailWithLinkRenderer") as? JsonObject)
      ?.get("thumbnail") as? JsonObject
      ?: return ""
    val thumbs = avatarRenderer["thumbnails"] as? JsonArray ?: return ""
    val url = thumbs
      .mapNotNull { it as? JsonObject }
      .maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
      ?.get("url")?.jsonPrimitive?.contentOrNull
      .orEmpty()
    return if (url.startsWith("//")) "https:$url" else url
  }

  private fun extractInnerTubeText(element: kotlinx.serialization.json.JsonElement?): String {
    if (element == null) return ""
    return when (element) {
      is JsonObject -> {
        element["simpleText"]?.jsonPrimitive?.contentOrNull?.let { return it }
        val runs = element["runs"] as? JsonArray
        if (runs != null) {
          return runs.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
            .joinToString("")
        }
        val accessibilityLabel = ((element["accessibility"] as? JsonObject)
          ?.get("accessibilityData") as? JsonObject)
          ?.get("label")?.jsonPrimitive?.contentOrNull
        accessibilityLabel.orEmpty()
      }
      is JsonArray -> element.joinToString(" ") { extractInnerTubeText(it) }
      else -> element.jsonPrimitive.contentOrNull.orEmpty()
    }
  }

  fun parseDurationTextToSeconds(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    val ascii = normalizeArabicDigits(raw).trim()
    val parts = ascii.split(':').mapNotNull { it.trim().toLongOrNull() }
    return when (parts.size) {
      2 -> (parts[0] * 60L) + parts[1]
      3 -> (parts[0] * 3600L) + (parts[1] * 60L) + parts[2]
      else -> 0L
    }
  }

  fun parseViewCountText(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    val normalized = normalizeArabicDigits(raw).replace(",", "").replace("٬", "").trim()
    val numMatch = Regex("""(\d+(?:\.\d+)?)""").find(normalized) ?: return 0L
    val base = numMatch.groupValues[1].toDoubleOrNull() ?: return 0L
    val lower = normalized.lowercase()
    val multiplier = when {
      lower.contains("مليار") || lower.contains("b") -> 1_000_000_000.0
      lower.contains("مليون") || lower.contains("m") -> 1_000_000.0
      lower.contains("ألف") || lower.contains("الف") || lower.contains("k") -> 1_000.0
      else -> 1.0
    }
    return (base * multiplier).toLong().coerceAtLeast(0L)
  }

  private fun normalizeArabicDigits(input: String): String {
    val sb = StringBuilder(input.length)
    for (ch in input) {
      when (ch) {
        in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
        in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
        '٫' -> sb.append('.')
        else -> sb.append(ch)
      }
    }
    return sb.toString()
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
      sendOriginHeaders = true,
      originUrl = "https://m.youtube.com",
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

  fun invalidate(videoId: String) {
    fullBundles.remove(videoId)
    partials.remove(videoId)
  }

  companion object {
    private const val CACHE_TTL_MS = 20 * 60 * 1000L // 20 minutes
  }
}
