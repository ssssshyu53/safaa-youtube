package com.example.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingSeekMap
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.amr.AmrExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.example.audio.MusiclessAudioProcessor
import com.example.audio.MusiclessModelHolder
import com.example.data.AudioTrackOption
import com.example.data.ExtractedStreamBundle
import com.example.data.VideoQualityOption
import com.example.player.SafaaYoutubeHttpDataSource
import com.example.vision.modesty.SafaaModelStores
import com.example.vision.modesty.VerifiedModelStore
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class DownloadStatus {
  QUEUED,
  DOWNLOADING,
  SEPARATING_MUSIC,
  MUXING,
  COMPLETED,
  FAILED,
  CANCELLED,
}

@Serializable
data class SafaaDownloadTask(
  val id: String,
  val videoId: String,
  val title: String,
  val channelName: String,
  val formatLabel: String,
  val isAudioOnly: Boolean,
  val removeMusic: Boolean,
  val status: DownloadStatus = DownloadStatus.QUEUED,
  val progressPercent: Int = 0,
  val savedUri: String? = null,
  val savedFileName: String? = null,
  val errorMessage: String? = null,
)

/**
 * Multi-format offline downloader supporting video resolutions and audio-only downloads
 * saved to the public Downloads/Safaa folder, with optional on-device AI music removal,
 * system progress notifications, and persistent download history.
 */
