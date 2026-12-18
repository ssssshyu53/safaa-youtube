package org.schabi.newpipe.player.musicless

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.player.helper.CustomRenderersFactory
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.postprocessing.Postprocessing

@RunWith(AndroidJUnit4::class)
class MusiclessDownloadExportTest {
    private fun stage(context: App, file: File): StoredFileHelper {
        val directory = org.schabi.newpipe.streams.io.StoredDirectoryHelper(context, Uri.fromFile(file.parentFile!!), "")
        val storage = MusiclessDownloadDestination.stage(context, directory, file.name)
        check(file.renameTo(File(storage.uri.path!!)))
        return storage
    }

    @Test
    fun sourceBitrateExportsStayWithinTenPercentAndCopyVideo() {
        val context = ApplicationProvider.getApplicationContext<App>()
        assertEquals(MusiclessModels.Status.READY, MusiclessModels.get(context).status)
        val directory = File(context.cacheDir, "musicless-size-test").apply { mkdirs() }
        val failures = mutableListOf<String>()
        try {
            for ((name, ranges) in listOf("aac48.m4a" to "", "h264.mp4" to "", "vp9.webm" to "", "vp9.webm" to "1000:5000")) {
                val file = File(directory, name)
                InstrumentationRegistry.getInstrumentation().context.assets.open("musicless-size/$name").use { source ->
                    file.outputStream().use { source.copyTo(it) }
                }
                val beforeSize = file.length()
                val beforeTracks = trackStats(file)
                val kind = if (name.endsWith("m4a")) 'a' else 'v'
                val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture").apply {
                    duration = 6
                    audioStreams = listOf(org.schabi.newpipe.extractor.stream.AudioStream.Builder().setId("audio").setContent(url, true).setAverageBitrate(48).build())
                }
                val algorithm = MusiclessDownload.select(true, kind, if (ranges.isEmpty()) null else Postprocessing.ALGORITHM_SEGMENTS, if (ranges.isEmpty()) null else arrayOf(ranges, ""), info)!!
                val mission = DownloadMission(arrayOf(info.url), stage(context, file), kind, algorithm)
                algorithm.setTemporalDir(directory)
                try {
                    algorithm.run(mission)
                } finally {
                    algorithm.cleanupTemporalDir()
                }
                val afterTracks = trackStats(file)
                android.util.Log.i("MusiclessSize", "$name ranges=$ranges input=$beforeSize output=${file.length()} before=$beforeTracks after=$afterTracks")
                assertTrue("$name audio bitrate was inflated", afterTracks.single { it.mime.startsWith("audio/") }.bitrate in 32_000..55_000)
                if (file.length() > beforeSize * 1.1) failures.add("$name grew: $beforeSize -> ${file.length()}")
                val beforeVideo = beforeTracks.filter { it.mime.startsWith("video/") }
                val afterVideo = afterTracks.filter { it.mime.startsWith("video/") }
                if (ranges.isEmpty()) {
                    if (beforeVideo.map { it.mime to it.hash } != afterVideo.map { it.mime to it.hash }) failures.add("$name video was not copied")
                } else {
                    assertEquals("Clipped export must retain video, allowing encoder fallback", 1, afterVideo.size)
                    val metadata = MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(file.path)
                        assertTrue(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 3850..4200)
                    } finally {
                        metadata.release()
                    }
                }
            }
            assertTrue(failures.joinToString("; "), failures.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    private data class TrackStats(val mime: String, val bitrate: Int, val measuredBitrate: Long, val channels: Int, val sampleRate: Int, val hash: String)

    private fun trackStats(file: File): List<TrackStats> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            return (0 until extractor.trackCount).map { index ->
                val format = extractor.getTrackFormat(index)
                fun integer(key: String) = if (format.containsKey(key)) format.getInteger(key) else -1
                extractor.selectTrack(index)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                val buffer = java.nio.ByteBuffer.allocate(1024 * 1024)
                var bytes = 0L
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    bytes += size
                    buffer.position(0).limit(size)
                    digest.update(buffer)
                    extractor.advance()
                }
                extractor.unselectTrack(index)
                val duration = format.getLong(MediaFormat.KEY_DURATION)
                TrackStats(format.getString(MediaFormat.KEY_MIME)!!, integer(MediaFormat.KEY_BIT_RATE), bytes * 8_000_000 / duration, integer(MediaFormat.KEY_CHANNEL_COUNT), integer(MediaFormat.KEY_SAMPLE_RATE), digest.digest().joinToString("") { "%02x".format(it) })
            }
        } finally {
            extractor.release()
        }
    }

    @Test
    fun realModelsExportVideoAudioAndClipsThenPlayOfflineWithoutInference() {
        val context = ApplicationProvider.getApplicationContext<App>()
        assertEquals("Provision verified models before this test", MusiclessModels.Status.READY, MusiclessModels.get(context).status)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val old = preferences.getBoolean(context.getString(R.string.remove_music_key), false)
        preferences.edit().putBoolean(context.getString(R.string.remove_music_key), true).commit()
        val directory = File(context.cacheDir, "musicless-export-test").apply { mkdirs() }
        try {
            for ((kind, ranges) in listOf('v' to "", 'a' to "", 'v' to "500:1500")) {
                val file = File(directory, "$kind-${ranges.hashCode()}.${if (kind == 'a') "m4a" else "mp4"}")
                InstrumentationRegistry.getInstrumentation().context.assets.open("musicless-spike.mp4").use { source ->
                    file.outputStream().use { source.copyTo(it) }
                }
                val info = StreamInfo(0, "https://www.youtube.com/watch?v=abcdefghijk", "https://www.youtube.com/watch?v=abcdefghijk", "Fixture").apply { duration = 3 }
                val innerName = if (ranges.isEmpty()) null else Postprocessing.ALGORITHM_SEGMENTS
                val algorithm = MusiclessDownload.select(true, kind, innerName, if (ranges.isEmpty()) null else arrayOf(ranges, ""), info)!!
                val mission = DownloadMission(arrayOf(info.url), stage(context, file), kind, algorithm)
                mission.offlineMetadata = OfflinePlaybackMetadata.capture(context, info, kind, info.url, ranges)
                algorithm.setTemporalDir(directory)
                try {
                    algorithm.run(mission)
                    assertEquals(DownloadMission.ERROR_NOTHING, mission.errCode)
                    assertTrue(mission.offlineMetadata.voicesOnly)
                    OfflinePlaybackMetadata.completed(mission)
                    assertTrue(OfflinePlaybackMetadata.resolve(context, Uri.fromFile(file).toString()).voicesOnly)
                    val metadata = MediaMetadataRetriever()
                    try {
                        metadata.setDataSource(file.path)
                        val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                        val expected = if (ranges.isEmpty()) 3000 else 1000
                        assertTrue("Wrong output duration $duration", duration in (expected - 150)..(expected + 200))
                        assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                        if (kind == 'v') assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                    } finally {
                        metadata.release()
                    }
                    playOffline(context, file)
                } finally {
                    algorithm.cleanupTemporalDir()
                    OfflinePlaybackMetadata.remove(context, Uri.fromFile(file).toString())
                }
            }
        } finally {
            preferences.edit().putBoolean(context.getString(R.string.remove_music_key), old).commit()
            directory.deleteRecursively()
        }
    }

    private fun playOffline(context: App, file: File) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ended = CountDownLatch(1)
        val error = AtomicReference<Exception>()
        var player: ExoPlayer? = null
        android.util.Log.i("MusiclessTest", "OFFLINE_PLAYBACK_START ${file.name}")
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context, CustomRenderersFactory(context)).build().apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) ended.countDown()
                    }
                    override fun onPlayerError(playbackError: androidx.media3.common.PlaybackException) {
                        error.set(playbackError)
                        ended.countDown()
                    }
                })
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true).build()
                setMediaItem(MusiclessSource.mark(MediaItem.fromUri(file.toURI().toString()), true))
                prepare()
                play()
            }
        }
        try {
            assertTrue("Offline playback hung", ended.await(30, TimeUnit.SECONDS))
            error.get()?.let { throw AssertionError("Offline playback failed", it) }
        } finally {
            instrumentation.runOnMainSync { player?.release() }
            android.util.Log.i("MusiclessTest", "OFFLINE_PLAYBACK_END ${file.name}")
        }
    }

    @Test
    fun cancellationStopsExportWhileItYieldsToPlayback() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val directory = File(context.cacheDir, "musicless-cancel-export-test").apply { mkdirs() }
        val file = File(directory, "cancelled.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("musicless-spike.mp4").use { source ->
            file.outputStream().use { source.copyTo(it) }
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = Runnable {
            entered.countDown()
            release.await()
        }
        val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture").apply { duration = 3 }
        val algorithm = MusiclessDownload.select(true, 'v', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), stage(context, file), 'v', algorithm)
        algorithm.setTemporalDir(directory)
        val failure = AtomicReference<Exception>()
        val worker = Thread {
            try {
                algorithm.run(mission)
            } catch (error: Exception) {
                failure.set(error)
            }
        }
        mission.threads = arrayOf(worker)
        try {
            MusiclessModelHolder.get().execute(playback, false)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            worker.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (MusiclessModelHolder.get().userCount() == 0 && worker.isAlive && System.nanoTime() < deadline) Thread.sleep(25)
            assertTrue("Export did not start its processor", MusiclessModelHolder.get().userCount() > 0)
            assertTrue("Export did not stage its input", directory.walkTopDown().any { it.name.endsWith(".input") })
            mission.cancel(true)
            worker.join(5000)
            assertFalse("Cancellation hung", worker.isAlive)
            assertTrue(failure.get() is java.io.InterruptedIOException)
            while (MusiclessFiles.isCleaning(mission.storage) && System.nanoTime() < deadline) Thread.sleep(10)
            assertFalse("Cancellation must release its destination", MusiclessFiles.isCleaning(mission.storage))
            assertFalse(file.exists())
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            release.countDown()
            worker.interrupt()
            worker.join(5000)
            algorithm.cleanupTemporalDir()
            directory.deleteRecursively()
        }
    }

    @Test
    fun unavailableVoicesMetadataFailsMissionButLeavesPublicOutputAlone() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val file = File(context.cacheDir, "musicless-metadata-failure.m4a").apply { writeBytes(ByteArray(100) { it.toByte() }) }
        val uri = Uri.fromFile(file).toString()
        val key = OfflinePlaybackMetadata.identity(context, uri)!!.key
        val record = File(context.filesDir, "offline_playback_metadata/$key.json")
        val blocked = listOf(record, File(record.path + ".bak"), File(record.path + ".new"))
        blocked.forEach { directory ->
            directory.mkdirs()
            File(directory, "block-write").writeText("fixture")
        }
        val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.current = mission.urls.size
        mission.psState = 2
        mission.offlineMetadata = OfflinePlaybackMetadata.capture(context, info, 'a', info.url, null)!!.apply { voicesOnly = true }
        try {
            DownloadMission::class.java.getDeclaredMethod("notifyFinished").apply { isAccessible = true }.invoke(mission)
            assertEquals(DownloadMission.ERROR_POSTPROCESSING, mission.errCode)
            assertTrue(file.exists())
            assertFalse(mission.isFinished)
            assertEquals(0, mission.psState)
            assertFalse(mission.offlineMetadata.voicesOnly)
            mission.resetState(true, false, DownloadMission.ERROR_NOTHING)
            assertEquals("Retry must separate the fresh download again", 0, mission.psState)
        } finally {
            blocked.forEach { it.deleteRecursively() }
            file.delete()
        }
    }

    @Test
    fun deleteEntryAfterSeparationKeepsTheFileAndPublishesItsMarkerAfterWritersExit() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val directory = File(context.cacheDir, "musicless-cancel-finalization").apply { mkdirs() }
        val file = File(directory, "voices.m4a").apply { writeText("separated voices") }
        val record = File(directory, "123").apply { writeText("pending mission") }
        val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.current = mission.urls.size
        mission.psState = 2
        mission.metadata = record
        mission.offlineMetadata = OfflinePlaybackMetadata.capture(context, info, 'a', info.url, null)!!.apply { voicesOnly = true }
        val release = CountDownLatch(1)
        val worker = Thread {
            while (release.count > 0) {
                try {
                    release.await()
                } catch (_: InterruptedException) { }
            }
            file.writeText("separated voices with artwork")
        }
        mission.threads = arrayOf(worker)
        worker.start()
        try {
            assertTrue(mission.cancel(false))
            assertEquals("separated voices", file.readText())
            assertTrue("Keep the journal until the artwork writer exits", record.exists())
            val journal = record.readBytes()
            release.countDown()
            worker.join(5000)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (MusiclessFiles.isCleaning(mission.storage) && System.nanoTime() < deadline) Thread.sleep(10)
            assertFalse(MusiclessFiles.isCleaning(mission.storage))
            assertEquals("separated voices with artwork", file.readText())
            assertFalse(OfflinePlaybackMetadata.resolve(context, file.toURI().toString()).voicesOnly)
            // Replay the durable pre-cleanup snapshot as if the process died before retirement.
            OfflinePlaybackMetadata.remove(context, file.toURI().toString())
            record.writeBytes(journal)
            val restored = requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
            restored.storage = StoredFileHelper.deserialize(restored.storage, context)
            assertTrue(MusiclessFiles.recoverCancellation(restored, record))
            assertEquals("separated voices with artwork", file.readText())
            assertFalse(OfflinePlaybackMetadata.resolve(context, file.toURI().toString()).voicesOnly)
        } finally {
            release.countDown()
            worker.join(5000)
            OfflinePlaybackMetadata.remove(context, file.toURI().toString())
            directory.deleteRecursively()
        }
    }

    @Test
    fun failedRemovalBecomesMissionErrorAndDeletesMusic() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val previous = MusiclessModels.get(context)
        val directory = File(context.cacheDir, "musicless-failed-export").apply { mkdirs() }
        val file = File(directory, "failed.m4a").apply { writeText("original music") }
        MusiclessModels.instance = MusiclessModels(File(directory, "absent-models"), "", MusiclessModels.NAMES, MusiclessModels.HASHES)
        val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val staged = stage(context, file)
        val mission = DownloadMission(arrayOf(info.url), staged, 'a', algorithm)
        algorithm.setTemporalDir(directory)
        try {
            DownloadMission::class.java.getDeclaredMethod("doPostprocessing").apply { isAccessible = true }.invoke(mission)
            assertEquals(DownloadMission.ERROR_POSTPROCESSING, mission.errCode)
            assertTrue(mission.errObject is MusiclessSeparationException)
            assertEquals(R.string.musicless_failed, MusiclessDownload.failureLabel(mission.psAlgorithm))
            assertFalse("Private input was retained on failure", File(staged.uri.path!!).exists())
            assertFalse("A public output was created on failure", file.exists())
            assertFalse(mission.isFinished)
        } finally {
            MusiclessModels.instance = previous
            algorithm.cleanupTemporalDir()
            directory.deleteRecursively()
        }
    }
}
