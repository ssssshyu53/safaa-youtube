package com.example

import com.example.audio.MusiclessModelHolder
import com.example.data.AudioTrackOption
import com.example.data.ExtractedStreamBundle
import com.example.data.MusicSuppressionStrength
import com.example.data.VideoQualityOption
import com.example.data.VisualShieldStrictness
import com.example.download.SafaaDownloadManager
import com.example.ui.components.SafaaWindowLayout
import com.example.vision.NudeNetClass
import com.example.vision.NudeNetDetection
import com.example.vision.modesty.GenderVoter
import com.example.vision.modesty.NudeNetFrameDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafaaV92UpgradesTest {

  @Test
  fun genderEnsemble_sparesBeardedSheikhAndBlocksWomenFaceOrBody() {
    // Bearded sheikh in ghutra/turban: ambiguous InsightFace (0.44) + strong FACE_MALE (0.82) -> +1 (spare!)
    assertEquals(
      1,
      GenderVoter.decideEnsemble(
        /* pFemaleInsight = */ 0.44f,
        /* nudeNetFemaleFaceScore = */ 0.05f,
        /* nudeNetMaleFaceScore = */ 0.82f,
        /* hasOverlappingFemaleBody = */ false,
        /* maleClearFloor = */ 0.58f,
        /* femaleBlockFloor = */ 0.48f,
      ),
    )

    // Medium-shot male face (32px, >= new MIN_FACE_PX=24) -> +1 (spare!)
    assertTrue("Expected MIN_FACE_PX <= 32 for 360p/thumbnail detection", GenderVoter.MIN_FACE_PX <= 32)
    assertEquals(
      1,
      GenderVoter.decideEnsemble(0.18f, 0f, 0f, false, 0.58f, 0.48f),
    )

    // Turned / body-only woman cue overrides any ambiguous face -> -1 (cover!)
    assertEquals(
      -1,
      GenderVoter.decideEnsemble(0.20f, 0f, 0.40f, true, 0.58f, 0.48f),
    )

    // Profile woman detected by NudeNet FACE_FEMALE -> -1 (cover!)
    assertEquals(
      -1,
      GenderVoter.decideEnsemble(Float.NaN, 0.58f, 0.05f, false, 0.58f, 0.48f),
    )
  }

  @Test
  fun nudeNetFrameCues_flagsUnmatchedFemaleFaceAndBodyWhileCorroboratingMale() {
    val yuNetBoxes = floatArrayOf(0.1f, 0.1f, 0.3f, 0.4f) // male speaker on left
    val dets = listOf(
      NudeNetDetection(NudeNetClass.FACE_MALE, 0.85f, 0.1f, 0.1f, 0.3f, 0.4f),
      NudeNetDetection(NudeNetClass.FACE_FEMALE, 0.62f, 0.6f, 0.15f, 0.8f, 0.45f), // missed by YuNet
      NudeNetDetection(NudeNetClass.FEMALE_BREAST_COVERED, 0.55f, 0.58f, 0.45f, 0.84f, 0.78f),
    )
    val cues = NudeNetFrameDetector.evaluateFrameCues(
      yuNetBoxes = yuNetBoxes,
      detections = dets,
      strictness = VisualShieldStrictness.STRICT,
    )
    assertEquals(0.85f, cues.perFaceMaleFaceScore[0], 0.001f)
    assertEquals(0f, cues.perFaceFemaleFaceScore[0], 0.001f)
    assertFalse(cues.perFaceHasFemaleBody[0])
    assertFalse(cues.explicitFlagged)
    // Both unmatched woman face & body box must be force-covered (2 boxes * 4 coords = 8 floats)
    assertEquals(8, cues.extraForcedCoverBoxes.size)
  }

  @Test
  fun musiclessLinearWienerMask_scalesMonotonicallyAndPreservesSilenceFloor() {
    val balanced = MusiclessModelHolder.applyLinearWienerMask(
      1.0f, 3.0f, MusicSuppressionStrength.BALANCED.exponent,
    )
    val strong = MusiclessModelHolder.applyLinearWienerMask(
      1.0f, 3.0f, MusicSuppressionStrength.STRONG.exponent,
    )
    val maximum = MusiclessModelHolder.applyLinearWienerMask(
      1.0f, 3.0f, MusicSuppressionStrength.MAXIMUM.exponent,
    )
    assertTrue("Expected maximum < strong < balanced", maximum < strong && strong < balanced)
    assertEquals(0.5f, MusiclessModelHolder.applyLinearWienerMask(0f, 0f, 2.15f), 1e-4f)
    assertTrue(MusiclessModelHolder.applyLinearWienerMask(4.0f, 0.0f, 3.40f) > 0.99f)
  }

  @Test
  fun downloadManager_prefersMp4AudioForMatchingLanguageToAvoid90PercentHang() {
    val arWebm = AudioTrackOption(
      id = "ar_webm",
      displayName = "العربية (أصلي)",
      locale = "ar",
      isOriginal = true,
      isDubbed = false,
      url = "https://example.com/audio_ar.webm",
      mimeType = "audio/webm",
      bitrateKbps = 128,
    )
    val arM4a = AudioTrackOption(
      id = "ar_m4a",
      displayName = "العربية (أصلي)",
      locale = "ar",
      isOriginal = true,
      isDubbed = false,
      url = "https://example.com/audio_ar.m4a",
      mimeType = "audio/mp4",
      bitrateKbps = 128,
    )
    val enM4a = AudioTrackOption(
      id = "en_m4a",
      displayName = "English (مدبلج)",
      locale = "en",
      isOriginal = false,
      isDubbed = true,
      url = "https://example.com/audio_en.m4a",
      mimeType = "audio/mp4",
      bitrateKbps = 128,
    )
    val dummyVideo = VideoQualityOption("720p", 720, "https://example.com/v.mp4", "video/mp4", true, 30, "avc1", 1000L)
    val bundle = ExtractedStreamBundle(
      videoId = "abc123def45",
      canonicalUrl = "https://www.youtube.com/watch?v=abc123def45",
      title = "Test",
      uploaderName = "Channel",
      thumbnailUrl = "",
      durationMs = 60_000L,
      videoOptions = listOf(dummyVideo),
      selectedVideo = dummyVideo,
      audioStreamUrl = arWebm.url,
      audioBitrateKbps = 128,
      audioMimeType = "audio/webm",
      audioTracks = listOf(arWebm, arM4a, enM4a),
      selectedAudioTrack = arWebm,
    )
    val (chosenUrl, chosenMime) = SafaaDownloadManager.selectBestDownloadAudioUrlAndMime(bundle, arWebm)
    assertEquals(arM4a.url, chosenUrl)
    assertEquals("audio/mp4", chosenMime)
  }

  @Test
  fun adaptiveWindowLayout_classifiesSmallPhoneLandscapeFoldableAndTablet() {
    val small = SafaaWindowLayout.fromDimensions(320, 640, isLandscape = false)
    assertTrue(small.isSmallPhone)
    assertFalse(small.useNavigationRail)
    assertFalse(small.useTwoPaneWatch)
    assertEquals(1, small.feedColumns)

    val phone = SafaaWindowLayout.fromDimensions(411, 915, isLandscape = false)
    assertFalse(phone.isSmallPhone)
    assertFalse(phone.useNavigationRail)
    assertEquals(1, phone.feedColumns)
    assertEquals(2, phone.shortsGridColumns)

    val landscapePhone = SafaaWindowLayout.fromDimensions(720, 360, isLandscape = true)
    assertTrue(landscapePhone.useNavigationRail)
    assertTrue(landscapePhone.useTwoPaneWatch)
    assertEquals(2, landscapePhone.feedColumns)

    val foldable = SafaaWindowLayout.fromDimensions(673, 841, isLandscape = false)
    assertTrue(foldable.isWideScreen)
    assertFalse(foldable.isExpandedTablet)
    assertEquals(2, foldable.feedColumns)
    assertEquals(3, foldable.shortsGridColumns)

    val tablet = SafaaWindowLayout.fromDimensions(1024, 768, isLandscape = true)
    assertTrue(tablet.isExpandedTablet)
    assertTrue(tablet.useNavigationRail)
    assertTrue(tablet.useTwoPaneWatch)
    assertEquals(3, tablet.feedColumns)
    assertEquals(4, tablet.shortsGridColumns)
  }
}
