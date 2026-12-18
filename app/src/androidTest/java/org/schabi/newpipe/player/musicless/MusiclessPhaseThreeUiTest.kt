package org.schabi.newpipe.player.musicless

import android.graphics.Bitmap
import android.net.Uri
import android.widget.RadioGroup
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.about.AboutActivity
import org.schabi.newpipe.download.DownloadDialog
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.local.media.LocalMediaFragment
import org.schabi.newpipe.local.media.LocalMediaItem
import us.shandian.giga.get.FinishedMission

@RunWith(AndroidJUnit4::class)
class MusiclessPhaseThreeUiTest {
    private val context get() = ApplicationProvider.getApplicationContext<App>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(500)
        val file = File(context.getExternalFilesDir("p3-screens"), "$name.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test
    fun downloadAndPhoneMenusThenBackgroundSaveThroughContentDescriptor() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val folderKey = context.getString(R.string.download_path_audio_key)
        val oldFolder = preferences.getString(folderKey, null)
        val musicKey = context.getString(R.string.remove_music_key)
        val oldMusic = preferences.getBoolean(musicKey, false)
        val directory = File(context.getExternalFilesDir(null), "p3-phone-ui").apply { mkdirs() }
        val original = File(directory, "Phone fixture.m4a")
        instrumentation.context.assets.open("musicless-silence.m4a").use { from -> original.outputStream().use { from.copyTo(it) } }
        val bytes = original.readBytes()
        val source = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".localmedia", original)
        val item = LocalMediaItem(-1, source.toString(), "Phone fixture.m4a", "", "", "", "audio/mp4", 9, 0, false)
        val copy = File(directory, "Phone fixture (no music, no silence).m4a")
        preferences.edit().putString(folderKey, Uri.fromFile(directory).toString()).putBoolean(musicKey, false).commit()
        try {
            ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
                val info = StreamInfo(0, "https://example.com/fixture", "https://example.com/fixture", "Download fixture").apply {
                    duration = 9
                    streamType = org.schabi.newpipe.extractor.stream.StreamType.AUDIO_STREAM
                    audioStreams = listOf(AudioStream.Builder().setId("fixture").setContent("https://example.com/fixture.m4a", true).setMediaFormat(MediaFormat.M4A).setAverageBitrate(48).build())
                }
                var dialog: DownloadDialog? = null
                scenario.onActivity { activity ->
                    dialog = DownloadDialog(activity, info)
                    dialog!!.showNow(activity.supportFragmentManager, "p3-download")
                    dialog!!.requireView().findViewById<RadioGroup>(R.id.video_audio_group).check(R.id.audio_button)
                }
                screenshot("download-audio-skip-silence")
                scenario.onActivity { dialog!!.dismissNow() }
                var fragment: LocalMediaFragment? = null
                scenario.onActivity { activity ->
                    fragment = LocalMediaFragment()
                    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment!!).commitNow()
                    val method = LocalMediaFragment::class.java.getDeclaredMethod("showActions", LocalMediaItem::class.java, FinishedMission::class.java, Boolean::class.javaPrimitiveType)
                    method.isAccessible = true
                    method.invoke(fragment, item, null, false)
                }
                screenshot("phone-item-menu")
                onView(withText(R.string.musicless_save)).perform(click())
                screenshot("phone-audio-choice")
                onView(withText(R.string.musicless_save_silence)).perform(click())
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(90)
                while (System.nanoTime() < deadline) {
                    if (copy.length() > 0 && OfflinePlaybackMetadata.resolve(context, Uri.fromFile(copy).toString()).voicesOnly) break
                    Thread.sleep(250)
                }
                assertTrue("Background service did not publish voices-only output", OfflinePlaybackMetadata.resolve(context, Uri.fromFile(copy).toString()).voicesOnly)
                assertTrue("Phone source changed", bytes.contentEquals(original.readBytes()))
                android.util.Log.i("MusiclessP3", "service-content-descriptor saved=$copy voicesOnly=true originalUnchanged=true")
                scenario.onActivity { activity -> activity.supportFragmentManager.beginTransaction().remove(fragment!!).commitNow() }
            }
        } finally {
            OfflinePlaybackMetadata.remove(context, Uri.fromFile(copy).toString())
            preferences.edit().putString(folderKey, oldFolder).putBoolean(musicKey, oldMusic).commit()
            directory.deleteRecursively()
        }
    }
}
