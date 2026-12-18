package org.schabi.newpipe.player.modesty

import android.graphics.Bitmap
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag

/** Opt-in HTTP DASH smoke. Supply modestyDashUrl and modestyIndexEnd instrument arguments. */
class ModestyDashTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val output = File(context.getExternalFilesDir(null), "modesty2").apply { mkdirs() }
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun await(label: String, seconds: Int = 90, predicate: () -> Boolean) {
        repeat(seconds * 10) {
            var ready = false
            main { ready = predicate() }
            if (ready) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out: $label")
    }

    @Test
    fun youtubeOrHttpFixtureUsesBoundDashAnalysis() {
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("modestyDashUrl")
        org.junit.Assume.assumeTrue("Supply HTTP fixture arguments", fixture != null)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val evidence = File(output, "extractor.txt")
        val real = if (args.getString("modestyFixtureOnly") == "true") {
            null
        } else {
            try {
                StreamInfo.getInfo("https://www.youtube.com/watch?v=aqz-KE-bpKQ").also { info ->
                    evidence.writeText(
                        info.videoOnlyStreams.joinToString("\n") {
                            "itag=${it.itag} height=${it.height} codec=${it.codec} index=${it.indexStart}-${it.indexEnd} delivery=${it.deliveryMethod}"
                        }
                    )
                }
            } catch (e: Exception) {
                evidence.writeText(e.stackTraceToString())
                null
            }
        }
        val realFormat = real?.takeIf { it.streamType == StreamType.VIDEO_STREAM }?.videoOnlyStreams?.let(ModestyFilter::analysisFormat)
        val format = realFormat ?: VideoStream.Builder().setId("fixture").setContent(fixture!!, true)
            .setIsVideoOnly(true).setResolution("360p").setHeight(360).setCodec("avc1.4d401e")
            .setMediaFormat(org.schabi.newpipe.extractor.MediaFormat.MPEG_4)
            .setIndexEnd(args.getString("modestyIndexEnd")!!.toInt()).build()
        val info = if (realFormat != null) {
            real!!
        } else {
            StreamInfo(ServiceList.YouTube.serviceId, "fixture", fixture!!, "DASH fixture").apply {
                streamType = StreamType.VIDEO_STREAM
                videoOnlyStreams = listOf(format)
            }
        }
        File(output, "source.txt").writeText(if (realFormat != null) "Real YouTube AVC ${format.itag}" else "Local HTTP fragmented MP4 fallback")
        val factory = DashRanges.factory()
        val source = DashSource({ start, end -> DashRanges.read(factory, android.net.Uri.parse(format.content), format.requestHeaders, start, end) }, format.indexEnd.toLong())
        try {
            source.open(0)
            assertTrue(source.read(ByteBuffer.allocate(2 * 1024 * 1024)) > 0)
            val first = source.timeUs()
            source.seekTo(12_000_000)
            assertTrue(source.read(ByteBuffer.allocate(2 * 1024 * 1024)) > 0)
            val seek = source.timeUs()
            File(output, "timestamps.txt").writeText("first=$first seek12s=$seek\n")
            assertTrue("first sample", first in 0..1_000_000)
            if (realFormat == null) {
                source.seekTo(0)
                while (source.canReadThrough(5_000_000)) source.advance()
                assertFalse(source.canReadThrough(9_999_999))
                assertTrue(source.canReadThrough(10_000_000))
            }
            assertTrue("seek origin", seek in 5_000_000..12_000_000)
        } finally {
            source.release()
        }
        val savedWho = ModestyFilter.who(context)
        val savedStyle = ModestyFilter.style(context)
        val savedNsfw = ModestyFilter.nsfw(context)
        ModestyFilter.prefs(context).edit().putInt(ModestyFilter.KEY_WHO, FaceTimeline.EVERYONE)
            .putInt(ModestyFilter.KEY_STYLE, FaceTimeline.FACE).putBoolean(ModestyFilter.KEY_NSFW, false).commit()
        var player: ExoPlayer? = null
        var hooks: ModestyPlayerHooks? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                lateinit var view: SurfaceView
                scenario.onActivity { activity ->
                    view = SurfaceView(activity)
                    activity.setContentView(view)
                }
                await("surface") { view.holder.surface.isValid }
                main {
                    val engine = ExoPlayer.Builder(context).build()
                    player = engine
                    hooks = ModestyPlayerHooks(context, { engine }, {}, {})
                    hooks!!.attach()
                    val item = MediaItem.fromUri(format.content).buildUpon().setTag(StreamInfoTag.of(info, listOf(format), 0, emptyList(), -1)).build()
                    engine.setMediaSource(ModestySource.wrap(ProgressiveMediaSource.Factory(factory).createMediaSource(item)))
                    ModestyFilter.connectSurface(engine, view.holder.surface, { throw AssertionError("Renderer failed") }, {})
                    engine.prepare()
                    engine.playWhenReady = false
                }
                ModestyFilter.models(context).awaitReady()
                await("bound DASH frame and timeline", 180) {
                    val engine = player!!
                    engine.videoFormat != null && ModestyFilter.timeline().matches(engine.videoFormat?.customData) &&
                        ModestyFilter.timeline().analyzed(500_000)
                }
                main { player!!.seekTo(9_000) }
                await("paused people frame") { ModestyFilter.timeline().analyzed(9_300_000) }
                Thread.sleep(1500)
                instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                    File(output, "dash-paused.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                main { player!!.seekTo(12_000) }
                await("seek analysis") { ModestyFilter.timeline().analyzed(12_300_000) }
                main {
                    val old = ModestyFilter.timeline()
                    val other = ModestySource.Token("different-video")
                    assertFalse(old.matches(other))
                    assertNull(ModestyFilter.timelineFor(other))
                }
                main {
                    player!!.clearVideoSurface()
                    ModestyFilter.releaseRenderer(player!!)
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                await("background stops analysis") { ModestyFilter.timelineFor(player!!.videoFormat?.customData) == null }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                await("foreground restores source binding") { ModestyFilter.timelineFor(player!!.videoFormat?.customData) != null }
                File(output, "result.txt").writeText("PASS: HTTP ranges, fragment seek timestamps, bound analysis, paused frame, seek, wrong-source rejection\n")
            } finally {
                main {
                    hooks?.detach()
                    player?.release()
                    ModestyFilter.prefs(context).edit().putInt(ModestyFilter.KEY_WHO, savedWho)
                        .putInt(ModestyFilter.KEY_STYLE, savedStyle).putBoolean(ModestyFilter.KEY_NSFW, savedNsfw).commit()
                }
            }
        }
    }
}
