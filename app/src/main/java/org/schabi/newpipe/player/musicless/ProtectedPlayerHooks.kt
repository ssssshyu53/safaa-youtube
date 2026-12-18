package org.schabi.newpipe.player.musicless

import androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
import androidx.media3.exoplayer.ExoPlayer
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.modesty.ModestyPlayerHooks
import org.schabi.newpipe.player.ui.VideoPlayerUi

internal class ProtectedPlayerHooks(
    player: Player,
    engine: () -> ExoPlayer?,
    restart: () -> Unit,
    clearThumbnail: () -> Unit,
    notifyPlayIntent: (Boolean, Int) -> Unit
) {
    private val updateUi = { player.UIs().call { (it as? VideoPlayerUi)?.updatePlaybackHold() } }
    val musicless = MusiclessPlayerHooks(player.context, engine, restart) {
        notifyPlayIntent(it, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        if (coverWaiting) updateUi()
    }
    private val modesty = ModestyPlayerHooks(
        player.context,
        engine,
        {
            clearThumbnail()
            restart()
        },
        {
            musicless.setCoverHold(it)
            updateUi()
        }
    )
    val coverWaiting: Boolean get() = musicless.coverWaiting

    fun attach() {
        musicless.attach()
        modesty.attach()
    }

    fun detach() {
        musicless.detach()
        modesty.detach()
    }

    fun onError() = modesty.releaseHold()
}
