package org.schabi.newpipe.player.musicless

import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.streams.io.StoredDirectoryHelper
import us.shandian.giga.get.DownloadMission

@RunWith(AndroidJUnit4::class)
class MusiclessPhaseThreeExportTest {
    private val context get() = ApplicationProvider.getApplicationContext<App>()

    private fun fixture(file: File) {
        InstrumentationRegistry.getInstrumentation().context.assets.open("musicless-silence.m4a").use { from -> file.outputStream().use { from.copyTo(it) } }
    }

    private fun duration(uri: Uri): Long = MediaMetadataRetriever().let {
        try {
            it.setDataSource(context, uri)
            it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        } finally {
            it.release()
        }
    }

    @Test
    fun interruptedCopyRecoveryNeverDeletesAReplacementAtTheSamePath() {
        val directory = File(context.cacheDir, "p3-recovery-identity").apply { mkdirs() }
        val copy = File(directory, "Phone (no music).m4a").apply { writeText("partial copy") }
        val moved = File(directory, "old-partial")
        val record = File(context.filesDir, "musicless-phone-output.json")
        val uri = Uri.fromFile(copy)
        fun journal() {
            record.writeText(org.json.JSONObject().put("uri", uri.toString()).put("parent", "").put("fileKey", MusiclessPhoneExport.fileKey(uri)).toString())
        }
        try {
            journal()
            assertTrue(copy.renameTo(moved))
            copy.writeText("user replacement")
            MusiclessPhoneExport.recover(context)
            assertEquals("user replacement", copy.readText())
            assertFalse(record.exists())
            copy.writeText("our interrupted output")
            journal()
            MusiclessPhoneExport.recover(context)
            assertFalse(copy.exists())
            assertFalse(record.exists())
            copy.writeText("our interrupted output")
            journal()
            assertTrue(copy.delete())
            MusiclessPhoneExport.recover(context)
            assertFalse(copy.exists())
            assertFalse(record.exists())
        } finally {
            record.delete()
            directory.deleteRecursively()
        }
    }

    @Test
    fun longSilencesAreRemovedWithAndWithoutMusicRemoval() {
        assertEquals(MusiclessModels.Status.READY, MusiclessModels.get(context).status)
        val directory = File(context.cacheDir, "p3-silence-test").apply { mkdirs() }
        try {
            for (music in listOf(false, true)) {
                val destination = StoredDirectoryHelper(context, Uri.fromFile(directory), "")
                val name = "silence-$music.m4a"
                val staged = MusiclessDownloadDestination.stage(context, destination, name)
                fixture(File(requireNotNull(staged.uri.path)))
                val before = duration(staged.uri)
                val info = StreamInfo(0, "fixture", "https://example.com/fixture", "Fixture")
                val algorithm = MusiclessDownload.select(music, 'a', null, null, info, true)!!
                val mission = DownloadMission(arrayOf(info.url), staged, 'a', algorithm)
                mission.offlineMetadata = OfflinePlaybackMetadata.capture(context, info, 'a', info.url, null)
                algorithm.setTemporalDir(directory)
                try {
                    assertFalse(File(directory, name).exists())
                    algorithm.run(mission)
                    assertEquals(Uri.fromFile(File(directory, name)), mission.storage.uri)
                    assertFalse(File(requireNotNull(staged.uri.path)).exists())
                    val after = duration(mission.storage.uri)
                    android.util.Log.i("MusiclessP3", "skip-silence music=$music beforeMs=$before afterMs=$after")
                    assertTrue("Silence not removed: $before -> $after", after > 100 && after < before - 3000)
                    assertEquals(music, mission.offlineMetadata.voicesOnly)
                    assertEquals(after, mission.offlineMetadata.durationMillis)
                    assertTrue(mission.offlineMetadata.chapters.isEmpty())
                    assertTrue(mission.sponsorBlockSegments.isEmpty())
                } finally {
                    algorithm.cleanupTemporalDir()
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun phoneContentUriProducesDistinctVoicesOnlyCopyWithPlaybackSwitchOff() {
        assertEquals(MusiclessModels.Status.READY, MusiclessModels.get(context).status)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(R.string.download_path_audio_key)
        val oldFolder = preferences.getString(key, null)
        val musicKey = context.getString(R.string.remove_music_key)
        val oldMusic = preferences.getBoolean(musicKey, false)
        preferences.edit().remove(key).putBoolean(musicKey, false).commit()
        val source = context.contentResolver.insert(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "P3 phone fixture.m4a")
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/WizeStreamP3Test")
            }
        )!!
        var copy: Uri? = null
        val cancelledTitle = "P3 canceled fixture ${System.nanoTime()}"
        val cancelledFilename = "$cancelledTitle (no music).m4a"
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("musicless-silence.m4a").use { from -> context.contentResolver.openOutputStream(source)!!.use { from.copyTo(it) } }
            val originalDuration = duration(source)
            val descriptor = context.contentResolver.openAssetFileDescriptor(source, "r")!!
            descriptor.use {
                copy = MusiclessPhoneExport.save(context, it.createInputStream(), "P3 phone fixture.m4a", true, true, {})
            }
            assertTrue(source != copy)
            assertEquals(originalDuration, duration(source))
            assertTrue(duration(copy!!) < originalDuration - 3000)
            assertTrue(OfflinePlaybackMetadata.resolve(context, copy.toString()).voicesOnly)
            assertFalse(OfflinePlaybackMetadata.resolve(context, source.toString()).voicesOnly)
            org.junit.Assert.assertThrows(java.io.InterruptedIOException::class.java) {
                context.contentResolver.openInputStream(source)!!.use { input ->
                    MusiclessPhoneExport.save(context, input, cancelledTitle, true, false, {
                        if (File(context.filesDir, "musicless-phone-output.json").exists()) throw java.io.InterruptedIOException("Cancel during publication")
                    })
                }
            }
            assertFalse(File(context.filesDir, "musicless-phone-output.json").exists())
            context.contentResolver.query(MediaStore.setIncludePending(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI), arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(cancelledFilename), null)!!.use {
                assertEquals("Cancelled save left an output", 0, it.count)
            }
            assertEquals(originalDuration, duration(source))
            context.contentResolver.query(copy!!, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals("P3 phone fixture (no music, no silence).m4a", it.getString(0))
                assertEquals("Music/WizeStream/", it.getString(1))
            }
            android.util.Log.i("MusiclessP3", "phone-content-uri source=$source output=$copy originalMs=$originalDuration copyMs=${duration(copy!!)} voicesOnly=true")
        } finally {
            copy?.let {
                OfflinePlaybackMetadata.remove(context, it.toString())
                context.contentResolver.delete(it, null, null)
            }
            context.contentResolver.delete(source, null, null)
            context.contentResolver.delete(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(cancelledFilename))
            preferences.edit().putString(key, oldFolder).putBoolean(musicKey, oldMusic).commit()
        }
    }
}
