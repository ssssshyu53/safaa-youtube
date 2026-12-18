package org.schabi.newpipe.player.musicless

import android.app.LocaleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.player.modesty.FaceTimeline
import org.schabi.newpipe.player.modesty.ModestyFilter
import org.schabi.newpipe.profiles.ProfileManager
import org.schabi.newpipe.settings.WizeStreamDefaultPreferences
import org.schabi.newpipe.settings.tabs.HomeStartupTab
import org.schabi.newpipe.settings.tabs.Tab
import org.schabi.newpipe.settings.tabs.TabsJsonHelper
import org.schabi.newpipe.util.ServiceVisibility

/** Install defaults, never replacements for user or restored preferences. */
object MusiclessDefaults {
    private const val APPLIED_KEY = "musicless_defaults_applied"

    fun apply(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (prefs.contains(APPLIED_KEY)) return
        if (prefs.contains(context.getString(R.string.last_used_preferences_version))) {
            check(prefs.edit().putBoolean(APPLIED_KEY, true).commit())
            return
        }
        val existing = prefs.all

        // Preserve the bundled baseline before our writes make upstream skip its empty-prefs check.
        WizeStreamDefaultPreferences.applyBundledDefaultsIfNeeded(context, true)
        val editor = prefs.edit()
        for ((key, value) in listOf(
            R.string.remove_music_key to MusiclessPrefs.isSupported(),
            R.string.show_next_video_key to true,
            R.string.sawn_show_youtube_explore_key to true,
            R.string.feed_show_shorts_items_key to true,
            R.string.sawn_hide_youtube_shorts_key to false,
            R.string.dearrow_enable_key to true,
            R.string.dearrow_thumbnails_key to true,
            // Original-language titles; DeArrow titles would replace them.
            R.string.prefer_original_video_titles_key to true,
            R.string.dearrow_titles_key to false,
            R.string.youtube_restricted_mode_enabled to true,
            R.string.show_age_restricted_content to false,
            R.string.sponsor_block_enable_key to true,
            R.string.sponsor_block_category_self_promo_key to true,
            R.string.update_app_key to true
        )) {
            val name = context.getString(key)
            if (!existing.containsKey(name)) editor.putBoolean(name, value)
        }
        // Enable YouTube-first Safaa modesty shield by default (women + NSFW protected, men clear).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val modestyPrefs = ModestyFilter.prefs(context)
            if (!modestyPrefs.contains("cover_who")) {
                modestyPrefs.edit()
                    .putInt("cover_who", FaceTimeline.WOMEN)
                    .putInt("cover_style", FaceTimeline.OUTLINE)
                    .putBoolean("cover_nsfw", true)
                    .apply()
            }
        }
        val contentLanguageKey = context.getString(R.string.content_language_key)
        if (!existing.containsKey(contentLanguageKey)) editor.putString(contentLanguageKey, "ar")
        val themeColorKey = context.getString(R.string.theme_color_key)
        if (!existing.containsKey(themeColorKey)) {
            editor.putString(themeColorKey, context.getString(R.string.theme_color_wizestream_value))
        }
        // Faster first frame and lighter Cover analysis; 60 fps stays allowed.
        val resolutionKey = context.getString(R.string.default_resolution_key)
        if (!existing.containsKey(resolutionKey)) editor.putString(resolutionKey, "1080p60")
        val tabsKey = context.getString(R.string.saved_tabs_key)
        if (!existing.containsKey(tabsKey)) {
            val tabs = listOf(
                Tab.Type.DEFAULT_KIOSK.tab,
                Tab.Type.FEED.tab,
                Tab.Type.SUBSCRIPTIONS.tab,
                Tab.Type.BOOKMARKS.tab,
                Tab.Type.DOWNLOADS.tab
            )
            editor.putString(tabsKey, TabsJsonHelper.getJsonToSave(tabs))
        }
        editor.apply()
        if (!existing.containsKey("home_startup_tab_json")) {
            HomeStartupTab.save(context, Tab.Type.DEFAULT_KIOSK.tab)
        }
        // Safaa is strictly YouTube-only: hide all non-YouTube streaming services by default.
        if (existing.keys.none { it.startsWith("service_visibility_") }) {
            val profileId = ProfileManager.getActiveProfileId(context)
            val keep = setOf(ServiceVisibility.keyForService(ServiceList.YouTube.serviceId))
            ServiceVisibility.getEntries(context, profileId).filter { it.key !in keep }
                .forEach { ServiceVisibility.setVisible(context, profileId, it.key, false) }
        }

        val languageKey = context.getString(R.string.app_language_key)
        val localesComponent = ComponentName(context, "androidx.appcompat.app.AppLocalesMetadataHolderService")
        val hasLanguage = existing.containsKey(languageKey) ||
            (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    context.packageManager.getComponentEnabledSetting(localesComponent) ==
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                ) ||
            existing.containsKey(context.getString(R.string.app_language_android_13_and_up_key)) ||
            !AppCompatDelegate.getApplicationLocales().isEmpty ||
            context.getFileStreamPath(
                "androidx.appcompat.app.AppCompatDelegate.application_locales_record_file"
            ).exists()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // No AppCompat activity exists yet to supply its framework LocaleManager.
            val manager = context.getSystemService(LocaleManager::class.java)
            if (!manager.applicationLocales.isEmpty || !hasLanguage) {
                // Framework locales are authoritative; AppCompat's early async sync can clear them.
                context.packageManager.setComponentEnabledSetting(
                    localesComponent,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                if (manager.applicationLocales.isEmpty) {
                    manager.applicationLocales = LocaleList.forLanguageTags("ar")
                }
            }
        } else if (!hasLanguage) {
            prefs.edit().putString(languageKey, "ar").apply()
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar"))
        }
        check(prefs.edit().putBoolean(APPLIED_KEY, true).commit()) {
            "Unable to commit Musicless defaults"
        }
    }
}
