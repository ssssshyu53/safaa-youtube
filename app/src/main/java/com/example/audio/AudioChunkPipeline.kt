package com.example.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.Closeable
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext

enum class EnginePhase {
  IDLE,
  PREPARING_MODEL,
  PREPARING_FIRST_CHUNK,
  PROCESSING,
  BUFFERED_READY,
  PAUSED_ORIGINAL_AUDIO,
  MODEL_MISSING,
  ERROR,
}

data class SeparationTelemetry(
  val phase: EnginePhase = EnginePhase.IDLE,
  val activeChunkIndex: Int = 0,
  val totalChunks: Int = 0,
  val bufferedAheadSeconds: Float = 0f,
  val delegateName: String = "",
  val precision: String = "FP32_OPT",
  val cacheHits: Int = 0,
  val chunksProcessed: Int = 0,
  val lastChunkLatencyMs: Long = 0L,
  val separationSpeedFactor: Float = 0f,
  val firstChunkProgressPercent: Int = 0,
  val errorMessage: String? = null,
)

/**
 * Look-Ahead On-Device Audio Separation Pipeline:
 *
 * 1. Decodes remote audio-only chunks locally via MediaExtractor + MediaCodec and resamples to
 *    44.1kHz Stereo Float PCM (zero FFmpegKit, zero external servers).
 * 2. Processes chunks through MdxNetVocalSeparator (Kim_Vocal_2.onnx) with 0.5s / 0.25s overlap
 *    and Hann Window Crossfade (Overlap-Add) to eliminate boundary clicks/pops.
 * 3. Pre-fetches current chunk + 2 upcoming chunks (~12 seconds ahead) on a background coroutine
 *    dispatcher and caches results in a 200MB Disk LRU Cache.
 * 4. Immediately cancels stale chunks on Seek and halts all AI work when Original Audio is active.
 */
