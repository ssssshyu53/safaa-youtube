package org.schabi.newpipe.themes

import android.widget.ImageView
import org.schabi.newpipe.player.modesty.ModestyPictureAsset

object ThemeIcons {
    /** Changes only artwork: listeners, labels, focus, tint and state remain native. */
    @JvmStatic
    fun apply(view: ImageView, slot: String) {
        val pack = ThemePacks.active(view.context) ?: return
        val asset = pack.icons[slot]?.let(pack.assets::get) ?: return
        view.setImageDrawable(ModestyPictureAsset.drawable(view.context, asset.bitmap))
    }
}
