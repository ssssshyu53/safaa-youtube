package com.example.vision

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean abstraction for an optional future on-device ONNX gender classifier.
 *
 * Contract:
 * - Reads strictly from a local bundled asset (`assets/gender_model.onnx`).
 * - NEVER downloads unverified models over the network.
 * - NEVER fabricates guesses or fallback heuristics when the model file is absent — returns `null`.
 */
interface GenderModelEngine {
  val isModelAvailable: Boolean
  suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float?
  fun close()
}

/**
 * Asset-only ONNX Runtime implementation of [GenderModelEngine].
 * If `assets/gender_model.onnx` is not bundled in the APK, [isModelAvailable] is `false`
 * and [predictFemaleProbability] deterministically returns `null`.
 */
class AssetOnnxGenderModelEngine(
  private val context: Context,
  private val assetFileName: String = DEFAULT_ASSET_MODEL_NAME,
) : GenderModelEngine {

  private val inferenceLock = Any()

  @Volatile
  private var ortEnv: OrtEnvironment? = null

  @Volatile
  private var ortSession: OrtSession? = null

  @Volatile
  private var initialized: Boolean = false

  @Volatile
  private var inputName: String = "input"

  @Volatile
  private var inputIsNhwc: Boolean = false

  @Volatile
  private var inputWidth: Int = 224

  @Volatile
  private var inputHeight: Int = 224

  override val isModelAvailable: Boolean by lazy {
    hasBundledAsset(context, assetFileName)
  }

  private fun ensureSessionLoaded(): OrtSession? {
    if (!isModelAvailable) return null
    ortSession?.let { return it }
    if (initialized) return ortSession

    synchronized(inferenceLock) {
      ortSession?.let { return it }
      if (initialized) return ortSession
      initialized = true

      val modelFile = copyAssetToCache(context, assetFileName) ?: return null
      return runCatching {
        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        val opts = OrtSession.SessionOptions().apply {
          setIntraOpNumThreads(2)
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        val session = env.createSession(modelFile.absolutePath, opts)
        val firstInput: Map.Entry<String, NodeInfo>? = session.inputInfo.entries.firstOrNull()
        if (firstInput != null) {
          inputName = firstInput.key
          val tensorInfo = firstInput.value.info as? TensorInfo
          val shape = tensorInfo?.shape
          if (shape != null && shape.size == 4) {
            if (shape[3] == 3L) {
              inputIsNhwc = true
              inputHeight = shape[1].toInt().takeIf { it in 64..512 } ?: 224
              inputWidth = shape[2].toInt().takeIf { it in 64..512 } ?: 224
            } else {
              inputIsNhwc = false
              inputHeight = shape[2].toInt().takeIf { it in 64..512 } ?: 224
              inputWidth = shape[3].toInt().takeIf { it in 64..512 } ?: 224
            }
          }
        }
        ortSession = session
        session
      }.onFailure { err ->
        Log.w(TAG, "Unable to open bundled $assetFileName: ${err.message}")
      }.getOrNull()
    }
  }

  override suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float? {
    if (!isModelAvailable) return null
    return withContext(Dispatchers.Default) {
      val session = ensureSessionLoaded() ?: return@withContext null
      val env = ortEnv ?: return@withContext null

      val scaled = if (faceBitmap.width == inputWidth && faceBitmap.height == inputHeight) {
        faceBitmap
      } else {
        Bitmap.createScaledBitmap(faceBitmap, inputWidth, inputHeight, true)
      }

      try {
        val pixels = IntArray(inputWidth * inputHeight)
        scaled.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

        val floatArray = FloatArray(3 * inputWidth * inputHeight)
        val planeSize = inputWidth * inputHeight

        if (inputIsNhwc) {
          var idx = 0
          for (p in pixels) {
            floatArray[idx++] = ((p shr 16) and 0xFF) / 255f
            floatArray[idx++] = ((p shr 8) and 0xFF) / 255f
            floatArray[idx++] = (p and 0xFF) / 255f
          }
        } else {
          for (i in pixels.indices) {
            val p = pixels[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            floatArray[i] = r
            floatArray[planeSize + i] = g
            floatArray[(2 * planeSize) + i] = b
          }
        }

        val shape = if (inputIsNhwc) {
          longArrayOf(1L, inputHeight.toLong(), inputWidth.toLong(), 3L)
        } else {
          longArrayOf(1L, 3L, inputHeight.toLong(), inputWidth.toLong())
        }

        synchronized(inferenceLock) {
          OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArray), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
              val rawOut = result[0].value
              val logits: FloatArray? = when (rawOut) {
                is Array<*> -> rawOut.firstOrNull() as? FloatArray
                is FloatArray -> rawOut
                else -> null
              }
              if (logits != null && logits.size >= 2) {
                softmaxFemaleProbability(maleLogit = logits[0], femaleLogit = logits[1])
              } else {
                null
              }
            }
          }
        }
      } catch (t: Throwable) {
        Log.w(TAG, "Bundled ONNX gender inference failed: ${t.message}")
        null
      } finally {
        if (scaled !== faceBitmap && !scaled.isRecycled) {
          scaled.recycle()
        }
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
    const val DEFAULT_ASSET_MODEL_NAME = "gender_model.onnx"

    fun hasBundledAsset(context: Context, assetFileName: String = DEFAULT_ASSET_MODEL_NAME): Boolean {
      return runCatching {
        context.assets.open(assetFileName).use { true }
      }.getOrDefault(false)
    }

    private fun copyAssetToCache(context: Context, assetFileName: String): File? {
      return runCatching {
        val target = File(File(context.cacheDir, "vision_assets").apply { mkdirs() }, assetFileName)
        if (target.exists() && target.length() > 0L) return@runCatching target
        context.assets.open(assetFileName).use { input ->
          target.outputStream().buffered(32 * 1024).use { output ->
            input.copyTo(output)
          }
        }
        target.takeIf { it.exists() && it.length() > 0L }
      }.getOrNull()
    }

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

/** No-op stub useful for unit tests when no local `assets/gender_model.onnx` is bundled. */
object UnavailableGenderModelEngine : GenderModelEngine {
  override val isModelAvailable: Boolean = false
  override suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float? = null
  override fun close() = Unit
}