class AudioChunkPipeline(
  private val separator: MdxNetVocalSeparator,
  private val diskCache: AudioDiskLruCache,
) : Closeable {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  // Serialize ONNX inference calls while allowing look-ahead extraction & cache lookups concurrently
  private val inferenceSemaphore = Semaphore(permits = 1)

  private val inFlightDeferred = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
  private val inFlightJobs = ConcurrentHashMap<Int, Job>()
  private val overlapTailCache = ConcurrentHashMap<Int, FloatArray>()

  private val isPausedForOriginalAudio = AtomicBoolean(true)
  private val currentTargetChunk = AtomicInteger(0)

  @Volatile private var videoId: String = ""
  @Volatile private var audioStreamUrl: String = ""
  @Volatile private var durationMs: Long = 0L
  @Volatile private var quality: SeparationQuality = SeparationQuality.ULTRA_FAST
  @Volatile private var streamUserAgent: String = USER_AGENT
  @Volatile private var streamCookieHeader: String? = null
  @Volatile private var streamSendOriginHeaders: Boolean = false
  @Volatile private var streamOriginUrl: String = "https://www.youtube.com"

  val config: ModelConfig
    get() = separator.config

  /** Effective non-overlapping step samples emitted per single-pass ONNX inference chunk. */
  val activeStepSamples: Int
    get() = quality.stepSamplesForChunk(config.chunkSamples)

  /** Effective PCM byte stride per chunk served to VirtualVocalWavDataSource. */
  val activeStepPcmBytes: Int
    get() = activeStepSamples * config.channels * 2

  val totalChunks: Int
    get() {
      val totalPcmBytes = WavHeaderBuilder.durationMsToPcmBytes(durationMs)
      if (totalPcmBytes <= 0L) return 0
      return ceil(totalPcmBytes.toDouble() / activeStepPcmBytes.toDouble()).toInt()
    }

  private val _telemetry = MutableStateFlow(
    SeparationTelemetry(
      phase = EnginePhase.PAUSED_ORIGINAL_AUDIO,
      delegateName = separator.activeExecutionProvider,
      precision = separator.activeModeLabel,
    )
  )
  val telemetry: StateFlow<SeparationTelemetry> = _telemetry.asStateFlow()

  fun configureTrack(
    videoId: String,
    audioStreamUrl: String,
    durationMs: Long,
    quality: SeparationQuality,
    customUserAgent: String? = null,
    cookieHeader: String? = null,
    sendOriginHeaders: Boolean = false,
    originUrl: String = "https://www.youtube.com",
  ) {
    cancelAllInFlight()
    overlapTailCache.clear()
    this.videoId = videoId
    this.audioStreamUrl = audioStreamUrl
    this.durationMs = durationMs
    this.quality = quality
    this.streamUserAgent = customUserAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT
    this.streamCookieHeader = cookieHeader?.takeIf { it.isNotBlank() }
    this.streamSendOriginHeaders = sendOriginHeaders
    this.streamOriginUrl = originUrl.ifBlank { "https://www.youtube.com" }
    currentTargetChunk.set(0)

    _telemetry.value = SeparationTelemetry(
      phase = if (isPausedForOriginalAudio.get()) {
        EnginePhase.PAUSED_ORIGINAL_AUDIO
      } else {
        EnginePhase.IDLE
      },
      totalChunks = totalChunks,
      delegateName = separator.activeExecutionProvider,
      precision = separator.activeModeLabel,
    )
  }

  fun updateQuality(newQuality: SeparationQuality) {
    if (quality != newQuality) {
      quality = newQuality
      overlapTailCache.clear()
    }
  }

  /** Called when user selects "Original Audio" — immediately halts AI inference to save battery. */
  fun pauseProcessing() {
    isPausedForOriginalAudio.set(true)
    cancelAllInFlight()
    _telemetry.update {
      it.copy(
        phase = EnginePhase.PAUSED_ORIGINAL_AUDIO,
        bufferedAheadSeconds = 0f,
      )
    }
  }

  /** Called when user activates "AI Vocals (No Music)" — starts look-ahead pre-fetching immediately. */
  fun resumeProcessing(currentPositionMs: Long) {
    isPausedForOriginalAudio.set(false)
    val startChunk = WavHeaderBuilder.positionMsToChunkIndex(currentPositionMs, activeStepSamples)
    onSeekToChunk(startChunk)
  }

  /**
   * Pre-computes ONLY the single chunk at [positionMs] so playback can begin immediately as soon
   * as 1 chunk is ready (instead of blocking ExoPlayer for 3 full chunks), updating live progress
   * percentage in [telemetry].
   */
  suspend fun prepareFirstChunkAt(positionMs: Long): Boolean {
    isPausedForOriginalAudio.set(false)
    if (audioStreamUrl.isBlank() || totalChunks <= 0) return false
    val startChunk = WavHeaderBuilder.positionMsToChunkIndex(positionMs, activeStepSamples)
      .coerceIn(0, (totalChunks - 1).coerceAtLeast(0))
    currentTargetChunk.set(startChunk)

    val cacheKey = diskCache.keyFor(videoId, quality, startChunk)
    if (diskCache.contains(cacheKey)) {
      _telemetry.update {
        it.copy(
          phase = EnginePhase.BUFFERED_READY,
          activeChunkIndex = startChunk,
          firstChunkProgressPercent = 100,
        )
      }
      scheduleLookAhead(startChunk)
      return true
    }

    _telemetry.update {
      it.copy(
        phase = EnginePhase.PREPARING_FIRST_CHUNK,
        activeChunkIndex = startChunk,
        firstChunkProgressPercent = 10,
      )
    }

    // Only schedule the single target chunk first so all CPU cores focus 100% on starting playback fast
    val deferred = ensureChunkScheduled(startChunk)
    return try {
      deferred.await()
      _telemetry.update { it.copy(firstChunkProgressPercent = 100) }
      // Now that playback is ready to start immediately, kick off background look-ahead
      if (!isPausedForOriginalAudio.get()) {
        scheduleLookAhead(startChunk)
      }
      true
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      Log.e(TAG, "First chunk $startChunk preparation failed", e)
      _telemetry.update {
        it.copy(
          phase = EnginePhase.ERROR,
          firstChunkProgressPercent = 0,
          errorMessage = e.message,
        )
      }
      false
    }
  }

  /**
   * Immediately cancels obsolete chunk processing jobs on Seek and kicks off look-ahead prefetch
   * for [chunkIndex] + [SeparationQuality.lookAheadChunks].
   */
  fun onSeekToChunk(chunkIndex: Int) {
    val safeChunk = chunkIndex.coerceIn(0, (totalChunks - 1).coerceAtLeast(0))
    currentTargetChunk.set(safeChunk)
    val lookAhead = quality.lookAheadChunks
    val keepRange = safeChunk..(safeChunk + lookAhead)

    inFlightJobs.entries.toList().forEach { (idx, job) ->
      if (idx !in keepRange) {
        job.cancel()
        inFlightJobs.remove(idx)
        inFlightDeferred.remove(idx)?.cancel()
      }
    }

    if (!isPausedForOriginalAudio.get() && audioStreamUrl.isNotBlank()) {
      scheduleLookAhead(safeChunk)
    }
  }

  /**
   * Suspends until the exact 44.1kHz Stereo 16-bit PCM bytes for [chunkIndex] are ready.
   * Returns instantly on Disk LRU Cache hit, otherwise awaits the background CompletableDeferred
   * so ExoPlayer displays its native buffering indicator while preserving 100% Lip-Sync.
   */
  suspend fun awaitChunkPcmBytes(chunkIndex: Int): ByteArray {
    if (chunkIndex < 0 || chunkIndex >= totalChunks) {
      return ByteArray(0)
    }
    val currentVid = videoId
    val currentQuality = quality
    val cacheKey = diskCache.keyFor(currentVid, currentQuality, chunkIndex)

    // 1. Instant Disk LRU Cache hit
    diskCache.get(cacheKey)?.let { cached ->
      _telemetry.update { it.copy(cacheHits = it.cacheHits + 1, activeChunkIndex = chunkIndex) }
      if (!isPausedForOriginalAudio.get()) {
        scheduleLookAhead(chunkIndex)
      }
      updateBufferedAheadEstimate(chunkIndex)
      return cached
    }

    // 2. Cancel stale jobs if this request represents a seek jump
    val prevTarget = currentTargetChunk.get()
    val lookAhead = quality.lookAheadChunks
    if (chunkIndex < prevTarget || chunkIndex > prevTarget + lookAhead + 1) {
      onSeekToChunk(chunkIndex)
    } else {
      currentTargetChunk.set(chunkIndex)
      scheduleLookAhead(chunkIndex)
    }

    val deferred = ensureChunkScheduled(chunkIndex)
    return try {
      val result = deferred.await()
      updateBufferedAheadEstimate(chunkIndex)
      result
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Exception) {
      Log.e(TAG, "Chunk $chunkIndex failed", e)
      _telemetry.update { it.copy(phase = EnginePhase.ERROR, errorMessage = e.message) }
      ByteArray(expectedChunkByteSize(chunkIndex))
    }
  }

  private fun scheduleLookAhead(baseChunk: Int) {
    val maxIdx = (totalChunks - 1).coerceAtLeast(0)
    val lookAhead = quality.lookAheadChunks
    for (offset in 0..lookAhead) {
      val target = baseChunk + offset
      if (target <= maxIdx) {
        ensureChunkScheduled(target)
      }
    }
  }

  private fun ensureChunkScheduled(chunkIndex: Int): CompletableDeferred<ByteArray> {
    val vid = videoId
    val url = audioStreamUrl
    val qual = quality
    val cacheKey = diskCache.keyFor(vid, qual, chunkIndex)

    diskCache.get(cacheKey)?.let { cached ->
      return CompletableDeferred(cached)
    }

    val existing = inFlightDeferred[chunkIndex]
    if (existing != null && !existing.isCancelled) {
      return existing
    }

    val deferred = CompletableDeferred<ByteArray>()
    val raced = inFlightDeferred.putIfAbsent(chunkIndex, deferred)
    if (raced != null && !raced.isCancelled) {
      return raced
    }

    val job = scope.launch {
      try {
        val pcmBytes = processChunkWithOverlap(vid, url, chunkIndex, qual)
        if (isActive && vid == videoId) {
          diskCache.put(cacheKey, pcmBytes)
          deferred.complete(pcmBytes)
          updateBufferedAheadEstimate(currentTargetChunk.get())
        } else {
          deferred.cancel()
        }
      } catch (ce: CancellationException) {
        deferred.cancel(ce)
      } catch (t: Throwable) {
        Log.e(TAG, "Error processing chunk $chunkIndex", t)
        deferred.completeExceptionally(t)
      } finally {
        inFlightJobs.remove(chunkIndex)
        inFlightDeferred.remove(chunkIndex)
      }
    }
    inFlightJobs[chunkIndex] = job
    return deferred
  }

  /**
   * Single-Pass Overlap-Add Chunk Processing (2x faster than double-inference):
   * - Decodes exact [chunkSamples] starting at `chunkIndex * stepSamples`.
   * - Runs ONE single ONNX / STFT pass (never two!).
   * - Smoothly Hann-crossfades the head `[0, overlapSamples)` with the trailing overlap tail saved
   *   from chunk `chunkIndex - 1`, saves `[stepSamples, chunkSamples)` for chunk `chunkIndex + 1`,
   *   and emits exact `stepSamples` as 16-bit Stereo PCM.
   */
  private suspend fun processChunkWithOverlap(
    vid: String,
    url: String,
    chunkIndex: Int,
    qual: SeparationQuality,
  ): ByteArray {
    coroutineContext.ensureActive()
    val chunkSamples = config.chunkSamples
    val overlapSamples = qual.overlapSamplesForChunk(chunkSamples)
    val stepSamples = qual.stepSamplesForChunk(chunkSamples)
    val startSample = chunkIndex.toLong() * stepSamples.toLong()
    val isFirstChunk = _telemetry.value.phase == EnginePhase.PREPARING_FIRST_CHUNK

    if (isFirstChunk) {
      _telemetry.update { it.copy(firstChunkProgressPercent = 25) }
    }

    val decodedStereoFloat = decodeAudioWindowTo44100Stereo(
      streamUrl = url,
      startSample44100 = startSample,
      targetFrames = chunkSamples,
    )

    coroutineContext.ensureActive()
    if (vid != videoId || isPausedForOriginalAudio.get()) {
      throw CancellationException("Audio chunk $chunkIndex obsolete after seek or track switch")
    }

    val startTimeMs = System.currentTimeMillis()
    val separatedFull: FloatArray

    inferenceSemaphore.withPermit {
      coroutineContext.ensureActive()
      if (vid != videoId || isPausedForOriginalAudio.get()) {
        throw CancellationException("Audio chunk $chunkIndex cancelled prior to ONNX inference")
      }
      if (isFirstChunk) {
        _telemetry.update { it.copy(firstChunkProgressPercent = 45) }
      }
      if (!separator.ensureInitialized()) {
        throw IllegalStateException("ONNX Runtime failed to initialize Kim_Vocal_2.onnx")
      }
      _telemetry.update {
        it.copy(
          phase = if (isFirstChunk) EnginePhase.PREPARING_FIRST_CHUNK else EnginePhase.PROCESSING,
          activeChunkIndex = chunkIndex,
          firstChunkProgressPercent = if (isFirstChunk) 65 else it.firstChunkProgressPercent,
          delegateName = separator.activeExecutionProvider,
          precision = separator.activeModeLabel,
        )
      }

      val mainInput = FloatArray(chunkSamples * 2)
      val mainCopyLen = minOf(mainInput.size, decodedStereoFloat.size)
      if (mainCopyLen > 0) {
        decodedStereoFloat.copyInto(mainInput, 0, 0, mainCopyLen)
      }
      // Single inference pass only! (Cuts processing time in half vs double-pass)
      separatedFull = separator.separateStereoChunk(
        interleavedStereo = mainInput,
        monoFastMode = qual.monoFastStft,
      )
    }

    // Apply Hann Window Crossfade on the head [0, overlapSamples) with previous chunk's tail
    val prevTail = overlapTailCache.remove(chunkIndex - 1)
    if (prevTail != null && prevTail.size >= overlapSamples * 2 && overlapSamples > 0) {
      val currentHead = separatedFull.copyOfRange(0, overlapSamples * 2)
      val crossfaded = StftProcessor.hannCrossfadeStereo(prevTail, currentHead, overlapSamples)
      crossfaded.copyInto(separatedFull, destinationOffset = 0)
    }

    // Save trailing [stepSamples, chunkSamples) as overlap tail for chunk (chunkIndex + 1)
    if (overlapSamples > 0 && chunkIndex + 1 < totalChunks) {
      val tailStart = stepSamples * 2
      val tailLen = overlapSamples * 2
      if (tailStart + tailLen <= separatedFull.size) {
        overlapTailCache[chunkIndex] = separatedFull.copyOfRange(tailStart, tailStart + tailLen)
      }
    }

    val emittedStereo = separatedFull.copyOf(stepSamples * 2)
    val elapsed = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)
    val stepDurationSec = stepSamples.toDouble() / config.sampleRate.toDouble()
    val speedFactor = (stepDurationSec / (elapsed / 1000.0)).toFloat().coerceIn(0.05f, 99.9f)

    _telemetry.update {
      it.copy(
        phase = EnginePhase.BUFFERED_READY,
        chunksProcessed = it.chunksProcessed + 1,
        lastChunkLatencyMs = elapsed,
        separationSpeedFactor = speedFactor,
        firstChunkProgressPercent = 100,
        delegateName = separator.activeExecutionProvider,
        precision = separator.activeModeLabel,
      )
    }

    val fullPcm = MdxNetVocalSeparator.floatStereoToPcm16(emittedStereo)
    val expectedBytes = expectedChunkByteSize(chunkIndex)
    return if (fullPcm.size > expectedBytes) fullPcm.copyOf(expectedBytes) else fullPcm
  }

  /**
   * Decodes a precise time window from the remote audio-only stream via Android MediaExtractor +
   * MediaCodec (no FFmpegKit), converting any sample rate (e.g. 48kHz Opus/AAC) & channel layout
   * into normalized interleaved 44.1kHz Stereo Float PCM.
   */
  private fun decodeAudioWindowTo44100Stereo(
    streamUrl: String,
    startSample44100: Long,
    targetFrames: Int,
  ): FloatArray {
    if (streamUrl.isBlank() || targetFrames <= 0) return FloatArray(targetFrames * 2)

    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      val headers = mutableMapOf("User-Agent" to streamUserAgent)
      if (streamSendOriginHeaders) {
        val cleanOrigin = streamOriginUrl.trimEnd('/')
        headers["Origin"] = cleanOrigin
        headers["Referer"] = "$cleanOrigin/"
      }
      val cookie = streamCookieHeader
      if (!cookie.isNullOrBlank() && com.example.data.OkHttpDownloader.isEligibleForYouTubeCookie(streamUrl)) {
        headers["Cookie"] = cookie
      }
      extractor.setDataSource(streamUrl, headers)
      var audioTrackIndex = -1
      var format: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val tf = extractor.getTrackFormat(i)
        val mime = tf.getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("audio/")) {
          audioTrackIndex = i
          format = tf
          break
        }
      }
      if (audioTrackIndex < 0 || format == null) {
        return FloatArray(targetFrames * 2)
      }
      extractor.selectTrack(audioTrackIndex)

      val mime = format.getString(MediaFormat.KEY_MIME)!!
      var srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

      val targetStartUs = (startSample44100 * 1_000_000L) / config.sampleRate.toLong()
      val targetDurationUs = (targetFrames.toLong() * 1_000_000L) / config.sampleRate.toLong()
      val targetEndUs = targetStartUs + targetDurationUs + 150_000L // small margin for resampler

      // Seek slightly before targetStartUs to prime decoder overlap frames cleanly
      val seekUs = (targetStartUs - 200_000L).coerceAtLeast(0L)
      extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

      codec = MediaCodec.createDecoderByType(mime).apply {
        configure(format, null, null, 0)
        start()
      }

      val collectedSamples = ArrayList<Float>(targetFrames * 2)
      val bufferInfo = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false
      val targetSrcFramesNeeded =
        ceil(targetFrames.toDouble() * srcSampleRate / config.sampleRate.toDouble()).toInt() + 1024

      while (!outputDone) {
        if (!inputDone) {
          val inIndex = codec.dequeueInputBuffer(10_000L)
          if (inIndex >= 0) {
            val inBuf = codec.getInputBuffer(inIndex)!!
            val sampleSize = extractor.readSampleData(inBuf, 0)
            if (sampleSize < 0) {
              codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              val ptsUs = extractor.sampleTime
              codec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
              extractor.advance()
              if (ptsUs > targetEndUs) {
                inputDone = true
              }
            }
          }
        }

        val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
        when {
          outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val outFmt = codec.outputFormat
            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
              srcSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
              srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
          }
          outIndex >= 0 -> {
            val outBuf = codec.getOutputBuffer(outIndex)
            if (outBuf != null && bufferInfo.size > 0) {
              val ptsUs = bufferInfo.presentationTimeUs
              val frameCount = bufferInfo.size / (2 * srcChannels)
              val bufferDurationUs = (frameCount.toLong() * 1_000_000L) / srcSampleRate.toLong()

              if (ptsUs + bufferDurationUs >= targetStartUs) {
                outBuf.position(bufferInfo.offset)
                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val skipFrames = if (ptsUs < targetStartUs) {
                  (((targetStartUs - ptsUs) * srcSampleRate) / 1_000_000L).toInt().coerceIn(0, frameCount)
                } else {
                  0
                }
                for (f in skipFrames until frameCount) {
                  val base = f * srcChannels
                  val left = shortBuf.get(base) / 32768f
                  val right = if (srcChannels >= 2) shortBuf.get(base + 1) / 32768f else left
                  collectedSamples.add(left)
                  collectedSamples.add(right)
                }
              }
            }
            codec.releaseOutputBuffer(outIndex, false)
            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
              collectedSamples.size / 2 >= targetSrcFramesNeeded
            ) {
              outputDone = true
            }
          }
          outIndex == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone -> {
            outputDone = true
          }
        }
      }

      val rawStereo = FloatArray(collectedSamples.size) { collectedSamples[it] }
      return resampleStereoToTarget(
        input = rawStereo,
        srcRate = srcSampleRate,
        dstRate = config.sampleRate,
        targetFrames = targetFrames,
      )
    } catch (e: Exception) {
      Log.w(TAG, "MediaCodec decode window error at sample $startSample44100: ${e.message}")
      return FloatArray(targetFrames * 2)
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
    }
  }

  private fun resampleStereoToTarget(
    input: FloatArray,
    srcRate: Int,
    dstRate: Int,
    targetFrames: Int,
  ): FloatArray {
    val out = FloatArray(targetFrames * 2)
    val srcFrames = input.size / 2
    if (srcFrames == 0) return out
    if (srcRate == dstRate) {
      val copyLen = minOf(input.size, out.size)
      input.copyInto(out, 0, 0, copyLen)
      return out
    }
    val ratio = srcRate.toDouble() / dstRate.toDouble()
    for (i in 0 until targetFrames) {
      val srcPos = i * ratio
      val idx0 = floor(srcPos).toInt()
      if (idx0 >= srcFrames) break
      val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
      val frac = (srcPos - idx0).toFloat()
      val invFrac = 1f - frac
      out[i * 2] = input[idx0 * 2] * invFrac + input[idx1 * 2] * frac
      out[i * 2 + 1] = input[idx0 * 2 + 1] * invFrac + input[idx1 * 2 + 1] * frac
    }
    return out
  }

  private fun expectedChunkByteSize(chunkIndex: Int): Int {
    val totalPcmBytes = WavHeaderBuilder.durationMsToPcmBytes(durationMs)
    val stepBytes = activeStepPcmBytes.toLong()
    val chunkStartByte = chunkIndex.toLong() * stepBytes
    val remaining = (totalPcmBytes - chunkStartByte).coerceAtLeast(0L)
    return minOf(stepBytes, remaining).toInt()
  }

  private fun updateBufferedAheadEstimate(currentChunk: Int) {
    val vid = videoId
    val qual = quality
    val lookAhead = qual.lookAheadChunks
    var cachedAhead = 0
    for (offset in 0..lookAhead) {
      val idx = currentChunk + offset
      if (idx < totalChunks && diskCache.contains(diskCache.keyFor(vid, qual, idx))) {
        cachedAhead++
      }
    }
    val stepSeconds = activeStepSamples.toDouble() / config.sampleRate.toDouble()
    val seconds = (cachedAhead * stepSeconds).toFloat()
    _telemetry.update { it.copy(bufferedAheadSeconds = seconds, activeChunkIndex = currentChunk) }
  }

  private fun cancelAllInFlight() {
    inFlightJobs.values.forEach { it.cancel() }
    inFlightJobs.clear()
    inFlightDeferred.values.forEach { it.cancel() }
    inFlightDeferred.clear()
  }

  override fun close() {
    cancelAllInFlight()
    scope.cancel()
  }

  companion object {
    private const val TAG = "AudioChunkPipeline"
    const val LOOK_AHEAD_CHUNKS = 2 // Current + 2 upcoming chunks (~12 seconds look-ahead)
    private const val USER_AGENT =
      "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
  }
}
