package org.schabi.newpipe.player.musicless

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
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
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.schabi.newpipe.App
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.postprocessing.MusiclessPostprocessing
import us.shandian.giga.postprocessing.Postprocessing

/** A mission snapshots the switch at enqueue time, never at export or retry time. */
object MusiclessDownload {
    const val ALGORITHM = "musicless"
    const val EXTRA = "musicless_download"
    const val SILENCE = "@silence"
    const val MUSIC_AND_SILENCE = "@music-and-silence"

    @JvmStatic
    fun sourceIdentity(source: String, kind: Char, skipSilence: Boolean): String = if (skipSilence && kind == 'a') source + (if ('#' in source) "&" else "#") + "wizestream-no-silence=1" else source

    @JvmStatic
    fun sourceIdentity(source: String, kind: Char, algorithm: Postprocessing?): String = sourceIdentity(source, kind, (algorithm as? MusiclessPostprocessing)?.skipSilence == true)

    // Keep the inner name/ranges visible to upstream HLS and segment mission setup.
    internal fun arguments(args: Array<String>?, kind: Char, removeMusic: Boolean, skipSilence: Boolean): Array<String>? = if (skipSilence && kind == 'a') (args ?: emptyArray()) + arrayOf(if (removeMusic) MUSIC_AND_SILENCE else SILENCE) else args

    @JvmStatic
    fun progressLabel(algorithm: Postprocessing?): Int = if ((algorithm as? MusiclessPostprocessing)?.removeMusic == false) org.schabi.newpipe.R.string.musicless_skipping_silence else org.schabi.newpipe.R.string.musicless_removing

    @JvmStatic
    fun failureLabel(algorithm: Postprocessing?): Int = if ((algorithm as? MusiclessPostprocessing)?.removeMusic == false) org.schabi.newpipe.R.string.musicless_audio_failed else org.schabi.newpipe.R.string.musicless_failed

    @JvmStatic
    fun isMusicless(algorithm: Postprocessing?): Boolean = algorithm is MusiclessPostprocessing

    @JvmStatic
    fun wasCancelled(algorithm: Postprocessing?): Boolean = (algorithm as? MusiclessPostprocessing)?.cancelled == true

    @JvmStatic
    fun setCancelled(algorithm: Postprocessing?, cancelled: Boolean) {
        (algorithm as? MusiclessPostprocessing)?.cancelled = cancelled
    }

    @JvmStatic
    fun isUnprocessed(mission: DownloadMission): Boolean = mission.storage != null && isMusicless(mission.psAlgorithm) && mission.psState != 2

    @JvmStatic
    fun needsCancellationCleanup(mission: DownloadMission, deleteFile: Boolean): Boolean {
        if (isUnprocessed(mission)) return true
        val metadata = mission.offlineMetadata ?: return false
        return !deleteFile && mission.storage != null && isMusicless(mission.psAlgorithm) && metadata.voicesOnly && !metadata.saved
    }

    @JvmStatic
    fun completeMetadata(mission: DownloadMission): Boolean {
        try {
            org.schabi.newpipe.download.OfflinePlaybackMetadata.completed(mission)
            return true
        } catch (error: MusiclessSeparationException) {
            mission.psState = 0
            mission.offlineMetadata.voicesOnly = false
            try {
                MusiclessFiles.discardPrivate(App.instance, mission.storage)
            } catch (cleanup: MusiclessSeparationException) {
                error.addSuppressed(cleanup)
            }
            mission.notifyError(DownloadMission.ERROR_POSTPROCESSING, error)
            return false
        }
    }

    /** Generic upstream recovery still handles non-Musicless postprocessors. */
    @JvmStatic
    fun recoverInterrupted(mission: DownloadMission): Boolean {
        if (!isMusicless(mission.psAlgorithm)) return false
        try {
            MusiclessFiles.discardPrivate(App.instance, mission.storage)
        } catch (error: MusiclessSeparationException) {
            mission.errObject = error
        }
        mission.offlineMetadata?.voicesOnly = false
        mission.psState = 0
        mission.errCode = DownloadMission.ERROR_POSTPROCESSING
        return true
    }

