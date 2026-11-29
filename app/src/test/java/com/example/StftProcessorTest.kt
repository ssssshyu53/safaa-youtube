package com.example

import com.example.audio.ModelConfig
import com.example.audio.StftProcessor
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StftProcessorTest {

  @Serializable
  private data class BinCheck(val bin: Int, val real: Float, val imag: Float)

  @Serializable
  private data class FrameCheck(val frame: Int, val bins: List<BinCheck>)

  @Serializable
  private data class StftReferenceJson(
    @SerialName("n_fft") val nFft: Int,
    @SerialName("hop_length") val hopLength: Int,
    @SerialName("sample_rate") val sampleRate: Int,
    @SerialName("signal_length") val signalLength: Int,
    @SerialName("num_frames") val numFrames: Int,
    @SerialName("num_bins") val numBins: Int,
    @SerialName("frame_bin_checks") val frameBinChecks: List<FrameCheck>,
  )

  private fun locateAssetsDir(): File {
    val candidates = listOf(
      File("src/main/assets"),
      File("app/src/main/assets"),
    )
    return candidates.firstOrNull { it.exists() } ?: candidates.first()
  }

  @Test
  fun stft_istft_roundTrip_withNonPowerOfTwo6144_hasErrorBelow1e3() {
    val nFft = 6144
    val hopLength = 1024
    val sampleRate = 44100
    val signalLength = hopLength * 16 // 16,384 samples (~0.37s)

    val original = FloatArray(signalLength) { i ->
      val t = i.toDouble() / sampleRate.toDouble()
      (0.50 * sin(2.0 * PI * 440.0 * t) +
        0.30 * cos(2.0 * PI * 1320.0 * t) +
        0.15 * sin(2.0 * PI * 3200.0 * t)).toFloat()
    }

    val processor = StftProcessor(nFft = nFft, hopLength = hopLength)
    val stft = processor.stft(original)
    val reconstructed = processor.istft(stft.real, stft.imag, original.size)

    assertEquals(original.size, reconstructed.size)
    assertEquals(nFft / 2 + 1, stft.numBins)

    var maxAbsError = 0f
    var sumSqErr = 0.0
    for (i in original.indices) {
      val err = abs(original[i] - reconstructed[i])
      if (err > maxAbsError) maxAbsError = err
      sumSqErr += (err * err).toDouble()
    }
    val rmsError = sqrt(sumSqErr / original.size)

    assertTrue(
      "Expected max reconstruction error < 1e-3, got $maxAbsError",
      maxAbsError < 1e-3f,
    )
    assertTrue(
      "Expected RMS reconstruction error < 1e-4, got $rmsError",
      rmsError < 1e-4,
    )
  }

  @Test
  fun modelConfig_dimensions_matchMdxNetChunkAndStftGeometry() {
    val configFile = File(locateAssetsDir(), ModelConfig.CONFIG_ASSET_NAME)
    assertTrue("Expected model_config.json to exist at ${configFile.absolutePath}", configFile.exists())

    val config = ModelConfig.fromJson(configFile.readText())
    assertTrue("dimF must be positive", config.dimF > 0)
    assertTrue("dimT must be >= 2", config.dimT >= 2)
    assertTrue("nFft must be even", config.nFft % 2 == 0)
    assertEquals(44100, config.sampleRate)
    assertEquals(1024, config.hopLength)
    assertTrue("nFft/2 + 1 must cover dimF", (config.nFft / 2 + 1) >= config.dimF)

    // Verify exact frame count matches dim_t for a chunk of length (dim_t - 1) * hop_length
    val expectedPaddedLen = config.chunkSamples + config.nFft
    val computedFrames = 1 + (expectedPaddedLen - config.nFft) / config.hopLength
    assertEquals(config.dimT, computedFrames)
  }

  @Test
  fun stft_matchesPythonReference_whenGeneratedByCi() {
    val refFile = File(locateAssetsDir(), "test_stft_reference.json")
    if (!refFile.exists()) {
      // Reference is generated in Stage 1 of CI by scripts/prepare_model.py
      return
    }
    val json = Json { ignoreUnknownKeys = true }
    val ref = json.decodeFromString<StftReferenceJson>(refFile.readText())

    val signal = FloatArray(ref.signalLength) { i ->
      val t = i.toDouble() / ref.sampleRate.toDouble()
      (0.5 * sin(2.0 * PI * 440.0 * t) +
        0.3 * cos(2.0 * PI * 1320.0 * t) +
        0.15 * sin(2.0 * PI * 2750.0 * t)).toFloat()
    }

    val processor = StftProcessor(nFft = ref.nFft, hopLength = ref.hopLength)
    val result = processor.stft(signal)

    assertEquals(ref.numFrames, result.numFrames)
    assertEquals(ref.numBins, result.numBins)

    for (frameCheck in ref.frameBinChecks) {
      val f = frameCheck.frame
      for (binCheck in frameCheck.bins) {
        val k = binCheck.bin
        val realErr = abs(result.real[f][k] - binCheck.real)
        val imagErr = abs(result.imag[f][k] - binCheck.imag)
        assertTrue("STFT real parity mismatch at frame=$f bin=$k (err=$realErr)", realErr < 5e-3f)
        assertTrue("STFT imag parity mismatch at frame=$f bin=$k (err=$imagErr)", imagErr < 5e-3f)
      }
    }
  }

  @Test
  fun hannCrossfadeStereo_preservesConstantSignalWithoutClicks() {
    val overlapFrames = 22050 // 0.5s at 44.1kHz
    val signal = FloatArray(overlapFrames * 2) { idx ->
      if (idx % 2 == 0) 0.75f else -0.42f
    }

    val blended = StftProcessor.hannCrossfadeStereo(signal, signal, overlapFrames)
    assertEquals(signal.size, blended.size)

    for (i in signal.indices) {
      assertEquals("Crossfade of identical signals must be unity", signal[i], blended[i], 1e-5f)
    }

    // Also verify endpoints of fading from 0.0 -> 1.0 are strictly smooth
    val zeros = FloatArray(overlapFrames * 2) { 0f }
    val ones = FloatArray(overlapFrames * 2) { 1f }
    val ramp = StftProcessor.hannCrossfadeStereo(zeros, ones, overlapFrames)
    assertEquals(0f, ramp[0], 1e-5f)
    assertEquals(1f, ramp[ramp.size - 2], 1e-5f)
    assertEquals(0.5f, ramp[(overlapFrames / 2) * 2], 1e-3f)
  }
}
