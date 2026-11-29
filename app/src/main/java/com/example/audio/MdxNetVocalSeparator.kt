package com.example.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.util.Collections

/**
 * On-Device Studio Vocal Separation Engine powered by MDX-Net (`Kim_Vocal_2.onnx`).
 *
 * - Reads model dimensions, FFT config, and compensation dynamically from `assets/model_config.json`.
 * - Loads `assets/kim_vocal_2.onnx` into ONNX Runtime with XNNPACK and NNAPI delegates,
 *   falling back cleanly to multi-threaded CPU execution on unsupported hardware.
 * - Executes stereo 44.1kHz STFT -> [1, 4, dim_f, dim_t] tensor -> ONNX -> iSTFT -> compensate.
 */
class MdxNetVocalSeparator(
  private val context: Context,
  val config: ModelConfig = ModelConfig.loadFromAssets(context),
) : Closeable {

  private val stftProcessor = StftProcessor(nFft = config.nFft, hopLength = config.hopLength)
  private val lock = Any()

  private var ortEnv: OrtEnvironment? = null
  private var ortSession: OrtSession? = null

  @Volatile
  var activeExecutionProvider: String = "غير مهيّأ"
    private set

  @Volatile
  var isModelBundled: Boolean = checkModelAssetExists()
    private set

  private fun checkModelAssetExists(): Boolean {
    return runCatching {
      context.assets.openFd(config.assetFile).use { it.length > 1024L }
    }.getOrElse {
      runCatching {
        context.assets.open(config.assetFile).use { it.available() > 0 }
      }.getOrDefault(false)
    }
  }

  /**
   * Lazily initializes ONNX Runtime session using an extracted cache file to avoid copying large
   * byte arrays onto the JVM heap.
   */
  fun ensureInitialized(): Boolean {
    synchronized(lock) {
      if (ortSession != null) return true
      if (!isModelBundled) {
        activeExecutionProvider = "النموذج غير مضمّن"
        return false
      }
      val env = OrtEnvironment.getEnvironment()
      ortEnv = env
      val modelFile = extractModelToCacheIfNeeded() ?: return false

      // Attempt 1: XNNPACK + NNAPI hardware acceleration
      ortSession = tryCreateSession(env, modelFile, enableNnapi = true, enableXnnpack = true)
        ?.also { activeExecutionProvider = "NNAPI + XNNPACK" }
        // Attempt 2: XNNPACK SIMD acceleration (fastest & most consistent across ARM64 CPUs)
        ?: tryCreateSession(env, modelFile, enableNnapi = false, enableXnnpack = true)
          ?.also { activeExecutionProvider = "XNNPACK (ARM NEON)" }
        // Attempt 3: Pure multi-threaded CPU fallback
        ?: tryCreateSession(env, modelFile, enableNnapi = false, enableXnnpack = false)
          ?.also { activeExecutionProvider = "CPU متعدد الأنوية" }

      return ortSession != null
    }
  }

  private fun tryCreateSession(
    env: OrtEnvironment,
    modelFile: File,
    enableNnapi: Boolean,
    enableXnnpack: Boolean,
  ): OrtSession? {
    return try {
      val opts = OrtSession.SessionOptions().apply {
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        if (enableXnnpack) {
          runCatching {
            addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
          }.onFailure {
            Log.w(TAG, "XNNPACK provider unavailable: ${it.message}")
          }
        }
        if (enableNnapi) {
          runCatching {
            addNnapi()
          }.onFailure {
            Log.w(TAG, "NNAPI delegate unavailable, falling back: ${it.message}")
          }
        }
      }
      env.createSession(modelFile.absolutePath, opts)
    } catch (t: Throwable) {
      Log.w(
        TAG,
        "Failed to create ORT session (nnapi=$enableNnapi, xnnpack=$enableXnnpack): ${t.message}"
      )
      null
    }
  }

  private fun extractModelToCacheIfNeeded(): File? {
    val targetDir = File(context.filesDir, "mdx_models").apply { mkdirs() }
    val targetFile = File(targetDir, "${config.modelName}_${config.precision}_${config.assetFile}")
    if (targetFile.exists() && targetFile.length() > 1_000_000L) {
      return targetFile
    }
    return runCatching {
      val tmp = File(targetDir, "${targetFile.name}.tmp")
      context.assets.open(config.assetFile).use { input ->
        tmp.outputStream().use { output ->
          input.copyTo(output, bufferSize = 256 * 1024)
        }
      }
      if (tmp.length() > 1024L) {
        tmp.renameTo(targetFile)
        targetFile
      } else {
        tmp.delete()
        null
      }
    }.onFailure {
      Log.e(TAG, "Failed extracting ONNX model to local storage", it)
    }.getOrNull()
  }

  /**
   * Separates vocals from an interleaved Stereo 44.1kHz float buffer of length `chunkSamples * 2`
   * (values normalized to [-1f, 1f]).
   *
   * Returns interleaved Stereo float vocals of the exact same length.
   */
  fun separateStereoChunk(interleavedStereo: FloatArray): FloatArray {
    val chunkSamples = config.chunkSamples
    val inputFrames = interleavedStereo.size / 2
    require(inputFrames > 0) { "Input audio chunk is empty" }

    // De-interleave and pad/crop to exact model chunkSamples
    val leftIn = FloatArray(chunkSamples)
    val rightIn = FloatArray(chunkSamples)
    val copyFrames = minOf(inputFrames, chunkSamples)
    for (i in 0 until copyFrames) {
      leftIn[i] = interleavedStereo[i * 2]
      rightIn[i] = interleavedStereo[i * 2 + 1]
    }

    val leftStft = stftProcessor.stft(leftIn)
    val rightStft = stftProcessor.stft(rightIn)

    val dimF = config.dimF
    val dimT = config.dimT
    val planeSize = dimF * dimT
    val inputTensorData = FloatArray(4 * planeSize)

    val availableFrames = minOf(dimT, leftStft.numFrames)
    val availableBins = minOf(dimF, leftStft.numBins)

    // Pack [1, 4, dim_f, dim_t] -> channels: [0]=L_Real, [1]=L_Imag, [2]=R_Real, [3]=R_Imag
    for (f in 0 until availableBins) {
      val rowOffset = f * dimT
      for (t in 0 until availableFrames) {
        inputTensorData[rowOffset + t] = leftStft.real[t][f]
        inputTensorData[planeSize + rowOffset + t] = leftStft.imag[t][f]
        inputTensorData[2 * planeSize + rowOffset + t] = rightStft.real[t][f]
        inputTensorData[3 * planeSize + rowOffset + t] = rightStft.imag[t][f]
      }
    }

    val session = synchronized(lock) {
      if (ortSession == null) ensureInitialized()
      ortSession
    } ?: throw IllegalStateException("ONNX Runtime session unavailable (kim_vocal_2.onnx missing)")

    val env = ortEnv ?: OrtEnvironment.getEnvironment()
    val shape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())

    val outputData: FloatArray = synchronized(lock) {
      OnnxTensor.createTensor(env, FloatBuffer.wrap(inputTensorData), shape).use { tensor ->
        session.run(Collections.singletonMap(config.inputName, tensor)).use { results ->
          val outTensor = results.get(config.outputName).orElse(results[0]) as OnnxTensor
          val buf = outTensor.floatBuffer
          val arr = FloatArray(buf.remaining())
          buf.get(arr)
          arr
        }
      }
    }

    // Unpack [1, 4, dim_f, dim_t] back to [dim_t][n_fft/2 + 1] with zero-padded upper frequency bins
    val totalBins = stftProcessor.numBins
    val outLeftReal = Array(dimT) { FloatArray(totalBins) }
    val outLeftImag = Array(dimT) { FloatArray(totalBins) }
    val outRightReal = Array(dimT) { FloatArray(totalBins) }
    val outRightImag = Array(dimT) { FloatArray(totalBins) }

    for (f in 0 until availableBins) {
      val rowOffset = f * dimT
      for (t in 0 until dimT) {
        outLeftReal[t][f] = outputData[rowOffset + t]
        outLeftImag[t][f] = outputData[planeSize + rowOffset + t]
        outRightReal[t][f] = outputData[2 * planeSize + rowOffset + t]
        outRightImag[t][f] = outputData[3 * planeSize + rowOffset + t]
      }
    }

    val vocalsLeft = stftProcessor.istft(outLeftReal, outLeftImag, chunkSamples)
    val vocalsRight = stftProcessor.istft(outRightReal, outRightImag, chunkSamples)

    // Apply MDX-Net compensate multiplier and re-interleave to exact input length
    val gain = config.compensate
    val result = FloatArray(inputFrames * 2)
    for (i in 0 until copyFrames) {
      result[i * 2] = (vocalsLeft[i] * gain).coerceIn(-1f, 1f)
      result[i * 2 + 1] = (vocalsRight[i] * gain).coerceIn(-1f, 1f)
    }
    return result
  }

  override fun close() {
    synchronized(lock) {
      runCatching { ortSession?.close() }
      ortSession = null
    }
  }

  companion object {
    private const val TAG = "MdxNetVocalSeparator"

    fun floatStereoToPcm16(stereo: FloatArray): ByteArray {
      val out = ByteArray(stereo.size * 2)
      for (i in stereo.indices) {
        val sample = (stereo[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
        out[i * 2] = (sample and 0xFF).toByte()
        out[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
      }
      return out
    }

    fun pcm16ToFloatStereo(pcm: ByteArray): FloatArray {
      val count = pcm.size / 2
      val out = FloatArray(count)
      for (i in 0 until count) {
        val lo = pcm[i * 2].toInt() and 0xFF
        val hi = pcm[i * 2 + 1].toInt()
        val sample = (hi shl 8) or lo
        out[i] = (sample / 32768f).coerceIn(-1f, 1f)
      }
      return out
    }
  }
}
