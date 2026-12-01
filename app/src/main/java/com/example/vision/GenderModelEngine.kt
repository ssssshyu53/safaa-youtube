package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import kotlin.math.exp

/**
 * Clean abstraction for an optional future on-device gender classifier.
 *
 * Contract:
 * - Reads strictly from a local bundled asset (`assets/gender_model.onnx`).
 * - NEVER downloads unverified models over the network.
 * - NEVER fabricates guesses or fallback heuristics when the model file is absent — returns `null`.
 * - Zero unused native ONNX Runtime binaries are bundled in the APK until a verified model asset exists,
 *   keeping the APK lightweight and 100% 16KB page-size compliant on Android 15/16.
 */
interface GenderModelEngine {
  val isModelAvailable: Boolean
  suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float?
  fun close()
}

/**
 * Asset-only implementation of [GenderModelEngine].
 * When no verified `assets/gender_model.onnx` is bundled in the APK, [isModelAvailable] is `false`
 * and [predictFemaleProbability] deterministically returns `null`.
 */
class AssetOnnxGenderModelEngine(
  private val context: Context,
  private val assetFileName: String = DEFAULT_ASSET_MODEL_NAME,
) : GenderModelEngine {

  override val isModelAvailable: Boolean by lazy {
    hasBundledAsset(context, assetFileName)
  }

  override suspend fun predictFemaleProbability(faceBitmap: Bitmap): Float? {
    // No bundled ONNX model asset is shipped in this build; never guess or download remote files.
    return null
  }

  override fun close() = Unit

  companion object {
    const val DEFAULT_ASSET_MODEL_NAME = "gender_model.onnx"

    fun hasBundledAsset(context: Context, assetFileName: String = DEFAULT_ASSET_MODEL_NAME): Boolean {
      return runCatching {
        context.assets.open(assetFileName).use { true }
      }.getOrDefault(false)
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
