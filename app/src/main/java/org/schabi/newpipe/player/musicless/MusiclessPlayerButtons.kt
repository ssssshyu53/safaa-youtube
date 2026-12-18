package org.schabi.newpipe.player.musicless

import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import java.util.Optional
import java.util.function.Supplier
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.PlayerBinding
import org.schabi.newpipe.player.modesty.ModestyFilter
import org.schabi.newpipe.player.modesty.ModestySettingsHooks
import org.schabi.newpipe.player.ui.PlayerActionImageButton

/** Main-player controls for the shared audio and video filter preferences. */
class MusiclessPlayerButtons(binding: PlayerBinding, activity: Supplier<Optional<AppCompatActivity>>) : AutoCloseable {
    private val context = binding.root.context
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val coverPrefs = ModestyFilter.prefs(context)
    private val models = MusiclessModels.get(context)
    private val music = insertAfter(binding.volumeBoostButton, R.id.removeMusicButton, R.drawable.ic_music_off, R.string.remove_music)
    private val cover = insertAfter(binding.videoAdjustmentsButton, R.id.coverPeopleButton, R.drawable.ic_person_off, R.string.modesty_people)
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    private val modelListener = MusiclessModels.Listener { refresh() }
    private var coverDialog: AlertDialog? = null

    init {
        music.isEnabled = MusiclessPrefs.isSupported()
        if (!music.isEnabled) {
            music.contentDescription = context.getString(R.string.musicless_requires_android7)
        } else {
            music.setOnClickListener {
                MusiclessPrefs.setOn(context, !MusiclessPrefs.isOn(context))
                if (models.status == MusiclessModels.Status.DOWNLOADING) {
                    Toast.makeText(context.applicationContext, models.summary(context), Toast.LENGTH_SHORT).show()
                }
                refresh()
            }
        }
        cover.setOnClickListener {
            activity.get().ifPresent { host -> coverDialog = ModestySettingsHooks.showPlaybackDialog(host) }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        coverPrefs.registerOnSharedPreferenceChangeListener(prefListener)
        models.addListener(modelListener)
        refresh()
    }

    private fun refresh() {
        music.isActivated = MusiclessPrefs.isOn(context)
        music.alpha = if (music.isActivated && models.status != MusiclessModels.Status.DOWNLOADING) 1f else 0.7f
        cover.isActivated = ModestyFilter.isOn(context)
        cover.alpha = if (cover.isActivated) 1f else 0.7f
    }

    override fun close() {
        coverDialog?.dismiss()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        coverPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        models.removeListener(modelListener)
        listOf(music, cover).forEach { button ->
            button.setOnClickListener(null)
            (button.parent as LinearLayout).removeView(button)
        }
    }

    private fun insertAfter(anchor: View, id: Int, icon: Int, label: Int): PlayerActionImageButton {
        val row = anchor.parent as LinearLayout
        val button = LayoutInflater.from(context).inflate(R.layout.player_filter_action, row, false) as PlayerActionImageButton
        button.id = id
        button.setImageResource(icon)
        button.contentDescription = context.getString(label)
        button.visibility = View.VISIBLE
        row.addView(button, row.indexOfChild(anchor) + 1)
        return button
    }
}
