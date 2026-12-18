package org.schabi.newpipe.player.musicless

import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.PlayerBinding
import org.schabi.newpipe.player.Player

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class MusiclessHooksTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun settingsSummaryUsesModelStatus() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        val models = MusiclessModels.get(context)
        val oldStatus = models.status
        models.status = MusiclessModels.Status.READY
        val preference = SwitchPreferenceCompat(context)
        val hooks = MusiclessSettingsHooks(context, preference)
        hooks.attach()
        try {
            assertEquals(context.getString(R.string.remove_music_summary), preference.summary)
        } finally {
            hooks.detach()
            models.status = oldStatus
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun playerPreferenceListenerRestartsOnlyWhileAttached() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()
        val models = MusiclessModels.get(context)
        val oldStatus = models.status
        models.status = MusiclessModels.Status.READY
        var restarts = 0
        val hooks = MusiclessPlayerHooks(context, { null }, { restarts++ }, {})
        hooks.attach()
        try {
            prefs.edit().putBoolean(context.getString(R.string.remove_music_key), true).commit()
            assertEquals(1, restarts)
            hooks.detach()
            prefs.edit().putBoolean(context.getString(R.string.remove_music_key), false).commit()
            assertEquals(1, restarts)
        } finally {
            hooks.detach()
            models.status = oldStatus
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun separationHoldPausesEngineAndRespectsUserIntent() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(context.getString(R.string.remove_music_key), true).commit()
        val models = MusiclessModels.get(context)
        val oldStatus = models.status
        models.status = MusiclessModels.Status.READY
        val player = ExoPlayer.Builder(context).build()
        val hooks = MusiclessPlayerHooks(context, { player }, {}, {})
        val sink = Any()
        val main = shadowOf(Looper.getMainLooper())
        hooks.attach()
        try {
            hooks.request(true)
            MusiclessHold.publish(sink, true)
            main.idle()
            assertFalse(player.playWhenReady)
            assertTrue(hooks.playIntent(false))
            MusiclessHold.publish(sink, false)
            main.idle()
            assertTrue(player.playWhenReady)
            MusiclessHold.publish(sink, true)
            main.idle()
            hooks.request(false)
            MusiclessHold.publish(sink, false)
            main.idle()
            assertFalse(player.playWhenReady)
        } finally {
            hooks.detach()
            main.idle()
            player.release()
            models.status = oldStatus
            prefs.edit().clear().commit()
        }
    }

    @Test
    @Config(sdk = [23])
    fun oldAndroidDisablesSettings() {
        val preference = SwitchPreferenceCompat(context)
        MusiclessSettingsHooks(context, preference)
        assertFalse(preference.isEnabled)
    }

    @Test
    fun downloadOverlayFollowsPlayIntent() {
        val player = mock(Player::class.java)
        `when`(player.context).thenReturn(context)
        `when`(player.musiclessWaiting).thenReturn(true)
        `when`(player.playWhenReady).thenReturn(true)
        val binding = PlayerBinding.inflate(LayoutInflater.from(ContextThemeWrapper(context, R.style.DarkTheme)))
        val hooks = MusiclessVideoUiHooks(player, binding)
        hooks.update()
        assertEquals(View.VISIBLE, binding.loadingPanel.visibility)
        assertEquals(context.getString(R.string.musicless_download_size), binding.loadingPanel.contentDescription)
        `when`(player.playWhenReady).thenReturn(false)
        `when`(player.currentState).thenReturn(Player.STATE_PAUSED)
        hooks.update()
        assertEquals(View.GONE, binding.loadingPanel.visibility)
        assertEquals(null, binding.loadingPanel.contentDescription)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicToggleAndNoticesAreRetained() {
        assertEquals("إزالة الموسيقى", context.getString(R.string.remove_music))
        assertEquals(5, MusiclessAbout.components.size)
    }
}
