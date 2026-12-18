package org.schabi.newpipe.player.musicless

import android.view.View
import android.widget.RadioGroup
import androidx.preference.PreferenceManager
import com.google.android.material.materialswitch.MaterialSwitch
import org.schabi.newpipe.R

/** Dialog-local snapshot, independent of later playback preference changes. */
class MusiclessDownloadOptions(root: View) {
    private val group = root.findViewById<RadioGroup>(R.id.video_audio_group)
    private val switch = root.findViewById<MaterialSwitch>(R.id.musicless_skip_silence).apply {
        isChecked = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.playback_skip_silence_key), false)
    }
    val skipSilence: Boolean get() = group.checkedRadioButtonId == R.id.audio_button && switch.isChecked

    fun update() {
        switch.visibility = if (group.checkedRadioButtonId == R.id.audio_button) View.VISIBLE else View.GONE
    }

    companion object {
        fun processedCopy(button: Int, removeMusic: Boolean, skipSilence: Boolean): Boolean = when (button) {
            R.id.audio_button -> removeMusic || skipSilence
            R.id.video_button -> removeMusic
            else -> false
        }

        internal fun outputPlan(button: Int, removeMusic: Boolean, plan: org.schabi.newpipe.download.DownloadOutputPlan, skipSilence: Boolean): org.schabi.newpipe.download.DownloadOutputPlan = MusiclessDownload.outputPlan(
            removeMusic && button != R.id.subtitle_button,
            button == R.id.audio_button,
            plan,
            skipSilence
        )
    }
}