class SafaaDownloadManager(
  private val appContext: Context,
) {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val historyLock = Any()
  private val historyJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }
  private val historyFile: File?
    get() = runCatching { File(appContext.filesDir, "safaa_downloads_history.json") }.getOrNull()

  private val _tasksFlow = MutableStateFlow<List<SafaaDownloadTask>>(emptyList())
  val tasksFlow: StateFlow<List<SafaaDownloadTask>> = _tasksFlow.asStateFlow()

  private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
  private val lastNotifiedState = ConcurrentHashMap<String, Pair<DownloadStatus, Int>>()

  init {
    loadHistoryFromDisk()
  }

  private fun loadHistoryFromDisk() {
    val file = historyFile ?: return
    if (!file.exists()) return
    runCatching {
      val text = file.readText()
      if (text.isBlank()) return
      val loaded = historyJson.decodeFromString<List<SafaaDownloadTask>>(text)
      if (loaded.isNotEmpty()) {
        _tasksFlow.value = loaded.take(50)
      }
    }
  }

  private fun persistHistoryToDisk() {
    val file = historyFile ?: return
    synchronized(historyLock) {
      runCatching {
        val snapshot = _tasksFlow.value
          .filter {
            it.status == DownloadStatus.COMPLETED ||
              it.status == DownloadStatus.FAILED ||
              it.status == DownloadStatus.CANCELLED
          }
          .take(50)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(historyJson.encodeToString(snapshot))
        if (file.exists()) file.delete()
        tmp.renameTo(file)
      }
    }
  }

  fun enqueueDownload(
    bundle: ExtractedStreamBundle,
    selectedVideo: VideoQualityOption?,
    selectedAudio: AudioTrackOption? = bundle.selectedAudioTrack,
    audioOnly: Boolean,
    removeMusic: Boolean,
  ): String {
    val taskId = UUID.randomUUID().toString()
    val videoOption = if (audioOnly) null else (selectedVideo ?: bundle.selectedVideo)
    val (audioUrl, audioMime) = selectBestDownloadAudioUrlAndMime(bundle, selectedAudio)
    val formatLabel = buildString {
      if (audioOnly) {
        append("صوت عالي الجودة")
      } else {
        append(videoOption?.label?.let { "فيديو $it" } ?: "فيديو")
      }
      if (selectedAudio != null && selectedAudio.displayName.isNotBlank()) {
        append(" • ${selectedAudio.displayName}")
      }
      if (removeMusic) append(" • بدون موسيقى")
    }

    val initialTask = SafaaDownloadTask(
      id = taskId,
      videoId = bundle.videoId,
      title = bundle.title.ifBlank { "Safaa_${bundle.videoId}" },
      channelName = bundle.uploaderName,
      formatLabel = formatLabel,
      isAudioOnly = audioOnly,
      removeMusic = removeMusic,
      status = DownloadStatus.QUEUED,
    )
    cancelFlags[taskId] = AtomicBoolean(false)
    _tasksFlow.update { current -> listOf(initialTask) + current }
    postOrUpdateNotification(initialTask)

    scope.launch {
      runDownloadTask(
        taskId = taskId,
        bundle = bundle,
        videoOption = videoOption,
        audioUrl = audioUrl,
        audioMime = audioMime,
        audioOnly = audioOnly,
        removeMusic = removeMusic,
      )
    }
    return taskId
  }

  fun cancelDownload(taskId: String) {
    cancelFlags[taskId]?.set(true)
    updateTask(taskId) { task ->
      if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.FAILED) {
        task
      } else {
        task.copy(status = DownloadStatus.CANCELLED, errorMessage = "تم إلغاء التحميل")
      }
    }
  }

  fun removeTask(taskId: String) {
    cancelFlags.remove(taskId)?.set(true)
    lastNotifiedState.remove(taskId)
    runCatching { NotificationManagerCompat.from(appContext).cancel(notificationIdFor(taskId)) }
    _tasksFlow.update { list -> list.filterNot { it.id == taskId } }
    persistHistoryToDisk()
  }

  fun openDownloadedFile(context: Context, task: SafaaDownloadTask): Boolean {
    val uriStr = task.savedUri ?: return false
    val uri = normalizeShareableUri(uriStr) ?: return false
    val mime = if (task.isAudioOnly) "audio/mp4" else "video/mp4"
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, mime)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
      context.startActivity(Intent.createChooser(intent, task.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    }.getOrDefault(false)
  }

  @OptIn(UnstableApi::class)
  private fun runDownloadTask(
    taskId: String,
    bundle: ExtractedStreamBundle,
    videoOption: VideoQualityOption?,
    audioUrl: String,
    audioMime: String,
    audioOnly: Boolean,
    removeMusic: Boolean,
  ) {
    val stageDir = File(File(appContext.cacheDir, "safaa_downloads"), taskId).apply { mkdirs() }
    val cancelFlag = cancelFlags[taskId] ?: AtomicBoolean(false)
    val expectedDurationUs = bundle.durationMs.coerceAtLeast(1_000L) * 1_000L
    val audioIsMp4 = audioMime.contains("mp4", ignoreCase = true) ||
      audioMime.contains("m4a", ignoreCase = true) ||
      audioUrl.contains("mime=audio%2Fmp4", ignoreCase = true) ||
      audioUrl.contains("itag=140", ignoreCase = true)
    val audioExt = if (audioIsMp4) "m4a" else "webm"
    fun checkCancelled() {
      if (cancelFlag.get() || Thread.currentThread().isInterrupted) {
        throw InterruptedIOException("Download cancelled")
      }
    }

    try {
      checkCancelled()
      if (removeMusic) {
        updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 2) }
        awaitMusiclessModels { checkCancelled() }
      }

      val outputFile = File(stageDir, if (audioOnly) "final.m4a" else "final.mp4")

      if (audioOnly) {
        val rawAudio = File(stageDir, "source_audio.$audioExt")
        updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 5) }
        downloadStream(audioUrl, rawAudio, { checkCancelled() }) { pct ->
          val scaled = if (removeMusic) (5 + pct * 0.35f).toInt() else (5 + pct * 0.83f).toInt()
          updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = scaled.coerceIn(5, 88)) }
        }
        checkCancelled()
        if (!removeMusic && audioIsMp4) {
          // Fast lossless stream-copy remux (< 1s, zero 90% stall from Transformer AAC re-encoding!)
          updateTask(taskId) { it.copy(status = DownloadStatus.MUXING, progressPercent = 90) }
          val remuxed = runCatching {
            muxTracksToMp4(
              videoFile = null,
              audioFile = rawAudio,
              outputFile = outputFile,
              checkCancelled = { checkCancelled() },
              expectedDurationUs = expectedDurationUs,
              onProgress = { pct ->
                updateTask(taskId) {
                  it.copy(status = DownloadStatus.MUXING, progressPercent = (90 + pct * 0.08f).toInt().coerceIn(90, 98))
                }
              },
            )
          }.isSuccess
          if (!remuxed) {
            rawAudio.copyTo(outputFile, overwrite = true)
          }
        } else {
          updateTask(taskId) {
            it.copy(
              status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
              progressPercent = if (removeMusic) 40 else 88,
            )
          }
          exportMediaWithTransformer(
            input = rawAudio,
            output = outputFile,
            audioOnly = true,
            fallbackAudioBitrate = bundle.audioBitrateKbps * 1000,
            removeMusic = removeMusic,
            expectedDurationUs = expectedDurationUs,
            checkCancelled = { checkCancelled() },
          ) { pct ->
            val base = if (removeMusic) 40 else 88
            val span = if (removeMusic) 56f else 10f
            updateTask(taskId) {
              it.copy(
                status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
                progressPercent = (base + pct * (span / 100f)).toInt().coerceIn(base, 98),
              )
            }
          }
        }
      } else {
        val chosenVideo = videoOption ?: throw IOException("No downloadable video format available")
        val videoIsMp4 = chosenVideo.mimeType.contains("mp4", ignoreCase = true) ||
          chosenVideo.url.contains("mime=video%2Fmp4", ignoreCase = true)
        val videoExt = if (videoIsMp4) "mp4" else "webm"
        val videoIsSeparate = chosenVideo.isVideoOnly && audioUrl.isNotBlank()
        if (!videoIsSeparate) {
          // Progressive muxed stream (usually 360p MP4)
          val rawVideo = File(stageDir, "source_progressive.mp4")
          updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 5) }
          downloadStream(chosenVideo.url, rawVideo, { checkCancelled() }) { pct ->
            val scaled = if (removeMusic) (5 + pct * 0.45f).toInt() else (5 + pct * 0.90f).toInt()
            updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = scaled.coerceIn(5, 95)) }
          }
          checkCancelled()
          if (removeMusic) {
            updateTask(taskId) { it.copy(status = DownloadStatus.SEPARATING_MUSIC, progressPercent = 50) }
            exportMediaWithTransformer(
              input = rawVideo,
              output = outputFile,
              audioOnly = false,
              fallbackAudioBitrate = bundle.audioBitrateKbps * 1000,
              removeMusic = true,
              expectedDurationUs = expectedDurationUs,
              checkCancelled = { checkCancelled() },
            ) { pct ->
              updateTask(taskId) {
                it.copy(status = DownloadStatus.SEPARATING_MUSIC, progressPercent = (50 + pct * 0.48f).toInt().coerceIn(50, 98))
              }
            }
          } else {
            rawVideo.copyTo(outputFile, overwrite = true)
          }
        } else {
          // Adaptive separate video + audio streams
          val rawVideo = File(stageDir, "source_video.$videoExt")
          val rawAudio = File(stageDir, "source_audio.$audioExt")
          val processedAudio = File(stageDir, "clean_audio.m4a")

          updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 5) }
          val videoSpan = if (removeMusic) 30f else 53f
          val audioStart = if (removeMusic) 35 else 58
          val audioSpan = if (removeMusic) 15f else 26f
          downloadStream(chosenVideo.url, rawVideo, { checkCancelled() }) { pct ->
            updateTask(taskId) {
              it.copy(
                status = DownloadStatus.DOWNLOADING,
                progressPercent = (5 + pct * (videoSpan / 100f)).toInt().coerceIn(5, audioStart),
              )
            }
          }
          checkCancelled()
          downloadStream(audioUrl, rawAudio, { checkCancelled() }) { pct ->
            updateTask(taskId) {
              it.copy(
                status = DownloadStatus.DOWNLOADING,
                progressPercent = (audioStart + pct * (audioSpan / 100f)).toInt().coerceIn(audioStart, audioStart + audioSpan.toInt()),
              )
            }
          }
          checkCancelled()

          val muxAudioSource = if (!removeMusic && audioIsMp4 && videoIsMp4) {
            // Fast direct MP4 muxing without slow Transformer re-encode!
            rawAudio
          } else {
            val base = if (removeMusic) 50 else 84
            val span = if (removeMusic) 36f else 8f
            updateTask(taskId) {
              it.copy(
                status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
                progressPercent = base,
              )
            }
            exportMediaWithTransformer(
              input = rawAudio,
              output = processedAudio,
              audioOnly = true,
              fallbackAudioBitrate = bundle.audioBitrateKbps * 1000,
              removeMusic = removeMusic,
              expectedDurationUs = expectedDurationUs,
              checkCancelled = { checkCancelled() },
            ) { pct ->
              updateTask(taskId) {
                it.copy(
                  status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
                  progressPercent = (base + pct * (span / 100f)).toInt().coerceIn(base, 94),
                )
              }
            }
            processedAudio
          }
          checkCancelled()
          val muxStart = if (removeMusic) 88 else 85
          val muxSpan = if (removeMusic) 10f else 13f
          updateTask(taskId) { it.copy(status = DownloadStatus.MUXING, progressPercent = muxStart) }
          muxTracksToMp4(
            videoFile = rawVideo,
            audioFile = muxAudioSource,
            outputFile = outputFile,
            checkCancelled = { checkCancelled() },
            expectedDurationUs = expectedDurationUs,
            onProgress = { pct ->
              updateTask(taskId) {
                it.copy(
                  status = DownloadStatus.MUXING,
                  progressPercent = (muxStart + pct * (muxSpan / 100f)).toInt().coerceIn(muxStart, 98),
                )
              }
            },
          )
        }
      }

      checkCancelled()
      if (!outputFile.exists() || outputFile.length() <= 0L) {
        throw IOException("تم إنتاج ملف فارغ أثناء التصدير")
      }

      val targetFileName = sanitizeFileName(
        baseTitle = bundle.title.ifBlank { "Safaa_${bundle.videoId}" },
        isAudioOnly = audioOnly,
        removeMusic = removeMusic,
        qualityTag = if (audioOnly) "" else "${videoOption?.resolutionHeight ?: 720}p",
      )
      val savedUri = publishToMediaStore(outputFile, targetFileName, audioOnly) { checkCancelled() }
      updateTask(taskId) {
        it.copy(
          status = DownloadStatus.COMPLETED,
          progressPercent = 100,
          savedUri = savedUri.toString(),
          savedFileName = targetFileName,
          errorMessage = null,
        )
      }
    } catch (cancelled: InterruptedIOException) {
      updateTask(taskId) {
        it.copy(status = DownloadStatus.CANCELLED, errorMessage = "تم إلغاء التحميل")
      }
    } catch (error: Throwable) {
      updateTask(taskId) {
        if (it.status == DownloadStatus.CANCELLED) it
        else it.copy(
          status = DownloadStatus.FAILED,
          errorMessage = error.message?.takeIf { m -> m.isNotBlank() } ?: "فشل التحميل",
        )
      }
    } finally {
      stageDir.deleteRecursively()
      cancelFlags.remove(taskId)
    }
  }

  private fun awaitMusiclessModels(checkCancelled: () -> Unit) {
    val models = SafaaModelStores.musicless(appContext)
    models.start()
    val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
    while (models.status == VerifiedModelStore.Status.DOWNLOADING && System.nanoTime() < deadline) {
      checkCancelled()
      Thread.sleep(200)
    }
    if (models.status != VerifiedModelStore.Status.READY) {
      throw IOException(models.error ?: "نموذج عزل الموسيقى غير جاهز بعد — يرجى المحاولة بعد اكتمال التنزيل من الإعدادات")
    }
  }

  @OptIn(UnstableApi::class)
  private fun downloadStream(
    url: String,
    destination: File,
    checkCancelled: () -> Unit,
    onProgress: (Int) -> Unit,
  ) {
    val factory = SafaaYoutubeHttpDataSource.Factory()
      .setRangeParameterEnabled(true)
      .setRnParameterEnabled(true)
      .setConnectTimeoutMs(15_000)
      .setReadTimeoutMs(20_000)
      .setAllowCrossProtocolRedirects(true)

    val knownTotal = extractContentLengthFromUrl(url)
    if (knownTotal > DOWNLOAD_CHUNK_BYTES) {
      downloadParallelChunks(
        factory = factory,
        url = url,
        destination = destination,
        totalLength = knownTotal,
        checkCancelled = checkCancelled,
        onProgress = onProgress,
      )
      return
    }

    // Sequential 2 MB ranged reads so YouTube never throttles unbounded connections
    val uri = Uri.parse(url)
    var offset = 0L
    val targetTotal = knownTotal
    destination.outputStream().use { out ->
      val buffer = ByteArray(128 * 1024)
      while (true) {
        checkCancelled()
        val requestLen = if (targetTotal > 0L) {
          minOf(DOWNLOAD_CHUNK_BYTES, targetTotal - offset)
        } else {
          DOWNLOAD_CHUNK_BYTES
        }
        if (requestLen <= 0L) break

        var chunkRead = 0L
        val ds = factory.createDataSource()
        var opened = false
        try {
          val spec = DataSpec.Builder()
            .setUri(uri)
            .setPosition(offset)
            .setLength(requestLen)
            .build()
          ds.open(spec)
          opened = true
          while (true) {
            checkCancelled()
            val n = ds.read(buffer, 0, buffer.size)
            if (n == C.RESULT_END_OF_INPUT || n < 0) break
            if (n > 0) {
              out.write(buffer, 0, n)
              chunkRead += n
              offset += n
              if (targetTotal > 0L) {
                onProgress(((offset * 100L) / targetTotal).toInt().coerceIn(0, 100))
              }
            }
          }
        } finally {
          if (opened) runCatching { ds.close() }
        }
        if (chunkRead <= 0L) break
        if (targetTotal <= 0L && chunkRead < requestLen) break
      }
    }
    if (offset <= 0L) {
      throw IOException("لم يتم استلام أي بيانات من الخادم")
    }
  }

  @OptIn(UnstableApi::class)
  private fun downloadParallelChunks(
    factory: SafaaYoutubeHttpDataSource.Factory,
    url: String,
    destination: File,
    totalLength: Long,
    checkCancelled: () -> Unit,
    onProgress: (Int) -> Unit,
  ) {
    RandomAccessFile(destination, "rw").use { raf ->
      raf.setLength(totalLength)
    }

    val chunks = buildList {
      var off = 0L
      while (off < totalLength) {
        val len = minOf(DOWNLOAD_CHUNK_BYTES, totalLength - off)
        add(off to len)
        off += len
      }
    }

    val workerCount = chunks.size.coerceAtMost(PARALLEL_DOWNLOAD_THREADS)
    val pool = Executors.newFixedThreadPool(workerCount)
    val totalRead = AtomicLong(0L)
    val lastReportedPct = java.util.concurrent.atomic.AtomicInteger(-1)
    val uri = Uri.parse(url)
    val futures = mutableListOf<Future<*>>()

    try {
      for ((chunkOffset, chunkLength) in chunks) {
        val future = pool.submit {
          var lastErr: IOException? = null
          var completed = false
          val buffer = ByteArray(128 * 1024)
          for (attempt in 0..2) {
            checkCancelled()
            var writtenThisAttempt = 0L
            val ds = factory.createDataSource()
            var opened = false
            try {
              val spec = DataSpec.Builder()
                .setUri(uri)
                .setPosition(chunkOffset)
                .setLength(chunkLength)
                .build()
              ds.open(spec)
              opened = true
              RandomAccessFile(destination, "rw").use { raf ->
                raf.seek(chunkOffset)
                while (writtenThisAttempt < chunkLength) {
                  checkCancelled()
                  val toRead = minOf(buffer.size.toLong(), chunkLength - writtenThisAttempt).toInt()
                  val n = ds.read(buffer, 0, toRead)
                  if (n == C.RESULT_END_OF_INPUT || n < 0) break
                  if (n > 0) {
                    raf.write(buffer, 0, n)
                    writtenThisAttempt += n
                    val nowTotal = totalRead.addAndGet(n.toLong())
                    val pct = ((nowTotal * 100L) / totalLength).toInt().coerceIn(0, 100)
                    val prevPct = lastReportedPct.get()
                    if (pct > prevPct && lastReportedPct.compareAndSet(prevPct, pct)) {
                      onProgress(pct)
                    }
                  }
                }
              }
              if (writtenThisAttempt >= chunkLength) {
                completed = true
                break
              }
              totalRead.addAndGet(-writtenThisAttempt)
              lastErr = IOException("نقص في حجم مقطع التحميل ($writtenThisAttempt/$chunkLength)")
            } catch (io: IOException) {
              if (writtenThisAttempt > 0L) {
                totalRead.addAndGet(-writtenThisAttempt)
              }
              if (io is InterruptedIOException) throw io
              lastErr = io
            } finally {
              if (opened) runCatching { ds.close() }
            }
          }
          if (!completed) {
            throw (lastErr ?: IOException("تعذر تنزيل جزء من الملف"))
          }
        }
        futures.add(future)
      }

      for (future in futures) {
        checkCancelled()
        try {
          future.get()
        } catch (ce: java.util.concurrent.ExecutionException) {
          val cause = ce.cause
          if (cause is InterruptedIOException) throw cause
          throw (cause ?: ce)
        }
      }
    } finally {
      futures.forEach { it.cancel(true) }
      pool.shutdownNow()
    }
  }

  @OptIn(UnstableApi::class)
  private fun exportMediaWithTransformer(
    input: File,
    output: File,
    audioOnly: Boolean,
    fallbackAudioBitrate: Int,
    removeMusic: Boolean,
    expectedDurationUs: Long = 0L,
    checkCancelled: () -> Unit,
    progress: (Int) -> Unit,
  ) {
    val bitrate = sourceAudioBitrate(input, fallbackAudioBitrate)
    val encoder = DefaultEncoderFactory.Builder(appContext)
      .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(bitrate).build())
      .setEnableFallback(true)
      .build()

    val extractorsFactory = ExtractorsFactory {
      DefaultExtractorsFactory()
        .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        .setAmrExtractorFlags(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        .createExtractors()
        .map { extractor ->
          if (extractor !is FragmentedMp4Extractor) return@map extractor
          object : ForwardingExtractor(extractor) {
            override fun init(output: ExtractorOutput) {
              super.init(
                object : ForwardingExtractorOutput(output) {
                  override fun seekMap(seekMap: SeekMap) {
                    super.seekMap(
                      object : ForwardingSeekMap(seekMap) {
                        override fun getDurationUs(): Long = C.TIME_UNSET
                      },
                    )
                  }
                },
              )
            }
          }
        }.toTypedArray()
    }

    val builder = Transformer.Builder(appContext)
      .setMuxerFactory(InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
      .setAudioMimeType(MimeTypes.AUDIO_AAC)
      .setEncoderFactory(encoder)
      .setAssetLoaderFactory(
        ExoPlayerAssetLoader.Factory(
          appContext,
          DefaultDecoderFactory.Builder(appContext).build(),
          Clock.DEFAULT,
          DefaultMediaSourceFactory(appContext, extractorsFactory).setEnableClippingInMediaPeriod(true),
        ),
      )

    val done = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>()
    val thread = HandlerThread("safaa-dl-export").apply {
      setUncaughtExceptionHandler { _, err ->
        failure.compareAndSet(null, err)
        done.countDown()
      }
      start()
    }
    val handler = Handler(thread.looper)
    val musiclessProcessor = if (removeMusic) MusiclessAudioProcessor(appContext, true) else null
    val processors = if (musiclessProcessor != null) {
      listOf(musiclessProcessor)
    } else {
      emptyList()
    }
    var transformer: Transformer? = null
    var lastReportedPct = 0

    handler.post {
      try {
        val edit = EditedMediaItem.Builder(MediaItem.fromUri(input.toURI().toString()))
          .setRemoveVideo(audioOnly)
          .setEffects(Effects(processors, emptyList()))
          .build()
        transformer = builder
          .setLooper(thread.looper)
          .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
          .addListener(
            object : Transformer.Listener {
              override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (exportResult.audioEncoderName == null && removeMusic) {
                  failure.set(IOException("تعذر معالجة المسار الصوتي"))
                }
                done.countDown()
              }

              override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
              ) {
                failure.set(exportException)
                done.countDown()
              }
            },
          ).build()
        transformer?.start(edit, output.path)
      } catch (error: Throwable) {
        failure.set(error)
        done.countDown()
      }
    }

    try {
      while (!done.await(250, TimeUnit.MILLISECONDS)) {
        checkCancelled()
        if (done.count == 0L) break
        handler.post {
          try {
            if (done.count == 0L) return@post
            val holder = ProgressHolder()
            val available = transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE
            val computedPct = if (available) {
              holder.progress
            } else if (musiclessProcessor != null && expectedDurationUs > 0L) {
              ((musiclessProcessor.emittedDurationUs * 100L) / expectedDurationUs).toInt().coerceIn(1, 99)
            } else {
              -1
            }
            if (computedPct > lastReportedPct) {
              lastReportedPct = computedPct
              progress(computedPct)
            }
          } catch (_: Throwable) {
            // Never let progress polling throw uncaught on HandlerThread
          }
        }
      }
      failure.get()?.let { throw it }
    } finally {
      val released = CountDownLatch(1)
      val posted = handler.post {
        try {
          try {
            transformer?.cancel()
          } catch (_: Throwable) {
          }
          processors.forEach { proc ->
            runCatching { proc.reset() }
          }
        } finally {
          released.countDown()
          runCatching { thread.quitSafely() }
        }
      }
      if (!posted) {
        released.countDown()
        runCatching { thread.quitSafely() }
      }
      val interrupted = Thread.interrupted()
      try {
        released.await(8, TimeUnit.SECONDS)
      } finally {
        if (interrupted) Thread.currentThread().interrupt()
      }
    }
  }

  private fun sourceAudioBitrate(input: File, fallback: Int): Int {
    val extractor = MediaExtractor()
    return try {
      extractor.setDataSource(input.path)
      for (index in 0 until extractor.trackCount) {
        val format = extractor.getTrackFormat(index)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
          val trackBitrate = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0
          if (trackBitrate > 0) return trackBitrate.coerceAtLeast(32_000)
        }
      }
      fallback.takeIf { it > 0 }?.coerceAtLeast(32_000) ?: 128_000
    } catch (_: Throwable) {
      128_000
    } finally {
      runCatching { extractor.release() }
    }
  }

  private fun muxTracksToMp4(
    videoFile: File?,
    audioFile: File,
    outputFile: File,
    checkCancelled: () -> Unit,
    expectedDurationUs: Long = 0L,
    onProgress: (Int) -> Unit = {},
  ) {
    val videoExtractor = if (videoFile != null) MediaExtractor() else null
    val audioExtractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
      var videoTrackIndex = -1
      var outVideoTrack = -1
      if (videoExtractor != null && videoFile != null) {
        videoExtractor.setDataSource(videoFile.path)
        for (i in 0 until videoExtractor.trackCount) {
          val format = videoExtractor.getTrackFormat(i)
          if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
            videoTrackIndex = i
            break
          }
        }
        if (videoTrackIndex < 0) throw IOException("لم يتم العثور على مسار الفيديو")
        videoExtractor.selectTrack(videoTrackIndex)
      }

      audioExtractor.setDataSource(audioFile.path)
      var audioTrackIndex = -1
      for (i in 0 until audioExtractor.trackCount) {
        val format = audioExtractor.getTrackFormat(i)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
          audioTrackIndex = i
          break
        }
      }
      if (audioTrackIndex < 0) throw IOException("لم يتم العثور على المسار الصوتي")
      audioExtractor.selectTrack(audioTrackIndex)

      muxer = MediaMuxer(outputFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      if (videoExtractor != null && videoFile != null && videoTrackIndex >= 0) {
        outVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrackIndex))
        val rotation = runCatching {
          val retriever = MediaMetadataRetriever()
          try {
            retriever.setDataSource(videoFile.path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
          } finally {
            runCatching { retriever.release() }
          }
        }.getOrNull()
        if (rotation != null && (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)) {
          muxer.setOrientationHint(rotation)
        }
      }
      val outAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrackIndex))
      muxer.start()
      var muxerStarted = true
      var samplesWritten = 0L

      var buffer = ByteBuffer.allocate(2 * 1024 * 1024)
      val bufferInfo = MediaCodec.BufferInfo()
      var lastReportedPct = 0

      fun copyTrack(extractor: MediaExtractor, outTrack: Int, basePct: Int, spanPct: Int) {
        var lastPtsUs = -1L
        while (true) {
          checkCancelled()
          buffer.clear()
          val sampleSize = extractor.readSampleData(buffer, 0)
          if (sampleSize < 0) break
          if (sampleSize >= buffer.capacity() - 1024 && buffer.capacity() < 8 * 1024 * 1024) {
            buffer = ByteBuffer.allocate(buffer.capacity() * 2)
            continue
          }
          val sampleFlags = extractor.sampleFlags
          if ((sampleFlags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            val rawPts = extractor.sampleTime.coerceAtLeast(0L)
            val safePts = if (lastPtsUs >= 0L && rawPts <= lastPtsUs) lastPtsUs + 1L else rawPts
            lastPtsUs = safePts
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = safePts
            bufferInfo.flags = if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
              MediaCodec.BUFFER_FLAG_KEY_FRAME
            } else {
              0
            }
            muxer.writeSampleData(outTrack, buffer, bufferInfo)
            samplesWritten++
            if (expectedDurationUs > 0L) {
              val pct = (basePct + (safePts * spanPct) / expectedDurationUs).toInt().coerceIn(0, 100)
              if (pct > lastReportedPct) {
                lastReportedPct = pct
                onProgress(pct)
              }
            }
          }
          if (!extractor.advance()) break
        }
      }

      if (videoExtractor != null && outVideoTrack >= 0) {
        copyTrack(videoExtractor, outVideoTrack, 0, 65)
        copyTrack(audioExtractor, outAudioTrack, 65, 35)
      } else {
        copyTrack(audioExtractor, outAudioTrack, 0, 100)
      }
      onProgress(100)
      if (muxerStarted && samplesWritten > 0L) {
        runCatching { muxer.stop() }
      }
    } finally {
      runCatching { muxer?.release() }
      runCatching { videoExtractor?.release() }
      runCatching { audioExtractor.release() }
    }
  }

  private fun publishToMediaStore(
    source: File,
    fileName: String,
    audioOnly: Boolean,
    checkCancelled: () -> Unit,
  ): Uri {
    val mime = if (audioOnly) "audio/mp4" else "video/mp4"
    val folder = Environment.DIRECTORY_DOWNLOADS

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
      val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Safaa")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }
      val resolver = appContext.contentResolver
      val uri = resolver.insert(collection, values) ?: throw IOException("تعذر إنشاء ملف الوجهة")
      try {
        resolver.openOutputStream(uri)?.use { out ->
          source.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
              checkCancelled()
              val n = input.read(buf)
              if (n < 0) break
              out.write(buf, 0, n)
            }
          }
        } ?: throw IOException("تعذر فتح مجرى الكتابة للملف")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
      } catch (error: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
      }
    }

    val destFile = try {
      val publicDir = File(Environment.getExternalStoragePublicDirectory(folder), "Safaa")
      if (!publicDir.exists()) publicDir.mkdirs()
      if (!publicDir.exists() || !publicDir.canWrite()) {
        throw IOException("Public Downloads directory unavailable")
      }
      val candidate = resolveUniqueFile(publicDir, fileName)
      source.copyTo(candidate, overwrite = true)
      candidate
    } catch (_: Throwable) {
      val appDownloads = appContext.getExternalFilesDir(folder) ?: appContext.filesDir
      val fallbackDir = File(appDownloads, "Safaa").apply { mkdirs() }
      val candidate = resolveUniqueFile(fallbackDir, fileName)
      source.copyTo(candidate, overwrite = true)
      candidate
    }
    runCatching {
      MediaScannerConnection.scanFile(appContext, arrayOf(destFile.absolutePath), arrayOf(mime), null)
    }
    return safeContentUriForFile(destFile)
  }

  private fun safeContentUriForFile(file: File): Uri =
    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)

  private fun normalizeShareableUri(uriStr: String): Uri? {
    val parsed = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return null
    if (parsed.scheme.equals("file", ignoreCase = true)) {
      val path = parsed.path ?: return null
      return runCatching { safeContentUriForFile(File(path)) }.getOrNull()
    }
    return parsed
  }

  private fun resolveUniqueFile(dir: File, desiredName: String): File {
    val dotIndex = desiredName.lastIndexOf('.')
    val stem = if (dotIndex > 0) desiredName.substring(0, dotIndex) else desiredName
    val ext = if (dotIndex > 0) desiredName.substring(dotIndex) else ""
    var index = 0
    while (index < 1000) {
      val name = if (index == 0) desiredName else "$stem ($index)$ext"
      val candidate = File(dir, name)
      if (!candidate.exists()) return candidate
      index++
    }
    return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
  }

  private fun updateTask(taskId: String, transform: (SafaaDownloadTask) -> SafaaDownloadTask) {
    var updatedTask: SafaaDownloadTask? = null
    _tasksFlow.update { list ->
      list.map { item ->
        if (item.id == taskId) {
          transform(item).also { updatedTask = it }
        } else {
          item
        }
      }
    }
    val task = updatedTask ?: return
    postOrUpdateNotification(task)
    if (task.status == DownloadStatus.COMPLETED ||
      task.status == DownloadStatus.FAILED ||
      task.status == DownloadStatus.CANCELLED
    ) {
      persistHistoryToDisk()
    }
  }

  private fun notificationIdFor(taskId: String): Int =
    (taskId.hashCode() and 0x0FFFFFFF) + 20_000

  private fun ensureNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      runCatching {
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
          ?: return
        if (manager.getNotificationChannel(DOWNLOAD_CHANNEL_ID) == null) {
          val channel = NotificationChannel(
            DOWNLOAD_CHANNEL_ID,
            "التحميلات",
            NotificationManager.IMPORTANCE_LOW,
          ).apply {
            description = "عرض تقدم تنزيل المقاطع والصوتيات وحالة اكتمالها"
            setShowBadge(false)
          }
          manager.createNotificationChannel(channel)
        }
      }
    }
  }

  private fun postOrUpdateNotification(task: SafaaDownloadTask) {
    val prev = lastNotifiedState[task.id]
    val isTerminal = task.status == DownloadStatus.COMPLETED ||
      task.status == DownloadStatus.FAILED ||
      task.status == DownloadStatus.CANCELLED
    if (!isTerminal && prev != null && prev.first == task.status &&
      kotlin.math.abs(task.progressPercent - prev.second) < 5
    ) {
      return
    }
    lastNotifiedState[task.id] = task.status to task.progressPercent

    runCatching {
      ensureNotificationChannel()
      val manager = NotificationManagerCompat.from(appContext)
      val notifId = notificationIdFor(task.id)
      if (task.status == DownloadStatus.CANCELLED) {
        manager.cancel(notifId)
        lastNotifiedState.remove(task.id)
        return
      }

      val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
          appContext,
          android.Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
      if (!canNotify) {
        return
      }

      val builder = NotificationCompat.Builder(appContext, DOWNLOAD_CHANNEL_ID)
        .setContentTitle(task.title)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)

      when (task.status) {
        DownloadStatus.COMPLETED -> {
          lastNotifiedState.remove(task.id)
          val viewIntent = task.savedUri?.let { uriStr ->
            normalizeShareableUri(uriStr)?.let { safeUri ->
              Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(safeUri, if (task.isAudioOnly) "audio/mp4" else "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
              }
            }
          } ?: appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
          val openPending = viewIntent?.let {
            PendingIntent.getActivity(
              appContext,
              notifId,
              it,
              PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
          }
          builder
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentText("اكتمل التحميل — محفوظ في التنزيلات (Downloads/Safaa)")
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
          if (openPending != null) {
            builder.setContentIntent(openPending)
          }
        }
        DownloadStatus.FAILED -> {
          lastNotifiedState.remove(task.id)
          builder
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentText(task.errorMessage ?: "تعذّر إكمال التحميل")
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
        }
        else -> {
          val stageLabel = when (task.status) {
            DownloadStatus.QUEUED -> "في انتظار بدء التحميل..."
            DownloadStatus.DOWNLOADING -> "جاري التحميل... ${task.progressPercent}%"
            DownloadStatus.SEPARATING_MUSIC -> "جاري عزل الموسيقى... ${task.progressPercent}%"
            DownloadStatus.MUXING -> "جاري تجهيز الملف... ${task.progressPercent}%"
            else -> "جاري التحميل..."
          }
          builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentText(stageLabel)
            .setProgress(100, task.progressPercent.coerceIn(0, 100), task.status == DownloadStatus.QUEUED)
            .setOngoing(true)
            .setSilent(true)
        }
      }
      manager.notify(notifId, builder.build())
    }
  }

  companion object {
    private const val DOWNLOAD_CHANNEL_ID = "safaa_downloads"
    private const val DOWNLOAD_CHUNK_BYTES = 2L * 1024L * 1024L // 2 MB chunks bypass YouTube single-stream throttle
    private const val PARALLEL_DOWNLOAD_THREADS = 4
    private val CLEN_PARAM_REGEX = Regex("""(?:[?&])clen=(\d+)""", RegexOption.IGNORE_CASE)

    /** Prefers `audio/mp4` (`m4a`) matching [selectedAudio]'s track/language so downloads fast-remux without hanging at 90%. */
    fun selectBestDownloadAudioUrlAndMime(
      bundle: ExtractedStreamBundle,
      selectedAudio: AudioTrackOption?,
    ): Pair<String, String> {
      val preferredLang = selectedAudio?.locale?.lowercase()?.trim().orEmpty()
      val preferredOrig = selectedAudio?.isOriginal
      val pool = bundle.audioTracks.filter { it.url.isNotBlank() }
      val mp4Match = pool.firstOrNull { track ->
        val isMp4 = track.mimeType.contains("mp4", ignoreCase = true) ||
          track.mimeType.contains("m4a", ignoreCase = true)
        val langMatch = preferredLang.isBlank() || track.locale.lowercase().trim() == preferredLang
        val origMatch = preferredOrig == null || track.isOriginal == preferredOrig
        isMp4 && langMatch && origMatch
      } ?: if (selectedAudio == null) {
        pool.firstOrNull {
          it.mimeType.contains("mp4", ignoreCase = true) || it.mimeType.contains("m4a", ignoreCase = true)
        }
      } else {
        null
      }

      if (mp4Match != null) {
        return mp4Match.url to mp4Match.mimeType
      }
      if (selectedAudio != null && selectedAudio.url.isNotBlank()) {
        return selectedAudio.url to selectedAudio.mimeType
      }
      return bundle.audioStreamUrl to bundle.audioMimeType
    }

    /** Converts legacy `file://` URIs to safe shareable scheme check for Robolectric/JVM tests. */
    fun requiresFileProviderUpgrade(uriStr: String?): Boolean =
      uriStr?.trim()?.startsWith("file://", ignoreCase = true) == true

    /** Extracts exact `clen` byte size from YouTube `/videoplayback` URLs for instant multi-thread chunking. */
    fun extractContentLengthFromUrl(url: String?): Long {
      if (url.isNullOrBlank()) return -1L
      val raw = CLEN_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1) ?: return -1L
      return raw.toLongOrNull()?.takeIf { it > 0L } ?: -1L
    }

    /** Sanitizes an Arabic/English video title into a filesystem-safe download filename. */
    fun sanitizeFileName(
      baseTitle: String,
      isAudioOnly: Boolean,
      removeMusic: Boolean,
      qualityTag: String = "",
    ): String {
      val cleaned = baseTitle
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.')
        .ifBlank { "Safaa_Media" }
        .take(90)
        .trim()
      val suffix = buildString {
        if (!isAudioOnly && qualityTag.isNotBlank()) append(" [$qualityTag]")
        if (removeMusic) append(" (بدون موسيقى)")
      }
      val ext = if (isAudioOnly) "m4a" else "mp4"
      return "$cleaned$suffix.$ext"
    }

    /** Picks cleanest downloadable video options per resolution, strongly preferring H.264/MP4 for universal playback. */
    fun selectableVideoOptions(options: List<VideoQualityOption>): List<VideoQualityOption> {
      if (options.isEmpty()) return emptyList()
      return options
        .filter { it.url.isNotBlank() && it.resolutionHeight > 0 }
        .groupBy { it.resolutionHeight }
        .entries
        .sortedByDescending { it.key }
        .map { (_, candidates) ->
          candidates.firstOrNull { !it.isVideoOnly && it.mimeType.contains("mp4", ignoreCase = true) }
            ?: candidates.firstOrNull { it.mimeType.contains("mp4", ignoreCase = true) }
            ?: candidates.first()
        }
    }
  }
}
