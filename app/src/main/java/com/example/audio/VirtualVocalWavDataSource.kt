package com.example.audio

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * Virtual Media3 DataSource that presents the live MDX-Net separated vocals as a seekable
 * 44.1kHz Stereo 16-bit PCM WAV stream (`safaa-vocal://<videoId>`).
 *
 * - Serves a synthetic 44-byte RIFF/WAVE header matching the exact video duration.
 * - Serves PCM bytes >= 44 on demand from [AudioChunkPipeline], returning immediately on Disk LRU
 *   Cache hit or suspending via CompletableDeferred so ExoPlayer naturally triggers Buffering
 *   while maintaining 100% Lip-Sync with the silent video track in MergingMediaSource.
 */
@OptIn(UnstableApi::class)
class VirtualVocalWavDataSource(
  private val pipeline: AudioChunkPipeline,
  private val durationMs: Long,
) : BaseDataSource(/* isNetwork = */ false) {

  private val totalPcmBytes: Long = WavHeaderBuilder.durationMsToPcmBytes(durationMs)
  private val totalVirtualBytes: Long = WavHeaderBuilder.WAV_HEADER_SIZE + totalPcmBytes
  private val wavHeader: ByteArray = WavHeaderBuilder.buildHeader(totalPcmBytes)

  private var currentUri: Uri? = null
  private var readPosition: Long = 0L
  private var bytesRemaining: Long = 0L
  private var isOpened: Boolean = false

  // Local read-through cache for the currently active chunk to avoid repeated map lookups per 8KB read
  private var cachedChunkIndex: Int = -1
  private var cachedChunkBytes: ByteArray? = null

  override fun open(dataSpec: DataSpec): Long {
    transferInitializing(dataSpec)
    currentUri = dataSpec.uri

    val requestedPosition = dataSpec.position
    if (requestedPosition < 0L || requestedPosition > totalVirtualBytes) {
      throw IOException("Seek position $requestedPosition out of virtual WAV bounds ($totalVirtualBytes)")
    }

    readPosition = requestedPosition
    val maxAvailable = totalVirtualBytes - requestedPosition
    bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
      min(dataSpec.length, maxAvailable)
    } else {
      maxAvailable
    }

    // Notify pipeline immediately when ExoPlayer seeks inside the PCM region
    if (readPosition >= WavHeaderBuilder.WAV_HEADER_SIZE && totalPcmBytes > 0L) {
      val target = WavHeaderBuilder.wavBytePositionToChunk(
        wavBytePosition = readPosition,
        chunkPcmBytes = pipeline.config.chunkPcmBytes,
      )
      pipeline.onSeekToChunk(target.chunkIndex)
    }

    isOpened = true
    transferStarted(dataSpec)
    return bytesRemaining
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (length == 0) return 0
    if (bytesRemaining <= 0L || readPosition >= totalVirtualBytes) {
      return C.RESULT_END_OF_INPUT
    }

    val toRead = min(length.toLong(), bytesRemaining).toInt()
    var bytesCopied = 0

    while (bytesCopied < toRead && readPosition < totalVirtualBytes) {
      if (readPosition < WavHeaderBuilder.WAV_HEADER_SIZE) {
        val headerOffset = readPosition.toInt()
        val headerCopy = min(toRead - bytesCopied, WavHeaderBuilder.WAV_HEADER_SIZE - headerOffset)
        wavHeader.copyInto(
          destination = buffer,
          destinationOffset = offset + bytesCopied,
          startIndex = headerOffset,
          endIndex = headerOffset + headerCopy,
        )
        readPosition += headerCopy
        bytesRemaining -= headerCopy
        bytesCopied += headerCopy
      } else {
        val chunkPcmBytes = pipeline.config.chunkPcmBytes
        val chunkPos = WavHeaderBuilder.wavBytePositionToChunk(readPosition, chunkPcmBytes)
        val chunkData = loadChunkBlocking(chunkPos.chunkIndex)
        if (chunkData.isEmpty() || chunkPos.offsetInChunk >= chunkData.size) {
          // End of available audio payload
          break
        }
        val availableInChunk = chunkData.size - chunkPos.offsetInChunk
        val copyLen = min(toRead - bytesCopied, availableInChunk)
        chunkData.copyInto(
          destination = buffer,
          destinationOffset = offset + bytesCopied,
          startIndex = chunkPos.offsetInChunk,
          endIndex = chunkPos.offsetInChunk + copyLen,
        )
        readPosition += copyLen
        bytesRemaining -= copyLen
        bytesCopied += copyLen
      }
    }

    if (bytesCopied > 0) {
      bytesTransferred(bytesCopied)
      return bytesCopied
    }
    return C.RESULT_END_OF_INPUT
  }

  private fun loadChunkBlocking(chunkIndex: Int): ByteArray {
    if (chunkIndex == cachedChunkIndex) {
      cachedChunkBytes?.let { return it }
    }
    val data = try {
      runBlocking {
        pipeline.awaitChunkPcmBytes(chunkIndex)
      }
    } catch (ce: CancellationException) {
      throw InterruptedIOException("Virtual vocal chunk $chunkIndex cancelled")
    } catch (ie: InterruptedException) {
      Thread.currentThread().interrupt()
      throw InterruptedIOException("Virtual vocal chunk $chunkIndex interrupted")
    }
    cachedChunkIndex = chunkIndex
    cachedChunkBytes = data
    return data
  }

  override fun getUri(): Uri? = currentUri

  override fun close() {
    currentUri = null
    cachedChunkIndex = -1
    cachedChunkBytes = null
    if (isOpened) {
      isOpened = false
      transferEnded()
    }
  }

  class Factory(
    private val pipeline: AudioChunkPipeline,
    private val durationMs: Long,
  ) : DataSource.Factory {
    override fun createDataSource(): DataSource =
      VirtualVocalWavDataSource(pipeline = pipeline, durationMs = durationMs)
  }

  companion object {
    fun buildUri(videoId: String): Uri = Uri.parse("safaa-vocal://$videoId.wav")
  }
}
