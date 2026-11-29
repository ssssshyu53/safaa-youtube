package com.example.audio

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class QualityGateReport(
  val status: String = "pending",
  @SerialName("cosine_similarity") val cosineSimilarity: Double = 1.0,
  @SerialName("max_abs_error") val maxAbsError: Double = 0.0,
  @SerialName("has_nan_or_inf") val hasNanOrInf: Boolean = false,
)

@Serializable
data class ModelConfig(
  @SerialName("model_name") val modelName: String = "Kim_Vocal_2",
  @SerialName("asset_file") val assetFile: String = "kim_vocal_2.onnx",
  val precision: String = "FP16",
  @SerialName("model_size_bytes") val modelSizeBytes: Long = 0L,
  @SerialName("input_name") val inputName: String = "input",
  @SerialName("output_name") val outputName: String = "output",
  @SerialName("dim_c") val dimC: Int = 4,
  @SerialName("dim_f") val dimF: Int = 3072,
  @SerialName("dim_t") val dimT: Int = 256,
  @SerialName("n_fft") val nFft: Int = 6144,
  @SerialName("hop_length") val hopLength: Int = 1024,
  @SerialName("sample_rate") val sampleRate: Int = 44100,
  val compensate: Float = 1.035f,
  val channels: Int = 2,
  @SerialName("primary_stem") val primaryStem: String = "Vocals",
  @SerialName("quality_gate") val qualityGate: QualityGateReport = QualityGateReport(),
) {
  /** Number of stereo audio frames per MDX-Net inference chunk: (dim_t - 1) * hop_length (~5.94s). */
  val chunkSamples: Int
    get() = (dimT - 1) * hopLength

  /** Bytes of interleaved 16-bit Stereo PCM per chunk. */
  val chunkPcmBytes: Int
    get() = chunkSamples * channels * 2

  /** Approximate duration of a single processing chunk in seconds. */
  val chunkDurationSeconds: Double
    get() = chunkSamples.toDouble() / sampleRate.toDouble()

  companion object {
    const val CONFIG_ASSET_NAME = "model_config.json"

    private val json = Json { ignoreUnknownKeys = true }

    fun fromJson(rawJson: String): ModelConfig = json.decodeFromString(rawJson)

    fun loadFromAssets(context: Context): ModelConfig {
      return runCatching {
        context.assets.open(CONFIG_ASSET_NAME).bufferedReader().use { reader ->
          fromJson(reader.readText())
        }
      }.getOrElse { ModelConfig() }
    }
  }
}

enum class SeparationQuality(val overlapSeconds: Float, val id: String) {
  HIGH_OVERLAP(overlapSeconds = 0.5f, id = "high_overlap"),
  ECO_FAST(overlapSeconds = 0.25f, id = "eco_fast");

  fun overlapSamples(sampleRate: Int = 44100): Int = (overlapSeconds * sampleRate).toInt()

  companion object {
    fun fromId(id: String?): SeparationQuality =
      entries.firstOrNull { it.id == id } ?: HIGH_OVERLAP
  }
}
