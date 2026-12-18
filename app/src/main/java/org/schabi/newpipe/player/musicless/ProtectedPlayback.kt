package org.schabi.newpipe.player.musicless

import android.content.Context
import android.widget.Toast
import org.schabi.newpipe.R
import org.schabi.newpipe.player.modesty.ModestyFilter

object ProtectedPlayback {
    fun required(context: Context): Boolean = MusiclessPrefs.isOn(context) || ModestyFilter.isOn(context)

    @JvmStatic
    fun refuseHandoff(context: Context): Boolean {
        if (!required(context)) return false
        Toast.makeText(context, R.string.protected_playback_on_phone, Toast.LENGTH_SHORT).show()
        return true
    }
}
