package org.schabi.newpipe.player

import android.media.AudioManager
import androidx.media3.common.Player as Media3Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.player.helper.AudioReactor
import org.schabi.newpipe.player.musicless.MusiclessModels
import org.schabi.newpipe.player.musicless.ProtectedPlayerHooks

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class MusiclessPlaybackGateTest {
    @Test
    fun blockedTransportAndFocusUpdateIntentWithoutStartingTheEngine() {
        val context = RuntimeEnvironment.getApplication()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(context.getString(R.string.remove_music_key), true)
            .putBoolean(context.getString(R.string.resume_on_audio_focus_gain_key), true).commit()
        val models = MusiclessModels.get(context)
        val previousStatus = models.status
        models.status = MusiclessModels.Status.FAILED
        val engine = mock(ExoPlayer::class.java)
        var actualPlay = false
        `when`(engine.playWhenReady).thenAnswer { actualPlay }
        doAnswer {
            actualPlay = it.getArgument(0)
            null
        }.`when`(engine).playWhenReady = anyBoolean()
        val state = mock(PlayerStateController::class.java)
        val player = mock(Player::class.java, CALLS_REAL_METHODS)
        doReturn(context).`when`(player).context
        val protection = ProtectedPlayerHooks(player, { engine }, {}, {}, state::onPlayWhenReadyChanged)
        val hooks = protection.musicless
        mapOf(
            "media3Player" to engine,
            "protection" to protection
        ).forEach { (name, value) ->
            Player::class.java.getDeclaredField(name).apply { isAccessible = true }.set(player, value)
        }
        player.requestPlayWhenReady(true)
        assertFalse(actualPlay)
        assertTrue(player.playWhenReady)
        verify(state).onPlayWhenReadyChanged(true, Media3Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        player.requestPlayWhenReady(false)
        assertFalse(player.playWhenReady)
        verify(state).onPlayWhenReadyChanged(false, Media3Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        player.requestPlayWhenReady(true)
        val reactor = AudioReactor(context, engine, {}, player::requestPlayWhenReady)
        try {
            reactor.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertFalse(player.playWhenReady)
            models.status = MusiclessModels.Status.READY
            hooks.update()
            assertFalse(actualPlay)
            models.status = MusiclessModels.Status.DOWNLOADING
            hooks.update()
            reactor.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(actualPlay)
            assertTrue(player.playWhenReady)
            models.status = MusiclessModels.Status.READY
            hooks.update()
            assertTrue(actualPlay)
        } finally {
            reactor.dispose()
            models.status = previousStatus
            PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        }
    }
}
