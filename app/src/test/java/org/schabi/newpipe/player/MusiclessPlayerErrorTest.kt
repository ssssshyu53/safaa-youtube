package org.schabi.newpipe.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.schabi.newpipe.R
import org.schabi.newpipe.player.musicless.MusiclessSeparationException
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.resolver.VideoPlaybackResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MusiclessPlayerErrorTest {
    @Test
    fun separationFailureStopsBeforeAudioTrackOrNetworkRecovery() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_UNSPECIFIED
        )) {
            val context = RuntimeEnvironment.getApplication()
            val player = mock(Player::class.java)
            val engine = mock(ExoPlayer::class.java)
            val queue = mock(PlayQueue::class.java)
            val dispatcher = mock(PlayerEventDispatcher::class.java)
            `when`(player.context).thenReturn(context)
            `when`(player.exoPlayer).thenReturn(engine)
            `when`(player.playQueue).thenReturn(queue)
            val error = PlaybackException(
                "Renderer error",
                IllegalStateException(MusiclessSeparationException(IOException("Model load failed"))),
                code
            )
            PlayerErrorController(player, dispatcher, mock(VideoPlaybackResolver::class.java)).onPlayerError(error)
            shadowOf(Looper.getMainLooper()).idle()

            verify(player).saveStreamProgressState()
            verify(player).requestPlayWhenReady(false)
            verify(player).changeState(Player.STATE_PAUSED)
            verify(player, never()).setRecovery()
            verify(player, never()).restartForAudioTrackRecovery()
            verify(player, never()).reloadPlayQueueManager()
            verify(player, never()).onPlaybackShutdown()
            verify(queue, never()).error()
            verify(dispatcher).notifyPlayerError(error, true)
            assertEquals(context.getString(R.string.musicless_failed), ShadowToast.getTextOfLatestToast())
        }
    }
}
