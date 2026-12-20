package com.example.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Exact 18 NudeNet v3 (`320n.onnx`) YOLOv8 detection classes in verified model index order (`0..17`).
 */
enum class NudeNetClass(
  val id: Int,
  val label: String,
  val isExplicitAwrah: Boolean,
  val isFemaleBody: Boolean,
  val isFemaleFace: Boolean,
  val isMaleFace: Boolean,
) {
  FEMALE_GENITALIA_COVERED(0, "FEMALE_GENITALIA_COVERED", isExplicitAwrah = true, isFemaleBody = true, isFemaleFace = false, isMaleFace = false),
  FACE_FEMALE(1, "FACE_FEMALE", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = true, isMaleFace = false),
  BUTTOCKS_EXPOSED(2, "BUTTOCKS_EXPOSED", isExplicitAwrah = true, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  FEMALE_BREAST_EXPOSED(3, "FEMALE_BREAST_EXPOSED", isExplicitAwrah = true, isFemaleBody = true, isFemaleFace = false, isMaleFace = false),
  FEMALE_GENITALIA_EXPOSED(4, "FEMALE_GENITALIA_EXPOSED", isExplicitAwrah = true, isFemaleBody = true, isFemaleFace = false, isMaleFace = false),
  MALE_BREAST_EXPOSED(5, "MALE_BREAST_EXPOSED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  ANUS_EXPOSED(6, "ANUS_EXPOSED", isExplicitAwrah = true, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  FEET_EXPOSED(7, "FEET_EXPOSED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  BELLY_COVERED(8, "BELLY_COVERED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  FEET_COVERED(9, "FEET_COVERED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  ARMPITS_COVERED(10, "ARMPITS_COVERED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  ARMPITS_EXPOSED(11, "ARMPITS_EXPOSED", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  FACE_MALE(12, "FACE_MALE", isExplicitAwrah = false, isFemaleBody = false, isFemaleFace = false, isMaleFace = true),
  BELLY_EXPOSED(13, "BELLY_EXPOSED", isExplicitAwrah = true, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  MALE_GENITALIA_EXPOSED(14, "MALE_GENITALIA_EXPOSED", isExplicitAwrah = true, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  ANUS_COVERED(15, "ANUS_COVERED", isExplicitAwrah = true, isFemaleBody = false, isFemaleFace = false, isMaleFace = false),
  FEMALE_BREAST_COVERED(16, "FEMALE_BREAST_COVERED", isExplicitAwrah = false, isFemaleBody = true, isFemaleFace = false, isMaleFace = false),
  BUTTOCKS_COVERED(17, "BUTTOCKS_COVERED", isExplicitAwrah = false, isFemaleBody = true, isFemaleFace = false, isMaleFace = false);

  companion object {
    fun fromIndex(index: Int): NudeNetClass? = entries.getOrNull(index)
  }
}

/**
 * Normalized bounding box detection (`0f..1f` relative to original image dimensions).
 */
data class NudeNetDetection(
  val label: NudeNetClass,
  val score: Float,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

interface NudeNetDetector {
  val isModelAvailable: Boolean
  suspend fun detect(bitmap: Bitmap, minScore: Float = 0.20f): List<NudeNetDetection>
  fun close()
}

/**
 * 100% On-Device HaramBlur-grade YOLOv8n NudeNet v3 detector (`assets/nudenet_320n.onnx`).
 *
 * - Reuses pre-allocated `320x320` Bitmap + `IntArray` + `FloatArray` buffers (zero per-frame GC churn).
 * - Matches upstream NudeNet v3 preprocessing: black-pad bottom/right to square, resize to `320x320`,
 *   RGB `[0.0f..1.0f]` NCHW `[1, 3, 320, 320]`.
 * - Decodes `[1, 22, 2100]` directly from `OnnxTensor.floatBuffer` with per-class NMS.
 */
class AssetOnnxNudeNetDetector(
  private val context: Context,
  private val assetFileName: String = DEFAULT_ASSET_MODEL_NAME,
) : NudeNetDetector {

  private val initMutex = Mutex()
  private val inferenceLock = Any()

  @Volatile
  private var ortEnv: OrtEnvironment? = null

  @Volatile
  private var ortSession: OrtSession? = null

  @Volatile
  private var inputName: String = "images"

  // Reusable zero-GC buffers guarded by inferenceLock
  private val inputBitmap: Bitmap by lazy {
    Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
  }
  private val inputCanvas: Canvas by lazy { Canvas(inputBitmap) }
  private val resizePaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val pixelBuffer = IntArray(INPUT_SIZE * INPUT_SIZE)
  private val floatInputBuffer = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)
  private val outputBuffer = FloatArray(NUM_CHANNELS * NUM_ANCHORS)

  override val isModelAvailable: Boolean by lazy {
    hasBundledAsset(context, assetFileName)
  }

  private suspend fun ensureSession(): OrtSession? {
    ortSession?.let { return it }
    if (!isModelAvailable) return null

    return initMutex.withLock {
      ortSession?.let { return@withLock it }
      withContext(Dispatchers.IO) {
        runCatching {
          val modelFile = copyAssetToFilesDir(context, assetFileName) ?: return@runCatching null
          val env = OrtEnvironment.getEnvironment()
          val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
          }
          val session = env.createSession(modelFile.absolutePath, opts)
          inputName = session.inputNames.firstOrNull() ?: "images"
          ortEnv = env
          ortSession = session
          session
        }.onFailure { err ->
          Log.w(TAG, "Failed to initialize NudeNet ONNX session: ${err.message}")
        }.getOrNull()
      }
    }
  }

  override suspend fun detect(bitmap: Bitmap, minScore: Float): List<NudeNetDetection> {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
    val session = ensureSession() ?: return emptyList()
    val env = ortEnv ?: return emptyList()

    return withContext(Dispatchers.Default) {
      synchronized(inferenceLock) {
        if (bitmap.isRecycled) return@synchronized emptyList()

        val srcW = bitmap.width
        val srcH = bitmap.height
        val maxSide = maxOf(srcW, srcH).toFloat()
        val destW = ((srcW / maxSide) * INPUT_SIZE).toInt().coerceIn(1, INPUT_SIZE)
        val destH = ((srcH / maxSide) * INPUT_SIZE).toInt().coerceIn(1, INPUT_SIZE)

        // Exact NudeNet v3 letterbox: image pinned to top-left (0,0), black padding on bottom/right
        inputCanvas.drawColor(Color.BLACK)
        inputCanvas.drawBitmap(
          bitmap,
          Rect(0, 0, srcW, srcH),
          RectF(0f, 0f, destW.toFloat(), destH.toFloat()),
          resizePaint,
        )

        inputBitmap.getPixels(pixelBuffer, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val planeSize = INPUT_SIZE * INPUT_SIZE
        val inv255 = 1f / 255f
        for (i in 0 until planeSize) {
          val p = pixelBuffer[i]
          floatInputBuffer[i] = ((p shr 16) and 0xFF) * inv255
          floatInputBuffer[planeSize + i] = ((p shr 8) and 0xFF) * inv255
          floatInputBuffer[(2 * planeSize) + i] = (p and 0xFF) * inv255
        }

        val shape = longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        runCatching {
          OnnxTensor.createTensor(env, FloatBuffer.wrap(floatInputBuffer), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
              val outTensor = result[0] as? OnnxTensor ?: return@use emptyList()
              val outShape = outTensor.info.shape
              val channels = outShape.getOrNull(1)?.toInt() ?: NUM_CHANNELS
              val anchors = outShape.getOrNull(2)?.toInt() ?: NUM_ANCHORS
              val fb = outTensor.floatBuffer
              fb.rewind()
              val totalNeeded = channels * anchors
              val raw = if (totalNeeded == outputBuffer.size) {
                fb.get(outputBuffer)
                outputBuffer
              } else {
                FloatArray(totalNeeded).also { fb.get(it) }
              }
              decodeYoloV8Output(
                flatOutput = raw,
                numChannels = channels,
                numAnchors = anchors,
                srcWidth = srcW,
                srcHeight = srcH,
                minScore = minScore,
              )
            }
          }
        }.onFailure { err ->
          Log.w(TAG, "NudeNet inference failed: ${err.message}")
        }.getOrDefault(emptyList())
      }
    }
  }

  override fun close() {
    synchronized(inferenceLock) {
      runCatching { ortSession?.close() }
      ortSession = null
    }
  }

  companion object {
    private const val TAG = "NudeNetDetector"
    const val DEFAULT_ASSET_MODEL_NAME = "nudenet_320n.onnx"
    const val EXPECTED_MODEL_BYTES = 12_150_158L
    const val INPUT_SIZE = 320
    const val NUM_CLASSES = 18
    const val NUM_CHANNELS = 4 + NUM_CLASSES // 22
    const val NUM_ANCHORS = 2100
    private const val NMS_IOU_THRESHOLD = 0.45f

    fun hasBundledAsset(context: Context, assetFileName: String = DEFAULT_ASSET_MODEL_NAME): Boolean {
      return runCatching {
        context.assets.open(assetFileName).use { true }
      }.getOrDefault(false)
    }

    private fun copyAssetToFilesDir(context: Context, assetFileName: String): File? {
      return runCatching {
        val dir = File(context.filesDir, "vision_models").apply { mkdirs() }
        val target = File(dir, assetFileName)
        if (target.exists() && target.length() == EXPECTED_MODEL_BYTES) {
          return@runCatching target
        }
        val tmp = File(dir, "$assetFileName.tmp")
        context.assets.open(assetFileName).use { input ->
          tmp.outputStream().buffered(64 * 1024).use { output ->
            input.copyTo(output)
          }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        target.takeIf { it.exists() && it.length() > 1_000_000L }
      }.getOrNull()
    }

    /**
     * Pure JVM-testable YOLOv8n `[1, 22, 2100]` decoder + per-class Greedy NMS.
     * Unpads square-letterbox coordinates back into normalized `[0f..1f]` original image space.
     */
    fun decodeYoloV8Output(
      flatOutput: FloatArray,
      numChannels: Int = NUM_CHANNELS,
      numAnchors: Int = NUM_ANCHORS,
      srcWidth: Int,
      srcHeight: Int,
      minScore: Float = 0.20f,
      nmsIouThreshold: Float = NMS_IOU_THRESHOLD,
    ): List<NudeNetDetection> {
      if (srcWidth <= 0 || srcHeight <= 0 || numChannels < 5 || numAnchors <= 0) return emptyList()
      if (flatOutput.size < numChannels * numAnchors) return emptyList()

      val maxSide = maxOf(srcWidth, srcHeight).toFloat()
      val scaleToOrig = maxSide / INPUT_SIZE.toFloat()
      val classCount = minOf(NUM_CLASSES, numChannels - 4)

      val rawCandidates = ArrayList<NudeNetDetection>(16)

      for (a in 0 until numAnchors) {
        var bestClassIdx = -1
        var bestScore = minScore
        for (c in 0 until classCount) {
          val score = flatOutput[(4 + c) * numAnchors + a]
          if (score >= bestScore) {
            bestScore = score
            bestClassIdx = c
          }
        }
        if (bestClassIdx < 0) continue
        val label = NudeNetClass.fromIndex(bestClassIdx) ?: continue

        val cx = flatOutput[0 * numAnchors + a]
        val cy = flatOutput[1 * numAnchors + a]
        val w = flatOutput[2 * numAnchors + a]
        val h = flatOutput[3 * numAnchors + a]
        if (w <= 0f || h <= 0f) continue

        val x1Orig = ((cx - w * 0.5f) * scaleToOrig).coerceIn(0f, srcWidth.toFloat())
        val y1Orig = ((cy - h * 0.5f) * scaleToOrig).coerceIn(0f, srcHeight.toFloat())
        val x2Orig = ((cx + w * 0.5f) * scaleToOrig).coerceIn(0f, srcWidth.toFloat())
        val y2Orig = ((cy + h * 0.5f) * scaleToOrig).coerceIn(0f, srcHeight.toFloat())

        if (x2Orig <= x1Orig || y2Orig <= y1Orig) continue

        rawCandidates.add(
          NudeNetDetection(
            label = label,
            score = bestScore,
            left = (x1Orig / srcWidth.toFloat()).coerceIn(0f, 1f),
            top = (y1Orig / srcHeight.toFloat()).coerceIn(0f, 1f),
            right = (x2Orig / srcWidth.toFloat()).coerceIn(0f, 1f),
            bottom = (y2Orig / srcHeight.toFloat()).coerceIn(0f, 1f),
          )
        )
      }

      if (rawCandidates.isEmpty()) return emptyList()

      // Per-class Greedy NMS
      val sorted = rawCandidates.sortedByDescending { it.score }
      val kept = ArrayList<NudeNetDetection>(sorted.size)
      for (cand in sorted) {
        var suppressed = false
        for (k in kept) {
          if (k.label == cand.label && computeIou(k, cand) > nmsIouThreshold) {
            suppressed = true
            break
          }
        }
        if (!suppressed) kept.add(cand)
      }
      return kept
    }

    fun computeIou(a: NudeNetDetection, b: NudeNetDetection): Float {
      val interLeft = maxOf(a.left, b.left)
      val interTop = maxOf(a.top, b.top)
      val interRight = minOf(a.right, b.right)
      val interBottom = minOf(a.bottom, b.bottom)
      val interW = (interRight - interLeft).coerceAtLeast(0f)
      val interH = (interBottom - interTop).coerceAtLeast(0f)
      val interArea = interW * interH
      if (interArea <= 0f) return 0f
      val areaA = ((a.right - a.left).coerceAtLeast(0f)) * ((a.bottom - a.top).coerceAtLeast(0f))
      val areaB = ((b.right - b.left).coerceAtLeast(0f)) * ((b.bottom - b.top).coerceAtLeast(0f))
      val union = areaA + areaB - interArea
      return if (union > 0f) interArea / union else 0f
    }
  }
}

object UnavailableNudeNetDetector : NudeNetDetector {
  override val isModelAvailable: Boolean = false
  override suspend fun detect(bitmap: Bitmap, minScore: Float): List<NudeNetDetection> = emptyList()
  override fun close() = Unit
}
