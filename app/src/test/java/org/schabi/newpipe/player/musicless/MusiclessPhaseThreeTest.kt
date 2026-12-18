package org.schabi.newpipe.player.musicless

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.preference.PreferenceManager
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.download.DownloadOutputPlan
import org.schabi.newpipe.extractor.stream.StreamInfo
import us.shandian.giga.postprocessing.MusiclessPostprocessing
import us.shandian.giga.postprocessing.Postprocessing

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MusiclessPhaseThreeTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun dialogPreferenceIsAudioOnlyAndFlowsToPostprocessorArguments() {
        val themed = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_Material3_DayNight)
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(context.getString(R.string.playback_skip_silence_key), true).commit()
        val root = LinearLayout(themed)
        val group = RadioGroup(themed).apply {
            id = R.id.video_audio_group
            addView(RadioButton(themed).apply { id = R.id.audio_button })
            addView(RadioButton(themed).apply { id = R.id.video_button })
        }
        val switch = MaterialSwitch(themed).apply { id = R.id.musicless_skip_silence }
        root.addView(group)
        root.addView(switch)
        val options = MusiclessDownloadOptions(root)
        group.check(R.id.audio_button)
        options.update()
        assertTrue(options.skipSilence)
        assertEquals(View.VISIBLE, switch.visibility)
        val info = StreamInfo(0, "fixture", "https://example.com", "Fixture")
        for (remove in listOf(false, true)) {
            val algorithm = MusiclessDownload.select(remove, 'a', Postprocessing.ALGORITHM_M4A_NO_DASH, arrayOf("fixture"), info, options.skipSilence) as MusiclessPostprocessing
            assertEquals(remove, algorithm.removeMusic)
            assertTrue(algorithm.skipSilence)
            assertTrue(algorithm.toString().contains("fixture"))
            assertEquals(if (remove) R.string.musicless_removing else R.string.musicless_skipping_silence, MusiclessDownload.progressLabel(algorithm))
            assertEquals(if (remove) R.string.musicless_failed else R.string.musicless_audio_failed, MusiclessDownload.failureLabel(algorithm))
        }
        switch.isChecked = false
        assertFalse(options.skipSilence)
        switch.isChecked = true
        group.check(R.id.video_button)
        options.update()
        assertFalse(options.skipSilence)
        assertEquals(View.GONE, switch.visibility)
        assertFalse((MusiclessDownload.select(true, 'v', null, null, info, true) as MusiclessPostprocessing).skipSilence)
    }

    @Test
    fun silenceTransportPreservesInnerMissionTypeAndRanges() {
        val info = StreamInfo(0, "fixture", "https://example.com", "Fixture")
        val file = java.io.File(context.cacheDir, "silence-transport.m4a").apply { writeText("fixture") }
        val storage = org.schabi.newpipe.streams.io.StoredFileHelper(context, null, android.net.Uri.fromFile(file), "")
        try {
            for (music in listOf(false, true)) {
                for (name in listOf(null, Postprocessing.ALGORITHM_SEGMENTS, Postprocessing.ALGORITHM_HLS_TO_MP4)) {
                    val inner = if (name == Postprocessing.ALGORITHM_SEGMENTS) arrayOf("1000:2000", "") else null
                    val args = MusiclessDownload.arguments(inner, 'a', music, true)
                    us.shandian.giga.service.DownloadManagerService.startMission(context, arrayOf(info.url), storage, 'a', 1, info, name, args, 0, arrayListOf(), null, null, null, music)
                    val intent = org.robolectric.Shadows.shadowOf(context).nextStartedService
                    assertEquals(name, intent.getStringExtra("DownloadManagerService.extra.postprocessingName"))
                    val received = intent.getStringArrayExtra("DownloadManagerService.extra.postprocessingArgs")
                    if (inner != null) assertEquals("1000:2000", received!![0])
                    val algorithm = MusiclessDownload.select(intent.getBooleanExtra(MusiclessDownload.EXTRA, false), 'a', name, received, info) as MusiclessPostprocessing
                    assertEquals(music, algorithm.removeMusic)
                    assertTrue(algorithm.skipSilence)
                    assertTrue(MusiclessDownload.sourceIdentity(info.url, 'a', algorithm).endsWith("#wizestream-no-silence=1"))
                    assertEquals(1, algorithm.toString().split(if (music) MusiclessDownload.MUSIC_AND_SILENCE else MusiclessDownload.SILENCE).size - 1)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun processorOrderIsMusicThenSilenceWithPlayerDefaults() {
        for (remove in listOf(false, true)) {
            val processors = MusiclessDownload.processors(context, remove, true)
            try {
                assertEquals(if (remove) 2 else 1, processors.size)
                if (remove) assertTrue(processors.first() is MusiclessAudioProcessor)
                assertTrue(processors.last() is SilenceSkippingAudioProcessor)
                processors.last().configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT))
                assertTrue(processors.last().isActive)
            } finally {
                processors.forEach { it.reset() }
            }
        }
    }

    @Test
    fun lostReadAccessLeavesNoOutputAndInterruptedCopyRecoveryPreservesOriginal() {
        val folder = java.io.File(context.cacheDir, "phone-recovery").apply { mkdirs() }
        val original = java.io.File(folder, "Original.m4a").apply { writeText("original music") }
        val copy = java.io.File(folder, "Original (no music).m4a").apply { writeText("partial copy") }
        val record = java.io.File(context.filesDir, "musicless-phone-output.json")
        try {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                MusiclessPhoneExport.save(
                    context,
                    object : java.io.InputStream() {
                        override fun read(): Int = throw java.io.IOException("Read grant lost")
                    },
                    "Original",
                    true,
                    false,
                    {}
                )
            }
            record.writeText(org.json.JSONObject().put("uri", android.net.Uri.fromFile(copy).toString()).put("parent", "").put("fileKey", MusiclessPhoneExport.fileKey(android.net.Uri.fromFile(copy))).toString())
            MusiclessPhoneExport.recover(context)
            assertFalse(copy.exists())
            assertFalse(record.exists())
            assertEquals("original music", original.readText())
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.matches(Regex("musicless-[0-9a-f-]{36}")) })
        } finally {
            folder.deleteRecursively()
            record.delete()
        }
    }

    @Test
    fun startupRecoveryRunsOffMainAndCannotRaceAnActiveSave() {
        val recoveryContext = org.mockito.Mockito.mock(android.content.Context::class.java)
        val filesDir = context.filesDir
        val callers = java.util.concurrent.ConcurrentLinkedQueue<Thread>()
        org.mockito.Mockito.`when`(recoveryContext.filesDir).thenAnswer {
            callers.add(Thread.currentThread())
            filesDir
        }
        val record = java.io.File(filesDir, "musicless-phone-output.json")
        record.writeText("""{"uri":"content://p3.documents/tree/root/document/missing"}""")
        try {
            val worker = MusiclessFiles.cleanOrphans(recoveryContext)
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertFalse(record.exists())
            assertTrue("Scan and journal recovery must both run on the worker", callers.size >= 2 && callers.all { it === worker })
            org.mockito.Mockito.verify(recoveryContext, org.mockito.Mockito.never()).contentResolver
            for (name in listOf("save", "recover")) {
                val method = MusiclessPhoneExport::class.java.declaredMethods.single { it.name.startsWith(name) && it.parameterTypes.firstOrNull() == android.content.Context::class.java }
                assertTrue("$name must serialize with startup recovery", java.lang.reflect.Modifier.isSynchronized(method.modifiers))
            }
        } finally {
            record.delete()
        }
    }

    @Test
    fun legacyDirectSaveRequestsWriteAccessBeforeOpeningTheSource() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        PreferenceManager.getDefaultSharedPreferences(context).edit().remove(context.getString(R.string.download_path_video_key)).commit()
        val item = org.schabi.newpipe.local.media.LocalMediaItem(-1, "content://missing/original", "Phone", "", "", "", "video/mp4", 9, 0, true)
        org.robolectric.Shadows.shadowOf(context).denyPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        MusiclessPhoneService.show(activity, item)
        assertEquals(listOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), org.robolectric.Shadows.shadowOf(activity).lastRequestedPermission.requestedPermissions.toList())
        org.junit.Assert.assertNull(org.robolectric.Shadows.shadowOf(context).nextStartedService)
        activity.finish()
    }

    @Test
    fun startupSafRecoveryDoesNotNeedTheRevokedParentGrant() {
        val recoveryContext = org.mockito.Mockito.mock(android.content.Context::class.java)
        org.mockito.Mockito.`when`(recoveryContext.filesDir).thenReturn(context.filesDir)
        org.mockito.Mockito.`when`(recoveryContext.contentResolver).thenThrow(SecurityException("Grant revoked"))
        val record = java.io.File(context.filesDir, "musicless-phone-output.json")
        record.writeText("""{"uri":"content://p3.documents/tree/root/document/missing","parent":"content://p3.documents/tree/root"}""")
        try {
            MusiclessPhoneExport.recover(recoveryContext)
            org.mockito.Mockito.verify(recoveryContext, org.mockito.Mockito.never()).contentResolver
            assertFalse(record.exists())
        } finally {
            record.delete()
        }
    }

    @Test
    fun savedPhoneCopyMetadataAlwaysMarksVoicesOnly() {
        for (audio in listOf(false, true)) {
            val metadata = MusiclessPhoneExport.metadata("content://fixture/copy", "Phone", audio, 3000)
            assertTrue(metadata.voicesOnly)
            assertEquals(3000L, metadata.durationMillis)
            assertEquals(if (audio) 'a' else 'v', metadata.kind)
            assertEquals("content://fixture/copy", metadata.source)
            assertFalse(metadata.saved)
        }
    }

    @Test
    fun processedCopiesHaveDistinctNamesAndSourceIdentities() {
        val plan = DownloadOutputPlan("Original.webm", "audio/webm", 123)
        val names = listOf(false, true).flatMap { music -> listOf(false, true).map { skip -> MusiclessDownload.outputPlan(music, true, plan, skip).filename } }
        assertEquals(4, names.distinct().size)
        assertEquals("Original (no silence).m4a", names[1])
        assertEquals("Original (voices) (no silence).m4a", names[3])
        assertEquals("Original (no music).mp4", MusiclessPhoneExport.filename("Original.mp4", false, true))
        assertEquals("Original (no music, no silence).m4a", MusiclessPhoneExport.filename("Original.mp3", true, true))
        assertEquals("Original (no music).m4a", MusiclessPhoneExport.filename("Original", true, false))
        assertEquals("source#existing&wizestream-no-silence=1", MusiclessDownload.sourceIdentity("source#existing", 'a', true))
        assertEquals("source", MusiclessDownload.sourceIdentity("source", 'v', true))
        assertFalse(org.schabi.newpipe.download.DownloadedCopyRepository.sameSource(0, "https://www.youtube.com/watch?v=abcdefghijk", "https://www.youtube.com/watch?v=abcdefghijk#wizestream-no-silence=1"))
    }
}
