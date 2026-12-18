package org.schabi.newpipe.player.musicless

import android.app.Application
import android.net.Uri
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.streams.io.StoredDirectoryHelper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MusiclessPhoneSafetyTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun concurrentCopiesNeverReplaceExistingFilesOrEachOther() {
        val folder = File(context.cacheDir, "phone-allocation").apply { mkdirs() }
        val original = File(folder, "Phone (no music).m4a").apply { writeText("original") }
        val directory = StoredDirectoryHelper(context, Uri.fromFile(folder), "")
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val jobs = (1..24).map { index ->
                pool.submit<Uri> {
                    start.await()
                    val storage = MusiclessPhoneExport.createCopy(context, directory, original.name, "audio/mp4")
                    File(storage.uri.path!!).writeText("copy $index")
                    storage.uri
                }
            }
            start.countDown()
            val copies = jobs.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(24, copies.distinct().size)
            assertEquals((1..24).map { "copy $it" }.toSet(), copies.map { File(it.path!!).readText() }.toSet())
            assertEquals("original", original.readText())
            for (name in listOf("../outside.m4a", "/outside.m4a", "nested/file.m4a", "nested\\file.m4a")) {
                assertThrows(IllegalArgumentException::class.java) { MusiclessPhoneExport.createCopy(context, directory, name, "audio/mp4") }
            }
        } finally {
            start.countDown()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
            folder.deleteRecursively()
        }
    }

    @Test
    fun invalidJournalsAreRetiredWithoutTouchingUnverifiedFiles() {
        val file = File(context.cacheDir, "unverified-phone-copy.m4a").apply { writeText("user file") }
        val record = File(context.filesDir, "musicless-phone-output.json")
        val uri = Uri.fromFile(file)
        try {
            for (text in listOf(
                "not json",
                "{}",
                "{\"uri\":\"unknown://output\"}",
                "{\"uri\":\"file:\"}",
                "{\"uri\":\"content:\"}",
                "{\"uri\":\"content:///output\"}",
                "{\"uri\":\"content://provider\"}",
                org.json.JSONObject().put("uri", uri.toString()).toString(),
                org.json.JSONObject().put("uri", uri.toString()).put("fileKey", "not-the-file").toString()
            )) {
                record.writeText(text)
                MusiclessPhoneExport.recover(context)
                assertEquals("user file", file.readText())
                org.junit.Assert.assertFalse(record.exists())
            }
        } finally {
            file.delete()
            record.delete()
        }
    }

    @Test
    fun recoveryDoesNotResolveAReusedDocumentId() {
        val record = File(context.filesDir, "musicless-phone-output.json")
        val mockContext = org.mockito.Mockito.mock(android.content.Context::class.java)
        org.mockito.Mockito.`when`(mockContext.filesDir).thenReturn(context.filesDir)
        record.writeText("""{"uri":"content://documents/document/music/voices.m4a"}""")
        try {
            MusiclessPhoneExport.recover(mockContext)
            org.mockito.Mockito.verify(mockContext, org.mockito.Mockito.never()).contentResolver
            assertTrue(!record.exists())
        } finally {
            record.delete()
        }
    }

    @Test
    @Config(sdk = [23])
    fun saveActionDoesNotStartServiceBelowApi24() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val item = org.schabi.newpipe.local.media.LocalMediaItem(-1, "content://slow.documents/original", "Phone", "", "", "", "video/mp4", 9, 0, true)
        try {
            MusiclessPhoneService.show(activity, item)
            org.junit.Assert.assertNull(org.robolectric.Shadows.shadowOf(context).nextStartedService)
        } finally {
            activity.finish()
        }
    }

    @Test
    fun saveActionPassesReadGrantWithoutOpeningSourceOnUiThread() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        org.robolectric.Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val item = org.schabi.newpipe.local.media.LocalMediaItem(-1, "content://slow.documents/original", "Phone", "", "", "", "video/mp4", 9, 0, true)
        try {
            MusiclessPhoneService.show(activity, item)
            val intent = org.robolectric.Shadows.shadowOf(context).nextStartedService
            assertEquals(Uri.parse(item.contentUri), intent.data)
            assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        } finally {
            activity.finish()
        }
    }
}
