package com.example

import com.example.data.AppSettings
import com.example.data.AppThemeMode
import com.example.data.AudioSeparationEngine
import com.example.data.OkHttpDownloader
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.vision.AssetOnnxGenderModelEngine
import com.example.vision.AssetOnnxNudeNetDetector
import com.example.vision.NudeNetClass
import com.example.vision.NudeNetDetection
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.ShieldTriggerReason
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HaramBlurVisualShieldTest {

  private fun locateAssetFile(name: String): File {
    val candidates = listOf(
      File("src/main/assets/$name"),
      File("app/src/main/assets/$name"),
    )
    return candidates.firstOrNull { it.exists() } ?: candidates.first()
  }

  private fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(64 * 1024)
      while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        digest.update(buf, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  @Test
  fun bundledOnnxModels_existWithVerifiedSizesAndChecksums() {
    val nudenet = locateAssetFile(AssetOnnxNudeNetDetector.DEFAULT_ASSET_MODEL_NAME)
    assertTrue("Expected nudenet_320n.onnx in assets", nudenet.exists())
    assertEquals(AssetOnnxNudeNetDetector.EXPECTED_MODEL_BYTES, nudenet.length())
    assertEquals(
      "c15d8273adad2d0a92f014cc69ab2d6c311a06777a55545f2c4eb46f51911f0f",
      sha256Hex(nudenet),
    )

    val genderage = locateAssetFile(AssetOnnxGenderModelEngine.DEFAULT_ASSET_MODEL_NAME)
    assertTrue("Expected genderage.onnx in assets", genderage.exists())
    assertEquals(AssetOnnxGenderModelEngine.EXPECTED_MODEL_BYTES, genderage.length())
    assertEquals(
      "4fde69b1c810857b88c64a335084f1c3fe8f01246c9a191b48c7bb756d6652fb",
      sha256Hex(genderage),
    )
  }

  @Test
  fun insightFaceGenderAge_mapsIndex0FemaleAndIndex1MaleCorrectly() {
    // InsightFace convention: pred[0] = Female logit, pred[1] = Male logit
    val pFemaleHigh = AssetOnnxGenderModelEngine.softmaxFemaleProbabilityFromInsightFace(
      pred0FemaleLogit = 2.8f,
      pred1MaleLogit = -1.9f,
    )
    assertTrue("Expected high female probability (> 0.98), was $pFemaleHigh", pFemaleHigh > 0.98f)

    val pFemaleLow = AssetOnnxGenderModelEngine.softmaxFemaleProbabilityFromInsightFace(
      pred0FemaleLogit = -2.2f,
      pred1MaleLogit = 2.5f,
    )
    assertTrue("Expected low female probability (< 0.02), was $pFemaleLow", pFemaleLow < 0.02f)
  }

  @Test
  fun nudeNetYoloDecoder_decodesLetterboxedBoxesAndAppliesPerClassNms() {
    val numChannels = AssetOnnxNudeNetDetector.NUM_CHANNELS
    val numAnchors = AssetOnnxNudeNetDetector.NUM_ANCHORS
    val output = FloatArray(numChannels * numAnchors)

    // Source image 1280x720 -> scaled to 320x180 inside 320x320 top-left letterbox
    // Anchor 10: high-confidence FACE_FEMALE centered at (160, 90), size 80x90
    val a1 = 10
    output[0 * numAnchors + a1] = 160f
    output[1 * numAnchors + a1] = 90f
    output[2 * numAnchors + a1] = 80f
    output[3 * numAnchors + a1] = 90f
    output[(4 + NudeNetClass.FACE_FEMALE.id) * numAnchors + a1] = 0.88f

    // Anchor 11: overlapping lower-score duplicate FACE_FEMALE -> should be suppressed by NMS
    val a2 = 11
    output[0 * numAnchors + a2] = 162f
    output[1 * numAnchors + a2] = 91f
    output[2 * numAnchors + a2] = 78f
    output[3 * numAnchors + a2] = 88f
    output[(4 + NudeNetClass.FACE_FEMALE.id) * numAnchors + a2] = 0.65f

    // Anchor 200: FEMALE_BREAST_COVERED centered at (160, 140), size 100x60
    val a3 = 200
    output[0 * numAnchors + a3] = 160f
    output[1 * numAnchors + a3] = 140f
    output[2 * numAnchors + a3] = 100f
    output[3 * numAnchors + a3] = 60f
    output[(4 + NudeNetClass.FEMALE_BREAST_COVERED.id) * numAnchors + a3] = 0.72f

    val detections = AssetOnnxNudeNetDetector.decodeYoloV8Output(
      flatOutput = output,
      srcWidth = 1280,
      srcHeight = 720,
      minScore = 0.25f,
    )

    assertEquals(2, detections.size)
    assertEquals(NudeNetClass.FACE_FEMALE, detections[0].label)
    assertEquals(0.88f, detections[0].score, 0.001f)
    assertEquals(0.5f, (detections[0].left + detections[0].right) / 2f, 0.02f)
    assertEquals(0.5f, (detections[0].top + detections[0].bottom) / 2f, 0.02f)
    assertEquals(NudeNetClass.FEMALE_BREAST_COVERED, detections[1].label)
  }

  @Test
  fun haramBlurEnsemble_blocksWomenAndAwrahAndLeavesBeardedMenClear() {
    // 1. Bearded male lecturer: NudeNet FACE_MALE + low InsightFace female probability -> SAFE
    val maleSafe = SafaaVisualShieldEngine.evaluateEnsembleDecision(
      mode = VisualShieldMode.WOMEN_ONLY,
      strictness = VisualShieldStrictness.STRICT,
      nudeNetDetections = listOf(
        NudeNetDetection(NudeNetClass.FACE_MALE, 0.89f, 0.3f, 0.2f, 0.6f, 0.6f),
      ),
      faceGenderProbs = listOf(0.04f),
      mlKitFaceCount = 1,
    )
    assertFalse("Male scholar must NOT be blurred in WOMEN_ONLY mode", maleSafe.shouldBlur)
    assertEquals(ShieldTriggerReason.NONE, maleSafe.reason)

    // 2. Woman detected by InsightFace GenderAge -> BLOCKED
    val femaleByGenderModel = SafaaVisualShieldEngine.evaluateEnsembleDecision(
      mode = VisualShieldMode.WOMEN_ONLY,
      strictness = VisualShieldStrictness.STRICT,
      nudeNetDetections = emptyList(),
      faceGenderProbs = listOf(0.82f),
      mlKitFaceCount = 1,
    )
    assertTrue(femaleByGenderModel.shouldBlur)
    assertEquals(ShieldTriggerReason.FEMALE_FACE, femaleByGenderModel.reason)

    // 3. Woman detected by NudeNet female body even when face is turned away / off-frame -> BLOCKED
    val femaleByBody = SafaaVisualShieldEngine.evaluateEnsembleDecision(
      mode = VisualShieldMode.WOMEN_ONLY,
      strictness = VisualShieldStrictness.STRICT,
      nudeNetDetections = listOf(
        NudeNetDetection(NudeNetClass.FEMALE_BREAST_COVERED, 0.56f, 0.3f, 0.4f, 0.7f, 0.8f),
      ),
      faceGenderProbs = emptyList(),
      mlKitFaceCount = 0,
    )
    assertTrue(femaleByBody.shouldBlur)
    assertEquals(ShieldTriggerReason.FEMALE_BODY, femaleByBody.reason)

    // 4. Explicit / exposed awrah -> BLOCKED in both WOMEN_ONLY and ALL_FACES
    val explicitBlocked = SafaaVisualShieldEngine.evaluateEnsembleDecision(
      mode = VisualShieldMode.WOMEN_ONLY,
      strictness = VisualShieldStrictness.BALANCED,
      nudeNetDetections = listOf(
        NudeNetDetection(NudeNetClass.FEMALE_BREAST_EXPOSED, 0.44f, 0.2f, 0.3f, 0.6f, 0.7f),
      ),
      faceGenderProbs = emptyList(),
      mlKitFaceCount = 0,
    )
    assertTrue(explicitBlocked.shouldBlur)
    assertEquals(ShieldTriggerReason.EXPLICIT_AWRAH, explicitBlocked.reason)

    // 5. Strictness sensitivity comparison: borderline female score triggers in ULTRA, not BALANCED
    val borderlineDet = listOf(
      NudeNetDetection(NudeNetClass.FACE_FEMALE, 0.32f, 0.2f, 0.2f, 0.4f, 0.5f),
    )
    assertFalse(
      SafaaVisualShieldEngine.evaluateEnsembleDecision(
        mode = VisualShieldMode.WOMEN_ONLY,
        strictness = VisualShieldStrictness.BALANCED,
        nudeNetDetections = borderlineDet,
        faceGenderProbs = listOf(0.18f),
        mlKitFaceCount = 1,
      ).shouldBlur
    )
    assertTrue(
      SafaaVisualShieldEngine.evaluateEnsembleDecision(
        mode = VisualShieldMode.WOMEN_ONLY,
        strictness = VisualShieldStrictness.ULTRA,
        nudeNetDetections = borderlineDet,
        faceGenderProbs = listOf(0.18f),
        mlKitFaceCount = 1,
      ).shouldBlur
    )

    // 6. ALL_FACES blocks any face (including men)
    val allFacesBlocked = SafaaVisualShieldEngine.evaluateEnsembleDecision(
      mode = VisualShieldMode.ALL_FACES,
      strictness = VisualShieldStrictness.STRICT,
      nudeNetDetections = listOf(
        NudeNetDetection(NudeNetClass.FACE_MALE, 0.85f, 0.3f, 0.2f, 0.6f, 0.6f),
      ),
      faceGenderProbs = listOf(0.02f),
      mlKitFaceCount = 1,
    )
    assertTrue(allFacesBlocked.shouldBlur)
    assertEquals(ShieldTriggerReason.ANY_FACE, allFacesBlocked.reason)

    // 7. MANUAL_ONLY never auto-blurs
    assertFalse(
      SafaaVisualShieldEngine.evaluateEnsembleDecision(
        mode = VisualShieldMode.MANUAL_ONLY,
        strictness = VisualShieldStrictness.ULTRA,
        nudeNetDetections = listOf(
          NudeNetDetection(NudeNetClass.FEMALE_BREAST_EXPOSED, 0.99f, 0.1f, 0.1f, 0.9f, 0.9f),
        ),
        faceGenderProbs = listOf(0.99f),
        mlKitFaceCount = 1,
      ).shouldBlur
    )
  }

  @Test
  fun okHttpDownloader_disablesAccountCookiesByDefault() {
    assertFalse(OkHttpDownloader.getInstance().enableAccountCookies)
  }

  @Test
  fun appSettings_defaultsToOnDeviceMusiclessOutlineShieldAndDarkWithLightOptionAvailable() {
    val defaults = AppSettings()
    assertEquals(AppThemeMode.DARK, defaults.themeMode)
    assertEquals(AudioSeparationEngine.ON_DEVICE, defaults.audioSeparationEngine)
    assertEquals(VisualShieldMode.WOMEN_ONLY, defaults.visualShieldMode)
    assertEquals(VisualShieldCoverStyle.OUTLINE, defaults.visualShieldCoverStyle)
    assertTrue(defaults.modestyNsfwEnabled)
    assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromId("light"))
  }
}
