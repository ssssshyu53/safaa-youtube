package org.schabi.newpipe.player.musicless

import android.content.Context
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.util.InfoCache
import org.schabi.newpipe.util.MembersOnlyContentHelper
import org.schabi.newpipe.util.ServiceHelper

object MusiclessContentSettings {
    @JvmStatic
    fun addPreferences(fragment: PreferenceFragmentCompat) {
        val context = fragment.requireContext()
        fragment.preferenceScreen.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = context.getString(R.string.sawn_show_youtube_explore_key)
                setTitle(R.string.sawn_show_youtube_explore)
                setDefaultValue(false)
            }
        )
        fragment.preferenceScreen.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = context.getString(R.string.sawn_hide_youtube_shorts_key)
                setTitle(R.string.sawn_hide_youtube_shorts)
                setDefaultValue(false)
                setOnPreferenceChangeListener { _, value ->
                    ServiceHelper.setHideMembersOnlyVideos(MembersOnlyContentHelper.shouldHide(context), value as Boolean)
                    InfoCache.getInstance().clearCache()
                    true
                }
            }
        )
    }

    @JvmStatic
    fun showKiosks(context: Context, serviceId: Int): Boolean = serviceId != ServiceList.YouTube.serviceId ||
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.sawn_show_youtube_explore_key), false)

    @JvmStatic
    fun drawerKioskIds(context: Context, service: StreamingService): List<String> = when {
        !showKiosks(context, service.serviceId) -> emptyList()

        service.serviceId == ServiceList.YouTube.serviceId && ServiceHelper.isYoutubeMusicMode(context) ->
            listOf("trending_music")

        else -> service.kioskList.availableKiosks.toList()
    }
}
