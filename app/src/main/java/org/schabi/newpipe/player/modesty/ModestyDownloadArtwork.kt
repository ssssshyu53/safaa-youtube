package org.schabi.newpipe.player.modesty

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import org.schabi.newpipe.download.artwork.AudioArtwork

internal object ModestyDownloadArtwork {
    fun cover(context: Context, artwork: AudioArtwork, policy: Thumbnails.Policy): AudioArtwork? {
        if (!policy.enabled) return artwork
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val bytes = artwork.bytes
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try {
            val filtered = Thumbnails.cover(context, source, policy)
            try {
                val output = ByteArrayOutputStream()
                if (!filtered.compress(Bitmap.CompressFormat.PNG, 100, output) || output.size() > AudioArtwork.MAX_BYTES) return null
                return AudioArtwork(output.toByteArray(), "image/png")
            } finally {
                if (filtered !== source) filtered.recycle()
            }
        } finally {
            source.recycle()
        }
    }
}
