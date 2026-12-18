package org.schabi.newpipe.player.modesty

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.mediaitem.MediaItemTag

private const val COVER_HOLD_MS = 3_000L
private const val CHECK_INTERVAL_MS = 40L

/** Owns source analysis and requests a bounded hold at startup or after a seek. */
class ModestyPlayerHooks(
    private val context: Context,
    private val engine: () -> ExoPlayer?,
    private val restart: () -> Unit,
    private val setHold: (Boolean) -> Unit
) : Player.Listener, DefaultLifecycleObserver {
    private val lifecycle = ProcessLifecycleOwner.get().lifecycle
    private var item: MediaItem? = null
    private val preferences = ModestyFilter.prefs(context)
    private val handler = Handler(Looper.getMainLooper())
    private var hold: Hold? = null
    private var seekDeadline = 0L
    private val checkHold = Runnable { checkHold() }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!ModestyFilter.isOn(context)) releaseHold()
        restart()
    }

    private data class Hold(val timeline: FaceTimeline, val deadline: Long, val seek: Boolean)

    fun attach() {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        engine()?.addListener(this)
        lifecycle.addObserver(this)
        update(startup = true)
    }

    override fun onStart(owner: LifecycleOwner) = update(startup = false)

    override fun onStop(owner: LifecycleOwner) {
        releaseHold()
        update(startup = false)
    }

    private fun update(startup: Boolean) {
        val player = engine()
        val current = player?.currentMediaItem
        val next = current?.takeIf {
            ModestyFilter.isLocal(it.localConfiguration?.uri) || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        if (next == item && ModestySource.id(next) == ModestySource.id(item)) return
        item = next
        seekDeadline = 0L
        ModestyFilter.onSourceOpened(context, next?.localConfiguration?.uri, ModestySource.id(next), ModestySource.youtubeVod(next)?.videoOnlyStreams)
        if (startup && player != null) beginHold(player, seek = false) else releaseHold()
    }

    private fun activeAnalysis(player: ExoPlayer): FaceTimeline? {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !ModestyFilter.isOn(context) ||
            player.isCurrentMediaItemLive || player.playerError != null
        ) {
            return null
        }
        val current = player.currentMediaItem
        if (MediaItemTag.from(current).orElse(null)?.streamType == StreamType.AUDIO_STREAM) return null
        return ModestySource.id(current)?.let(ModestyFilter::activeAnalysisFor)
    }

    private fun beginHold(player: ExoPlayer, seek: Boolean) {
        val timeline = activeAnalysis(player)
        if (timeline == null || timeline.readyForPlayback(player.currentPosition * 1000, seek)) {
            releaseHold()
            return
        }
        val previous = hold
        hold = Hold(timeline, if (seek) seekDeadline else SystemClock.uptimeMillis() + COVER_HOLD_MS, seek)
        if (previous == null) setHold(true)
        checkHold()
    }

    private fun checkHold() {
        handler.removeCallbacks(checkHold)
        val pending = hold ?: return
        val player = engine()
        val remaining = pending.deadline - SystemClock.uptimeMillis()
        if (remaining <= 0 || player == null || activeAnalysis(player) !== pending.timeline ||
            pending.timeline.readyForPlayback(player.currentPosition * 1000, pending.seek)
        ) {
            releaseHold()
        } else {
            handler.postDelayed(checkHold, minOf(remaining, CHECK_INTERVAL_MS))
        }
    }

    fun releaseHold() {
        handler.removeCallbacks(checkHold)
        if (hold == null) return
        hold = null
        setHold(false)
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
        if (!ModestyFilter.isOn(context)) return
        val source = ModestySource.id(newPosition.mediaItem) ?: return
        val timeline = ModestyFilter.timelineFor(ModestySource.Token(source)) ?: return
        val now = SystemClock.uptimeMillis()
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            seekDeadline = hold?.takeIf { it.timeline === timeline }?.deadline ?: (now + COVER_HOLD_MS)
        }
        timeline.observeSeek(newPosition.positionMs * 1000, Log.isLoggable("Modesty", Log.DEBUG))
        if (now < seekDeadline) engine()?.let { beginHold(it, seek = true) }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update(startup = true)
    override fun onTimelineChanged(timeline: Timeline, reason: Int) = update(startup = true)

    fun detach() {
        handler.removeCallbacks(checkHold)
        hold = null
        seekDeadline = 0L
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        lifecycle.removeObserver(this)
        engine()?.let {
            it.removeListener(this)
            ModestyFilter.releaseRenderer(it)
        }
        item = null
        ModestyFilter.stop()
    }
}
