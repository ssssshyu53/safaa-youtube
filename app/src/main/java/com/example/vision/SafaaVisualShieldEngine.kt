package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.LruCache
import com.example.data.OkHttpDownloader
import com.example.data.VisualStrictness
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.net.URI
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class FrameScanResult(
  val shouldBlur: Boolean,
  val faceCount: Int,
  val maxFemaleProbability: Float?,
)

/**
 * 100% On-Device Visual Shield Engine ("صفاء البصري", HaramBlur-style):
 * - Detects faces locally via Google ML Kit Face Detection (`PERFORMANCE_MODE_FAST`).
 * - Classifies each cropped face locally via ONNX Runtime (`VisualModelManager`).
 * - Scans WebView & Compose thumbnails on a 2-thread pool (`limitedParallelism(2)`) backed by
 *   an `LruCache<String, Boolean>(500)` for buttery 60fps scrolling.
 * - Analyzes 224x224 `TextureView` video frames off the Main Thread for real-time video shielding.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SafaaVisualShieldEngine(
  context: Context,
  private val httpClient: OkHttpClient = OkHttpDownloader.getInstance().client,
) {
  val modelManager: VisualModelManager = VisualModelManager(context, httpClient)
  val modelState: StateFlow<VisualModelState> = modelManager.state

  private val thumbnailDispatcher = Dispatchers.Default.limitedParallelism(2)
  private val thumbnailDecisionCache = LruCache<String, Boolean>(THUMBNAIL_CACHE_CAPACITY)

  private val faceDetector: FaceDetector by lazy {
    val options = FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
      .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
      .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
      .setMinFaceSize(0.08f)
      .build()
    FaceDetection.getClient(options)
  }

  suspend fun warmUpModelIfNeeded(forceRetry: Boolean = false) {
    modelManager.ensureModelLoaded(forceRetryDownload = forceRetry)
  }

  /** Fast cache lookup for thumbnails (`null` = not scanned yet). */
  fun getCachedThumbnailDecision(url: String, strictness: VisualStrictness): Boolean? {
    return thumbnailDecisionCache.get(cacheKey(url, strictness))
  }

  fun clearThumbnailCache() {
    thumbnailDecisionCache.evictAll()
  }

  /**
   * Scans a YouTube thumbnail or channel avatar URL on the 2-worker pool with `LruCache(500)`.
   * Returns `true` if the image MUST stay blurred, or `false` if safe to reveal.
   */
  suspend fun shouldBlurThumbnailUrl(
    url: String,
    strictness: VisualStrictness,
  ): Boolean {
    val cleanUrl = url.trim()
    if (!isAllowedThumbnailHost(cleanUrl)) return false

    val key = cacheKey(cleanUrl, strictness)
    thumbnailDecisionCache.get(key)?.let { return it }

    return withContext(thumbnailDispatcher) {
      thumbnailDecisionCache.get(key)?.let { return@withContext it }

      val bitmap = downloadDownsampledBitmap(cleanUrl)
      if (bitmap == null) {
        // Network failure: conservative in strict mode, reveal in normal mode
        val fallback = strictness == VisualStrictness.STRICT
        return@withContext fallback
      }

      val decision = try {
        analyzeBitmapInternal(bitmap, strictness).shouldBlur
      } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
      }

      thumbnailDecisionCache.put(key, decision)
      decision
    }
  }

  /**
   * Analyzes a live `224x224` video frame captured from `TextureView.getBitmap(224, 224)` strictly
   * on `Dispatchers.Default` and recycles [frameBitmap] upon completion.
   */
  suspend fun analyzeVideoFrame(
    frameBitmap: Bitmap,
    strictness: VisualStrictness,
  ): FrameScanResult = withContext(Dispatchers.Default) {
    try {
      analyzeBitmapInternal(frameBitmap, strictness)
    } finally {
      if (!frameBitmap.isRecycled) {
        frameBitmap.recycle()
      }
    }
  }

  private suspend fun analyzeBitmapInternal(
    bitmap: Bitmap,
    strictness: VisualStrictness,
  ): FrameScanResult {
    val faces = detectFacesSuspend(bitmap)
    if (faces.isEmpty()) {
      return FrameScanResult(shouldBlur = false, faceCount = 0, maxFemaleProbability = null)
    }

    var maxFemaleProb: Float? = null
    for (face in faces) {
      val crop = cropFaceWithPadding(bitmap, face.boundingBox)
      val femaleProb = if (crop != null) {
        try {
          modelManager.classifyFemaleProbability(crop)
        } finally {
          if (crop !== bitmap && !crop.isRecycled) crop.recycle()
        }
      } else {
        null
      }

      if (femaleProb != null) {
        maxFemaleProb = maxOf(maxFemaleProb ?: 0f, femaleProb)
      }

      if (evaluateFaceDecision(femaleProb, hasFace = true, strictness = strictness)) {
        return FrameScanResult(
          shouldBlur = true,
          faceCount = faces.size,
          maxFemaleProbability = maxFemaleProb,
        )
      }
    }

    return FrameScanResult(
      shouldBlur = false,
      faceCount = faces.size,
      maxFemaleProbability = maxFemaleProb,
    )
  }

  private suspend fun detectFacesSuspend(bitmap: Bitmap): List<Face> =
    suspendCancellableCoroutine { cont ->
      val inputImage = InputImage.fromBitmap(bitmap, 0)
      faceDetector.process(inputImage)
        .addOnSuccessListener { faces ->
          if (cont.isActive) cont.resume(faces.orEmpty())
        }
        .addOnFailureListener {
          if (cont.isActive) cont.resume(emptyList())
        }
    }

  private fun cropFaceWithPadding(source: Bitmap, box: Rect): Bitmap? {
    if (source.width <= 0 || source.height <= 0) return null
    val padX = (box.width() * 0.22f).toInt()
    val padY = (box.height() * 0.25f).toInt()
    val left = (box.left - padX).coerceIn(0, source.width - 1)
    val top = (box.top - padY).coerceIn(0, source.height - 1)
    val right = (box.right + padX).coerceIn(left + 1, source.width)
    val bottom = (box.bottom + padY).coerceIn(top + 1, source.height)
    val w = right - left
    val h = bottom - top
    if (w < 16 || h < 16) return null
    return runCatching { Bitmap.createBitmap(source, left, top, w, h) }.getOrNull()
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

  private fun cacheKey(url: String, strictness: VisualStrictness): String = "${strictness.id}|$url"

  companion object {
    const val THUMBNAIL_CACHE_CAPACITY = 500
    const val VIDEO_FRAME_SAMPLE_INTERVAL_MS = 300L
    const val BLUR_COOLDOWN_MS = 1_500L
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

    fun isAllowedThumbnailHost(url: String): Boolean {
      val uri = runCatching { URI(url) }.getOrNull() ?: return false
      if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) {
        return false
      }
      val host = uri.host?.lowercase() ?: return false
      return ALLOWED_THUMB_HOSTS.any { allowed -> host == allowed || host.endsWith(".$allowed") }
    }

    /**
     * Pure classification decision rule:
     * - No face -> never blur (`false`).
     * - Model gave a probability:
     *   * NORMAL: blur when `femaleProb >= 0.60f`
     *   * STRICT: blur when `femaleProb >= 0.40f` (any uncertainty >= 40%)
     * - Model not ready yet / face too small or unclear (`femaleProb == null`):
     *   * STRICT: blur any detected unverified face (`true`) for maximum safety.
     *   * NORMAL: do not falsely blur every face when model isn't loaded (`false`).
     */
    fun evaluateFaceDecision(
      femaleProbability: Float?,
      hasFace: Boolean,
      strictness: VisualStrictness,
    ): Boolean {
      if (!hasFace) return false
      if (femaleProbability == null) {
        return strictness == VisualStrictness.STRICT
      }
      return femaleProbability >= strictness.threshold
    }

    /**
     * Hysteresis / Cooldown state helper (1.5s hold after last female detection) to prevent
     * rapid screen flickering on fast camera cuts.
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
