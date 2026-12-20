package com.example

import com.example.download.SafaaDownloadManager
import com.example.ui.theme.IbmPlexSansArabicFontFamily
import com.example.ui.theme.Typography
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafaaV93DownloadAndFontTest {

  @Test
  fun typography_usesIbmPlexSansArabicAcrossAllMaterial3Slots() {
    val slots = listOf(
      Typography.displayLarge,
      Typography.displayMedium,
      Typography.displaySmall,
      Typography.headlineLarge,
      Typography.headlineMedium,
      Typography.headlineSmall,
      Typography.titleLarge,
      Typography.titleMedium,
      Typography.titleSmall,
      Typography.bodyLarge,
      Typography.bodyMedium,
      Typography.bodySmall,
      Typography.labelLarge,
      Typography.labelMedium,
      Typography.labelSmall,
    )
    slots.forEach { style ->
      assertEquals(IbmPlexSansArabicFontFamily, style.fontFamily)
    }
  }

  @Test
  fun fontResources_containsAllFourValidIbmPlexArabicTtfWeights() {
    val fontDir = listOf(
      File("src/main/res/font"),
      File("app/src/main/res/font"),
    ).firstOrNull { it.isDirectory }
    assertTrue("Expected res/font directory to exist", fontDir != null)
    val expected = listOf(
      "ibm_plex_sans_arabic_regular.ttf",
      "ibm_plex_sans_arabic_medium.ttf",
      "ibm_plex_sans_arabic_semibold.ttf",
      "ibm_plex_sans_arabic_bold.ttf",
    )
    expected.forEach { name ->
      val file = File(fontDir, name)
      assertTrue("Missing font file: $name", file.exists())
      assertTrue("Font file unexpectedly small: $name (${file.length()})", file.length() > 150_000L)
    }
  }

  @Test
  fun downloadManager_sanitizesFileNamesAndParsesClenSafely() {
    val videoName = SafaaDownloadManager.sanitizeFileName(
      baseTitle = "شرح: الفقه/الميسر* <الدرس 1>?",
      isAudioOnly = false,
      removeMusic = true,
      qualityTag = "720p",
    )
    assertFalse(videoName.contains(':'))
    assertFalse(videoName.contains('/'))
    assertFalse(videoName.contains('*'))
    assertTrue(videoName.endsWith("[720p] (بدون موسيقى).mp4"))

    val audioName = SafaaDownloadManager.sanitizeFileName(
      baseTitle = "...",
      isAudioOnly = true,
      removeMusic = false,
    )
    assertEquals("Safaa_Media.m4a", audioName)

    assertEquals(
      12345678L,
      SafaaDownloadManager.extractContentLengthFromUrl("https://rr1.googlevideo.com/videoplayback?itag=140&clen=12345678&sparams=clen"),
    )
    assertEquals(-1L, SafaaDownloadManager.extractContentLengthFromUrl("https://rr1.googlevideo.com/videoplayback?itag=140"))
  }

  @Test
  fun downloadManager_flagsLegacyFileUrisForFileProviderUpgrade() {
    assertTrue(SafaaDownloadManager.requiresFileProviderUpgrade("file:///storage/emulated/0/Download/Safaa/test.mp4"))
    assertFalse(SafaaDownloadManager.requiresFileProviderUpgrade("content://media/external/downloads/42"))
    assertFalse(SafaaDownloadManager.requiresFileProviderUpgrade(null))
  }
}
