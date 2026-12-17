package com.example.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DownloadStatus {
  QUEUED,
  DOWNLOADING,
  SEPARATING_MUSIC,
  MUXING,
  COMPLETED,
  FAILED,
  CANCELLED,
}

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
 * Multi-format offline downloader supporting selectable video MP4 resolutions and M4A/AAC audio-only
 * downloads, with optional on-device Spleeter AI music removal powered by Media3 Transformer and
 * Safaa's anti-403 {@link SafaaYoutubeHttpDataSource}.
 */
class SafaaDownloadManager(
  private val appContext: Context,
) {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _tasksFlow = MutableStateFlow<List<SafaaDownloadTask>>(emptyList())
  val tasksFlow: StateFlow<List<SafaaDownloadTask>> = _tasksFlow.asStateFlow()

  private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

  fun enqueueDownload(
    bundle: ExtractedStreamBundle,
    selectedVideo: VideoQualityOption?,
    selectedAudio: AudioTrackOption? = bundle.selectedAudioTrack,
    audioOnly: Boolean,
    removeMusic: Boolean,
  ): String {
    val taskId = UUID.randomUUID().toString()
    val videoOption = if (audioOnly) null else (selectedVideo ?: bundle.selectedVideo)
    val audioUrl = selectedAudio?.url?.takeIf { it.isNotBlank() } ?: bundle.audioStreamUrl
    val formatLabel = buildString {
      if (audioOnly) {
        append("صوت M4A • ${bundle.audioBitrateKbps.coerceAtLeast(96)}kbps")
      } else {
        append(videoOption?.label ?: "فيديو MP4")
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

    scope.launch {
      runDownloadTask(
        taskId = taskId,
        bundle = bundle,
        videoOption = videoOption,
        audioUrl = audioUrl,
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
    _tasksFlow.update { list -> list.filterNot { it.id == taskId } }
  }

  fun openDownloadedFile(context: Context, task: SafaaDownloadTask): Boolean {
    val uriStr = task.savedUri ?: return false
    val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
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
    audioOnly: Boolean,
    removeMusic: Boolean,
  ) {
    val stageDir = File(File(appContext.cacheDir, "safaa_downloads"), taskId).apply { mkdirs() }
    val cancelFlag = cancelFlags[taskId] ?: AtomicBoolean(false)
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
        val rawAudio = File(stageDir, "source_audio")
        updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 5) }
        downloadStream(audioUrl, rawAudio, { checkCancelled() }) { pct ->
          val scaled = if (removeMusic) (5 + pct * 0.35f).toInt() else (5 + pct * 0.85f).toInt()
          updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = scaled.coerceIn(5, 90)) }
        }
        checkCancelled()
        updateTask(taskId) {
          it.copy(
            status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
            progressPercent = if (removeMusic) 40 else 90,
          )
        }
        exportMediaWithTransformer(
          input = rawAudio,
          output = outputFile,
          audioOnly = true,
          fallbackAudioBitrate = bundle.audioBitrateKbps * 1000,
          removeMusic = removeMusic,
          checkCancelled = { checkCancelled() },
        ) { pct ->
          val base = if (removeMusic) 40 else 90
          val span = if (removeMusic) 55f else 8f
          updateTask(taskId) {
            it.copy(
              status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
              progressPercent = (base + pct * (span / 100f)).toInt().coerceIn(base, 98),
            )
          }
        }
      } else {
        val chosenVideo = videoOption ?: throw IOException("No downloadable video format available")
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
          val rawVideo = File(stageDir, "source_video")
          val rawAudio = File(stageDir, "source_audio")
          val processedAudio = File(stageDir, "clean_audio.m4a")

          updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 5) }
          downloadStream(chosenVideo.url, rawVideo, { checkCancelled() }) { pct ->
            updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = (5 + pct * 0.30f).toInt().coerceIn(5, 35)) }
          }
          checkCancelled()
          downloadStream(audioUrl, rawAudio, { checkCancelled() }) { pct ->
            updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, progressPercent = (35 + pct * 0.15f).toInt().coerceIn(35, 50)) }
          }
          checkCancelled()

          updateTask(taskId) {
            it.copy(
              status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
              progressPercent = 50,
            )
          }
          exportMediaWithTransformer(
            input = rawAudio,
            output = processedAudio,
            audioOnly = true,
            fallbackAudioBitrate = bundle.audioBitrateKbps * 1000,
            removeMusic = removeMusic,
            checkCancelled = { checkCancelled() },
          ) { pct ->
            updateTask(taskId) {
              it.copy(
                status = if (removeMusic) DownloadStatus.SEPARATING_MUSIC else DownloadStatus.MUXING,
                progressPercent = (50 + pct * 0.35f).toInt().coerceIn(50, 85),
              )
            }
          }
          checkCancelled()
          updateTask(taskId) { it.copy(status = DownloadStatus.MUXING, progressPercent = 88) }
          muxVideoAndAudioToMp4(rawVideo, processedAudio, outputFile) { checkCancelled() }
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
    val models = if (MusiclessModelHolder.preferMdxNet) {
      SafaaModelStores.mdxNet(appContext)
    } else {
      SafaaModelStores.musicless(appContext)
    }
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
      .setRangeParameterEnabled(false)
      .setRnParameterEnabled(true)
      .setAllowCrossProtocolRedirects(true)
    val dataSource = factory.createDataSource()
    val spec = DataSpec(Uri.parse(url))
    var opened = false
    try {
      val contentLength = dataSource.open(spec)
      opened = true
      var totalRead = 0L
      val buffer = ByteArray(128 * 1024)
      destination.outputStream().use { out ->
        while (true) {
          checkCancelled()
          val read = dataSource.read(buffer, 0, buffer.size)
          if (read == C.RESULT_END_OF_INPUT || read < 0) break
          if (read > 0) {
            out.write(buffer, 0, read)
            totalRead += read
            if (contentLength > 0L) {
              val pct = ((totalRead * 100L) / contentLength).toInt().coerceIn(0, 100)
              onProgress(pct)
            }
          }
        }
      }
      if (totalRead <= 0L) {
        throw IOException("لم يتم استلام أي بيانات من الخادم")
      }
    } finally {
      if (opened) {
        runCatching { dataSource.close() }
      }
    }
  }

  @OptIn(UnstableApi::class)
  private fun exportMediaWithTransformer(
    input: File,
    output: File,
    audioOnly: Boolean,
    fallbackAudioBitrate: Int,
    removeMusic: Boolean,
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

    val thread = HandlerThread("safaa-dl-export").apply { start() }
    val handler = Handler(thread.looper)
    val done = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>()
    val processors = if (removeMusic) {
      listOf(MusiclessAudioProcessor(appContext, true))
    } else {
      emptyList()
    }
    var transformer: Transformer? = null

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
        handler.post {
          val holder = ProgressHolder()
          if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
            progress(holder.progress)
          }
        }
      }
      failure.get()?.let { throw it }
    } finally {
      val released = CountDownLatch(1)
      handler.post {
        try {
          transformer?.cancel()
          processors.forEach { it.reset() }
        } finally {
          released.countDown()
          thread.quitSafely()
        }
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

  private fun muxVideoAndAudioToMp4(
    videoFile: File,
    audioFile: File,
    outputFile: File,
    checkCancelled: () -> Unit,
  ) {
    val videoExtractor = MediaExtractor()
    val audioExtractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
      videoExtractor.setDataSource(videoFile.path)
      audioExtractor.setDataSource(audioFile.path)

      var videoTrackIndex = -1
      for (i in 0 until videoExtractor.trackCount) {
        val format = videoExtractor.getTrackFormat(i)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
          videoTrackIndex = i
          break
        }
      }
      if (videoTrackIndex < 0) throw IOException("لم يتم العثور على مسار الفيديو")
      videoExtractor.selectTrack(videoTrackIndex)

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
      val outVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrackIndex))
      val outAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrackIndex))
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
      muxer.start()

      val buffer = ByteBuffer.allocate(1024 * 1024)
      val bufferInfo = MediaCodec.BufferInfo()

      fun copyTrack(extractor: MediaExtractor, outTrack: Int) {
        while (true) {
          checkCancelled()
          val sampleSize = extractor.readSampleData(buffer, 0)
          if (sampleSize < 0) break
          val sampleFlags = extractor.sampleFlags
          if ((sampleFlags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = extractor.sampleTime
            bufferInfo.flags = if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
              MediaCodec.BUFFER_FLAG_KEY_FRAME
            } else {
              0
            }
            muxer.writeSampleData(outTrack, buffer, bufferInfo)
          }
          if (!extractor.advance()) break
        }
      }

      copyTrack(videoExtractor, outVideoTrack)
      copyTrack(audioExtractor, outAudioTrack)
      muxer.stop()
    } finally {
      runCatching { muxer?.release() }
      runCatching { videoExtractor.release() }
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
    val folder = if (audioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val collection = if (audioOnly) {
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
      } else {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
      }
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

    val dir = File(Environment.getExternalStoragePublicDirectory(folder), "Safaa").apply { mkdirs() }
    val destFile = resolveUniqueFile(dir, fileName)
    source.copyTo(destFile, overwrite = true)
    MediaScannerConnection.scanFile(appContext, arrayOf(destFile.absolutePath), arrayOf(mime), null)
    return Uri.fromFile(destFile)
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
    _tasksFlow.update { list ->
      list.map { item -> if (item.id == taskId) transform(item) else item }
    }
  }

  companion object {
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
