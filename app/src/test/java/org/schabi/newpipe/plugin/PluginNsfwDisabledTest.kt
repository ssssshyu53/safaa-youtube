package org.schabi.newpipe.plugin

import androidx.preference.PreferenceManager
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.schabi.newpipe.R
import org.schabi.newpipe.profiles.ProfileManager

@RunWith(RobolectricTestRunner::class)
class PluginNsfwDisabledTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun sawnNeverShowsOrEnablesNsfwPluginsEvenWithRestoredConsent() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(context.getString(R.string.plugins_show_nsfw_key), true)
            .putBoolean("plugins_nsfw_age_confirmed", true)
            .commit()
        assertFalse(PluginNsfwPreferences.isVisible(context))
        assertFalse(PluginNsfwPreferences.canEnable(context))
        assertFalse(PluginNsfwPreferences.confirmAdult(context, ProfileManager.getActiveProfileId(context)))
    }
}
