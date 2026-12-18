package org.schabi.newpipe.player.modesty

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import androidx.core.content.FileProvider
import androidx.media3.common.Player as Media3Player
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerService
import org.schabi.newpipe.player.playqueue.LocalMediaPlayQueue
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.player.ui.MainPlayerUi
import org.schabi.newpipe.player.ui.PopupPlayerUi
import org.schabi.newpipe.player.video.VideoAdjustmentState
import org.schabi.newpipe.util.NavigationHelper

/** Opt-in device smoke: put a CC clip with visible faces at 500 ms in cacheDir/modesty-people.mp4. */
class ModestyPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val output = File(context.getExternalFilesDir(null), "modesty1").apply { mkdirs() }

    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun await(label: String, seconds: Int = 30, predicate: () -> Boolean) {
        repeat(seconds * 10) {
            var done = false
            main { done = predicate() }
            if (done) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out: $label")
    }

    private fun awaitSelectiveCover(label: String) {
        await(label, 120) {
            val timeline = ModestyFilter.timeline()
            timeline.analyzed(500_000) && timeline.boxesAt(500_000).let { it !== FaceTimeline.ALL && it.size >= 4 }
        }
    }

    private fun screenshot(name: String) {
        main { org.schabi.newpipe.player.helper.PlayerHolder.getInstance().player.orElse(null)?.UIs()?.get(org.schabi.newpipe.player.ui.VideoPlayerUi::class.java)?.orElse(null)?.hideControls(0, 0) }
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(output, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test
    fun unknownVideoOutputLosesFineDetail() {
        val clip = File(context.cacheDir, "cover-test-stripes.mp4")
        instrumentation.context.assets.open("modesty/stripes.mp4").use { input -> clip.outputStream().use { input.copyTo(it) } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var view: android.view.SurfaceView
            scenario.onActivity { activity ->
                view = android.view.SurfaceView(activity)
                activity.setContentView(view)
            }
            await("test surface") { view.holder.surface.isValid }
            for (cover in listOf(false, true)) {
                val rendered = CountDownLatch(1)
                lateinit var engine: androidx.media3.exoplayer.ExoPlayer
                main {
                    ModestyFilter.stop()
                    engine = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
                    engine.addListener(object : Media3Player.Listener {
                        override fun onRenderedFirstFrame() {
                            rendered.countDown()
                        }
                    })
                    if (cover) {
                        ModestyFilter.connectSurface(engine, view.holder.surface, { throw AssertionError("Cover EGL failed") }, {})
                    } else {
                        engine.setVideoSurface(view.holder.surface)
                    }
                    engine.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(clip)))
                    engine.prepare()
                    engine.playWhenReady = false
                }
                try {
                    assertTrue("Decoder rendered a frame", rendered.await(15, TimeUnit.SECONDS))
                    Thread.sleep(500) // Allow the GL consumer to post its covered frame.
                    val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
                    val copied = CountDownLatch(1)
                    var result = -1
                    android.view.PixelCopy.request(view, bitmap, {
                        result = it
                        copied.countDown()
                    }, android.os.Handler(context.mainLooper))
                    assertTrue(copied.await(5, TimeUnit.SECONDS))
                    org.junit.Assert.assertEquals(android.view.PixelCopy.SUCCESS, result)
                    val transitions = (16 until 304).count { x ->
                        kotlin.math.abs(android.graphics.Color.red(bitmap.getPixel(x, 90)) - android.graphics.Color.red(bitmap.getPixel(x - 1, 90))) > 60
                    }
                    bitmap.recycle()
                    assertTrue("Expected ${if (cover) "covered" else "visible"} stripes, got $transitions transitions", if (cover) transitions < 35 else transitions > 55)
                } finally {
                    main {
                        engine.clearVideoSurface()
                        ModestyFilter.releaseRenderer(engine)
                        engine.release()
                    }
                }
            }
        }
        clip.delete()
    }

    @Test
    fun localContentPauseRecoveryModesAndStreamFailClosed() {
        val clip = File(context.cacheDir, "modesty-people.mp4")
        org.junit.Assume.assumeTrue("Push a CC clip to app cache/modesty-people.mp4 first", clip.isFile)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val musicKey = context.getString(R.string.remove_music_key)
        val sphereKey = org.schabi.newpipe.player.OptionalPlaybackFeatures.SPHERICAL_KEY
        val pipKey = context.getString(R.string.native_pip_key)
        val saved = listOf(musicKey, sphereKey, pipKey).associateWith { preferences.all[it] }
        val adjustmentPreferences = org.schabi.newpipe.player.video.VideoAdjustmentPreferences(preferences)
        val savedAdjustments = adjustmentPreferences.load()
        val coverPreferences = ModestyFilter.prefs(context)
        val savedCover = coverPreferences.all
        preferences.edit().putBoolean(musicKey, false).putBoolean(pipKey, false).commit()
        main {
            ModestyFilter.setWho(context, 0)
            ModestyFilter.setNsfw(context, false)
        }
        val connected = CountDownLatch(1)
        lateinit var service: PlayerService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as PlayerService.LocalBinder).service
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var bound = false
        val launchIntent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        fun liveActivities() = Stage.entries.filter { it != Stage.DESTROYED }
            .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>()
        try {
            // Playback navigation replaces intents and recreates MainActivity; track actual lifecycle, not intent identity.
            instrumentation.startActivitySync(launchIntent)
            try {
                main {
                    bound = context.bindService(
                        Intent(context, PlayerService::class.java).setAction(PlayerService.BIND_PLAYER_HOLDER_ACTION),
                        connection,
                        Context.BIND_AUTO_CREATE
                    )
                }
                assertTrue(connected.await(15, TimeUnit.SECONDS))
                val item = PlayQueueItem.localMedia("Tears of Steel · CC BY 3.0", clip.toURI().toString(), 32, null, null, null, "video/mp4", -1, true, null)
                val queue = LocalMediaPlayQueue(listOf(item), 0)
                main { NavigationHelper.playOnMainPlayer(liveActivities().single(), queue) }
                await("main video playback", 60) {
                    service.player?.getExoPlayer()?.playbackState == Media3Player.STATE_READY && service.player?.getExoPlayer()?.videoFormat != null
                }
                lateinit var player: Player
                main {
                    player = service.player!!
                    player.requestPlayWhenReady(false)
                    player.exoPlayer.seekTo(500)
                }
                Thread.sleep(1500)
                screenshot("01-off-main")
                main {
                    val ui = player.UIs().get(MainPlayerUi::class.java).get()
                    ui.binding.playbackSpeed.performClick()
                    ui.parentActivity.get().supportFragmentManager.executePendingTransactions()
                }
                Thread.sleep(500)
                main {
                    val manager = player.UIs().get(MainPlayerUi::class.java).get().parentActivity.get().supportFragmentManager
                    val dialog = manager.fragments.filterIsInstance<org.schabi.newpipe.player.helper.PlaybackParameterDialog>().single()
                    val root = dialog.requireDialog().window!!.decorView
                    for (title in listOf(R.string.modesty_people, R.string.modesty_style, R.string.modesty_nsfw)) {
                        val views = arrayListOf<android.view.View>()
                        root.findViewsWithText(views, context.getString(title), android.view.View.FIND_VIEWS_WITH_TEXT)
                        assertTrue("Missing playback Cover row", views.isNotEmpty())
                        views.first().requestRectangleOnScreen(android.graphics.Rect(0, 0, views.first().width, views.first().height), true)
                    }
                }
                screenshot("01-playback-cover-controls")
                main {
                    player.UIs().get(MainPlayerUi::class.java).get().parentActivity.get().supportFragmentManager.fragments
                        .filterIsInstance<org.schabi.newpipe.player.helper.PlaybackParameterDialog>().single().dismiss()
                }
                var before = player.exoPlayer
                main {
                    ModestyFilter.setStyle(context, FaceTimeline.FACE)
                    before = player.exoPlayer
                    ModestyFilter.setWho(context, 1)
                    assertNotSame(before, player.exoPlayer)
                }
                await("covered phone video") { player.getExoPlayer()?.videoFormat != null }
                main {
                    org.junit.Assert.assertNotNull(ModestySource.id(player.exoPlayer.currentMediaItem))
                    assertTrue(ModestyFilter.timeline().matches(player.exoPlayer.videoFormat?.customData))
                }
                awaitSelectiveCover("unchanged phone file face analysis")
                screenshot("02-everyone-face-paused")
                Thread.sleep(11000)
                awaitSelectiveCover("phone face analysis after pause")
                screenshot("03-long-pause")
                main {
                    assertFalse(player.exoPlayer.playWhenReady)
                    player.videoAdjustments.update(VideoAdjustmentState(enabled = true, brightness = 30))
                    assertFalse(player.videoAdjustments.pipelineActive)
                    player.UIs().get(MainPlayerUi::class.java).get().toggleFullscreenWithOrientation()
                }
                Thread.sleep(2000)
                screenshot("04-fullscreen-adjustments-suppressed")
                main {
                    preferences.edit().putBoolean(sphereKey, true).commit()
                    player.sphericalPlayback.mode = org.schabi.newpipe.player.video.SphericalPlaybackState.Mode.EQUIRECTANGULAR
                    val ui = player.UIs().get(MainPlayerUi::class.java).get()
                    ui.setupVideoSurfaceIfNeeded()
                    assertFalse(ui.isSphericalVideo)
                }
                screenshot("04-spherical-disabled")
                main { preferences.edit().putBoolean(sphereKey, false).commit() }
                main { assertTrue(org.schabi.newpipe.player.pip.NativePipController(liveActivities().single()).enterPictureInPicture()) }
                Thread.sleep(2000)
                screenshot("04-pip")
                context.startActivity(
                    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
                await("return from PiP") { !service.player!!.UIs().get(MainPlayerUi::class.java).get().parentActivity.get().isInPictureInPictureMode }
                main {
                    player.requestPlayWhenReady(false)
                    player.exoPlayer.seekTo(500)
                    player.restartForSurfaceRecovery()
                }
                await("surface recovery") { player.getExoPlayer()?.playbackState == Media3Player.STATE_READY }
                Thread.sleep(2000)
                screenshot("05-surface-recovery")
                for ((style, name) in listOf(FaceTimeline.BODY to "body", FaceTimeline.OUTLINE to "outline", FaceTimeline.FRAME to "frame")) {
                    main { ModestyFilter.setStyle(context, style) }
                    await("$name analysis", 120) { ModestyFilter.timeline().analyzed(800_000) }
                    screenshot("06-$name")
                }
                main { NavigationHelper.playOnPopupPlayer(context, queue, true) }
                await("popup video") {
                    service.player?.UIs()?.get(PopupPlayerUi::class.java)?.orElse(null)?.renderedVideoSurface?.isShown == true &&
                        service.player?.getExoPlayer()?.videoFormat != null
                }
                main {
                    player.requestPlayWhenReady(false)
                    player.exoPlayer.seekTo(500)
                }
                await("popup source binding") { ModestyFilter.timeline().matches(player.exoPlayer.videoFormat?.customData) }
                screenshot("07-popup")
                main { NavigationHelper.playOnBackgroundPlayer(context, queue, true) }
                Thread.sleep(2000)
                screenshot("08-background")
                main { NavigationHelper.playOnMainPlayer(context, queue, true) }
                await("return to main video") {
                    service.player?.UIs()?.get(MainPlayerUi::class.java)?.orElse(null)?.parentActivity?.isPresent == true &&
                        service.player?.UIs()?.get(MainPlayerUi::class.java)?.orElse(null)?.renderedVideoSurface?.isShown == true &&
                        service.player?.getExoPlayer()?.videoFormat != null && service.player?.getExoPlayer()?.playbackState == Media3Player.STATE_READY
                }
                main {
                    player = service.player!!
                    player.requestPlayWhenReady(false)
                    ModestyFilter.setStyle(context, FaceTimeline.FACE)
                }
                await("face style engine") { player.getExoPlayer()?.playbackState == Media3Player.STATE_READY }
                val shared = File(context.cacheDir, "update/modesty-people.mp4").apply {
                    parentFile!!.mkdirs()
                    clip.copyTo(this, overwrite = true)
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", shared)
                val contentItem = PlayQueueItem.localMedia("Tears of Steel · content URI", uri.toString(), 32, null, null, null, "video/mp4", -1, true, null)
                main { NavigationHelper.playOnMainPlayer(player.UIs().get(MainPlayerUi::class.java).get().parentActivity.get(), LocalMediaPlayQueue(listOf(contentItem), 0)) }
                await("content URI video") {
                    player.exoPlayer.currentMediaItem?.localConfiguration?.uri == uri && player.exoPlayer.videoFormat != null &&
                        player.exoPlayer.playbackState == Media3Player.STATE_READY
                }
                main {
                    player.requestPlayWhenReady(false)
                    player.exoPlayer.seekTo(500)
                }
                awaitSelectiveCover("unchanged content URI face analysis")
                screenshot("09-content-uri")
                main { ModestyFilter.setNsfw(context, true) }
                await("NSFW analysis", 120) { ModestyFilter.timeline().analyzed(1_000_000) }
                screenshot("09-nsfw-option")
                main { ModestyFilter.setNsfw(context, false) }
                await("NSFW off engine") { player.getExoPlayer()?.playbackState == Media3Player.STATE_READY }
                awaitSelectiveCover("faces before content URI replacement")
                val timeline = ModestyFilter.timeline()
                val replacement = clip.copyTo(File(shared.parentFile, "replacement.mp4"), overwrite = true)
                // Same bytes and size, different inode. The URI and player source stay the same.
                android.system.Os.rename(replacement.path, shared.path)
                await("replaced URI stays covered") { !timeline.analyzed(500_000) && timeline.boxesAt(500_000) === FaceTimeline.ALL }
                Thread.sleep(500)
                main {
                    assertSame(timeline, ModestyFilter.timeline())
                    assertTrue(timeline.matches(player.exoPlayer.videoFormat?.customData))
                    assertSame(FaceTimeline.ALL, timeline.boxesAt(500_000))
                }
                screenshot("09-content-replaced")
                val stream = InstrumentationRegistry.getArguments().getString("modestyStream")
                if (stream != null) {
                    val streamItem = PlayQueueItem.liveTv("Sintel · HTTPS stream", stream, null, "video/mp4", null)
                    main { NavigationHelper.playOnMainPlayer(player.UIs().get(MainPlayerUi::class.java).get().parentActivity.get(), LocalMediaPlayQueue(listOf(streamItem), 0)) }
                    await("HTTPS stream decoded", 60) {
                        player.exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString() == stream &&
                            player.exoPlayer.playbackState == Media3Player.STATE_READY && player.exoPlayer.videoFormat != null
                    }
                    main {
                        player.requestPlayWhenReady(false)
                        player.exoPlayer.seekTo(20000)
                    }
                    Thread.sleep(2000)
                    main { assertSame(FaceTimeline.ALL, ModestyFilter.timeline().boxesAt(0)) }
                    screenshot("10-stream-whole-frame")
                }
                main { ModestyFilter.setWho(context, 0) }
                await("Cover off restores effects") { player.getExoPlayer()?.playbackState == Media3Player.STATE_READY && player.videoAdjustments.pipelineActive }
                Thread.sleep(1500)
                screenshot("11-off-restored")
            } finally {
                main {
                    org.schabi.newpipe.player.helper.PlayerHolder.getInstance().stopService()
                    liveActivities().forEach { it.finish() }
                }
                await("MainActivity destroyed") { liveActivities().isEmpty() }
                await("Cover work released") {
                    Thread.getAllStackTraces().none { (thread, trace) ->
                        thread.name == "ModestyGl" || (thread.name == "FaceAnalyzer" && trace.any { it.className == FaceAnalyzer::class.java.name })
                    }
                }
            }
        } finally {
            main {
                org.schabi.newpipe.player.helper.PlayerHolder.getInstance().stopService()
                ModestyFilter.setWho(context, 0)
                ModestyFilter.setNsfw(context, false)
            }
            if (bound) context.unbindService(connection)
            adjustmentPreferences.save(savedAdjustments)
            preferences.edit().apply {
                saved.forEach { (key, value) -> if (value is Boolean) putBoolean(key, value) else remove(key) }
            }.commit()
            coverPreferences.edit().clear().apply {
                savedCover.forEach { (key, value) ->
                    when (value) {
                        is Int -> putInt(key, value)
                        is Boolean -> putBoolean(key, value)
                    }
                }
            }.commit()
        }
    }
}
