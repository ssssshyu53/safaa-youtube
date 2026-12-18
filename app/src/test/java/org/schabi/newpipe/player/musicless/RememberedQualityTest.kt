package org.schabi.newpipe.player.musicless

import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.schabi.newpipe.R

@RunWith(RobolectricTestRunner::class)
class RememberedQualityTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val main = context.getString(R.string.default_resolution_key)
    private val popup = context.getString(R.string.default_popup_resolution_key)

    @Test
    fun pickedQualityBecomesTheDefaultForThatPlayerOnly() {
        prefs.edit().clear().commit()
        RememberedQuality.save(context, false, "480p")
        RememberedQuality.save(context, true, "240p")
        RememberedQuality.save(context, false, null)
        assertEquals("480p", prefs.getString(main, null))
        assertEquals("240p", prefs.getString(popup, null))
    }

    @Test
    fun switchOffKeepsTheDefault() {
        prefs.edit().clear().putBoolean(context.getString(R.string.sawn_remember_quality_key), false).commit()
        RememberedQuality.save(context, false, "480p")
        assertNull(prefs.getString(main, null))
    }
}
