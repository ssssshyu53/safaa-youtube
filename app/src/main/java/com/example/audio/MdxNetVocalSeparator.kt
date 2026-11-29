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
  var isModelBundled: Boolean = checkModelAssetExists()
    private set

  @Volatile
  var activeExecutionProvider: String = if (isModelBundled) "جاهز (MDX-Net)" else "العزل الطيفي الفوري (STFT DSP)"
    private set

  val activeModeLabel: String
    get() = if (isModelBundled) config.precision else "STFT DSP"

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
   * Lazily initializes ONNX Runtime session when `kim_vocal_2.onnx` is bundled; otherwise activates
   * the built-in real-time JTransforms STFT Spectral Vocal Isolator immediately.
   *
   * Prioritizes XNNPACK on ARM64 big cores (max 4 threads, SEQUENTIAL execution, ALL_OPT) and
   * passes the extracted `filesDir` file path directly to `createSession` (zero ByteArray copy).
   */
  fun ensureInitialized(): Boolean {
    synchronized(lock) {
      if (ortSession != null) return true
      if (!isModelBundled) {
        activeExecutionProvider = "العزل الطيفي الفوري (STFT DSP)"
        return true
      }
      val env = OrtEnvironment.getEnvironment()
      ortEnv = env
      val modelFile = extractModelToCacheIfNeeded() ?: return false

      // Attempt 1: XNNPACK SIMD acceleration (fastest & most consistent across ARM64 mobile CPUs)
      ortSession = tryCreateSession(env, modelFile, enableXnnpack = true)
        ?.also { activeExecutionProvider = "XNNPACK (ARM NEON)" }
        // Attempt 2: Pure multi-threaded CPU fallback
        ?: tryCreateSession(env, modelFile, enableXnnpack = false)
          ?.also { activeExecutionProvider = "CPU (${recommendedMobileThreads()} خيوط)" }

      return ortSession != null
    }
  }

  private fun recommendedMobileThreads(): Int =
    (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

  private fun tryCreateSession(
    env: OrtEnvironment,
    modelFile: File,
    enableXnnpack: Boolean,
  ): OrtSession? {
    return try {
      OrtSession.SessionOptions().use { opts ->
        val threads = recommendedMobileThreads()
        opts.setIntraOpNumThreads(threads)
        opts.setInterOpNumThreads(1)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        if (enableXnnpack) {
          runCatching {
            opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
          }.onFailure {
            Log.w(TAG, "XNNPACK provider unavailable, falling back to CPU: ${it.message}")
          }
        }
        env.createSession(modelFile.absolutePath, opts)
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to create ORT session (xnnpack=$enableXnnpack): ${t.message}")
      null
    }
  }

  private fun extractModelToCacheIfNeeded(): File? {
    val targetDir = File(context.filesDir, "mdx_models").apply { mkdirs() }
    val targetFile = File(targetDir, "${config.modelName}_${config.precision}_${config.assetFile}")
    val sizeMatches = if (config.modelSizeBytes > 0L) {
      targetFile.length() == config.modelSizeBytes
    } else {
      targetFile.length() > 1_000_000L
    }
    if (targetFile.exists() && sizeMatches) {
      return targetFile
    }
    // Clean up obsolete precision files so internal storage never bloats
    targetDir.listFiles()?.forEach { existing ->
      if (existing.name != targetFile.name) {
        runCatching { existing.delete() }
      }
    }
    return runCatching {
      val tmp = File(targetDir, "${targetFile.name}.tmp")
      context.assets.open(config.assetFile).use { input ->
        tmp.outputStream().use { output ->
          input.copyTo(output, bufferSize = 256 * 1024)
        }
      }
      if (tmp.length() > 1024L) {
        if (targetFile.exists()) targetFile.delete()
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
   * When [monoFastMode] is true (Ultra-Fast Light Mode), computes a single Mono STFT & iSTFT
   * (cutting FFT/iFFT CPU time in half) while feeding the exact `[1, 4, dim_f, dim_t]` shape
   * expected by `Kim_Vocal_2.onnx`.
   */
  fun separateStereoChunk(
    interleavedStereo: FloatArray,
    monoFastMode: Boolean = false,
  ): FloatArray {
    val chunkSamples = config.chunkSamples
    val inputFrames = interleavedStereo.size / 2
    require(inputFrames > 0) { "Input audio chunk is empty" }

    // If Kim_Vocal_2.onnx is not bundled yet, run the real-time STFT Spectral Vocal Isolator
    val activeSession = synchronized(lock) {
      if (isModelBundled && ortSession == null) ensureInitialized()
      ortSession
    }
    if (activeSession == null) {
      activeExecutionProvider = "العزل الطيفي الفوري (STFT DSP)"
      return SpectralVocalIsolator.isolateVocalsStereo(
        stftProcessor = stftProcessor,
        interleavedStereo = interleavedStereo,
        sampleRate = config.sampleRate,
      )
    }

    val copyFrames = minOf(inputFrames, chunkSamples)
    val dimF = config.dimF
    val dimT = config.dimT
    val planeSize = dimF * dimT
    val inputTensorData = FloatArray(4 * planeSize)

    if (monoFastMode) {
      val monoIn = FloatArray(chunkSamples)
      for (i in 0 until copyFrames) {
        monoIn[i] = 0.5f * (interleavedStereo[i * 2] + interleavedStereo[i * 2 + 1])
      }
      val monoStft = stftProcessor.stft(monoIn)
      val availableFrames = minOf(dimT, monoStft.numFrames)
      val availableBins = minOf(dimF, monoStft.numBins)
      for (f in 0 until availableBins) {
        val rowOffset = f * dimT
        for (t in 0 until availableFrames) {
          val r = monoStft.real[t][f]
          val im = monoStft.imag[t][f]
          inputTensorData[rowOffset + t] = r
          inputTensorData[planeSize + rowOffset + t] = im
          inputTensorData[2 * planeSize + rowOffset + t] = r
          inputTensorData[3 * planeSize + rowOffset + t] = im
        }
      }
    } else {
      val leftIn = FloatArray(chunkSamples)
      val rightIn = FloatArray(chunkSamples)
      for (i in 0 until copyFrames) {
        leftIn[i] = interleavedStereo[i * 2]
        rightIn[i] = interleavedStereo[i * 2 + 1]
      }
      val leftStft = stftProcessor.stft(leftIn)
      val rightStft = stftProcessor.stft(rightIn)
      val availableFrames = minOf(dimT, leftStft.numFrames)
      val availableBins = minOf(dimF, leftStft.numBins)
      for (f in 0 until availableBins) {
        val rowOffset = f * dimT
        for (t in 0 until availableFrames) {
          inputTensorData[rowOffset + t] = leftStft.real[t][f]
          inputTensorData[planeSize + rowOffset + t] = leftStft.imag[t][f]
          inputTensorData[2 * planeSize + rowOffset + t] = rightStft.real[t][f]
          inputTensorData[3 * planeSize + rowOffset + t] = rightStft.imag[t][f]
        }
      }
    }

    val session = activeSession
    val env = ortEnv ?: OrtEnvironment.getEnvironment()
    val dimC = config.dimC.coerceAtLeast(4)
    val shape = longArrayOf(1L, dimC.toLong(), dimF.toLong(), dimT.toLong())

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

    check(outputData.size >= 4 * planeSize) {
      "Unexpected ONNX output tensor size ${outputData.size}, expected >= ${4 * planeSize}"
    }

    val totalBins = stftProcessor.numBins
    val availableBins = minOf(dimF, totalBins)
    val gain = config.compensate
    val result = FloatArray(inputFrames * 2)

    if (monoFastMode) {
      val outMonoReal = Array(dimT) { FloatArray(totalBins) }
      val outMonoImag = Array(dimT) { FloatArray(totalBins) }
      for (f in 0 until availableBins) {
        val rowOffset = f * dimT
        for (t in 0 until dimT) {
          val lr = outputData[rowOffset + t]
          val li = outputData[planeSize + rowOffset + t]
          val rr = outputData[2 * planeSize + rowOffset + t]
          val ri = outputData[3 * planeSize + rowOffset + t]
          val mr = 0.5f * ((if (lr.isFinite()) lr else 0f) + (if (rr.isFinite()) rr else 0f))
          val mi = 0.5f * ((if (li.isFinite()) li else 0f) + (if (ri.isFinite()) ri else 0f))
          outMonoReal[t][f] = mr
          outMonoImag[t][f] = mi
        }
      }
      val vocalsMono = stftProcessor.istft(outMonoReal, outMonoImag, chunkSamples)
      for (i in 0 until copyFrames) {
        val s = vocalsMono[i] * gain
        val clamped = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
        result[i * 2] = clamped
        result[i * 2 + 1] = clamped
      }
    } else {
      val outLeftReal = Array(dimT) { FloatArray(totalBins) }
      val outLeftImag = Array(dimT) { FloatArray(totalBins) }
      val outRightReal = Array(dimT) { FloatArray(totalBins) }
      val outRightImag = Array(dimT) { FloatArray(totalBins) }
      for (f in 0 until availableBins) {
        val rowOffset = f * dimT
        for (t in 0 until dimT) {
          val lr = outputData[rowOffset + t]
          val li = outputData[planeSize + rowOffset + t]
          val rr = outputData[2 * planeSize + rowOffset + t]
          val ri = outputData[3 * planeSize + rowOffset + t]
          outLeftReal[t][f] = if (lr.isFinite()) lr else 0f
          outLeftImag[t][f] = if (li.isFinite()) li else 0f
          outRightReal[t][f] = if (rr.isFinite()) rr else 0f
          outRightImag[t][f] = if (ri.isFinite()) ri else 0f
        }
      }
      val vocalsLeft = stftProcessor.istft(outLeftReal, outLeftImag, chunkSamples)
      val vocalsRight = stftProcessor.istft(outRightReal, outRightImag, chunkSamples)
      for (i in 0 until copyFrames) {
        val lSample = vocalsLeft[i] * gain
        val rSample = vocalsRight[i] * gain
        result[i * 2] = if (lSample.isFinite()) lSample.coerceIn(-1f, 1f) else 0f
        result[i * 2 + 1] = if (rSample.isFinite()) rSample.coerceIn(-1f, 1f) else 0f
      }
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
