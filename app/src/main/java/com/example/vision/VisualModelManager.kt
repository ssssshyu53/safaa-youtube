package com.example.vision

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.data.OkHttpDownloader
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface VisualModelState {
  data object NotDownloaded : VisualModelState
  data class Downloading(val progressPercent: Int) : VisualModelState
  data object Ready : VisualModelState
  data class FallbackMode(val reason: String) : VisualModelState
}

/**
 * Manages the lightweight on-device ONNX gender classifier (`gender_classifier.onnx`) without
 * bloating the APK or breaking CI builds:
 * 1. Reads from `assets/gender_classifier.onnx` if bundled in the APK.
 * 2. Otherwise downloads it once in the background into `context.filesDir/models/gender_classifier.onnx`
 *    with progress updates (`VisualModelState.Downloading`).
 * 3. Runs thread-safe ONNX Runtime inference on cropped `224x224` face bitmaps (`Dispatchers.Default`)
 *    supporting both NCHW (`[1,3,224,224]`) and NHWC (`[1,224,224,3]`) models.
 */
class VisualModelManager(
  private val context: Context,
  private val httpClient: OkHttpClient = OkHttpDownloader.getInstance().client,
) {
  private val modelsDir: File
    get() = File(context.filesDir, "models").apply { mkdirs() }

  private val modelFile: File
    get() = File(modelsDir, MODEL_FILE_NAME)

  private val _state = MutableStateFlow<VisualModelState>(
    if (modelFile.exists() && modelFile.length() > MIN_VALID_MODEL_BYTES) {
      VisualModelState.Ready
    } else {
      VisualModelState.NotDownloaded
    }
  )
  val state: StateFlow<VisualModelState> = _state.asStateFlow()

  private val initMutex = Mutex()
  private val inferenceLock = Any()

  @Volatile
  private var ortEnv: OrtEnvironment? = null

  @Volatile
  private var ortSession: OrtSession? = null

  @Volatile
  private var inputName: String = "input"

  @Volatile
  private var inputIsNhwc: Boolean = false

  @Volatile
  private var inputWidth: Int = 224

  @Volatile
  private var inputHeight: Int = 224

  fun isModelReady(): Boolean = ortSession != null || (modelFile.exists() && modelFile.length() > MIN_VALID_MODEL_BYTES)

  /**
   * Ensures the on-device ONNX gender classifier is available (checking assets first, then local
   * `filesDir/models`, then downloading once over HTTPS if needed).
   */
  suspend fun ensureModelLoaded(forceRetryDownload: Boolean = false): Boolean = withContext(Dispatchers.IO) {
    if (ortSession != null) {
      _state.value = VisualModelState.Ready
      return@withContext true
    }

    initMutex.withLock {
      if (ortSession != null) {
        _state.value = VisualModelState.Ready
        return@withLock true
      }

      // 1. Copy from bundled assets if packaged
      if (!modelFile.exists() || modelFile.length() < MIN_VALID_MODEL_BYTES) {
        copyBundledAssetIfPresent()
      }

      // 2. Download once in background if missing
      if ((!modelFile.exists() || modelFile.length() < MIN_VALID_MODEL_BYTES) &&
        (_state.value !is VisualModelState.FallbackMode || forceRetryDownload)
      ) {
        val downloaded = downloadModelToFilesDir()
        if (!downloaded) {
          return@withLock false
        }
      }

      // 3. Load OrtSession on-device
      if (modelFile.exists() && modelFile.length() >= MIN_VALID_MODEL_BYTES) {
        val loaded = loadOrtSession(modelFile)
        if (loaded) {
          _state.value = VisualModelState.Ready
          return@withLock true
        }
      }

      _state.value = VisualModelState.FallbackMode("يعمل الحجب البصري بالوضع الاحتياطي المحلي (ML Kit)")
      false
    }
  }

  private fun copyBundledAssetIfPresent(): Boolean {
    return runCatching {
      context.assets.open(MODEL_FILE_NAME).use { input ->
        val tmp = File(modelsDir, "$MODEL_FILE_NAME.asset.tmp")
        tmp.outputStream().buffered(32 * 1024).use { output ->
          input.copyTo(output)
        }
        if (tmp.length() >= MIN_VALID_MODEL_BYTES) {
          if (modelFile.exists()) modelFile.delete()
          tmp.renameTo(modelFile)
        } else {
          tmp.delete()
          false
        }
      }
    }.getOrDefault(false)
  }

  private suspend fun downloadModelToFilesDir(): Boolean {
    val tmpFile = File(modelsDir, "$MODEL_FILE_NAME.download.tmp")
    for (url in MODEL_DOWNLOAD_URLS) {
      try {
        _state.value = VisualModelState.Downloading(1)
        val req = Request.Builder()
          .url(url)
          .get()
          .header("User-Agent", OkHttpDownloader.USER_AGENT)
          .build()

        val success = httpClient.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return@use false
          val body = resp.body ?: return@use false
          val total = body.contentLength()
          if (total > MAX_MODEL_BYTES) return@use false

          var downloaded = 0L
          var lastPct = 1
          val buffer = ByteArray(16 * 1024)
          body.byteStream().use { input ->
            tmpFile.outputStream().buffered(32 * 1024).use { output ->
              while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read == -1) break
                downloaded += read
                if (downloaded > MAX_MODEL_BYTES) return@use false
                output.write(buffer, 0, read)
                if (total > 0L) {
                  val pct = ((downloaded * 100L) / total).toInt().coerceIn(1, 99)
                  if (pct - lastPct >= 3 || pct == 99) {
                    lastPct = pct
                    _state.value = VisualModelState.Downloading(pct)
                  }
                }
              }
            }
          }
          downloaded >= MIN_VALID_MODEL_BYTES
        }

        if (success && tmpFile.exists()) {
          if (modelFile.exists()) modelFile.delete()
          if (tmpFile.renameTo(modelFile)) {
            _state.value = VisualModelState.Downloading(100)
            return true
          }
        }
      } catch (ce: CancellationException) {
        runCatching { tmpFile.delete() }
        throw ce
      } catch (t: Throwable) {
        Log.w(TAG, "Model download attempt failed for $url: ${t.message}")
      } finally {
        if (tmpFile.exists()) runCatching { tmpFile.delete() }
      }
    }

    _state.value = VisualModelState.FallbackMode("تعذّر تنزيل نموذج التصنيف — يعمل الحجب بالوضع الاحتياطي")
    return false
  }

  private fun loadOrtSession(file: File): Boolean {
    return runCatching {
      val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
      val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(2)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
      }
      val session = env.createSession(file.absolutePath, opts)
      val firstInput: Map.Entry<String, NodeInfo>? = session.inputInfo.entries.firstOrNull()
      if (firstInput != null) {
        inputName = firstInput.key
        val tensorInfo = firstInput.value.info as? TensorInfo
        val shape = tensorInfo?.shape
        if (shape != null && shape.size == 4) {
          // Detect NHWC [1, H, W, 3] vs NCHW [1, 3, H, W]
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
      true
    }.onFailure { err ->
      Log.w(TAG, "Failed to initialize ONNX gender session: ${err.message}")
      runCatching { file.delete() }
    }.getOrDefault(false)
  }

  /**
   * Classifies a cropped face bitmap and returns the female probability in `[0f, 1f]`, or `null`
   * if the ONNX model is not loaded yet.
   *
   * `gender_googlenet.onnx` expects BGR mean-subtracted (`[104, 117, 123]`) NCHW `[1,3,224,224]`
   * and outputs 2 logits `[male, female]`.
   */
  fun classifyFemaleProbability(faceCrop: Bitmap): Float? {
    val session = ortSession ?: return null
    val env = ortEnv ?: return null

    val scaled = if (faceCrop.width == inputWidth && faceCrop.height == inputHeight) {
      faceCrop
    } else {
      Bitmap.createScaledBitmap(faceCrop, inputWidth, inputHeight, true)
    }

    return try {
      val pixels = IntArray(inputWidth * inputHeight)
      scaled.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

      val floatArray = FloatArray(3 * inputWidth * inputHeight)
      val planeSize = inputWidth * inputHeight

      if (inputIsNhwc) {
        var idx = 0
        for (p in pixels) {
          floatArray[idx++] = (((p shr 16) and 0xFF) / 255f)
          floatArray[idx++] = (((p shr 8) and 0xFF) / 255f)
          floatArray[idx++] = ((p and 0xFF) / 255f)
        }
      } else {
        // NCHW BGR mean subtraction matching ONNX Model Zoo gender_googlenet
        for (i in pixels.indices) {
          val p = pixels[i]
          val r = ((p shr 16) and 0xFF).toFloat()
          val g = ((p shr 8) and 0xFF).toFloat()
          val b = (p and 0xFF).toFloat()
          floatArray[i] = b - 104f
          floatArray[planeSize + i] = g - 117f
          floatArray[(2 * planeSize) + i] = r - 123f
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
              is Array<*> -> (rawOut.firstOrNull() as? FloatArray)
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
      Log.w(TAG, "ONNX gender inference error: ${t.message}")
      null
    } finally {
      if (scaled !== faceCrop && !scaled.isRecycled) {
        scaled.recycle()
      }
    }
  }

  companion object {
    private const val TAG = "VisualModelManager"
    const val MODEL_FILE_NAME = "gender_classifier.onnx"
    private const val MIN_VALID_MODEL_BYTES = 500_000L
    private const val MAX_MODEL_BYTES = 40L * 1024L * 1024L

    // Official ONNX Model Zoo lightweight GoogLeNet gender classifier (~23 MB)
    private val MODEL_DOWNLOAD_URLS = listOf(
      "https://github.com/onnx/models/raw/main/validated/vision/body_analysis/age_gender/models/gender_googlenet.onnx",
      "https://huggingface.co/onnxmodelzoo/gender_googlenet/resolve/main/gender_googlenet.onnx",
    )

    fun softmaxFemaleProbability(maleLogit: Float, femaleLogit: Float): Float {
      // If model already outputs probabilities in [0, 1] summing ~1, respect them directly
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
