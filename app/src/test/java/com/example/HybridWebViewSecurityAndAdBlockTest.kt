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
      "https://adservice.google.com/adsid/integrator.js",
      "https://m.youtube.com/pagead/adview?ai=123",
      "https://m.youtube.com/api/stats/ads?cpn=abc",
      "https://www.youtube.com/ptracking?html5=1",
      "https://m.youtube.com/youtubei/v1/player/ad_break",
      "https://m.youtube.com/get_midroll_info?v=dQw4w9WgXcQ",
      "https://www.youtube.com/pcs/activeview?xai=1",
    )
    for (url in adUrls) {
      assertTrue("Expected ad URL to be blocked: $url", WebViewAdBlocker.shouldBlockRequest(url))
    }

    val safeAllowlistedUrls = listOf(
      "https://m.youtube.com/",
      "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
      "https://m.youtube.com/youtubei/v1/browse?prettyPrint=false",
      "https://m.youtube.com/youtubei/v1/next?prettyPrint=false",
      "https://m.youtube.com/youtubei/v1/search?prettyPrint=false",
      "https://m.youtube.com/youtubei/v1/guide?prettyPrint=false",
      "https://accounts.google.com/v3/signin/identifier",
      "https://www.gstatic.com/youtube/img/branding/favicon/favicon_144x144.png",
      "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
    )
    for (url in safeAllowlistedUrls) {
      assertFalse("Expected safe allowlisted URL not to be blocked: $url", WebViewAdBlocker.shouldBlockRequest(url))
    }

    assertTrue(
      WebViewAdBlocker.isLikelyAdMediaPlaybackUrl(
        "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=18&ctier=L&oad=5000"
      )
    )
    assertFalse(
      WebViewAdBlocker.isLikelyAdMediaPlaybackUrl(
        "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4"
      )
    )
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
    // Unsigned ump=1 / srfvp=1 appended client-side by WebView should be cleanly stripped while preserving pot=
    val unsignedUmpVideo =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=136&mime=video%2Fmp4&sparams=expire%2Citag%2Cmime&ump=1&srfvp=1&pot=abc123"
    val strippedUmp = com.example.data.InnerTubeFallbackExtractor.stripVideoPlaybackRangeParams(unsignedUmpVideo)
    assertTrue("Expected unsigned ump=1 URL to be stripped cleanly", strippedUmp != null)
    assertFalse(strippedUmp!!.contains("ump=1"))
    assertFalse(strippedUmp.contains("srfvp=1"))
    assertTrue(strippedUmp.contains("pot=abc123"))

    // Cryptographically signed ump inside sparams MUST still be rejected
    val signedUmpVideo =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=136&mime=video%2Fmp4&sparams=expire%2Citag%2Cump&ump=1"
    assertTrue(com.example.data.InnerTubeFallbackExtractor.stripVideoPlaybackRangeParams(signedUmpVideo) == null)

    val rawVideo =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=136&mime=video%2Fmp4&sparams=expire%2Citag%2Cmime&range=0-65535&rn=1&rbuf=0&pot=abc123"
    val rawAudio =
      "https://rr2---sn-xyz.googlevideo.com/videoplayback?expire=1999999999&itag=140&mime=audio%2Fmp4&range=0-32767&rn=2&rbuf=0&pot=abc123"

    val cleanedVideo = com.example.data.InnerTubeFallbackExtractor.stripVideoPlaybackRangeParams(rawVideo)
    assertTrue(cleanedVideo != null)
    assertFalse(cleanedVideo!!.contains("range="))
    assertTrue(cleanedVideo.contains("pot=abc123"))

    val cache = com.example.data.WebViewStreamCaptureCache()
    cache.updateMetadata("dQw4w9WgXcQ", "Sample", "Author", 120_000L)
    assertTrue(cache.recordSniffedPlaybackUrl("dQw4w9WgXcQ", rawVideo, "TestUA") == null)
    val completed = cache.recordSniffedPlaybackUrl("dQw4w9WgXcQ", rawAudio, "TestUA")
    assertTrue(completed != null)
    assertTrue(completed!!.title == "Sample")
    assertTrue(completed.customUserAgent == "TestUA")
    assertTrue(completed.originUrl == "https://m.youtube.com")
    assertTrue(completed.attachCookies)
  }

  @Test
  fun innerTubeCandidates_returnsAdaptiveProgressiveAndHlsTiersInOrder() {
    val multiTierJson = """
      {
        "playabilityStatus": { "status": "OK" },
        "videoDetails": {
          "videoId": "dQw4w9WgXcQ",
          "title": "Multi Tier Test",
          "author": "Channel",
          "lengthSeconds": "180"
        },
        "streamingData": {
          "hlsManifestUrl": "https://manifest.googlevideo.com/api/manifest/hls_variant/source/youtube/file/index.m3u8",
          "formats": [
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=18&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
              "height": 360,
              "fps": 30,
              "bitrate": 500000
            }
          ],
          "adaptiveFormats": [
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1500000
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

    val candidates = com.example.data.InnerTubeFallbackExtractor.parsePlayerResponseCandidates(
      rawJson = multiTierJson,
      expectedVideoId = "dQw4w9WgXcQ",
    )
    assertTrue("Expected 3 fallback tiers (Adaptive, Progressive, HLS)", candidates.size == 3)
    assertTrue(candidates[0].selectedVideo.isVideoOnly && candidates[0].selectedVideo.resolutionHeight == 720)
    assertTrue(!candidates[1].selectedVideo.isVideoOnly && candidates[1].selectedVideo.url.contains("itag=18"))
    assertTrue(
      com.example.data.InnerTubeFallbackExtractor.isHlsUrl(
        candidates[2].selectedVideo.url,
        candidates[2].selectedVideo.mimeType,
      )
    )
  }

  @Test
  fun streamUrlUserAgentInference_matchesClientParameter() {
    val androidUrl = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=18&c=ANDROID&mime=video%2Fmp4"
    val vrUrl = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&c=ANDROID_VR&mime=video%2Fmp4"
    val iosUrl = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&c=IOS&mime=video%2Fmp4"
    val mwebUrl = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=18&c=MWEB&mime=video%2Fmp4"

    assertTrue(
      com.example.data.InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(androidUrl)
        .contains("com.google.android.youtube")
    )
    assertTrue(
      com.example.data.InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(vrUrl)
        .contains("youtube.vr.oculus")
    )
    assertTrue(
      com.example.data.InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(iosUrl)
        .contains("com.google.ios.youtube")
    )
    assertFalse(com.example.data.InnerTubeFallbackExtractor.shouldSendOriginHeadersForStreamUrl(androidUrl))
    assertFalse(com.example.data.InnerTubeFallbackExtractor.shouldSendOriginHeadersForStreamUrl(iosUrl))
    assertTrue(com.example.data.InnerTubeFallbackExtractor.shouldSendOriginHeadersForStreamUrl(mwebUrl))
  }

  @Test
  fun spectralVocalIsolator_suppressesStereoAndSubBassMusicWhilePreservingCenterVocals() {
    val stft = com.example.audio.StftProcessor(nFft = 6144, hopLength = 1024)
    val sampleRate = 44_100
    val numFrames = 44_100 // 1 second

    fun rms(stereo: FloatArray): Double {
      var sum = 0.0
      for (s in stereo) sum += s.toDouble() * s.toDouble()
      return kotlin.math.sqrt(sum / stereo.size.coerceAtLeast(1))
    }

    // 1. Anti-phase wide stereo music (L = +sin, R = -sin) -> should be suppressed > 90%
    val stereoMusic = FloatArray(numFrames * 2)
    for (i in 0 until numFrames) {
      val v = (0.5 * kotlin.math.sin(2.0 * Math.PI * 600.0 * i / sampleRate)).toFloat()
      stereoMusic[i * 2] = v
      stereoMusic[i * 2 + 1] = -v
    }
    val isolatedFromStereo = com.example.audio.SpectralVocalIsolator.isolateVocalsStereo(
      interleavedStereo = stereoMusic,
      stftProcessor = stft,
      sampleRate = sampleRate,
    )
    assertTrue(
      "Expected stereo music RMS to drop > 90%",
      rms(isolatedFromStereo) < rms(stereoMusic) * 0.10,
    )

    // 2. Sub-bass 50Hz kick/bass (L = R) -> should be suppressed > 85%
    val subBass = FloatArray(numFrames * 2)
    for (i in 0 until numFrames) {
      val v = (0.5 * kotlin.math.sin(2.0 * Math.PI * 50.0 * i / sampleRate)).toFloat()
      subBass[i * 2] = v
      subBass[i * 2 + 1] = v
    }
    val isolatedFromBass = com.example.audio.SpectralVocalIsolator.isolateVocalsStereo(
      interleavedStereo = subBass,
      stftProcessor = stft,
      sampleRate = sampleRate,
    )
    assertTrue(
      "Expected sub-bass RMS to drop > 85%",
      rms(isolatedFromBass) < rms(subBass) * 0.15,
    )

    // 3. Modulated center speech-like vocal (440Hz + 880Hz AM @ 4Hz) -> retains strong vocal energy
    val vocal = FloatArray(numFrames * 2)
    for (i in 0 until numFrames) {
      val env = 0.5 + 0.5 * kotlin.math.sin(2.0 * Math.PI * 4.0 * i / sampleRate)
      val sig = env * (
        0.35 * kotlin.math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) +
          0.25 * kotlin.math.sin(2.0 * Math.PI * 880.0 * i / sampleRate)
        )
      vocal[i * 2] = sig.toFloat()
      vocal[i * 2 + 1] = sig.toFloat()
    }
    val isolatedVocal = com.example.audio.SpectralVocalIsolator.isolateVocalsStereo(
      interleavedStereo = vocal,
      stftProcessor = stft,
      sampleRate = sampleRate,
    )
    assertTrue(
      "Expected center vocal RMS to be preserved (> 40%)",
      rms(isolatedVocal) > rms(vocal) * 0.40,
    )
    assertTrue(isolatedVocal.all { it.isFinite() && it in -1.0f..1.0f })
  }

  @Test
  fun innerTubeParser_prioritizesH264Avc1AndExcludesAv1ByDefault() {
    val mixedCodecsJson = """
      {
        "playabilityStatus": { "status": "OK" },
        "videoDetails": {
          "videoId": "dQw4w9WgXcQ",
          "title": "Codec Test",
          "author": "Channel",
          "lengthSeconds": "180"
        },
        "streamingData": {
          "adaptiveFormats": [
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=398&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"av01.0.05M.08\"",
              "height": 720,
              "fps": 60,
              "bitrate": 2200000
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=247&mime=video%2Fwebm",
              "mimeType": "video/webm; codecs=\"vp9\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1600000
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1400000
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=399&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"av01.0.08M.08\"",
              "height": 1080,
              "fps": 60,
              "bitrate": 4000000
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
      rawJson = mixedCodecsJson,
      expectedVideoId = "dQw4w9WgXcQ",
    )
    assertTrue("Expected non-null bundle", bundle != null)
    assertTrue(
      "Expected H.264 avc1 (itag=136) to be selected over AV1 and VP9 at 720p",
      bundle!!.selectedVideo.url.contains("itag=136"),
    )
    assertTrue(
      "Expected selected codec to be avc1",
      bundle.selectedVideo.codec.contains("avc1", ignoreCase = true),
    )
    assertFalse(
      "Expected all AV1 options (itag 398/399) to be excluded when H.264/VP9 exist",
      bundle.videoOptions.any { it.codec.contains("av01", ignoreCase = true) },
    )
  }
}
