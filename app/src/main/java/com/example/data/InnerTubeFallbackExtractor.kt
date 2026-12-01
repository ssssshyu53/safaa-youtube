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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
  private const val MAX_JSON_CHARS = 512_000
  const val HLS_MIME_TYPE = "application/x-mpegURL"
  private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
  private val VISITOR_DATA_REGEX = Regex("^[A-Za-z0-9_%+=/.-]{8,200}$")
  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  private val TRANSIENT_PLAYBACK_PARAMS = setOf("range", "rn", "rbuf", "ump", "srfvp", "alr")

  @Volatile
  private var cachedVisitorData: String? = null

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  /** Stores genuine YouTube VISITOR_DATA observed in WebView (`ytcfg.get('VISITOR_DATA')`). */
  fun updateVisitorData(rawVisitorData: String?) {
    val trimmed = rawVisitorData?.trim() ?: return
    if (VISITOR_DATA_REGEX.matches(trimmed)) {
      cachedVisitorData = trimmed
    }
  }

  private fun getOrFetchVisitorData(client: OkHttpClient): String? {
    cachedVisitorData?.let { return it }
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
      cachedVisitorData = fetched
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
    val reqBuilder = Request.Builder()
      .url(streamUrl)
      .get()
      .header("User-Agent", userAgent)
    if (!isHls) {
      reqBuilder.header("Range", "bytes=0-65535")
    }
    if (sendOriginHeaders) {
      val cleanOrigin = originUrl.trimEnd('/')
      reqBuilder
        .header("Origin", cleanOrigin)
        .header("Referer", "$cleanOrigin/")
    }
    if (!cookieHeader.isNullOrBlank() && OkHttpDownloader.isEligibleForYouTubeCookie(streamUrl)) {
      reqBuilder.header("Cookie", cookieHeader)
    }
    return runCatching {
      client.newCall(reqBuilder.build()).execute().use { resp ->
        val ok = resp.code == 200 || resp.code == 206
        if (!ok) {
          Log.w(TAG, "Stream URL probe rejected with HTTP ${resp.code} (hls=$isHls)")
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
    val visitorData = cachedVisitorData ?: getOrFetchVisitorData(client)

    for (profile in CLIENT_PROFILES) {
      if (profile.requiresAuthCookies && !hasAuth) continue

      val profileVisitorData = if (profile.sendOriginHeaders || profile.name.startsWith("TV")) {
        visitorData
      } else {
        // Only attach browser visitorData to native VR/iOS when explicitly captured from live WebView
        cachedVisitorData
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
    val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.longOrNull ?: 0L
    val thumbnailUrl = extractBestThumbnailUrl(videoDetails)
      ?: "https://i.ytimg.com/vi/$expectedVideoId/hqdefault.jpg"

    val adaptiveFormats = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
    val progressiveFormats = (streamingData["formats"] as? JsonArray).orEmpty()

    val videoOnlyOptions = parseVideoOptions(adaptiveFormats, isVideoOnly = true)
    val progressiveOptions = parseVideoOptions(progressiveFormats, isVideoOnly = false)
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
          audioStreamUrl = bestAudioAdaptive.url,
          audioBitrateKbps = bestAudioAdaptive.bitrateKbps.coerceAtLeast(48),
          audioMimeType = bestAudioAdaptive.mimeType,
          uploadAudioUrl = lightestAudioAdaptive?.url ?: bestAudioAdaptive.url,
          uploadAudioBitrateKbps = lightestAudioAdaptive?.bitrateKbps ?: bestAudioAdaptive.bitrateKbps,
          uploadAudioMimeType = lightestAudioAdaptive?.mimeType ?: bestAudioAdaptive.mimeType,
          uploadAudioSizeBytes = lightestAudioAdaptive?.contentLengthBytes ?: -1L,
          customUserAgent = customUserAgent,
          attachCookies = attachCookies,
          sendOriginHeaders = sendOriginHeaders,
          originUrl = originUrl,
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
      val baseMime = mimeFull.substringBefore(';').trim()
      val codec = codecRegex.find(mimeFull)?.groupValues?.getOrNull(1).orEmpty()
      val isAv1 = NewPipeRepository.isAv1Codec(codec, mimeFull)
      val rank = NewPipeRepository.codecCompatibilityRank(codec, mimeFull)
      RawVideo(height, fps, url, baseMime, codec, isAv1, rank, bitrate)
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
