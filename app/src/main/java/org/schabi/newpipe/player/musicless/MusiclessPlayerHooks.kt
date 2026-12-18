package org.schabi.newpipe.player.musicless

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R

/** Combines playback holds without losing the user's intended playback state. */
class MusiclessPlayerHooks(
    private val context: Context,
    private val engine: () -> ExoPlayer?,
    private val restart: () -> Unit,
    private val blockedRequest: (Boolean) -> Unit
) {
    private val gate = MusiclessDownloadGate()
    private val models = MusiclessModels.get(context)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val modelListener = MusiclessModels.Listener { update() }
    private var separationWaiting = false
    private val holdListener = MusiclessHold.Listener { holding ->
        separationWaiting = holding
        update()
    }
    private val sourceListener = object : androidx.media3.common.Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = update()
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = update()
    }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == context.getString(R.string.remove_music_key) || key == null) {
            if (MusiclessPrefs.isOn(context)) models.start()
            restart()
        }
    }

    var waiting = false
        private set
    var coverWaiting = false
        private set

    fun playIntent(actual: Boolean): Boolean = gate.playIntent(actual)

    fun setCoverHold(hold: Boolean) {
        coverWaiting = hold
        update()
    }

    fun update() = applyGate(null)

    fun request(play: Boolean) = applyGate(play)

    private fun applyGate(request: Boolean?) {
        val player = engine() ?: return
        val separates = MusiclessPrefs.isOn(context) && !MusiclessSource.isVoicesOnly(player.currentMediaItem)
        waiting = separates && models.status != MusiclessModels.Status.READY
        val resume = gate.update(waiting || coverWaiting || (separates && separationWaiting), player.playWhenReady)
        player.playWhenReady = if (request == null) resume else gate.request(request)
        if (request != null && gate.isBlocked) blockedRequest(request)
    }

    fun attach() {
        engine()?.addListener(sourceListener)
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        models.addListener(modelListener)
        MusiclessHold.addListener(holdListener)
        if (MusiclessPrefs.isOn(context)) models.start()
    }

    fun detach() {
        engine()?.removeListener(sourceListener)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        models.removeListener(modelListener)
        MusiclessHold.removeListener(holdListener)
        separationWaiting = false
        waiting = false
        coverWaiting = false
        gate.reset()
    }
}
