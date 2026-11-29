package com.example.audio

import kotlin.math.sqrt

/**
 * Real-Time On-Device Studio Spectral Vocal Isolator (STFT Mid-Side Wiener + Formant + Stationary
 * Accompaniment Suppressor).
 *
 * Uses the exact same JTransforms 6144-point Hann STFT/iSTFT pipeline as MDX-Net (`StftProcessor`)
 * to provide genuine, immediate vocal isolation / background music removal on-device whenever the
 * optional 64MB `kim_vocal_2.onnx` neural weights are not yet bundled in the APK.
 */
object SpectralVocalIsolator {

  private const val EPS = 1e-8f
  private const val STEREO_SUPPRESSION_ALPHA = 2.1f
  private const val STATIONARY_FLOOR_BETA = 0.72f
  private const val MIN_MASK_GAIN = 0.03f
  private const val OUTPUT_MAKEUP_GAIN = 1.15f

  /**
   * Isolates center human vocals and suppresses stereo/bass/percussive background music from an
   * interleaved Stereo float buffer (`sampleRate` Hz, normalized to `[-1f, 1f]`).
   */
  fun isolateVocalsStereo(
    stftProcessor: StftProcessor,
    interleavedStereo: FloatArray,
    sampleRate: Int = 44100,
  ): FloatArray {
    val inputFrames = interleavedStereo.size / 2
    if (inputFrames <= 0) return FloatArray(0)

    val leftIn = FloatArray(inputFrames)
    val rightIn = FloatArray(inputFrames)
    for (i in 0 until inputFrames) {
      leftIn[i] = interleavedStereo[i * 2]
      rightIn[i] = interleavedStereo[i * 2 + 1]
    }

    val leftStft = stftProcessor.stft(leftIn)
    val rightStft = stftProcessor.stft(rightIn)

    val numFrames = leftStft.numFrames
    val numBins = leftStft.numBins
    val freqPerBin = sampleRate.toFloat() / stftProcessor.nFft.toFloat()

    // Precompute smooth vocal formant frequency weighting curve
    val formantWeight = FloatArray(numBins) { bin ->
      computeVocalBandWeight(bin * freqPerBin)
    }

    val outReal = Array(numFrames) { FloatArray(numBins) }
    val outImag = Array(numFrames) { FloatArray(numBins) }
    val midMagPerBin = FloatArray(numFrames)

    // Process each frequency bin across all time frames in the chunk
    for (bin in 0 until numBins) {
      val bandWeight = formantWeight[bin]
      if (bandWeight <= 0.002f) {
        continue
      }

      // Pass 1: Compute Mid-Side Wiener center mask magnitudes to estimate stationary music floor
      for (t in 0 until numFrames) {
        val lr = leftStft.real[t][bin]
        val li = leftStft.imag[t][bin]
        val rr = rightStft.real[t][bin]
        val ri = rightStft.imag[t][bin]

        val mr = 0.5f * (lr + rr)
        val mi = 0.5f * (li + ri)
        val sr = 0.5f * (lr - rr)
        val si = 0.5f * (li - ri)

        val midPow = mr * mr + mi * mi
        val sidePow = sr * sr + si * si
        val wiener = ((midPow - STEREO_SUPPRESSION_ALPHA * sidePow) / (midPow + EPS)).coerceIn(0f, 1f)
        midMagPerBin[t] = sqrt(midPow) * wiener
      }

      // Estimate stationary accompaniment floor (25th percentile across the chunk window)
      val stationaryFloor = if (numFrames >= 8) {
        estimatePercentile(midMagPerBin, numFrames, 0.25f)
      } else {
        0f
      }

      // Pass 2: Apply combined Mid-Side Wiener + Stationary Suppression + Vocal Formant mask
      for (t in 0 until numFrames) {
        val lr = leftStft.real[t][bin]
        val li = leftStft.imag[t][bin]
        val rr = rightStft.real[t][bin]
        val ri = rightStft.imag[t][bin]

        val mr = 0.5f * (lr + rr)
        val mi = 0.5f * (li + ri)
        val sr = 0.5f * (lr - rr)
        val si = 0.5f * (li - ri)

        val midPow = mr * mr + mi * mi
        val sidePow = sr * sr + si * si

        // Wiener center-channel extraction: strips wide stereo music cleanly
        val centerMask = ((midPow - STEREO_SUPPRESSION_ALPHA * sidePow) / (midPow + EPS))
          .coerceIn(0f, 1f)

        // Soft spectral subtraction against stationary drones/chords
        val centerMag = sqrt(midPow) * centerMask
        val speechMask = if (stationaryFloor > EPS && centerMag > EPS) {
          val excess = (centerMag - STATIONARY_FLOOR_BETA * stationaryFloor).coerceAtLeast(0f)
          (excess / (centerMag + EPS)).coerceIn(MIN_MASK_GAIN, 1f)
        } else {
          1f
        }

        val totalGain = (centerMask * speechMask * bandWeight * OUTPUT_MAKEUP_GAIN)
          .coerceIn(0f, 1.35f)
        outReal[t][bin] = mr * totalGain
        outImag[t][bin] = mi * totalGain
      }
    }

    val vocalsMono = stftProcessor.istft(outReal, outImag, inputFrames)
    val result = FloatArray(inputFrames * 2)
    for (i in 0 until inputFrames) {
      val s = vocalsMono[i]
      val safe = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
      result[i * 2] = safe
      result[i * 2 + 1] = safe
    }
    return result
  }

  /**
   * Smooth vocal frequency weighting:
   * - Attenuates sub-bass / kick drums (< 100 Hz)
   * - Preserves full human vocal fundamentals & formants (130 Hz – 4,800 Hz)
   * - Gently preserves consonant clarity (4,800 Hz – 7,500 Hz)
   * - Smoothly rolls off high-frequency cymbals / hi-hats (> 7,500 Hz)
   */
  internal fun computeVocalBandWeight(freqHz: Float): Float {
    return when {
      freqHz < 85f -> 0.01f
      freqHz < 140f -> {
        val t = (freqHz - 85f) / (140f - 85f)
        0.01f + 0.99f * t * t
      }
      freqHz <= 4800f -> 1.0f
      freqHz <= 7600f -> {
        val t = (freqHz - 4800f) / (7600f - 4800f)
        1.0f - 0.55f * t
      }
      freqHz <= 10000f -> {
        val t = (freqHz - 7600f) / (10000f - 7600f)
        0.45f * (1f - t) * (1f - t)
      }
      else -> 0.0f
    }
  }

  private fun estimatePercentile(values: FloatArray, count: Int, percentile: Float): Float {
    val copy = values.copyOf(count)
    copy.sort()
    val idx = ((count - 1) * percentile).toInt().coerceIn(0, count - 1)
    return copy[idx]
  }
}
