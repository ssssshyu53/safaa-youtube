package com.example

import com.example.audio.AudioDiskLruCache
import com.example.audio.ModelConfig
import com.example.audio.SeparationQuality
import com.example.audio.WavHeaderBuilder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualVocalWavDataSourceTest {

  @Test
  fun wavHeaderBuilder_createsValid44ByteStereo44100PcmHeader() {
    val durationMs = 120_000L // 2 minutes
    val expectedPcmBytes = (120_000L * 44100L / 1000L) * 4L // 21,168,000 bytes
    assertEquals(expectedPcmBytes, WavHeaderBuilder.durationMsToPcmBytes(durationMs))
    assertEquals(44L + expectedPcmBytes, WavHeaderBuilder.totalVirtualWavSize(durationMs))

    val header = WavHeaderBuilder.buildHeader(expectedPcmBytes)
    assertEquals(44, header.size)

    val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
    assertEquals((expectedPcmBytes + 36L).toInt(), bb.getInt(4))
    assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
    assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
    assertEquals(16, bb.getInt(16)) // PCM subchunk1 size
    assertEquals(1.toShort(), bb.getShort(20)) // AudioFormat = PCM
    assertEquals(2.toShort(), bb.getShort(22)) // Stereo
    assertEquals(44100, bb.getInt(24)) // SampleRate
    assertEquals(176400, bb.getInt(28)) // ByteRate = 44100 * 2 * 2
    assertEquals(4.toShort(), bb.getShort(32)) // BlockAlign
    assertEquals(16.toShort(), bb.getShort(34)) // BitsPerSample
    assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
    assertEquals(expectedPcmBytes.toInt(), bb.getInt(40))
  }

  @Test
  fun wavBytePositionToChunk_mapsSeekOffsetsAcrossChunkBoundariesAccurately() {
    val config = ModelConfig(dimT = 256, hopLength = 1024, sampleRate = 44100)
    val chunkPcmBytes = config.chunkPcmBytes // (255 * 1024) * 4 = 1,044,480 bytes

    // First PCM byte right after 44-byte WAV header
    val first = WavHeaderBuilder.wavBytePositionToChunk(44L, chunkPcmBytes)
    assertEquals(0, first.chunkIndex)
    assertEquals(0, first.offsetInChunk)

    // Last byte of chunk 0
    val endOfChunk0 = WavHeaderBuilder.wavBytePositionToChunk(44L + chunkPcmBytes - 1L, chunkPcmBytes)
    assertEquals(0, endOfChunk0.chunkIndex)
    assertEquals(chunkPcmBytes - 1, endOfChunk0.offsetInChunk)

    // Exact start of chunk 3 + 512 byte offset
    val seekInChunk3 = WavHeaderBuilder.wavBytePositionToChunk(
      wavBytePosition = 44L + (3L * chunkPcmBytes) + 512L,
      chunkPcmBytes = chunkPcmBytes,
    )
    assertEquals(3, seekInChunk3.chunkIndex)
    assertEquals(512, seekInChunk3.offsetInChunk)

    // Timestamp -> chunk index -> start microsecond consistency
    val chunkIdx = WavHeaderBuilder.positionMsToChunkIndex(15_000L, config.chunkSamples)
    assertEquals(2, chunkIdx) // 15s / ~5.92s = chunk index 2
    val startUs = WavHeaderBuilder.chunkIndexToStartUs(chunkIdx, config.chunkSamples)
    assertTrue(startUs in 11_000_000L..12_500_000L)
  }

  @Test
  fun diskLruCache_evictsOldestChunksWhenExceedingCeiling() {
    val tmpDir: File = createTempDirectory("safaa_lru_test").toFile()
    try {
      // Limit cache to 2500 bytes, insert 3 chunks of 1000 bytes each
      val cache = AudioDiskLruCache(cacheDir = tmpDir, maxBytes = 2500L)
      val k0 = cache.keyFor("vid1", SeparationQuality.HIGH_OVERLAP, 0)
      val k1 = cache.keyFor("vid1", SeparationQuality.HIGH_OVERLAP, 1)
      val k2 = cache.keyFor("vid1", SeparationQuality.HIGH_OVERLAP, 2)

      cache.put(k0, ByteArray(1000) { 1 })
      Thread.sleep(15)
      cache.put(k1, ByteArray(1000) { 2 })
      Thread.sleep(15)
      cache.put(k2, ByteArray(1000) { 3 })

      assertTrue("Total cache size must stay <= 2500 bytes", cache.totalSizeBytes() <= 2500L)
      assertNull("Oldest entry k0 should be evicted", cache.get(k0))
      assertNotNull("Recent entry k1 should remain", cache.get(k1))
      assertNotNull("Newest entry k2 should remain", cache.get(k2))

      cache.clear()
      assertEquals(0L, cache.totalSizeBytes())
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun separationQuality_ultraFastUsesLowOverlapAndSinglePassStep() {
    val config = ModelConfig(dimT = 256, hopLength = 1024, sampleRate = 44100)
    val ultra = SeparationQuality.ULTRA_FAST
    assertEquals(SeparationQuality.ULTRA_FAST, SeparationQuality.fromId(null))
    assertEquals(SeparationQuality.ULTRA_FAST, SeparationQuality.fromId("ultra_fast"))
    assertTrue(ultra.monoFastStft)
    assertTrue(ultra.overlapRatio in 0.08f..0.15f)
    assertEquals(1, ultra.lookAheadChunks)

    val overlap = ultra.overlapSamplesForChunk(config.chunkSamples)
    val step = ultra.stepSamplesForChunk(config.chunkSamples)
    assertEquals(config.chunkSamples, overlap + step)
    assertTrue("Step must be >= 85% of chunk for single-pass speed", step >= (config.chunkSamples * 0.85f).toInt())
  }
}
