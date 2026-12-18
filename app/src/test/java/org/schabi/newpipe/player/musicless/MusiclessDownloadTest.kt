package org.schabi.newpipe.player.musicless

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.streams.io.StoredDirectoryHelper
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.postprocessing.Postprocessing

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MusiclessDownloadTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val info get() = StreamInfo(0, "https://www.youtube.com/watch?v=abcdefghijk", "https://www.youtube.com/watch?v=abcdefghijk", "Fixture").apply { duration = 3 }

    @org.junit.Before
    fun setStagingRoot() {
        val app = org.mockito.Mockito.mock(org.schabi.newpipe.App::class.java)
        org.mockito.Mockito.`when`(app.noBackupFilesDir).thenReturn(context.noBackupFilesDir)
        org.robolectric.util.ReflectionHelpers.setStaticField(org.schabi.newpipe.App::class.java, "instance", app)
    }

    private fun stage(directory: File, name: String, data: String): Pair<StoredFileHelper, File> {
        val storage = MusiclessDownloadDestination.stage(context, org.schabi.newpipe.streams.io.StoredDirectoryHelper(context, Uri.fromFile(directory), ""), name)
        return storage to File(storage.uri.path!!).apply { writeText(data) }
    }

    @Test
    fun wholeFileExportDoesNotUsePartialFragmentDurations() {
        // FFmpeg AAC sine with -movflags +dash -frag_duration 300000.
        val data = checkNotNull(javaClass.getResourceAsStream("/musicless/fragmented.m4a")).use { it.readBytes() }
        val extractor = MusiclessDownload.wholeFileExtractors().createExtractors()
            .single { it.underlyingImplementation is FragmentedMp4Extractor }
        val durations = mutableListOf<Long>()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = androidx.media3.extractor.DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) {
                durations.add(seekMap.durationUs)
            }
        })
        val stream = data.inputStream()
        val input = DefaultExtractorInput(stream::read, 0, data.size.toLong())
        val position = PositionHolder()
        var result = extractor.read(input, position)
        while (result == Extractor.RESULT_CONTINUE) result = extractor.read(input, position)
        assertEquals(Extractor.RESULT_END_OF_INPUT, result)
        assertTrue(durations.size > 1)
        assertTrue(durations.all { it == C.TIME_UNSET })
    }

    @Test
    fun audioBitrateUsesTrackThenStreamThenDefaultAndClampsTinyValues() {
        assertEquals(48_000, MusiclessDownload.audioBitrate(48_000, 96_000))
        assertEquals(64_000, MusiclessDownload.audioBitrate(-1, 64_000))
        assertEquals(128_000, MusiclessDownload.audioBitrate(0, -1))
        assertEquals(32_000, MusiclessDownload.audioBitrate(1, 96_000))
        assertEquals(32_000, MusiclessDownload.audioBitrate(-1, 8_000))
    }

    @Test
    fun clippedVideoBitrateUsesTrackOrEstimatesFileRateWithoutAudio() {
        assertEquals(80_000, MusiclessDownload.videoBitrate(80_000, 150_000, 6_000_000, 48_000))
        assertEquals(152_000, MusiclessDownload.videoBitrate(-1, 150_000, 6_000_000, 48_000))
        assertEquals(1, MusiclessDownload.videoBitrate(-1, 1, 6_000_000, 48_000))
        assertEquals(androidx.media3.transformer.VideoEncoderSettings.NO_VALUE, MusiclessDownload.videoBitrate(-1, 150_000, 0, 48_000))
    }

    @Test
    fun streamBitrateMatchesOnlyTheDownloadedAudioAndConvertsKbps() {
        val selected = org.schabi.newpipe.extractor.stream.AudioStream.Builder()
            .setId("selected").setContent("selected", true).setAverageBitrate(48).build()
        val other = org.schabi.newpipe.extractor.stream.AudioStream.Builder()
            .setId("other").setContent("other", true).setAverageBitrate(128).build()
        val streams = info.apply { audioStreams = listOf(other, selected) }
        assertEquals(48_000, MusiclessDownload.streamAudioBitrate(streams, arrayOf("video", "selected")))
        assertEquals(0, MusiclessDownload.streamAudioBitrate(streams, arrayOf("missing")))
        assertEquals(0, MusiclessDownload.streamAudioBitrate(null, arrayOf("selected")))
        val recovery = arrayOf(us.shandian.giga.get.MissionRecoveryInfo(selected))
        assertEquals(48_000, MusiclessDownload.streamAudioBitrate(streams, arrayOf("refreshed-url"), recovery))
        assertEquals(48_000, MusiclessDownload.streamAudioBitrate(null, arrayOf("refreshed-url"), recovery))
    }

    @Test
    fun selectionSnapshotsOnOffAndPreservesInnerAlgorithms() {
        assertNull(MusiclessDownload.select(false, 'a', null, null, info))
        assertFalse(MusiclessDownload.isMusicless(MusiclessDownload.select(false, 'a', Postprocessing.ALGORITHM_M4A_NO_DASH, null, info)))
        for (name in listOf(null, Postprocessing.ALGORITHM_M4A_NO_DASH, Postprocessing.ALGORITHM_SEGMENTS, Postprocessing.ALGORITHM_HLS_TO_MP4)) {
            val algorithm = MusiclessDownload.select(true, 'v', name, arrayOf("fixture"), info)!!
            assertTrue(MusiclessDownload.isMusicless(algorithm))
            if (name != null) assertTrue(algorithm.toString().contains(name))
        }
        assertFalse(MusiclessDownload.isMusicless(MusiclessDownload.select(true, 's', Postprocessing.ALGORITHM_TTML_CONVERTER, null, info)))
    }

    @Test
    fun enqueueUsesTheOutputPlanSnapshotInsteadOfRereadingPreferences() {
        val preferences = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(R.string.remove_music_key)
        val original = preferences.getBoolean(key, false)
        val file = File(context.cacheDir, "snapshot.m4a").apply { writeText("fixture") }
        val storage = StoredFileHelper(context, null, Uri.fromFile(file), "")
        try {
            for (snapshot in listOf(true, false)) {
                preferences.edit().putBoolean(key, !snapshot).commit()
                us.shandian.giga.service.DownloadManagerService.startMission(
                    context, arrayOf(info.url), storage, 'a', 1, info, null, null, 0,
                    arrayListOf(), null, null, null, snapshot
                )
                val intent = org.robolectric.Shadows.shadowOf(context).nextStartedService
                assertEquals(snapshot, intent.getBooleanExtra(MusiclessDownload.EXTRA, !snapshot))
            }
        } finally {
            preferences.edit().putBoolean(key, original).commit()
            file.delete()
        }
    }

    @Test
    fun unavailableModelsFailClosedAndRemoveOriginalAndTemporaryFiles() {
        val directory = File(context.cacheDir, "musicless-failure-${System.nanoTime()}").apply { mkdirs() }
        val (storage, original) = stage(directory, "voices.m4a", "unprocessed music")
        val output = File(directory, "export.tmp").apply { writeText("partial") }
        File(output.path + ".input").writeText("private source")
        val previous = MusiclessModels.instance
        MusiclessModels.instance = MusiclessModels(File(directory, "models"), "", MusiclessModels.NAMES, MusiclessModels.HASHES)
        val mission = DownloadMission(arrayOf(info.url), storage, 'a', null)
        try {
            val error = assertThrows(MusiclessSeparationException::class.java) { MusiclessDownload.process(mission, output, null, context) }
            assertEquals(context.getString(R.string.musicless_failed), error.message)
            assertFalse(original.exists())
            assertFalse(output.exists())
            assertFalse(File(output.path + ".input").exists())
        } finally {
            MusiclessModels.instance = previous
            directory.deleteRecursively()
        }
    }

    @Test
    fun stagedSafDownloadReopensTheGrantedTree() {
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Movies")
        val directory = StoredDirectoryHelper(context, tree, "video")
        val storage = MusiclessDownloadDestination.stage(context, directory, "voices.mp4")
        assertEquals(directory.uri, storage.parentUri)
        val reopened = StoredDirectoryHelper(context, storage.parentUri, storage.tag)
        assertEquals(directory.uri, reopened.uri)
        assertEquals(listOf(tree), context.contentResolver.persistedUriPermissions.map { it.uri })
    }

    @Test
    fun downloadedBytesStayPrivateAndPublishingDoesNotOverwrite() {
        val directory = File(context.cacheDir, "public-voices").apply { mkdirs() }
        val existing = File(directory, "voices.m4a").apply { writeText("user original") }
        val (storage, privateSource) = stage(directory, existing.name, "unprocessed music")
        val output = File(context.cacheDir, "separated").apply { writeText("processed voices") }
        assertEquals(listOf(existing.name), directory.list()!!.toList())
        assertEquals("unprocessed music", privateSource.readText())
        val copy = MusiclessDownloadDestination.publish(context, storage, output, true) {}
        assertEquals("user original", existing.readText())
        assertEquals("processed voices", File(copy.uri.path!!).readText())
    }

    @Test
    fun cancellationRecoveryRetainsRecordWhenTheGrantIsUnavailable() {
        val record = File(context.cacheDir, "lost-grant-record").apply { writeText("journal") }
        val invalid = StoredFileHelper(Uri.parse("content://documents/tree/foo"), "unknown.m4a", "audio/mp4", "")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), invalid, 'a', algorithm)
        MusiclessDownload.setCancelled(algorithm, true)
        assertFalse(MusiclessFiles.recoverCancellation(mission, record))
        assertTrue(record.exists())
        assertFalse(MusiclessFiles.isCleaning(invalid))
        assertEquals(DownloadMission.ERROR_POSTPROCESSING, mission.errCode)
    }

    @Test
    fun invalidSavedAlgorithmCannotLeaveAnUnprocessedFile() {
        val (storage, file) = stage(context.cacheDir, "invalid-algorithm.m4a", "music")
        val algorithm = MusiclessDownload.select(true, 'a', "unknown-algorithm", null, info)!!
        val mission = DownloadMission(arrayOf(info.url), storage, 'a', algorithm)
        assertThrows(MusiclessSeparationException::class.java) { algorithm.run(mission) }
        assertFalse(file.exists())
    }

    @Test
    fun cancellationScrubsUnprocessedSourceAndHonorsDeleteMode() {
        for (delete in listOf(false, true)) {
            val (storage, file) = stage(context.cacheDir, "cancelled-$delete.m4a", "music")
            val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
            val mission = DownloadMission(arrayOf(info.url), storage, 'a', algorithm)
            assertTrue(mission.cancel(delete))
            if (delete) assertFalse(file.exists()) else assertEquals(0L, file.length())
            file.delete()
        }
    }

    @Test
    fun restartHonorsTheSerializedCancellationDeleteMode() {
        for (delete in listOf(false, true)) {
            val directory = File(context.cacheDir, "restart-cancel-$delete").apply { mkdirs() }
            val (storage, file) = stage(directory, "voices.m4a", "music")
            val record = File(directory, "123")
            val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
            val mission = DownloadMission(arrayOf(info.url), storage, 'a', algorithm)
            // Keep a real cancellation journal alive without leaving a worker behind in the test.
            val release = java.util.concurrent.CountDownLatch(1)
            val worker = Thread {
                while (release.count > 0) {
                    try {
                        release.await()
                    } catch (_: InterruptedException) { }
                }
            }
            mission.metadata = record
            mission.threads = arrayOf(worker)
            worker.start()
            try {
                assertTrue(mission.cancel(delete))
                val restored = requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
                restored.storage = StoredFileHelper.deserialize(restored.storage, context)
                assertTrue(MusiclessFiles.recoverCancellation(restored, record))
                if (delete) {
                    assertFalse(file.exists())
                } else {
                    assertTrue("Non-deleting cancellation must retain the destination after restart", file.exists())
                    assertTrue(restored.storage.canWrite())
                    assertEquals(0L, file.length())
                }
                assertFalse(record.exists())
            } finally {
                release.countDown()
                worker.join(5000)
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while (MusiclessFiles.isCleaning(mission.storage) && System.nanoTime() < deadline) Thread.sleep(10)
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun currentFailedMissionSurvivesSerializationAndCorruptRecordsAreIgnored() {
        val file = File(context.cacheDir, "failed-mission.m4a").apply { writeText("fixture") }
        val record = File(context.cacheDir, "failed-mission-record")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.errCode = DownloadMission.ERROR_POSTPROCESSING
        mission.errObject = MusiclessSeparationException(IOException("export failed"))
        try {
            java.io.ObjectOutputStream(record.outputStream()).use { it.writeObject(mission) }
            val restored = requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
            assertTrue(MusiclessDownload.needsRetry(restored))
            assertTrue(restored.errObject is MusiclessSeparationException)
            assertEquals("export failed", restored.errObject.cause?.message)
            record.writeText("corrupt serialized mission")
            assertNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
            assertEquals("fixture", file.readText())
        } finally {
            file.delete()
            record.delete()
        }
    }

    @Test
    fun providerWithoutDeleteSupportIsTruncated() {
        val file = File(context.cacheDir, "write-only-provider.m4a").apply { writeText("music") }
        val storage = object : StoredFileHelper(context, null, Uri.fromFile(file), "") {
            override fun delete() = false
        }
        try {
            MusiclessFiles.discard(storage)
            assertEquals(0L, file.length())
            file.writeText("music")
            val denied = object : StoredFileHelper(context, null, Uri.fromFile(file), "") {
                override fun delete() = false
                override fun truncate() {
                    throw IOException("Provider denied cleanup")
                }
            }
            assertThrows(MusiclessSeparationException::class.java) { MusiclessFiles.discard(denied) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun deleteEntryBeforePostprocessingScrubsLateWorkerWrites() {
        val (storage, file) = stage(context.cacheDir, "cancel-before-processing.m4a", "music")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), storage, 'a', algorithm)
        val record = File(context.cacheDir, "cancel-pending-record").apply { writeText("placeholder") }
        mission.metadata = record
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val worker = Thread {
            started.countDown()
            while (release.count > 0) {
                try {
                    release.await()
                } catch (_: InterruptedException) { }
            }
            file.writeText("late unprocessed music")
        }
        mission.threads = arrayOf(worker)
        worker.start()
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        try {
            assertTrue(mission.cancel(false))
            assertTrue("Keep restart cleanup metadata until all writers exit", record.exists())
            val persisted = requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
            assertTrue(MusiclessDownload.wasCancelled(persisted.psAlgorithm))
            assertFalse(persisted.enqueued)
            val replacement = StoredFileHelper(context, null, Uri.fromFile(file), "")
            assertTrue(MusiclessFiles.isCleaning(replacement))
            val manager = org.mockito.Mockito.mock(us.shandian.giga.service.DownloadManager::class.java, org.mockito.Mockito.CALLS_REAL_METHODS)
            assertEquals(us.shandian.giga.service.MissionState.PendingRunning, manager.checkForExistingMission(replacement))
        } finally {
            release.countDown()
            worker.join(5000)
        }
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
        while (MusiclessFiles.isCleaning(mission.storage) && System.nanoTime() < deadline) Thread.sleep(10)
        assertFalse(MusiclessFiles.isCleaning(mission.storage))
        assertEquals(0L, file.length())
        assertFalse(record.exists())
        file.delete()
    }

    @Test
    fun failedJournalRetirementKeepsDestinationReserved() {
        val directory = File(context.cacheDir, "musicless-retirement-${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "voices.m4a").apply { writeText("music") }
        val record = File(directory, "123")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.metadata = record
        MusiclessDownload.setCancelled(algorithm, true)
        assertTrue(MusiclessFiles.recordCancellation(mission))
        try {
            assertFalse(MusiclessFiles.cancel(mission, null, emptyArray(), java.util.concurrent.Callable { false }))
            assertTrue(record.exists())
            val replacement = StoredFileHelper(context, null, Uri.fromFile(file), "")
            assertTrue(MusiclessFiles.isCleaning(replacement))
            val manager = org.mockito.Mockito.mock(us.shandian.giga.service.DownloadManager::class.java, org.mockito.Mockito.CALLS_REAL_METHODS)
            assertEquals(us.shandian.giga.service.MissionState.PendingRunning, manager.checkForExistingMission(replacement))
        } finally {
            assertTrue(MusiclessFiles.cancel(mission, null, emptyArray(), java.util.concurrent.Callable { MusiclessFiles.retireRecord(record) }))
            directory.deleteRecursively()
        }
        assertFalse(MusiclessFiles.isCleaning(mission.storage))
    }

    @Test
    fun cancellationJournalRestoresBackupAndSurfacesWriteFailure() {
        val directory = File(context.cacheDir, "musicless-atomic-${System.nanoTime()}").apply { mkdirs() }
        val record = File(directory, "123")
        val file = File(directory, "voices.m4a").apply { writeText("music") }
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.metadata = record
        try {
            assertTrue(MusiclessFiles.recordCancellation(mission))
            assertTrue(record.renameTo(File(record.path + ".bak")))
            record.writeText("interrupted replacement")
            MusiclessFiles.restoreCancellationRecords(directory)
            val recovered = requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record))
            assertTrue(MusiclessDownload.isMusicless(recovered.psAlgorithm))
            MusiclessDownload.setCancelled(algorithm, true)
            assertTrue(MusiclessFiles.recordCancellation(mission))
            assertTrue(MusiclessDownload.wasCancelled(requireNotNull(us.shandian.giga.util.Utility.readFromFile<DownloadMission>(record)).psAlgorithm))
            File(record.path + ".new").writeText("stale atomic sidecar")
            assertTrue(MusiclessFiles.retireRecord(record))
            val blocked = File(directory, "blocked-parent").apply { writeText("not a directory") }
            mission.metadata = File(blocked, "456")
            assertFalse(MusiclessFiles.recordCancellation(mission))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun replacingPendingMusiclessMissionKeepsStorageUntilCleanup() {
        val (storage, file) = stage(context.cacheDir, "replace-pending.m4a", "music")
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), storage, 'a', algorithm)
        val manager = org.mockito.Mockito.mock(us.shandian.giga.service.DownloadManager::class.java, org.mockito.Mockito.CALLS_REAL_METHODS)
        us.shandian.giga.service.DownloadManager::class.java.getDeclaredField("mMissionsPending").apply {
            isAccessible = true
            set(manager, arrayListOf(mission))
        }
        manager.forgetMission(storage)
        assertTrue(mission.deleted)
        assertTrue(storage.canWrite())
        assertEquals(0L, file.length())
        assertFalse(MusiclessFiles.isCleaning(storage))
        file.writeText("replacement download")
        assertEquals("replacement download", file.readText())
        file.delete()
    }

    @Test
    fun mutableOfflineCopyCannotInstallAnAudioBypassInTheQueue() {
        val file = File(context.cacheDir, "queued-voices.m4a").apply { writeText("verified voices") }
        // Robolectric's fstat(FileDescriptor) reports size 0. Supply the asset length as a provider would.
        val provider = org.robolectric.Robolectric.buildContentProvider(QueueCopyProvider::class.java).create("queued-copy").get()
        provider.file = file
        val uri = "content://queued-copy/voices.m4a"
        OfflinePlaybackMetadata.save(context, uri, file.name, MusiclessPhoneExport.metadata(uri, "Queued", true, 3000))
        assertTrue(OfflinePlaybackMetadata.resolve(context, uri).voicesOnly)
        val factory = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(context))
        val dataSource = org.mockito.Mockito.mock(org.schabi.newpipe.player.helper.PlayerDataSource::class.java)
        org.mockito.Mockito.`when`(dataSource.progressiveMediaSourceFactory).thenReturn(factory)
        val controller = org.schabi.newpipe.player.PlayerStreamController(
            org.mockito.Mockito.mock(org.schabi.newpipe.player.Player::class.java),
            context,
            org.mockito.Mockito.mock(org.schabi.newpipe.player.resolver.AudioPlaybackResolver::class.java),
            org.mockito.Mockito.mock(org.schabi.newpipe.player.resolver.VideoPlaybackResolver::class.java),
            dataSource
        )
        val item = org.schabi.newpipe.player.playqueue.PlayQueueItem.localMedia("Queued", uri, 3, "", null, null, "audio/mp4", -1, false, null)
        val queued = requireNotNull(controller.sourceOfLocal(item))
        file.delete()
        file.writeText("replacement containing music")
        assertFalse(MusiclessSource.isVoicesOnly(queued.mediaItem))
    }

    class QueueCopyProvider : android.content.ContentProvider() {
        lateinit var file: File

        override fun onCreate() = true
        override fun openAssetFile(uri: Uri, mode: String) = android.content.res.AssetFileDescriptor(
            android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY),
            0,
            file.length()
        )
        override fun getType(uri: Uri) = "audio/mp4"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): android.database.Cursor? = null
        override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = error("Read only")
        override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, args: Array<out String>?): Int = error("Read only")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("Read only")
    }

    @Test
    fun wrapperPreservesVerifiedVoicesOnlyMarker() {
        val item = org.schabi.newpipe.player.playqueue.PlayQueueItem.localMedia("File", "file:///voices.m4a", 3, "", null, null, "audio/mp4", -1, false, null)
        val tag = org.schabi.newpipe.player.mediaitem.LocalMediaItemTag.of(item)
        val source = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(context))
            .createMediaSource(MusiclessSource.mark(tag.asMediaItem(), true))
        val loaded = org.schabi.newpipe.player.mediasource.LoadedMediaSource(source, tag, item, Long.MAX_VALUE)
        assertTrue(MusiclessSource.isVoicesOnly(loaded.mediaItem))
    }

    @Test
    fun startupReclaimsWorkFilesEvenAfterMissionRecordWasDeleted() {
        val orphan = File(context.cacheDir, "musicless-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        File(orphan, "source.tmp.input").writeText("original audio")
        File(orphan, "output.tmp").writeText("partial export")
        val live = MusiclessFiles.workDirectory(context.cacheDir).apply { mkdirs() }
        val unrelated = File(context.cacheDir, "musicless-unrelated-${System.nanoTime()}").apply { mkdirs() }
        File(unrelated, "keep").writeText("other data")
        try {
            MusiclessFiles.cleanOrphans(context).join()
            assertFalse(orphan.exists())
            assertTrue(live.exists())
            assertTrue(File(unrelated, "keep").exists())
        } finally {
            orphan.deleteRecursively()
            unrelated.deleteRecursively()
        }
    }

    @Test
    fun restoredAlgorithmReclaimsItsOwnWorkingCopies() {
        val parent = File(context.cacheDir, "musicless-work-${System.nanoTime()}").apply { mkdirs() }
        val unrelated = File(parent, "leave-me").apply { writeText("other download") }
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        try {
            algorithm.setTemporalDir(parent)
            val work = parent.listFiles()!!.single { it.isDirectory }
            File(work, "output.tmp").writeText("partial export")
            File(work, "output.tmp.input").writeText("original source")
            val bytes = java.io.ByteArrayOutputStream()
            java.io.ObjectOutputStream(bytes).use { it.writeObject(algorithm) }
            val restored = java.io.ObjectInputStream(bytes.toByteArray().inputStream()).use { it.readObject() as Postprocessing }
            restored.cleanupTemporalDir()
            assertFalse(work.exists())
            assertTrue(unrelated.exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun truncatedMusiclessFailureRequiresFreshDownloadRetry() {
        val file = File(context.cacheDir, "retry-truncated.m4a").apply { writeBytes(byteArrayOf()) }
        val algorithm = MusiclessDownload.select(true, 'a', null, null, info)!!
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', algorithm)
        mission.current = mission.urls.size
        mission.errCode = DownloadMission.ERROR_POSTPROCESSING
        try {
            assertFalse(mission.hasInvalidStorage())
            assertTrue(MusiclessDownload.needsRetry(mission))
            mission.resetState(true, false, DownloadMission.ERROR_NOTHING)
            assertEquals(0, mission.current)
            assertEquals(0, mission.psState)
        } finally {
            file.delete()
        }
    }

    @Test
    fun interruptedLegacyMissionDoesNotEraseAReplacement() {
        val file = File(context.cacheDir, "interrupted.m4a").apply { writeText("user replacement") }
        val mission = DownloadMission(arrayOf(info.url), StoredFileHelper(context, null, Uri.fromFile(file), ""), 'a', MusiclessDownload.select(true, 'a', null, null, info))
        mission.offlineMetadata = OfflinePlaybackMetadata.capture(context, info, 'a', info.url, null)!!.apply { voicesOnly = true }
        mission.psState = 1
        try {
            assertTrue(MusiclessDownload.recoverInterrupted(mission))
            assertEquals("user replacement", file.readText())
            assertFalse(mission.offlineMetadata.voicesOnly)
            assertEquals(0, mission.psState)
            assertTrue(MusiclessDownload.needsRetry(mission))
            val ordinary = DownloadMission(arrayOf(info.url), mission.storage, 'a', null)
            assertFalse(MusiclessDownload.recoverInterrupted(ordinary))
            assertEquals(DownloadMission.ERROR_NOTHING, ordinary.errCode)
        } finally {
            file.delete()
        }
    }

    @Test
    fun outputPolicyKeepsTheSnapshotAndSizeAndChangesOnlyTheContainer() {
        val original = org.schabi.newpipe.download.DownloadOutputPlan("title.with.dots.webm", "video/webm", 123)
        assertEquals(original, MusiclessDownload.outputPlan(false, false, original))
        for (audio in listOf(false, true)) {
            val output = MusiclessDownload.outputPlan(true, audio, original)
            assertEquals("title.with.dots (voices).${if (audio) "m4a" else "mp4"}", output.filename)
            assertEquals(if (audio) "audio/mp4" else "video/mp4", output.mimeType)
            assertEquals(original.estimatedSize, output.estimatedSize)
        }
    }

    @Test
    fun voicesOnlySurvivesMissionSerialization() {
        val metadata = OfflinePlaybackMetadata.capture(context, info, 'a', info.url, null)!!
        assertFalse(metadata.voicesOnly)
        metadata.voicesOnly = true
        val bytes = java.io.ByteArrayOutputStream()
        java.io.ObjectOutputStream(bytes).use { it.writeObject(metadata) }
        val restored = java.io.ObjectInputStream(bytes.toByteArray().inputStream()).use {
            it.readObject() as org.schabi.newpipe.download.OfflineDownloadMetadata
        }
        assertTrue(restored.voicesOnly)
    }

    @Test
    fun markedSourceBypassesModelsAndEveryUnmarkedSourceResetsIt() {
        val marked = MusiclessSource.mark(MediaItem.fromUri("file:///voices.m4a"), true)
        assertTrue(MusiclessSource.isVoicesOnly(marked))
        assertFalse(MusiclessSource.isVoicesOnly(MediaItem.fromUri("https://example.org/stream")))
        assertFalse(MusiclessSource.isVoicesOnly(MusiclessSource.mark(marked, false)))
        val processor = MusiclessAudioProcessor(context)
        processor.passThrough = true
        val format = AudioFormat(48000, 1, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))
        processor.flush()
        val pcm = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder())
        repeat(10) { pcm.putShort((it * 100).toShort()) }
        pcm.flip()
        processor.queueInput(pcm)
        val output = processor.output
        repeat(10) { assertEquals((it * 100).toShort(), output.short) }
        processor.queueEndOfStream()
        assertTrue(processor.isEnded)
        processor.reset()
    }
}
