package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import org.jtransforms.fft.FloatFFT_1D

/**
 * High-precision STFT / iSTFT processor backed by JTransforms FloatFFT_1D.
 *
 * Supports non-power-of-two FFT sizes such as n_fft = 6144 and n_fft = 7680 (required by MDX-Net
 * Kim_Vocal_2.onnx) with PyTorch/Librosa-equivalent center=True reflect padding and periodic Hann
 * window COLA synthesis.
 */
class StftProcessor(
  val nFft: Int = 6144,
  val hopLength: Int = 1024,
) {
  init {
    require(nFft > 0 && nFft % 2 == 0) { "nFft must be a positive even integer, got $nFft" }
    require(hopLength > 0 && hopLength <= nFft) {
      "hopLength must be in 1..nFft, got $hopLength"
    }
  }

  val padLength: Int = nFft / 2
  val numBins: Int = nFft / 2 + 1

  private val fft = FloatFFT_1D(nFft.toLong())
  private val window: FloatArray = FloatArray(nFft) { n ->
    (0.5 * (1.0 - cos(2.0 * PI * n / nFft))).toFloat()
  }
  private val windowSquared: FloatArray = FloatArray(nFft) { i -> window[i] * window[i] }

  data class StftResult(
    val real: Array<FloatArray>,
    val imag: Array<FloatArray>,
  ) {
    val numFrames: Int
      get() = real.size

    val numBins: Int
      get() = if (real.isEmpty()) 0 else real[0].size
  }

  /**
   * Computes center=True reflect-padded STFT matching PyTorch `torch.stft(..., center=True)`.
   * Returns [numFrames][nFft/2 + 1] real and imaginary arrays.
   */
  fun stft(signal: FloatArray): StftResult {
    require(signal.isNotEmpty()) { "Input signal cannot be empty" }
    val padded = reflectPad(signal, padLength)
    val numFrames = 1 + (padded.size - nFft) / hopLength
    val real = Array(numFrames) { FloatArray(numBins) }
    val imag = Array(numFrames) { FloatArray(numBins) }
    val fftBuffer = FloatArray(nFft)

    for (frame in 0 until numFrames) {
      val start = frame * hopLength
      for (i in 0 until nFft) {
        fftBuffer[i] = padded[start + i] * window[i]
      }
      fft.realForward(fftBuffer)

      val rOut = real[frame]
      val iOut = imag[frame]
      // JTransforms even-length realForward packing:
      // [0] = Re(0), [1] = Re(n/2), [2k] = Re(k), [2k+1] = Im(k)
      rOut[0] = fftBuffer[0]
      iOut[0] = 0f
      val nyquist = nFft / 2
      rOut[nyquist] = fftBuffer[1]
      iOut[nyquist] = 0f
      for (k in 1 until nyquist) {
        rOut[k] = fftBuffer[2 * k]
        iOut[k] = fftBuffer[2 * k + 1]
      }
    }
    return StftResult(real = real, imag = imag)
  }

  /**
   * Computes Inverse STFT using Hann synthesis window + squared-window COLA overlap-add
   * normalization, stripping the center=True reflect padding.
   */
  fun istft(real: Array<FloatArray>, imag: Array<FloatArray>, outputLength: Int): FloatArray {
    val numFrames = real.size
    if (numFrames == 0 || outputLength <= 0) return FloatArray(outputLength.coerceAtLeast(0))

    val paddedLen = nFft + (numFrames - 1) * hopLength
    val accum = DoubleArray(paddedLen)
    val norm = DoubleArray(paddedLen)
    val fftBuffer = FloatArray(nFft)
    val nyquist = nFft / 2

    for (frame in 0 until numFrames) {
      val rIn = real[frame]
      val iIn = imag[frame]
      val availableBins = minOf(rIn.size, numBins)

      fftBuffer.fill(0f)
      if (availableBins > 0) {
        fftBuffer[0] = rIn[0]
      }
      if (availableBins > nyquist) {
        fftBuffer[1] = rIn[nyquist]
      }
      val maxK = minOf(nyquist - 1, availableBins - 1)
      for (k in 1..maxK) {
        fftBuffer[2 * k] = rIn[k]
        fftBuffer[2 * k + 1] = iIn[k]
      }

      fft.realInverse(fftBuffer, true)

      val start = frame * hopLength
      for (i in 0 until nFft) {
        val pos = start + i
        accum[pos] += (fftBuffer[i] * window[i]).toDouble()
        norm[pos] += windowSquared[i].toDouble()
      }
    }

    val output = FloatArray(outputLength)
    for (i in 0 until outputLength) {
      val pos = padLength + i
      if (pos < paddedLen && norm[pos] > 1e-8) {
        output[i] = (accum[pos] / norm[pos]).toFloat()
      }
    }
    return output
  }

  companion object {
    /**
     * Reflect-pads a 1D signal on both ends by [pad] samples (mirroring without repeating boundary
     * sample, equivalent to numpy.pad(..., mode="reflect") and torch.nn.functional.pad reflect).
     */
    fun reflectPad(signal: FloatArray, pad: Int): FloatArray {
      val n = signal.size
      if (n == 1) {
        return FloatArray(n + 2 * pad) { signal[0] }
      }
      val out = FloatArray(n + 2 * pad)
      val period = 2 * (n - 1)

      fun reflectIndex(rawIdx: Int): Int {
        var idx = rawIdx % period
        if (idx < 0) idx += period
        return if (idx < n) idx else period - idx
      }

      for (i in 0 until pad) {
        out[i] = signal[reflectIndex(pad - i)]
      }
      signal.copyInto(out, destinationOffset = pad)
      for (i in 0 until pad) {
        out[pad + n + i] = signal[reflectIndex(n - 2 - i)]
      }
      return out
    }

    /**
     * Smoothly blends the overlapping boundary region between [prevTail] and [nextHead] using a
     * complementary squared-cosine / Hann crossfade window (w_out + w_in == 1.0) to eliminate
     * clicks and pops between consecutive MDX-Net inference chunks.
     *
     * Both arrays are interleaved stereo float samples of length `overlapFrames * 2`.
     */
    fun hannCrossfadeStereo(
      prevTail: FloatArray,
      nextHead: FloatArray,
      overlapFrames: Int,
    ): FloatArray {
      val totalSamples = overlapFrames * 2
      require(prevTail.size >= totalSamples && nextHead.size >= totalSamples) {
        "Crossfade buffers must have at least $totalSamples interleaved stereo samples"
      }
      val out = FloatArray(totalSamples)
      if (overlapFrames <= 0) return out
      val denom = (overlapFrames - 1).coerceAtLeast(1).toDouble()
      for (frame in 0 until overlapFrames) {
        // Half-period raised cosine fade: fadeIn rises 0 -> 1, fadeOut = 1 - fadeIn falls 1 -> 0
        val fadeIn = (0.5 * (1.0 - cos(PI * frame / denom))).toFloat()
        val fadeOut = 1f - fadeIn
        val lIdx = frame * 2
        val rIdx = lIdx + 1
        out[lIdx] = prevTail[lIdx] * fadeOut + nextHead[lIdx] * fadeIn
        out[rIdx] = prevTail[rIdx] * fadeOut + nextHead[rIdx] * fadeIn
      }
      return out
    }
  }
}
