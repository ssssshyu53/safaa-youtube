package org.schabi.newpipe.player.modesty

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import org.schabi.newpipe.player.musicless.MusiclessPlayerHooks

/** Opt-in paused-seek benchmark. See the Modesty seek log for stage timings. */
class ModestySeekTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun await(seconds: Int = 20, predicate: () -> Boolean): Boolean {
        return (1..seconds * 100).any {
            var done = false
            main { done = predicate() }
            if (!done) Thread.sleep(10)
            done
        }
    }

    @Test
    fun playbackHolds() {
        val args = InstrumentationRegistry.getArguments()
        val input = args.getString("modestyHoldInput")
        val stream = args.getString("modestyHoldStream")
        assumeTrue("Supply modestyHoldInput and modestyHoldStream and set log.tag.Modesty=DEBUG", input != null && stream != null && Log.isLoggable("Modesty", Log.DEBUG))
        val prefs = ModestyFilter.prefs(context)
        val saved = prefs.all
        prefs.edit().putInt(ModestyFilter.KEY_WHO, FaceTimeline.EVERYONE).putInt(ModestyFilter.KEY_STYLE, FaceTimeline.FACE)
            .putBoolean(ModestyFilter.KEY_NSFW, false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var view: SurfaceView
                scenario.onActivity {
                    view = SurfaceView(it)
                    it.setContentView(view)
                }
                check(await { view.holder.surface.isValid })
                val sourceFactory = ProgressiveMediaSource.Factory(DashRanges.factory())
                lateinit var engine: ExoPlayer
                lateinit var hooks: ModestyPlayerHooks
                lateinit var gate: MusiclessPlayerHooks
                var holdCount = 0
                var holdStart = 0L
                var holdMs = 0L
                main {
                    engine = ExoPlayer.Builder(context).build()
                    gate = MusiclessPlayerHooks(context, { engine }, {}, {})
                    hooks = ModestyPlayerHooks(context, { engine }, {}) { waiting ->
                        gate.setCoverHold(waiting)
                        check(engine.playWhenReady != waiting) { "Expected a real engine pause/resume" }
                        if (waiting) {
                            holdStart = SystemClock.uptimeMillis()
                            holdCount++
                        } else {
                            holdMs = SystemClock.uptimeMillis() - holdStart
                        }
                    }
                    hooks.attach()
                    gate.request(true)
                    val item = MediaItem.fromUri(Uri.fromFile(File(context.cacheDir, input!!)))
                    engine.setMediaSource(ModestySource.local(context, item, sourceFactory))
                    ModestyFilter.connectSurface(engine, view.holder.surface, { error("Cover renderer failed") }, {})
                    engine.prepare()
                }
                try {
                    for ((index, targetMs) in listOf(0L, 5000L, 35000L, 500L).withIndex()) {
                        if (index != 0) main { engine.seekTo(targetMs) }
                        check(await(20) { holdCount == index + 1 && !gate.coverWaiting && engine.isPlaying }) {
                            "Playback did not hold and resume at $targetMs (holdCount=$holdCount)"
                        }
                        check(holdMs in 1..3150) { "Hold exceeded bound: $holdMs ms" }
                        Log.i("Modesty", "playback hold position=$targetMs duration=$holdMs ms")
                    }
                    main { gate.request(false) }
                    check(await(35) { ModestyFilter.timeline().seekTrace?.isDrawn == true }) {
                        "The renderer did not leave full-frame cover after the last seek"
                    }
                    main {
                        engine.setMediaSource(sourceFactory.createMediaSource(MediaItem.fromUri(stream!!)))
                        engine.prepare()
                        gate.request(true)
                    }
                    check(await { engine.isPlaying && engine.currentPosition > 400 })
                    check(holdCount == 4) { "Unanalyzable stream held playback" }
                    Log.i("Modesty", "unanalyzable network stream played without a Cover hold")
                } finally {
                    main {
                        engine.clearVideoSurface()
                        hooks.detach()
                        engine.release()
                    }
                }
            }
        } finally {
            val editor = prefs.edit().clear()
            for ((key, value) in saved) {
                when (value) {
                    is Int -> editor.putInt(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                }
            }
            editor.commit()
        }
    }

    @Test
    fun pausedSeeks() {
        val args = InstrumentationRegistry.getArguments()
        val input = args.getString("modestySeekInput")
        assumeTrue("Supply modestySeekInput and set log.tag.Modesty=DEBUG", input != null && Log.isLoggable("Modesty", Log.DEBUG))
        val uri = if (input!!.startsWith("http")) Uri.parse(input) else Uri.fromFile(File(context.cacheDir, input))
        val builder = MediaItem.Builder().setUri(uri)
        if (uri.scheme != "file") {
            val format = VideoStream.Builder().setId("seek-fixture").setContent(input, true)
                .setIsVideoOnly(true).setResolution("360p").setHeight(360).setCodec("avc1.4d401e")
                .setMediaFormat(org.schabi.newpipe.extractor.MediaFormat.MPEG_4)
                .setIndexEnd(args.getString("modestyIndexEnd")!!.toInt()).build()
            val info = StreamInfo(ServiceList.YouTube.serviceId, "seek-fixture", input, "Seek fixture").apply {
                streamType = StreamType.VIDEO_STREAM
                videoOnlyStreams = listOf(format)
            }
            builder.setTag(StreamInfoTag.of(info, listOf(format), 0, emptyList(), -1))
        }
        val prefs = ModestyFilter.prefs(context)
        val who = ModestyFilter.who(context)
        val style = ModestyFilter.style(context)
        val nsfw = ModestyFilter.nsfw(context)
        prefs.edit().putInt(ModestyFilter.KEY_WHO, FaceTimeline.EVERYONE).putInt(ModestyFilter.KEY_STYLE, FaceTimeline.FACE)
            .putBoolean(ModestyFilter.KEY_NSFW, false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var view: SurfaceView
                scenario.onActivity {
                    view = SurfaceView(it)
                    it.setContentView(view)
                }
                check(await { view.holder.surface.isValid })
                val sourceFactory = ProgressiveMediaSource.Factory(DashRanges.factory())
                for ((label, from, to) in listOf(
                    Triple("forward5", 0L, 5000L),
                    Triple("forward30", 0L, 30000L),
                    Triple("backWatched", 15000L, 5000L),
                    Triple("backUnwatched", 24000L, 14000L)
                )) {
                    repeat(3) { run ->
                        lateinit var engine: ExoPlayer
                        lateinit var hooks: ModestyPlayerHooks
                        main {
                            engine = ExoPlayer.Builder(context).build()
                            hooks = ModestyPlayerHooks(context, { engine }, {}, {})
                            hooks.attach()
                            val item = builder.build()
                            val source = if (uri.scheme == "file") {
                                ModestySource.local(context, item, sourceFactory)
                            } else {
                                ModestySource.wrap(sourceFactory.createMediaSource(item))
                            }
                            engine.setMediaSource(source)
                            ModestyFilter.connectSurface(engine, view.holder.surface, { error("Cover renderer failed") }, {})
                            engine.prepare()
                        }
                        try {
                            check(await(60) { engine.playbackState == Player.STATE_READY && ModestyFilter.timeline().analyzed(500_000) })
                            if (label == "backWatched") check(await(90) { ModestyFilter.timeline().analyzed(15_000_000) })
                            if (from != 0L) {
                                main { engine.seekTo(from) }
                                check(await(20) { ModestyFilter.timeline().seekTrace?.isDrawn == true })
                            }
                            main {
                                val cached = ModestyFilter.timeline().analyzed(to * 1000)
                                Log.d("Modesty", "seek trial $label run=${run + 1} input=$input cached=$cached until=${ModestyFilter.timeline().untilUs()}")
                                engine.seekTo(to)
                            }
                            val drawn = await { ModestyFilter.timeline().seekTrace?.isDrawn == true }
                            Log.d("Modesty", "seek trial end $label run=${run + 1} drawn=$drawn")
                        } finally {
                            main {
                                engine.clearVideoSurface()
                                hooks.detach()
                                engine.release()
                            }
                        }
                    }
                }
            }
        } finally {
            prefs.edit().putInt(ModestyFilter.KEY_WHO, who).putInt(ModestyFilter.KEY_STYLE, style)
                .putBoolean(ModestyFilter.KEY_NSFW, nsfw).commit()
        }
    }
}