    internal fun outputPlan(enabled: Boolean, audio: Boolean, plan: org.schabi.newpipe.download.DownloadOutputPlan, skipSilence: Boolean = false): org.schabi.newpipe.download.DownloadOutputPlan {
        val skip = audio && skipSilence
        if (!enabled && !skip) return plan
        return plan.copy(
            filename = "${plan.filename.substringBeforeLast('.')}${if (enabled) " (voices)" else ""}${if (skip) " (no silence)" else ""}.${if (audio) "m4a" else "mp4"}",
            mimeType = if (audio) "audio/mp4" else "video/mp4"
        )
    }

    @JvmStatic
    fun recordCancellation(mission: DownloadMission, lock: Any): Boolean {
        (mission.psAlgorithm as? MusiclessPostprocessing)?.let {
            it.cancelled = true
            it.deleteFileOnCancel = mission.deleteFileOnCancel
        }
        // Keep a recoverable cleanup record until every writer has stopped.
        return synchronized(lock) { MusiclessFiles.recordCancellation(mission) }
    }

    @JvmStatic
    fun writeMissionRecord(mission: DownloadMission) {
        if (wasCancelled(mission.psAlgorithm)) {
            MusiclessFiles.recordCancellation(mission)
        } else {
            us.shandian.giga.get.MissionMetadataStore.write(mission.metadata, mission)
        }
    }

    @JvmStatic
    fun deleteMissionRecord(mission: DownloadMission): Boolean {
        val record = mission.metadata ?: return true
        val cancelled = wasCancelled(mission.psAlgorithm)
        val result = if (cancelled) MusiclessFiles.retireRecord(record) else us.shandian.giga.get.MissionMetadataStore.delete(record)
        if (result || !cancelled) mission.metadata = null
        return result
    }

    @JvmStatic
    fun needsRetry(mission: DownloadMission): Boolean = isMusicless(mission.psAlgorithm) && mission.isPsFailed

    @JvmStatic
    @JvmOverloads
    fun select(enabled: Boolean, kind: Char, name: String?, args: Array<String>?, info: org.schabi.newpipe.extractor.stream.StreamInfo, skipSilence: Boolean = false): Postprocessing? {
        val transported = args?.lastOrNull() in listOf(SILENCE, MUSIC_AND_SILENCE)
        val skip = (skipSilence || transported) && kind == 'a'
        val innerArgs = if (transported) args!!.dropLast(1).toTypedArray() else args.orEmpty()
        return if ((enabled || skip) && kind in listOf('a', 'v')) {
            val flags = if (skip) arrayOf(if (enabled) MUSIC_AND_SILENCE else SILENCE) else emptyArray()
            Postprocessing.getAlgorithm(ALGORITHM, flags + arrayOf(name.orEmpty()) + innerArgs, info)
        } else {
            name?.let { Postprocessing.getAlgorithm(it, args, info) }
        }
    }

