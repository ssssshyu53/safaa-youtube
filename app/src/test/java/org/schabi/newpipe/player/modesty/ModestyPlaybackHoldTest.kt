package org.schabi.newpipe.player.modesty

import android.app.Application
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.preference.PreferenceManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.download.DownloadedStreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import org.schabi.newpipe.player.musicless.MusiclessModels
import org.schabi.newpipe.player.musicless.MusiclessPlayerHooks

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ModestyPlaybackHoldTest {
    private val context = RuntimeEnvironment.getApplication()
    private val owner = ProcessLifecycleOwner.get()
    private val lifecycle = owner.lifecycle as LifecycleRegistry
    private val engine = mock(ExoPlayer::class.java)
    private val gate = MusiclessPlayerHooks(context, { engine }, {}, {})
    private val hooks = ModestyPlayerHooks(context, { engine }, {}, gate::setCoverHold)
    private val musicModels = MusiclessModels.get(context)
    private val musicStatus = musicModels.status
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private var playing = true
    private var positionMs = 0L
    private val network = MediaItem.fromUri("https://example.org/video.mp4")

    @Before
    fun setUp() {
        lifecycle.currentState = Lifecycle.State.STARTED
        ModestyFilter.models = mock(MusiclessModels::class.java).also { store ->
            doAnswer { CountDownLatch(1).await() }.`when`(store).awaitReady()
        }
        ModestyFilter.setWho(context, FaceTimeline.EVERYONE)
        `when`(engine.playWhenReady).thenAnswer { playing }
        `when`(engine.currentPosition).thenAnswer { positionMs }
        doAnswer {
            playing = it.getArgument(0)
            null
        }.`when`(engine).playWhenReady = anyBoolean()
        hooks.attach()
    }

    @After
    fun tearDown() {
        hooks.detach()
        gate.detach()
        lifecycle.currentState = Lifecycle.State.CREATED
        ModestyFilter.models = null
        ModestyFilter.prefs(context).edit().clear().commit()
        preferences.edit().clear().commit()
        musicModels.status = musicStatus
    }

    private fun advance(ms: Long = 40L) = shadowOf(Looper.getMainLooper()).idleFor(ms, MILLISECONDS)

    private fun open(item: MediaItem) {
        `when`(engine.currentMediaItem).thenReturn(item)
        hooks.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
    }

    private fun local(item: MediaItem = MediaItem.fromUri("file:///local.mp4")): MediaItem = ModestySource.local(
        context,
        item,
        mock(ProgressiveMediaSource.Factory::class.java)
    ).mediaItem

    @Test
    fun onlyCurrentAnalyzableNonLiveSourceHolds() {
        open(network)
        assertFalse(gate.coverWaiting)
        open(MediaItem.fromUri("file:///untagged.mp4"))
        assertFalse(gate.coverWaiting)
        val audio = DownloadedStreamInfo("file:///audio.mp3", 0, "https://example.org", "Audio").apply {
            streamType = StreamType.AUDIO_STREAM
        }
        open(local(StreamInfoTag.of(audio).asMediaItem().buildUpon().setUri(audio.copyUri).build()))
        assertFalse(gate.coverWaiting)
        `when`(engine.isCurrentMediaItemLive).thenReturn(true)
        open(local())
        assertFalse(gate.coverWaiting)
        `when`(engine.isCurrentMediaItemLive).thenReturn(false)
        open(local())
        assertTrue(gate.coverWaiting)
        assertFalse(playing)
        open(network)
        assertFalse(gate.coverWaiting)
        assertTrue(playing)
    }

    @Test
    fun releasesWhenCurrentPositionIsAnalyzedButPreservesPause() {
        positionMs = 5000
        val item = local()
        open(item)
        gate.request(false)
        val version = ModestySource.version(ModestySource.id(item)!!)!!
        val identity = LocalVideoVersion.Identity(1, 1, 1, 1, 1, 0, 1, null, null)
        version.playerOpened(identity)
        assertTrue(version.verify(identity))
        val timeline = ModestyFilter.timeline()
        timeline.restart(0)
        timeline.add(4_000_000, FaceTimeline.NONE)
        advance()
        assertTrue(gate.coverWaiting)
        timeline.add(5_000_000, FaceTimeline.NONE)
        advance()
        assertFalse(gate.coverWaiting)
        assertFalse(playing)
    }

    @Test
    fun aSeekAdjustmentCanHoldWithoutExtendingTheOriginalDeadline() {
        val item = local()
        open(item)
        val identity = LocalVideoVersion.Identity(1, 1, 1, 1, 1, 0, 1, null, null)
        val version = ModestySource.version(ModestySource.id(item)!!)!!
        version.playerOpened(identity)
        assertTrue(version.verify(identity))
        val timeline = ModestyFilter.timeline()
        timeline.restart(0)
        for (timeUs in 0L..1_000_000L step 500_000L) timeline.add(timeUs, FaceTimeline.NONE)
        advance()
        assertFalse(gate.coverWaiting)

        fun position(ms: Long) = Player.PositionInfo(null, 0, item, null, 0, ms, ms, -1, -1)
        positionMs = 900
        hooks.onPositionDiscontinuity(position(0), position(900), Player.DISCONTINUITY_REASON_SEEK)
        assertTrue(playing)
        advance(2000)
        positionMs = 1100
        hooks.onPositionDiscontinuity(position(900), position(1100), Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
        assertTrue(gate.coverWaiting)
        assertFalse(playing)
        advance(1000)
        assertFalse(gate.coverWaiting)
        assertTrue(playing)
    }

    @Test
    fun playCannotOverrideHoldAndCapDoesNotReleaseDownloadGate() {
        preferences.edit().putBoolean(context.getString(R.string.remove_music_key), true).commit()
        musicModels.status = MusiclessModels.Status.DOWNLOADING
        gate.update()
        open(local())
        gate.request(true)
        advance(2999)
        assertTrue(gate.coverWaiting)
        assertTrue(gate.waiting)
        assertFalse(playing)
        advance(1)
        assertFalse(gate.coverWaiting)
        assertFalse(playing)
        musicModels.status = MusiclessModels.Status.READY
        gate.update()
        assertTrue(playing)
    }

    @Test
    fun downloadCompletionCannotReleaseCoverHold() {
        open(local())
        preferences.edit().putBoolean(context.getString(R.string.remove_music_key), true).commit()
        musicModels.status = MusiclessModels.Status.DOWNLOADING
        gate.update()
        gate.request(false)
        musicModels.status = MusiclessModels.Status.READY
        gate.update()
        assertTrue(gate.coverWaiting)
        assertFalse(playing)
        ModestyFilter.setWho(context, ModestyFilter.OFF)
        assertFalse(gate.coverWaiting)
        assertFalse(playing)
    }

    @Test
    fun sourceAnalysisFailureAndBackgroundReleaseEarly() {
        val item = local()
        open(item)
        ModestySource.version(ModestySource.id(item)!!)!!.playerOpened(null)
        advance()
        assertFalse(gate.coverWaiting)
        assertTrue(playing)
        open(local())
        assertTrue(gate.coverWaiting)
        lifecycle.currentState = Lifecycle.State.CREATED
        assertFalse(gate.coverWaiting)
        assertTrue(playing)
    }
}
