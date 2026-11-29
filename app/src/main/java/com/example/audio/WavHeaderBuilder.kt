package com.example.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin builder for a virtual RIFF/WAVE 44-byte header (44.1kHz Stereo 16-bit PCM)
 * plus exact byte-range <-> chunk index math for frame-accurate ExoPlayer seeking.
 */
object WavHeaderBuilder {
  const val WAV_HEADER_SIZE = 44
  const val SAMPLE_RATE = 44100
  const val CHANNELS = 2
  const val BITS_PER_SAMPLE = 16
  const val BYTES_PER_SAMPLE_FRAME = CHANNELS * (BITS_PER_SAMPLE / 8) // 4 bytes
  const val BYTE_RATE = SAMPLE_RATE * BYTES_PER_SAMPLE_FRAME // 176,400 bytes/sec

  /** Computes exact total PCM payload size in bytes for a track duration in milliseconds. */
  fun durationMsToPcmBytes(durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val totalFrames = (durationMs * SAMPLE_RATE) / 1000L
    return totalFrames * BYTES_PER_SAMPLE_FRAME
  }

  /** Total virtual WAV file size (44-byte header + PCM payload). */
  fun totalVirtualWavSize(durationMs: Long): Long =
    WAV_HEADER_SIZE.toLong() + durationMsToPcmBytes(durationMs)

  /** Builds a standards-compliant 44-byte RIFF/WAVE PCM header (little-endian). */
  fun buildHeader(pcmDataSizeBytes: Long): ByteArray {
    // WAV RIFF 32-bit chunk size caps at 0xFFFFFFFF (over 6.7 hours at 44.1kHz stereo 16-bit)
    val clampedDataSize = pcmDataSizeBytes.coerceIn(0L, 0xFFFF_FFD2L)
    val riffChunkSize = clampedDataSize + 36L

    val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    // RIFF header
    buffer.put('R'.code.toByte())
    buffer.put('I'.code.toByte())
    buffer.put('F'.code.toByte())
    buffer.put('F'.code.toByte())
    buffer.putInt(riffChunkSize.toInt())
    buffer.put('W'.code.toByte())
    buffer.put('A'.code.toByte())
    buffer.put('V'.code.toByte())
    buffer.put('E'.code.toByte())

    // fmt subchunk
    buffer.put('f'.code.toByte())
    buffer.put('m'.code.toByte())
    buffer.put('t'.code.toByte())
    buffer.put(' '.code.toByte())
    buffer.putInt(16) // PCM fmt chunk size
    buffer.putShort(1) // AudioFormat = 1 (PCM)
    buffer.putShort(CHANNELS.toShort())
    buffer.putInt(SAMPLE_RATE)
    buffer.putInt(BYTE_RATE)
    buffer.putShort(BYTES_PER_SAMPLE_FRAME.toShort()) // BlockAlign
    buffer.putShort(BITS_PER_SAMPLE.toShort())

    // data subchunk
    buffer.put('d'.code.toByte())
    buffer.put('a'.code.toByte())
    buffer.put('t'.code.toByte())
    buffer.put('a'.code.toByte())
    buffer.putInt(clampedDataSize.toInt())

    return buffer.array()
  }

  data class ChunkBytePosition(
    val chunkIndex: Int,
    val offsetInChunk: Int,
  )

  /** Maps a virtual WAV byte position (must be >= 44) to its target chunk index and intra-chunk offset. */
  fun wavBytePositionToChunk(wavBytePosition: Long, chunkPcmBytes: Int): ChunkBytePosition {
    require(wavBytePosition >= WAV_HEADER_SIZE) {
      "Byte position $wavBytePosition lies within WAV header (< $WAV_HEADER_SIZE)"
    }
    require(chunkPcmBytes > 0) { "chunkPcmBytes must be positive" }
    val pcmOffset = wavBytePosition - WAV_HEADER_SIZE
    val chunkIndex = (pcmOffset / chunkPcmBytes).toInt()
    val offsetInChunk = (pcmOffset % chunkPcmBytes).toInt()
    return ChunkBytePosition(chunkIndex = chunkIndex, offsetInChunk = offsetInChunk)
  }

  /** Converts a playback timestamp in milliseconds to its MDX-Net chunk index. */
  fun positionMsToChunkIndex(positionMs: Long, chunkSamples: Int): Int {
    if (positionMs <= 0L) return 0
    val sampleIndex = (positionMs * SAMPLE_RATE) / 1000L
    return (sampleIndex / chunkSamples).toInt()
  }

  /** Converts a chunk index back to its exact start timestamp in microseconds (for MediaExtractor). */
  fun chunkIndexToStartUs(chunkIndex: Int, chunkSamples: Int): Long {
    val startSample = chunkIndex.toLong() * chunkSamples.toLong()
    return (startSample * 1_000_000L) / SAMPLE_RATE.toLong()
  }
}