    @JvmStatic
    fun process(mission: DownloadMission, output: File, inner: Postprocessing?, context: Context = App.instance, sourceAudioBitrate: Int = 0, removeMusic: Boolean = true, skipSilence: Boolean = false) {
        val input = File(output.path + ".input")
        var success = false
        fun checkCancelled() {
            if (mission.isCancellationRequested) throw InterruptedIOException("Musicless download cancelled")
        }
        try {
            checkCancelled()
            inner?.let {
                it.setTemporalDir(output.parentFile!!)
                try {
                    it.run(mission)
                    if (mission.errCode != DownloadMission.ERROR_NOTHING) throw IOException("Preparing musicless source failed", mission.errObject)
                } finally {
                    it.cleanupTemporalDir()
                }
            }
            if (removeMusic) awaitModels(context, ::checkCancelled)
            mission.storage.stream.use { source ->
                input.outputStream().use { destination ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = source.read(buffer)
                        if (count < 0) break
                        destination.write(buffer, 0, count)
                    }
                }
            }
            export(context, input, output, mission.kind == 'a', sourceAudioBitrate, removeMusic, skipSilence, ::checkCancelled)
            checkCancelled()
            if (skipSilence) {
                val duration = durationMillis(output)
                mission.duration = duration / 1000
                // Silence changes the timeline; source-time chapters and skips would target speech.
                mission.sponsorBlockSegments = emptyArray()
                mission.offlineMetadata = mission.offlineMetadata?.copy(durationMillis = duration, chapters = emptyList())
            }
            val stage = mission.storage
            val published = MusiclessDownloadDestination.publish(context, stage, output, mission.kind == 'a', ::checkCancelled)
            synchronized(mission) {
                checkCancelled()
                org.schabi.newpipe.download.offline.OfflineLibrary.movePending(context, stage.uri.toString(), published.uri.toString())
                mission.storage = published
                mission.length = output.length()
                mission.done = mission.length
                mission.offlineMetadata?.voicesOnly = removeMusic
                success = true
            }
            MusiclessFiles.discardPrivate(context, stage)
        } catch (error: Exception) {
            if (error is InterruptedIOException || error is InterruptedException || mission.isCancellationRequested) throw InterruptedIOException("Musicless download cancelled").apply { initCause(error) }
            throw MusiclessSeparationException(error, removeMusic)
        } finally {
            input.delete()
            output.delete()
            // Never leave the downloaded original (or an incomplete replacement) after failure.
            if (!success) {
                if (!mission.deleted) MusiclessFiles.discardPrivate(context, mission.storage)
            }
        }
    }

    internal fun durationMillis(file: File): Long {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: throw IOException("Missing exported duration")
        } finally {
            retriever.release()
        }
    }

    internal fun audioBitrate(trackBitrate: Int, streamBitrate: Int): Int = (trackBitrate.takeIf { it > 0 } ?: streamBitrate.takeIf { it > 0 } ?: 128_000).coerceAtLeast(32_000)

    internal fun streamAudioBitrate(info: org.schabi.newpipe.extractor.stream.StreamInfo?, urls: Array<String>, recovery: Array<us.shandian.giga.get.MissionRecoveryInfo>? = null): Int {
        val stream = info?.audioStreams?.firstOrNull { it.content in urls }
        val kbps = stream?.averageBitrate ?: recovery?.firstOrNull { it.kind == 'a' }?.desiredBitrate ?: 0
        return stream?.bitrate?.takeIf { it > 0 } ?: (kbps.toLong() * 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun sourceAudioBitrate(input: File, fallback: Int): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.path)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    return audioBitrate(if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0, fallback)
                }
            }
            return audioBitrate(0, fallback)
        } finally {
            extractor.release()
        }
    }

    internal fun videoBitrate(trackBitrate: Int, bytes: Long, durationUs: Long, audioBitrate: Int): Int = when {
        trackBitrate > 0 -> trackBitrate
        durationUs > 0 -> (bytes * 8_000_000 / durationUs - audioBitrate).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        else -> VideoEncoderSettings.NO_VALUE
    }

    private fun sourceVideoBitrate(input: File, audioBitrate: Int): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.path)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    // WebM usually omits track bitrate; estimate from file rate minus its audio.
                    return videoBitrate(if (format.containsKey(MediaFormat.KEY_BIT_RATE)) format.getInteger(MediaFormat.KEY_BIT_RATE) else 0, input.length(), if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0, audioBitrate)
                }
            }
            return VideoEncoderSettings.NO_VALUE
        } finally {
            extractor.release()
        }
    }

    internal fun exportBuilder(context: Context, input: File, fallbackAudioBitrate: Int, transcodeVideo: Boolean = false): Transformer.Builder {
        val bitrate = sourceAudioBitrate(input, fallbackAudioBitrate)
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(bitrate).build())
            .setEnableFallback(true)
        if (transcodeVideo) encoder.setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(sourceVideoBitrate(input, bitrate)).build())
        // The default MP4 muxer supports VP9/AV1 too; leave unedited video eligible for copying.
        return Transformer.Builder(context)
            // Offline files do not need the muxer's 400 KB streaming metadata reservation.
            .setMuxerFactory(InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder.build())
    }

    internal fun awaitModels(context: Context, checkCancelled: () -> Unit) {
        val models = MusiclessModels.get(context)
        models.start()
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
        while (models.status == MusiclessModels.Status.DOWNLOADING && System.nanoTime() < deadline) {
            checkCancelled()
            Thread.sleep(250)
        }
        if (models.status != MusiclessModels.Status.READY) throw IOException(models.error ?: "Voice models not ready")
    }

    internal fun processors(context: Context, removeMusic: Boolean, skipSilence: Boolean): List<androidx.media3.common.audio.AudioProcessor> = buildList {
        if (removeMusic) add(MusiclessAudioProcessor(context, true))
        if (skipSilence) add(androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor().apply { setEnabled(true) })
    }

    internal fun wholeFileExtractors(): ExtractorsFactory = ExtractorsFactory {
        DefaultExtractorsFactory()
            .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
            .setAmrExtractorFlags(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
            .createExtractors().map { extractor ->
                if (extractor !is FragmentedMp4Extractor) return@map extractor
                object : ForwardingExtractor(extractor) {
                    override fun init(output: ExtractorOutput) {
                        super.init(object : ForwardingExtractorOutput(output) {
                            override fun seekMap(seekMap: SeekMap) {
                                // Per-fragment indexes aren't a stable total duration. Export to EOF.
                                super.seekMap(object : ForwardingSeekMap(seekMap) {
                                    override fun getDurationUs(): Long = C.TIME_UNSET
                                })
                            }
                        })
                    }
                }
            }.toTypedArray()
    }

    internal fun export(context: Context, input: File, output: File, audioOnly: Boolean, sourceAudioBitrate: Int = 0, removeMusic: Boolean = true, skipSilence: Boolean = false, checkCancelled: () -> Unit, progress: (Int) -> Unit = {}) {
        val builder = exportBuilder(context, input, sourceAudioBitrate).setAssetLoaderFactory(
            ExoPlayerAssetLoader.Factory(
                context,
                DefaultDecoderFactory.Builder(context).build(),
                Clock.DEFAULT,
                DefaultMediaSourceFactory(context, wholeFileExtractors()).setEnableClippingInMediaPeriod(true)
            )
        )
        val thread = HandlerThread("musicless-export").apply { start() }
        val handler = Handler(thread.looper)
        val done = CountDownLatch(1)
        val failure = AtomicReference<Exception>()
        val processors = processors(context, removeMusic, skipSilence)
        var transformer: Transformer? = null
        handler.post {
            try {
                val edit = EditedMediaItem.Builder(MediaItem.fromUri(input.toURI().toString()))
                    .setRemoveVideo(audioOnly).setEffects(Effects(processors, emptyList())).build()
                transformer = builder.setLooper(thread.looper)
                    .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (exportResult.audioEncoderName == null) failure.set(IOException("No processed audio track"))
                            done.countDown()
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            failure.set(exportException)
                            done.countDown()
                        }
                    }).build()
                transformer!!.start(edit, output.path)
            } catch (error: Exception) {
                failure.set(error)
                done.countDown()
            }
        }
        try {
            while (!done.await(250, TimeUnit.MILLISECONDS)) {
                checkCancelled()
                handler.post {
                    val holder = androidx.media3.transformer.ProgressHolder()
                    if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress)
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
                if (!released.await(10, TimeUnit.SECONDS)) throw IOException("Musicless exporter did not stop")
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }
}
