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
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class GenderAgePrediction(
  val femaleProbability: Float,
  val estimatedAge: Int,
)

/**
 * On-device facial gender & age classifier backed by InsightFace `assets/genderage.onnx` (`buffalo_l`).
 *
 * Verified tensor contract:
 * - Input `data`: `[1, 3, 96, 96]`, float32, **raw RGB `[0.0f..255.0f]`**
 *   (graph embeds `_minusscalar0` & `_mulscalar0` normalization internally).
 * - Output `fc1`: `[1, 3]`, float32 where **`fc1[0]` = Female logit**, **`fc1[1]` = Male logit**,
 *   and **`fc1[2] * 100` = Age**.
 */
interface GenderModelEngine {
  val isModelAvailable: Boolean
  suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float?
  suspend fun predictFaceInFrame(frameBitmap: Bitmap, faceBounds: Rect): GenderAgePrediction? = null
  fun close()
}

class AssetOnnxGenderModelEngine(
  private val context: Context,
  private val assetFileName: String = DEFAULT_ASSET_MODEL_NAME,
) : GenderModelEngine {

  private val initMutex = Mutex()
  private val inferenceLock = Any()

  @Volatile
  private var ortEnv: OrtEnvironment? = null

  @Volatile
  private var ortSession: OrtSession? = null

  @Volatile
  private var inputName: String = "data"

  private val cropBitmap: Bitmap by lazy {
    Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
  }
  private val cropCanvas: Canvas by lazy { Canvas(cropBitmap) }
  private val cropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
  private val pixelBuffer = IntArray(INPUT_SIZE * INPUT_SIZE)
  private val floatInputBuffer = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)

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
          inputName = session.inputNames.firstOrNull() ?: "data"
          ortEnv = env
          ortSession = session
          session
        }.onFailure { err ->
          Log.w(TAG, "Failed to initialize InsightFace GenderAge session: ${err.message}")
        }.getOrNull()
      }
    }
  }

  override suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float? {
    if (faceBitmap.isRecycled || faceBitmap.width <= 0 || faceBitmap.height <= 0) return null
    return predictFaceInFrame(
      frameBitmap = faceBitmap,
      faceBounds = Rect(0, 0, faceBitmap.width, faceBitmap.height),
    )?.femaleProbability
  }

  /**
   * Crops a square region centered on [faceBounds] with InsightFace's `1.5x` context scale
   * (preserving hair/hijab/jawline cues), resizes to `96x96`, and runs `genderage.onnx`.
   */
  override suspend fun predictFaceInFrame(
    frameBitmap: Bitmap,
    faceBounds: Rect,
  ): GenderAgePrediction? {
    if (frameBitmap.isRecycled || frameBitmap.width <= 0 || frameBitmap.height <= 0) return null
    val session = ensureSession() ?: return null
    val env = ortEnv ?: return null

    return withContext(Dispatchers.Default) {
      synchronized(inferenceLock) {
        if (frameBitmap.isRecycled) return@synchronized null

        val imgW = frameBitmap.width.toFloat()
        val imgH = frameBitmap.height.toFloat()
        val bw = faceBounds.width().coerceAtLeast(1).toFloat()
        val bh = faceBounds.height().coerceAtLeast(1).toFloat()

        // InsightFace attribute.py uses scale = 96 / (max(w, h) * 1.5) around bbox center
        val cropSide = maxOf(bw, bh) * 1.5f
        val cx = faceBounds.exactCenterX()
        val cy = faceBounds.exactCenterY()
        val rawLeft = cx - cropSide * 0.5f
        val rawTop = cy - cropSide * 0.5f
        val rawRight = cx + cropSide * 0.5f
        val rawBottom = cy + cropSide * 0.5f

        val clampedLeft = rawLeft.coerceIn(0f, imgW)
        val clampedTop = rawTop.coerceIn(0f, imgH)
        val clampedRight = rawRight.coerceIn(0f, imgW)
        val clampedBottom = rawBottom.coerceIn(0f, imgH)
        if (clampedRight <= clampedLeft || clampedBottom <= clampedTop) return@synchronized null

        // Map clamped source rect into [0..96] preserving centered context padding on out-of-bounds edges
        val scale = INPUT_SIZE.toFloat() / cropSide
        val dstLeft = (clampedLeft - rawLeft) * scale
        val dstTop = (clampedTop - rawTop) * scale
        val dstRight = (clampedRight - rawLeft) * scale
        val dstBottom = (clampedBottom - rawTop) * scale

        cropCanvas.drawColor(Color.BLACK)
        cropCanvas.drawBitmap(
          frameBitmap,
          Rect(
            clampedLeft.toInt(),
            clampedTop.toInt(),
            clampedRight.toInt().coerceAtLeast(clampedLeft.toInt() + 1),
            clampedBottom.toInt().coerceAtLeast(clampedTop.toInt() + 1),
          ),
          RectF(dstLeft, dstTop, dstRight, dstBottom),
          cropPaint,
        )

        cropBitmap.getPixels(pixelBuffer, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val planeSize = INPUT_SIZE * INPUT_SIZE
        // IMPORTANT: genderage.onnx expects raw RGB [0..255] floats (normalization is inside graph)
        for (i in 0 until planeSize) {
          val p = pixelBuffer[i]
          floatInputBuffer[i] = ((p shr 16) and 0xFF).toFloat()
          floatInputBuffer[planeSize + i] = ((p shr 8) and 0xFF).toFloat()
          floatInputBuffer[(2 * planeSize) + i] = (p and 0xFF).toFloat()
        }

        val shape = longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        runCatching {
          OnnxTensor.createTensor(env, FloatBuffer.wrap(floatInputBuffer), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
              val outTensor = result[0] as? OnnxTensor ?: return@use null
              val fb = outTensor.floatBuffer
              fb.rewind()
              if (fb.remaining() < 3) return@use null
              val femaleLogit = fb.get(0)
              val maleLogit = fb.get(1)
              val ageRaw = fb.get(2)
              GenderAgePrediction(
                femaleProbability = softmaxFemaleProbabilityFromInsightFace(
                  pred0FemaleLogit = femaleLogit,
                  pred1MaleLogit = maleLogit,
                ),
                estimatedAge = (ageRaw * 100f).roundToInt().coerceIn(0, 120),
              )
            }
          }
        }.onFailure { err ->
          Log.w(TAG, "GenderAge inference failed: ${err.message}")
        }.getOrNull()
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
    private const val TAG = "GenderModelEngine"
    const val DEFAULT_ASSET_MODEL_NAME = "genderage.onnx"
    const val EXPECTED_MODEL_BYTES = 1_322_532L
    const val INPUT_SIZE = 96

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
          tmp.outputStream().buffered(32 * 1024).use { output ->
            input.copyTo(output)
          }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        target.takeIf { it.exists() && it.length() > 100_000L }
      }.getOrNull()
    }

    /**
     * Exact InsightFace `genderage.onnx` softmax mapper (`pred[0] = Female`, `pred[1] = Male`).
     */
    fun softmaxFemaleProbabilityFromInsightFace(
      pred0FemaleLogit: Float,
      pred1MaleLogit: Float,
    ): Float = softmaxFemaleProbability(maleLogit = pred1MaleLogit, femaleLogit = pred0FemaleLogit)

    fun softmaxFemaleProbability(maleLogit: Float, femaleLogit: Float): Float {
      val sum = maleLogit + femaleLogit
      if (maleLogit in 0f..1f && femaleLogit in 0f..1f && kotlin.math.abs(sum - 1f) < 0.02f) {
        return femaleLogit.coerceIn(0f, 1f)
      }
      val maxVal = maxOf(maleLogit, femaleLogit)
      val expMale = exp((maleLogit - maxVal).toDouble())
      val expFemale = exp((femaleLogit - maxVal).toDouble())
      val denom = expMale + expFemale
      return if (denom > 0.0) (expFemale / denom).toFloat().coerceIn(0f, 1f) else 0.5f
    }
  }
}

/** No-op stub useful for unit tests when native ONNX models are not loaded. */
object UnavailableGenderModelEngine : GenderModelEngine {
  override val isModelAvailable: Boolean = false
  override suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float? = null
  override suspend fun predictFaceInFrame(frameBitmap: Bitmap, faceBounds: Rect): GenderAgePrediction? = null
  override fun close() = Unit
}
