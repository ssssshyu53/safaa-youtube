package org.schabi.newpipe.player.modesty

import android.content.Context
import androidx.media3.common.MediaMetadata

object ModestyArtwork {
    fun sessionMetadata(context: Context, metadata: MediaMetadata): MediaMetadata = if (ModestyFilter.isOn(context)) {
        metadata.buildUpon().setArtworkUri(null).setArtworkData(null, null).build()
    } else {
        metadata
    }
}
