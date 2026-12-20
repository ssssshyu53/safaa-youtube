package com.example

import com.example.audio.MusiclessAudioProcessor
import com.example.data.AudioTrackOption
import com.example.data.NewPipeRepository
import com.example.data.VideoQualityOption
import com.example.download.SafaaDownloadManager
import com.example.update.SafaaUpdateManager
import com.example.web.WebViewAdBlocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafaaV7UpgradesTest {

  @Test
  fun `computeSeparationMask is scale invariant and strengthens music suppression cleanly`() {
    // Positional Java args only
    val quietVocalMask = MusiclessAudioProcessor.computeSeparationMask(1e-5f, 0f, 2.6f)
    assertTrue("Quiet pure vocal should stay near 1.0, was $quietVocalMask", quietVocalMask > 0.95f)

    val balanced = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 2.0f)
    val strong = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 2.6f)
    val maximum = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 3.2f)

    assertTrue("Maximum ($maximum) must suppress music more strongly than Strong ($strong)", maximum < strong)
    assertTrue("Strong ($strong) must suppress music more strongly than Balanced ($balanced)", strong < balanced)
  }

  @Test
  fun `selectPreferredAudioTrack honors disableAutoDubbing toggle`() {
    val tracks = listOf(
      AudioTrackOption(
        id = "dub_ar",
        displayName = "العربية (مدبلج)",
        locale = "ar",
        isOriginal = false,
        isDubbed = true,
        url = "https://example.com/dub",
      ),
      AudioTrackOption(
        id = "orig_en",
        displayName = "English (الأصلي)",
        locale = "en",
        isOriginal = true,
        isDubbed = false,
        url = "https://example.com/orig",
      ),
    )

    val whenDisabled = NewPipeRepository.selectPreferredAudioTrack(tracks, true)
    assertEquals("orig_en", whenDisabled?.id)

    val whenEnabled = NewPipeRepository.selectPreferredAudioTrack(tracks, false)
    assertEquals("dub_ar", whenEnabled?.id)
  }

  @Test
  fun `webViewAdBlocker keeps Google 2FA hosts and intent fallback links inside app`() {
    val google2faUrls = listOf(
      "https://accounts.google.com/v3/signin/challenge/dp",
      "https://signin.google.com/accounts/SetSID",
      "https://challenges.google.com/challenge",
      "https://id.google.com/verify",
    )
    google2faUrls.forEach { url ->
      assertTrue("Host should allow in-WebView auth: $url", WebViewAdBlocker.isAllowedInWebView(url))
      assertTrue("Host should trigger Google auth polling protection: $url", WebViewAdBlocker.isGoogleAccountAuthUrl(url))
      assertFalse("Auth host must never be ad-blocked: $url", WebViewAdBlocker.shouldBlockRequest(url))
    }

    val intentWithFallback =
      "intent://accounts.google.com/SignIn#Intent;scheme=https;package=com.google.android.gms;S.browser_fallback_url=https%3A%2F%2Faccounts.google.com%2FCheckCookie%3Fcontinue%3Dhttps%3A%2F%2Fm.youtube.com;end"
    assertEquals(
      "https://accounts.google.com/CheckCookie?continue=https://m.youtube.com",
      WebViewAdBlocker.extractIntentFallbackUrl(intentWithFallback),
    )

    val unsafeIntent =
      "intent://evil#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"
    assertNull(WebViewAdBlocker.extractIntentFallbackUrl(unsafeIntent))
  }

  @Test
  fun `updateManager compares release versions and validates trusted GitHub release URLs`() {
    assertTrue(SafaaUpdateManager.compareReleaseVersions("v7.0.0-21", "7.0.0", 20) > 0)
    assertEquals(0, SafaaUpdateManager.compareReleaseVersions("v7.0.0-20", "7.0.0", 20))
    assertTrue(SafaaUpdateManager.compareReleaseVersions("v7.1.0-1", "7.0.0", 99) > 0)
    assertTrue(SafaaUpdateManager.compareReleaseVersions("v6.0.0-99", "7.0.0", 1) < 0)

    assertTrue(
      SafaaUpdateManager.isTrustedReleaseDownloadUrl(
        "https://github.com/ssssshyu53/safaa-youtube/releases/download/v7.0.0-21/app-release.apk",
      ),
    )
    assertFalse(
      SafaaUpdateManager.isTrustedReleaseDownloadUrl(
        "https://evil-mirror.example.com/app-release.apk",
      ),
    )
  }

  @Test
  fun `downloadManager sanitizes filenames cleanly and prefers MP4 per resolution`() {
    val audioName = SafaaDownloadManager.sanitizeFileName(
      baseTitle = "درس: تلاوة خاشعة / صوت نقي? *رائع*",
      isAudioOnly = true,
      removeMusic = true,
    )
    assertEquals("درس تلاوة خاشعة صوت نقي رائع (بدون موسيقى).m4a", audioName)

    val videoName = SafaaDownloadManager.sanitizeFileName(
      baseTitle = "Lecture 01",
      isAudioOnly = false,
      removeMusic = false,
      qualityTag = "720p",
    )
    assertEquals("Lecture 01 [720p].mp4", videoName)

    val options = listOf(
      VideoQualityOption("720p", 720, "https://a/webm", "video/webm", true, 30),
      VideoQualityOption("720p", 720, "https://a/mp4", "video/mp4", true, 30),
      VideoQualityOption("360p", 360, "https://a/360", "video/mp4", false, 30),
    )
    val picked = SafaaDownloadManager.selectableVideoOptions(options)
    assertEquals(2, picked.size)
    assertEquals("https://a/mp4", picked.first().url)
  }
}
