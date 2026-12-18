package org.schabi.newpipe.player.musicless

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R

/** With "Remember the last quality you pick" on, a quality picked in the player becomes the default. */
object RememberedQuality {
    @JvmStatic
    fun save(context: Context, popup: Boolean, quality: String?) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (quality.isNullOrBlank() || !prefs.getBoolean(context.getString(R.string.sawn_remember_quality_key), true)) return
        val key = if (popup) R.string.default_popup_resolution_key else R.string.default_resolution_key
        prefs.edit { putString(context.getString(key), quality) }
    }
}
