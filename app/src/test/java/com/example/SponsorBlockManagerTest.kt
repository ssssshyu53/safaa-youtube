package com.example

import com.example.data.NewPipeRepository
import com.example.data.SponsorBlockManager
import com.example.data.SponsorCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockManagerTest {

  @Test
  fun computeSha256Prefix_matchesStandardTestVectors() {
    // FIPS 180-4 standard vector: SHA-256("abc") = ba7816bf8f01cfea414140de5dae2223...
    assertEquals("ba78", SponsorBlockManager.computeSha256Prefix("abc", 4))
    // SHA-256("dQw4w9WgXcQ") starts with 5f6b...
    val prefix4 = SponsorBlockManager.computeSha256Prefix("dQw4w9WgXcQ", 4)
    assertEquals(4, prefix4.length)
    assertEquals("5f6b", prefix4)
    assertTrue("Prefix must be lowercase hex", prefix4.all { it in '0'..'9' || it in 'a'..'f' })
  }

  @Test
  fun parseSkipSegmentsJson_filtersByVideoIdAndEnabledCategoriesAndSorts() {
    val sampleResponse = """
      [
        {
          "videoID": "otherVideo01",
          "segments": [
            {"segment": [10.0, 25.0], "UUID": "other-1", "category": "sponsor", "actionType": "skip"}
          ]
        },
        {
          "videoID": "dQw4w9WgXcQ",
          "segments": [
            {"segment": [120.5, 145.0], "UUID": "seg-interaction", "category": "interaction", "actionType": "skip"},
            {"segment": [15.25, 42.75], "UUID": "seg-sponsor", "category": "sponsor", "actionType": "skip"},
            {"segment": [60.0, 80.0], "UUID": "seg-selfpromo", "category": "selfpromo", "actionType": "skip"},
            {"segment": [90.0, 85.0], "UUID": "seg-invalid", "category": "sponsor", "actionType": "skip"},
            {"segment": [5.0, 10.0], "UUID": "seg-mute", "category": "sponsor", "actionType": "mute"}
          ]
        }
      ]
    """.trimIndent()

    // Request sponsor + interaction only (selfpromo disabled)
    val enabled = setOf(SponsorCategory.SPONSOR, SponsorCategory.INTERACTION)
    val parsed = SponsorBlockManager.parseSkipSegmentsJson(
      rawJson = sampleResponse,
      targetVideoId = "dQw4w9WgXcQ",
      enabledCategories = enabled,
    )

    assertEquals(2, parsed.size)
    // Chronologically sorted
    assertEquals("seg-sponsor", parsed[0].uuid)
    assertEquals(SponsorCategory.SPONSOR, parsed[0].category)
    assertEquals(15_250L, parsed[0].startMs)
    assertEquals(42_750L, parsed[0].endMs)

    assertEquals("seg-interaction", parsed[1].uuid)
    assertEquals(SponsorCategory.INTERACTION, parsed[1].category)
    assertEquals(120_500L, parsed[1].startMs)
    assertEquals(145_000L, parsed[1].endMs)
  }

  @Test
  fun extractYouTubeVideoId_handlesAllStandardUrlFormats() {
    assertEquals("dQw4w9WgXcQ", NewPipeRepository.extractYouTubeVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    assertEquals("dQw4w9WgXcQ", NewPipeRepository.extractYouTubeVideoId("https://youtu.be/dQw4w9WgXcQ?t=42"))
    assertEquals("dQw4w9WgXcQ", NewPipeRepository.extractYouTubeVideoId("https://youtube.com/shorts/dQw4w9WgXcQ"))
    assertEquals("dQw4w9WgXcQ", NewPipeRepository.extractYouTubeVideoId("dQw4w9WgXcQ"))
    assertNull(NewPipeRepository.extractYouTubeVideoId("أنشودة بدون موسيقى"))
  }
}
