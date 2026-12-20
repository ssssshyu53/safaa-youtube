package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.data.OkHttpDownloader
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.vision.modesty.Frame
import com.example.vision.modesty.SafaaModelStores
import com.example.vision.modesty.SafaaThumbnailsCensor
import com.example.vision.modesty.YuNet
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

enum class ShieldTriggerReason(val arabicMessage: String) {
  NONE(""),
  EXPLICIT_AWRAH("تم حجب مشهد غير مناسب (صفاء البصري AI)"),
  FEMALE_BODY("تم حجب صورة/مشهد نسائي (صفاء البصري AI)"),
  FEMALE_FACE("تم حجب وجه امرأة (صفاء البصري AI)"),
  ANY_FACE("تم حجب وجه بشري (الوضع المتشدد)"),
}

data class FrameScanResult(
  val shouldBlur: Boolean,
  val faceCount: Int,
  val reason: ShieldTriggerReason = ShieldTriggerReason.NONE,
)

/**
 * 100% On-Device HaramBlur-Grade Dual-Model Visual Shield Engine ("صفاء البصري"):
 *
 * Combines 3 complementary local detectors (zero images ever leave the phone):
 * 1. **NudeNet v3 (`nudenet_320n.onnx`)**: YOLOv8n anatomical/clothing & gender face detector
 *    (`FACE_FEMALE`, `FEMALE_BREAST_COVERED/EXPOSED`, `BUTTOCKS_*`, `BELLY_EXPOSED`, etc.).
 * 2. **Google ML Kit Face Detection**: high-speed multi-angle face bounding box detector.
 * 3. **InsightFace (`genderage.onnx`)**: accurate facial gender classifier (`fc1[0] = Female`,
 *    `fc1[1] = Male`) with `1.5x` head/hijab context framing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SafaaVisualShieldEngine(
  private val context: Context,
  private val httpClient: OkHttpClient = OkHttpDownloader.getInstance().client,
  val genderModelEngine: GenderModelEngine = AssetOnnxGenderModelEngine(context),
  val nudeNetDetector: NudeNetDetector = AssetOnnxNudeNetDetector(context),
) {
  private val appContext = context.applicationContext
  private val thumbnailDispatcher = Dispatchers.Default.limitedParallelism(3)
  private val thumbnailDecisionCache = LruCache<String, Boolean>(THUMBNAIL_CACHE_CAPACITY)
  private val inFlightThumbnailScans = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

  private val yuNetLock = Any()
  @Volatile private var yuNetInitAttempted = false
  @Volatile private var yuNetDetector: YuNet? = null

  private fun getOrCreateYuNet(): YuNet? {
    yuNetDetector?.let { return it }
    if (yuNetInitAttempted) return null
    synchronized(yuNetLock) {
      yuNetDetector?.let { return it }
      if (yuNetInitAttempted) return null
      yuNetInitAttempted = true
      return runCatching {
        val bytes = appContext.assets.open("yunet.onnx").use { it.readBytes() }
        YuNet(bytes).also { yuNetDetector = it }
      }.getOrNull()
    }
  }

  val isDualAiModelReady: Boolean
    get() = nudeNetDetector.isModelAvailable && genderModelEngine.isModelAvailable

  /** Fast cache lookup for thumbnails (`null` = not scanned yet). */
  fun getCachedThumbnailDecision(
    url: String,
    mode: VisualShieldMode,
    strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
    coverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
    nsfwEnabled: Boolean = true,
  ): Boolean? {
    if (mode == VisualShieldMode.MANUAL_ONLY) return false
    return thumbnailDecisionCache.get(cacheKey(url, mode, strictness, coverStyle, nsfwEnabled))
  }

  fun clearThumbnailCache() {
    thumbnailDecisionCache.evictAll()
  }

  /**
   * Scans a YouTube thumbnail or channel avatar URL on the 3-worker pool with `LruCache(600)` and
   * in-flight request deduplication.
   *
   * Uses Sawn's ensemble (`YuNet + GenderVoter(0.90) + YOLO11n-seg + NSFW`) whenever Modesty
   * models are ready, plus bundled `NudeNet v3 + InsightFace + ML Kit` for instant zero-download
   * protection. Never recycles Coil-owned bitmaps!
   */
  suspend fun shouldBlurThumbnailUrl(
    url: String,
    mode: VisualShieldMode,
    strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
    coverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
    nsfwEnabled: Boolean = true,
  ): Boolean {
    if (mode == VisualShieldMode.MANUAL_ONLY) return false
    val cleanUrl = url.trim()
    if (!isAllowedThumbnailHost(cleanUrl)) return false

    val key = cacheKey(cleanUrl, mode, strictness, coverStyle, nsfwEnabled)
    thumbnailDecisionCache.get(key)?.let { return it }

    inFlightThumbnailScans[key]?.let { existing ->
      return runCatching { existing.await() }.getOrDefault(false)
    }

    val deferred = CompletableDeferred<Boolean>()
    val raced = inFlightThumbnailScans.putIfAbsent(key, deferred)
    if (raced != null) {
      return runCatching { raced.await() }.getOrDefault(false)
    }

    return try {
      val decision = withContext(thumbnailDispatcher) {
        thumbnailDecisionCache.get(key)?.let { return@withContext it }

        val loaded = loadBitmapPreferringCoil(cleanUrl) ?: return@withContext false
        try {
          val sawnBlocked = if (SafaaModelStores.modesty(appContext).isReady) {
            SafaaThumbnailsCensor.shouldBlockStill(
              context = appContext,
              bitmap = loaded.bitmap,
              mode = mode,
              coverStyle = coverStyle,
              strictness = strictness,
              nsfwEnabled = nsfwEnabled,
            )
          } else {
            false
          }
          sawnBlocked || analyzeBitmapInternal(loaded.bitmap, mode, strictness).shouldBlur
        } finally {
          if (loaded.ownsBitmap && !loaded.bitmap.isRecycled) {
            loaded.bitmap.recycle()
          }
        }
      }
      thumbnailDecisionCache.put(key, decision)
      deferred.complete(decision)
      decision
    } catch (t: Throwable) {
      deferred.complete(false)
      false
    } finally {
      inFlightThumbnailScans.remove(key, deferred)
    }
  }

  /**
   * Analyzes a live video frame captured from `TextureView` on `Dispatchers.Default`.
   * Set [recycleAfterScan] = `false` when using double-buffered reusable bitmaps.
   */
  suspend fun analyzeVideoFrame(
    frameBitmap: Bitmap,
    mode: VisualShieldMode,
    strictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
    recycleAfterScan: Boolean = false,
  ): FrameScanResult = withContext(Dispatchers.Default) {
    try {
      if (mode == VisualShieldMode.MANUAL_ONLY) {
        return@withContext FrameScanResult(shouldBlur = false, faceCount = 0, reason = ShieldTriggerReason.NONE)
      }
      analyzeBitmapInternal(frameBitmap, mode, strictness)
    } finally {
      if (recycleAfterScan && !frameBitmap.isRecycled) {
        frameBitmap.recycle()
      }
    }
  }

  private suspend fun analyzeBitmapInternal(
    bitmap: Bitmap,
    mode: VisualShieldMode,
    strictness: VisualShieldStrictness,
  ): FrameScanResult {
    if (mode == VisualShieldMode.MANUAL_ONLY) {
      return FrameScanResult(shouldBlur = false, faceCount = 0, reason = ShieldTriggerReason.NONE)
    }
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
      return FrameScanResult(shouldBlur = false, faceCount = 0, reason = ShieldTriggerReason.NONE)
    }

    val thresholds = thresholdsFor(strictness)

    // 1. Primary fast pass: NudeNet v3 (320n.onnx) detects awrah, female bodies, & clear female faces
    val nudeNetDetections = if (nudeNetDetector.isModelAvailable) {
      nudeNetDetector.detect(bitmap, minScore = 0.20f)
    } else {
      emptyList()
    }

    // Fast short-circuit if NudeNet already detects explicit awrah, female body, or confident female face
    val earlyDecision = evaluateEnsembleDecision(
      mode = mode,
      strictness = strictness,
      nudeNetDetections = nudeNetDetections,
      faceGenderProbs = emptyList(),
      mlKitFaceCount = 0,
    )
    if (earlyDecision.shouldBlur) {
      return FrameScanResult(
        shouldBlur = true,
        faceCount = nudeNetDetections.count { it.label.isFemaleFace || it.label.isMaleFace },
        reason = earlyDecision.reason,
      )
    }

    // 2. Secondary pass: Sawn YuNet ONNX face detection (replaces ML Kit, zero 16KB issues)
    val mlKitFaces = detectFacesWithYuNet(bitmap).filter { rect ->
      isReliableFaceBounds(
        boxWidth = rect.width(),
        boxHeight = rect.height(),
        imageWidth = bitmap.width,
        imageHeight = bitmap.height,
      )
    }

    if (mode == VisualShieldMode.ALL_FACES) {
      val allDecision = evaluateEnsembleDecision(
        mode = mode,
        strictness = strictness,
        nudeNetDetections = nudeNetDetections,
        faceGenderProbs = emptyList(),
        mlKitFaceCount = mlKitFaces.size,
      )
      return FrameScanResult(
        shouldBlur = allDecision.shouldBlur,
        faceCount = mlKitFaces.size,
        reason = allDecision.reason,
      )
    }

    // 3. Precision pass (WOMEN_ONLY): run InsightFace genderage.onnx on up to 4 candidate face boxes
    val candidateRects = buildCandidateFaceRects(
      mlKitFaces = mlKitFaces,
      nudeNetDetections = nudeNetDetections,
      imgW = bitmap.width,
      imgH = bitmap.height,
      maxFaces = 4,
    )

    val faceGenderProbs = ArrayList<Float>(candidateRects.size)
    if (genderModelEngine.isModelAvailable && candidateRects.isNotEmpty()) {
      for (rect in candidateRects) {
        val pred = genderModelEngine.predictFaceInFrame(bitmap, rect) ?: continue
        val normRect = NudeNetDetection(
          label = NudeNetClass.FACE_MALE,
          score = 1f,
          left = rect.left.toFloat() / bitmap.width.toFloat(),
          top = rect.top.toFloat() / bitmap.height.toFloat(),
          right = rect.right.toFloat() / bitmap.width.toFloat(),
          bottom = rect.bottom.toFloat() / bitmap.height.toFloat(),
        )
        val overlappingMale = nudeNetDetections
          .filter { it.label == NudeNetClass.FACE_MALE && AssetOnnxNudeNetDetector.computeIou(normRect, it) > 0.28f }
          .maxOfOrNull { it.score } ?: 0f
        val overlappingFemale = nudeNetDetections
          .filter { it.label == NudeNetClass.FACE_FEMALE && AssetOnnxNudeNetDetector.computeIou(normRect, it) > 0.28f }
          .maxOfOrNull { it.score } ?: 0f
        val corroboratedMale = overlappingMale >= 0.52f && overlappingFemale < 0.28f && pred.femaleProbability < 0.68f
        val effectiveFemaleProb = if (corroboratedMale) minOf(pred.femaleProbability, 0.25f) else pred.femaleProbability
        faceGenderProbs.add(effectiveFemaleProb)
        // Stop early only when female probability clears threshold AND isn't contradicted by strong FACE_MALE
        if (effectiveFemaleProb >= thresholds.genderFemaleDirect) {
          return FrameScanResult(
            shouldBlur = true,
            faceCount = candidateRects.size,
            reason = ShieldTriggerReason.FEMALE_FACE,
          )
        }
      }
    }

    val finalDecision = evaluateEnsembleDecision(
      mode = mode,
      strictness = strictness,
      nudeNetDetections = nudeNetDetections,
      faceGenderProbs = faceGenderProbs,
      mlKitFaceCount = mlKitFaces.size,
    )
    return FrameScanResult(
      shouldBlur = finalDecision.shouldBlur,
      faceCount = candidateRects.size.coerceAtLeast(mlKitFaces.size),
      reason = finalDecision.reason,
    )
  }

  private fun buildCandidateFaceRects(
    mlKitFaces: List<Rect>,
    nudeNetDetections: List<NudeNetDetection>,
    imgW: Int,
    imgH: Int,
    maxFaces: Int,
  ): List<Rect> {
    val rects = ArrayList<Rect>(maxFaces)
    mlKitFaces
      .sortedByDescending { it.width() * it.height() }
      .take(maxFaces)
      .forEach { rects.add(it) }

    // Add NudeNet face detections that ML Kit might miss (profile/partial/hijab-framed faces)
    if (rects.size < maxFaces) {
      nudeNetDetections
        .filter { (it.label.isFemaleFace || it.label.isMaleFace) && it.score >= 0.20f }
        .sortedByDescending { it.score }
        .forEach { det ->
          if (rects.size >= maxFaces) return@forEach
          val r = Rect(
            (det.left * imgW).toInt().coerceIn(0, imgW - 1),
            (det.top * imgH).toInt().coerceIn(0, imgH - 1),
            (det.right * imgW).toInt().coerceIn(1, imgW),
            (det.bottom * imgH).toInt().coerceIn(1, imgH),
          )
          if (r.width() >= MIN_FACE_PIXEL_DIM && r.height() >= MIN_FACE_PIXEL_DIM) {
            val overlapsExisting = rects.any { existing -> rectIou(existing, r) > 0.35f }
            if (!overlapsExisting) rects.add(r)
          }
        }
    }
    return rects
  }

  private fun rectIou(a: Rect, b: Rect): Float {
    val interL = maxOf(a.left, b.left)
    val interT = maxOf(a.top, b.top)
    val interR = minOf(a.right, b.right)
    val interB = minOf(a.bottom, b.bottom)
    val iw = (interR - interL).coerceAtLeast(0)
    val ih = (interB - interT).coerceAtLeast(0)
    val interArea = iw.toFloat() * ih.toFloat()
    if (interArea <= 0f) return 0f
    val areaA = a.width().toFloat() * a.height().toFloat()
    val areaB = b.width().toFloat() * b.height().toFloat()
    val union = areaA + areaB - interArea
    return if (union > 0f) interArea / union else 0f
  }

  private fun detectFacesWithYuNet(bitmap: Bitmap): List<Rect> {
    val detector = getOrCreateYuNet() ?: return emptyList()
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return emptyList()
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val frame = object : Frame {
      override fun width(): Int = w
      override fun height(): Int = h
      override fun rgb(x: Int, y: Int): Int =
        pixels[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)] and 0xffffff
    }
    val raw = synchronized(yuNetLock) {
      runCatching { detector.detect(frame, YuNet.ENSEMBLE_SCORE) }.getOrNull()
    } ?: return emptyList()
    val out = ArrayList<Rect>(raw.size / 4)
    var i = 0
    while (i + 3 < raw.size) {
      val left = (raw[i] * w).toInt().coerceIn(0, w - 1)
      val top = (raw[i + 1] * h).toInt().coerceIn(0, h - 1)
      val right = (raw[i + 2] * w).toInt().coerceIn(left + 1, w)
      val bottom = (raw[i + 3] * h).toInt().coerceIn(top + 1, h)
      out.add(Rect(left, top, right, bottom))
      i += 4
    }
    return out
  }

  private data class LoadedBitmap(
    val bitmap: Bitmap,
    val ownsBitmap: Boolean,
  )

  private suspend fun loadBitmapPreferringCoil(url: String): LoadedBitmap? {
    val coilBitmap = runCatching {
      val req = ImageRequest.Builder(appContext)
        .data(url)
        .size(480)
        .allowHardware(false)
        .build()
      val result = appContext.imageLoader.execute(req)
      if (result is SuccessResult) {
        (result.drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
      } else {
        null
      }
    }.getOrNull()

    if (coilBitmap != null) {
      return LoadedBitmap(bitmap = coilBitmap, ownsBitmap = false)
    }

    val directBitmap = downloadDownsampledBitmap(url) ?: return null
    return LoadedBitmap(bitmap = directBitmap, ownsBitmap = true)
  }

  private suspend fun downloadDownsampledBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
      val req = Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", OkHttpDownloader.USER_AGENT)
        .build()
      httpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val bytes = resp.body?.bytes() ?: return@use null
        if (bytes.isEmpty() || bytes.size > MAX_THUMBNAIL_BYTES) return@use null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxDim / sampleSize > 360) {
          sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
          inSampleSize = sampleSize
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
      }
    }.getOrNull()
  }

  private fun cacheKey(
    url: String,
    mode: VisualShieldMode,
    strictness: VisualShieldStrictness,
    coverStyle: VisualShieldCoverStyle,
    nsfwEnabled: Boolean,
  ): String = "${mode.id}|${strictness.id}|${coverStyle.id}|$nsfwEnabled|$url"

  fun close() {
    synchronized(yuNetLock) {
      runCatching { yuNetDetector?.close() }
      yuNetDetector = null
    }
    runCatching { nudeNetDetector.close() }
    runCatching { genderModelEngine.close() }
  }

  data class StrictnessThresholds(
    val explicit: Float,
    val bellyExposed: Float,
    val femaleBreastCovered: Float,
    val buttocksCovered: Float,
    val nudenetFemaleFaceDirect: Float,
    val nudenetFemaleFaceBorderline: Float,
    val genderFemaleDirect: Float,
    val genderFemaleConsensus: Float,
  )

  data class EnsembleDecision(
    val shouldBlur: Boolean,
    val reason: ShieldTriggerReason,
  )

  companion object {
    const val THUMBNAIL_CACHE_CAPACITY = 600
    const val VIDEO_FRAME_SAMPLE_INTERVAL_MS = 250L
    const val BLUR_COOLDOWN_MS = 2_000L
    const val BALANCED_COOLDOWN_MS = 1_500L
    private const val MIN_FACE_SIZE_RATIO = 0.08f
    private const val MIN_FACE_PIXEL_DIM = 16
    private const val MAX_THUMBNAIL_BYTES = 2 * 1024 * 1024 // 2 MB cap per thumbnail

    private val ALLOWED_THUMB_HOSTS = listOf(
      "i.ytimg.com",
      "i1.ytimg.com",
      "i2.ytimg.com",
      "i3.ytimg.com",
      "i4.ytimg.com",
      "i9.ytimg.com",
      "yt3.ggpht.com",
      "yt3.googleusercontent.com",
      "lh3.googleusercontent.com",
    )

    fun cooldownMsFor(strictness: VisualShieldStrictness): Long = when (strictness) {
      VisualShieldStrictness.BALANCED -> BALANCED_COOLDOWN_MS
      VisualShieldStrictness.STRICT,
      VisualShieldStrictness.ULTRA -> BLUR_COOLDOWN_MS
    }

    fun thresholdsFor(strictness: VisualShieldStrictness): StrictnessThresholds = when (strictness) {
      VisualShieldStrictness.BALANCED -> StrictnessThresholds(
        explicit = 0.35f,
        bellyExposed = 0.42f,
        femaleBreastCovered = 0.42f,
        buttocksCovered = 0.55f,
        nudenetFemaleFaceDirect = 0.48f,
        nudenetFemaleFaceBorderline = 0.28f,
        genderFemaleDirect = 0.60f,
        genderFemaleConsensus = 0.42f,
      )
      VisualShieldStrictness.STRICT -> StrictnessThresholds(
        explicit = 0.28f,
        bellyExposed = 0.35f,
        femaleBreastCovered = 0.32f,
        buttocksCovered = 0.42f,
        nudenetFemaleFaceDirect = 0.38f,
        nudenetFemaleFaceBorderline = 0.24f,
        genderFemaleDirect = 0.50f,
        genderFemaleConsensus = 0.36f,
      )
      VisualShieldStrictness.ULTRA -> StrictnessThresholds(
        explicit = 0.22f,
        bellyExposed = 0.28f,
        femaleBreastCovered = 0.25f,
        buttocksCovered = 0.34f,
        nudenetFemaleFaceDirect = 0.30f,
        nudenetFemaleFaceBorderline = 0.20f,
        genderFemaleDirect = 0.40f,
        genderFemaleConsensus = 0.30f,
      )
    }

    fun isAllowedThumbnailHost(url: String): Boolean {
      val uri = runCatching { URI(url) }.getOrNull() ?: return false
      if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) {
        return false
      }
      val host = uri.host?.lowercase() ?: return false
      return ALLOWED_THUMB_HOSTS.any { allowed -> host == allowed || host.endsWith(".$allowed") }
    }

    /** Filters out tiny background false-positive detections. */
    fun isReliableFaceBounds(
      boxWidth: Int,
      boxHeight: Int,
      imageWidth: Int,
      imageHeight: Int,
    ): Boolean {
      if (boxWidth < MIN_FACE_PIXEL_DIM || boxHeight < MIN_FACE_PIXEL_DIM) return false
      if (imageWidth <= 0 || imageHeight <= 0) return false
      val minImageSide = minOf(imageWidth, imageHeight).toFloat()
      val faceSizeRatio = minOf(boxWidth, boxHeight) / minImageSide
      return faceSizeRatio >= 0.07f
    }

    /**
     * Pure JVM-testable HaramBlur Dual-Model Ensemble Decision:
     * Combines NudeNet v3 anatomical/face detections with InsightFace GenderAge probabilities
     * and ML Kit face detections according to [mode] and [strictness].
     */
    fun evaluateEnsembleDecision(
      mode: VisualShieldMode,
      strictness: VisualShieldStrictness,
      nudeNetDetections: List<NudeNetDetection>,
      faceGenderProbs: List<Float>,
      mlKitFaceCount: Int,
    ): EnsembleDecision {
      if (mode == VisualShieldMode.MANUAL_ONLY) {
        return EnsembleDecision(shouldBlur = false, reason = ShieldTriggerReason.NONE)
      }

      val t = thresholdsFor(strictness)

      // 1. Explicit awrah / nudity (applies in BOTH WOMEN_ONLY and ALL_FACES)
      for (det in nudeNetDetections) {
        val triggered = when (det.label) {
          NudeNetClass.FEMALE_BREAST_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_COVERED,
          NudeNetClass.BUTTOCKS_EXPOSED,
          NudeNetClass.ANUS_EXPOSED,
          NudeNetClass.ANUS_COVERED,
          NudeNetClass.MALE_GENITALIA_EXPOSED -> det.score >= t.explicit
          NudeNetClass.BELLY_EXPOSED -> det.score >= t.bellyExposed
          else -> false
        }
        if (triggered) {
          return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.EXPLICIT_AWRAH)
        }
      }

      // 2. Female body silhouette/clothing (detects women even when face is turned/covered/blurred)
      for (det in nudeNetDetections) {
        val triggered = when (det.label) {
          NudeNetClass.FEMALE_BREAST_COVERED -> det.score >= t.femaleBreastCovered
          NudeNetClass.BUTTOCKS_COVERED -> det.score >= t.buttocksCovered
          else -> false
        }
        if (triggered) {
          return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.FEMALE_BODY)
        }
      }

      // 3. ALL_FACES mode: blur any detected human face
      if (mode == VisualShieldMode.ALL_FACES) {
        val hasNudeNetFace = nudeNetDetections.any {
          (it.label.isFemaleFace || it.label.isMaleFace) && it.score >= 0.30f
        }
        if (mlKitFaceCount > 0 || hasNudeNetFace) {
          return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.ANY_FACE)
        }
        return EnsembleDecision(shouldBlur = false, reason = ShieldTriggerReason.NONE)
      }

      // 4. WOMEN_ONLY mode: InsightFace GenderAge + NudeNet FACE_FEMALE consensus
      val maxGenderProb = faceGenderProbs.maxOrNull() ?: 0f
      if (maxGenderProb >= t.genderFemaleDirect) {
        return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.FEMALE_FACE)
      }

      val femaleFaces = nudeNetDetections.filter { it.label == NudeNetClass.FACE_FEMALE }
      val maleFaces = nudeNetDetections.filter { it.label == NudeNetClass.FACE_MALE }

      for (ff in femaleFaces) {
        // Check if an overlapping FACE_MALE box strongly contradicts this FACE_FEMALE box
        val overlappingMaleMax = maleFaces
          .filter { AssetOnnxNudeNetDetector.computeIou(ff, it) > 0.35f }
          .maxOfOrNull { it.score } ?: 0f

        if (ff.score >= t.nudenetFemaleFaceDirect && overlappingMaleMax <= ff.score * 1.15f) {
          return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.FEMALE_FACE)
        }
        if (ff.score >= t.nudenetFemaleFaceBorderline && maxGenderProb >= t.genderFemaleConsensus) {
          return EnsembleDecision(shouldBlur = true, reason = ShieldTriggerReason.FEMALE_FACE)
        }
      }

      return EnsembleDecision(shouldBlur = false, reason = ShieldTriggerReason.NONE)
    }

    /** Legacy simple helper preserved for unit test compatibility. */
    fun evaluateVisualModeDecision(
      mode: VisualShieldMode,
      hasRealFace: Boolean,
    ): Boolean = mode == VisualShieldMode.ALL_FACES && hasRealFace

    /**
     * Hysteresis / Cooldown state helper to prevent rapid screen flickering on fast camera cuts.
     */
    fun shouldKeepBlurActive(
      detectedNow: Boolean,
      lastDetectedAtMs: Long,
      nowMs: Long,
      cooldownMs: Long = BLUR_COOLDOWN_MS,
    ): Boolean {
      if (detectedNow) return true
      if (lastDetectedAtMs <= 0L) return false
      return (nowMs - lastDetectedAtMs) < cooldownMs
    }
  }
}
