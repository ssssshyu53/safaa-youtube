package com.example

import com.example.data.OkHttpDownloader
import com.example.web.WebViewAdBlocker
import com.example.web.WebViewUserAgentMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridWebViewSecurityAndAdBlockTest {

  @Test
  fun userAgentProfiles_neverContainWebViewMarkers() {
    for (mode in WebViewUserAgentMode.entries) {
      assertFalse(
        "User-Agent ${mode.id} must not contain '; wv'",
        mode.userAgentString.contains("; wv", ignoreCase = true),
      )
      assertFalse(
        "User-Agent ${mode.id} must not contain 'Version/4.0'",
        mode.userAgentString.contains("Version/4.0", ignoreCase = true),
      )
    }

    val rawStockWebViewUa =
      "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/128.0.0.0 Mobile Safari/537.36"
    val sanitized = WebViewUserAgentMode.sanitizeWebViewMarkers(rawStockWebViewUa)
    assertFalse(sanitized.contains("; wv", ignoreCase = true))
    assertFalse(sanitized.contains("Version/4.0", ignoreCase = true))
    assertTrue(sanitized.contains("Chrome/128.0.0.0"))
  }

  @Test
  fun adBlocker_blocksKnownAdHostsAndTrackingPaths_andAllowsYouTubeContent() {
    val adUrls = listOf(
      "https://googleads.g.doubleclick.net/pagead/id",
      "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
      "https://www.googleadservices.com/pagead/conversion/",
      "https://m.youtube.com/pagead/adview?ai=123",
      "https://m.youtube.com/api/stats/ads?cpn=abc",
      "https://www.youtube.com/ptracking?html5=1",
    )
    for (url in adUrls) {
      assertTrue("Expected ad URL to be blocked: $url", WebViewAdBlocker.shouldBlockRequest(url))
    }

    val contentUrls = listOf(
      "https://m.youtube.com/",
      "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
      "https://accounts.google.com/v3/signin/identifier",
      "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
    )
    for (url in contentUrls) {
      assertFalse("Expected legitimate URL not to be blocked: $url", WebViewAdBlocker.shouldBlockRequest(url))
    }
  }

  @Test
  fun domainAllowlist_keepsYouTubeAndGoogleAuthInWebView_andRejectsUnsafeSchemes() {
    assertTrue(WebViewAdBlocker.isAllowedInWebView("https://m.youtube.com/feed/subscriptions"))
    assertTrue(WebViewAdBlocker.isAllowedInWebView("https://accounts.google.com/ServiceLogin"))
    assertTrue(WebViewAdBlocker.isAllowedInWebView("https://myaccount.google.com/security"))
    assertTrue(WebViewAdBlocker.isGoogleAccountAuthUrl("https://accounts.google.com/v3/signin"))

    assertFalse(WebViewAdBlocker.isAllowedInWebView("https://evil-youtube.com.attacker.net/login"))
    assertFalse(WebViewAdBlocker.isAllowedInWebView("javascript:alert(1)"))
    assertFalse(WebViewAdBlocker.isAllowedInWebView("file:///etc/passwd"))
    assertFalse(WebViewAdBlocker.isGoogleAccountAuthUrl("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))
  }

  @Test
  fun videoIdValidator_enforcesStrict11CharAlphanumericFormat() {
    assertTrue(WebViewAdBlocker.isValidVideoId("dQw4w9WgXcQ"))
    assertTrue(WebViewAdBlocker.isValidVideoId("aB3_4-5cD6E"))
    assertFalse(WebViewAdBlocker.isValidVideoId("short"))
    assertFalse(WebViewAdBlocker.isValidVideoId("dQw4w9WgXcQ&evil=1"))
    assertFalse(WebViewAdBlocker.isValidVideoId("javascript:1"))
    assertFalse(WebViewAdBlocker.isValidVideoId(""))
  }

  @Test
  fun cookieEligibility_restrictsAccountCookiesToHttpsYouTubeOnly() {
    assertTrue(OkHttpDownloader.isEligibleForYouTubeCookie("https://www.youtube.com/youtubei/v1/player"))
    assertTrue(OkHttpDownloader.isEligibleForYouTubeCookie("https://rr1---sn-abc.googlevideo.com/videoplayback"))
    assertFalse(OkHttpDownloader.isEligibleForYouTubeCookie("http://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    assertFalse(OkHttpDownloader.isEligibleForYouTubeCookie("https://sponsor.ajay.app/api/skipSegments/5f6b"))
    assertFalse(OkHttpDownloader.isEligibleForYouTubeCookie("https://attacker.example/youtube.com"))
  }

  @Test
  fun sapisidHashComputation_producesValidSha1AuthHeader() {
    val cookie = "PREF=f6=400; SAPISID=test_sapisid_value/12345; SID=abc"
    val auth = com.example.data.InnerTubeFallbackExtractor.computeSapisidHashHeader(
      cookieHeader = cookie,
      origin = "https://www.youtube.com",
      timestampSec = 1700000000L,
    )
    assertTrue(auth != null && auth.startsWith("SAPISIDHASH 1700000000_"))
    val hexPart = auth!!.substringAfter("_")
    assertTrue("Expected 40-char lowercase SHA-1 hex", Regex("^[0-9a-f]{40}$").matches(hexPart))

    val noAuth = com.example.data.InnerTubeFallbackExtractor.computeSapisidHashHeader("PREF=f6=400")
    assertTrue(noAuth == null)
  }

  @Test
  fun innerTubeParser_extractsSafeStreamsAndRejectsUntrustedHosts() {
    val safeJson = """
      {
        "playabilityStatus": { "status": "OK" },
        "videoDetails": {
          "videoId": "dQw4w9WgXcQ",
          "title": "Test Video",
          "author": "Test Channel",
          "lengthSeconds": "212"
        },
        "streamingData": {
          "adaptiveFormats": [
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1500000
            },
            {
              "url": "https://evil.attacker.example/videoplayback?itag=137",
              "mimeType": "video/mp4; codecs=\"avc1.640028\"",
              "height": 1080,
              "fps": 30,
              "bitrate": 3000000
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4",
              "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
              "averageBitrate": 128000
            }
          ]
        }
      }
    """.trimIndent()

    val bundle = com.example.data.InnerTubeFallbackExtractor.parsePlayerResponseJson(
      rawJson = safeJson,
      expectedVideoId = "dQw4w9WgXcQ",
    )
    assertTrue(bundle != null)
    assertTrue(bundle!!.videoOptions.size == 1)
    assertTrue(bundle.selectedVideo.resolutionHeight == 720)
    assertTrue(bundle.audioStreamUrl.contains("itag=140"))
  }

  @Test
  fun playbackUrlSanitizer_stripsTransientRangeParamsAndCapturesVideoAudioPair() {
    val rawVideo =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=136&mime=video%2Fmp4&range=0-65535&rn=1&rbuf=0&ump=1&srfvp=1&pot=abc123"
    val rawAudio =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=140&mime=audio%2Fmp4&range=0-32767&rn=2&rbuf=0&pot=abc123"

    val cleanedVideo = com.example.data.InnerTubeFallbackExtractor.stripVideoPlaybackRangeParams(rawVideo)
    assertTrue(cleanedVideo != null)
    assertFalse(cleanedVideo!!.contains("range="))
    assertFalse(cleanedVideo.contains("ump="))
    assertTrue(cleanedVideo.contains("pot=abc123"))

    val cache = com.example.data.WebViewStreamCaptureCache()
    cache.updateMetadata("dQw4w9WgXcQ", "Sample", "Author", 120_000L)
    assertTrue(cache.recordSniffedPlaybackUrl("dQw4w9WgXcQ", rawVideo, "TestUA") == null)
    val completed = cache.recordSniffedPlaybackUrl("dQw4w9WgXcQ", rawAudio, "TestUA")
    assertTrue(completed != null)
    assertTrue(completed!!.title == "Sample")
    assertTrue(completed.customUserAgent == "TestUA")
    assertTrue(completed.attachCookies)
  }
}
