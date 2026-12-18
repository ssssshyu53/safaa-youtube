package org.schabi.newpipe.player.musicless

import android.app.Application
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.player.modesty.FaceTimeline
import org.schabi.newpipe.player.modesty.ModestyFilter
import org.schabi.newpipe.profiles.ProfileManager
import org.schabi.newpipe.settings.WizeStreamDefaultPreferences
import org.schabi.newpipe.settings.sponsorblock.SponsorBlockBehavior
import org.schabi.newpipe.settings.sponsorblock.SponsorBlockCategoryConfig
import org.schabi.newpipe.settings.sponsorblock.SponsorBlockCategoryRepository
import org.schabi.newpipe.settings.tabs.HomeStartupTab
import org.schabi.newpipe.settings.tabs.Tab
import org.schabi.newpipe.settings.tabs.TabsJsonHelper
import org.schabi.newpipe.settings.tabs.TabsManager
import org.schabi.newpipe.util.ServiceHelper
import org.schabi.newpipe.util.ServiceVisibility

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MusiclessDefaultsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    @Before
    @After
    fun reset() {
        prefs.edit().clear().commit()
        ModestyFilter.prefs(context).edit().clear().commit()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        context.deleteFile("androidx.appcompat.app.AppCompatDelegate.application_locales_record_file")
    }

    @Test
    fun freshInstallGetsSafaaYouTubeOnlyDefaults() {
        MusiclessDefaults.apply(context)
        PreferenceManager.setDefaultValues(context, R.xml.content_settings, true)
        PreferenceManager.setDefaultValues(context, R.xml.video_audio_settings, true)
        PreferenceManager.setDefaultValues(context, R.xml.sponsor_block_settings, true)
        assertTrue(MusiclessPrefs.isOn(context))
        assertTrue(ModestyFilter.isOn(context))
        assertEquals(FaceTimeline.WOMEN, ModestyFilter.who(context))
        assertEquals(FaceTimeline.OUTLINE, ModestyFilter.style(context))
        assertTrue(ModestyFilter.nsfw(context))
        assertTrue(prefs.getBoolean(context.getString(R.string.youtube_restricted_mode_enabled), false))
        assertEquals("ar", prefs.getString(context.getString(R.string.content_language_key), null))
        assertFalse(prefs.getBoolean(context.getString(R.string.show_age_restricted_content), true))
        assertEquals("1080p60", prefs.getString(context.getString(R.string.default_resolution_key), null))
        assertTrue(prefs.getBoolean(context.getString(R.string.prefer_original_video_titles_key), false))
        assertFalse(prefs.getBoolean(context.getString(R.string.dearrow_titles_key), true))
        assertEquals("system", prefs.getString(context.getString(R.string.content_country_key), null))
        assertTrue(prefs.getBoolean(context.getString(R.string.sponsor_block_enable_key), false))
        val enabledCategories = SponsorBlockCategoryConfig.ALL.filter { SponsorBlockCategoryRepository.isEnabled(context, it) }
        assertEquals(listOf(SponsorBlockCategoryConfig.SPONSOR, SponsorBlockCategoryConfig.SELF_PROMO), enabledCategories)
        enabledCategories.forEach {
            assertEquals(SponsorBlockBehavior.SKIP, SponsorBlockCategoryRepository.getBehavior(context, it))
        }
        assertTrue(prefs.getBoolean(context.getString(R.string.show_next_video_key), false))
        assertTrue(prefs.getBoolean(context.getString(R.string.sawn_show_youtube_explore_key), false))
        assertTrue(prefs.getBoolean(context.getString(R.string.feed_show_shorts_items_key), false))
        assertFalse(prefs.getBoolean(context.getString(R.string.sawn_hide_youtube_shorts_key), true))
        val previousFilter = ServiceList.YouTube.filterConfig
        try {
            ServiceHelper.configureMembersOnlyFilter(context)
            assertFalse(ServiceList.YouTube.filterConfig.isBlockShorts)
        } finally {
            ServiceList.YouTube.filterConfig = previousFilter
        }
        assertTrue(prefs.getBoolean(context.getString(R.string.dearrow_enable_key), false))
        assertTrue(prefs.getBoolean(context.getString(R.string.dearrow_thumbnails_key), false))
        assertEquals("ar", prefs.getString(context.getString(R.string.app_language_key), null))
        assertEquals("ar", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        val tabs = TabsJsonHelper.getTabsFromJson(prefs.getString(context.getString(R.string.saved_tabs_key), null))
        assertEquals(
            listOf(
                Tab.DefaultKioskTab(),
                Tab.FeedTab(),
                Tab.SubscriptionsTab(),
                Tab.BookmarksTab(),
                Tab.DownloadsTab()
            ),
            tabs
        )
        assertEquals(Tab.DefaultKioskTab.ID, tabs[HomeStartupTab.startupIndex(context, tabs)].tabId)
        assertTrue(prefs.getBoolean(WizeStreamDefaultPreferences.DEFAULTS_APPLIED_KEY, false))
        assertFalse(prefs.getBoolean(context.getString(R.string.auto_queue_key), true))
    }

    @Test
    fun exploreSwitchControlsYouTubeDrawerKiosks() {
        val youtube = ServiceList.YouTube
        val peerTube = ServiceList.PeerTube
        val youtubeKiosks = youtube.kioskList.availableKiosks.toList()
        val peerTubeKiosks = peerTube.kioskList.availableKiosks.toList()
        assertTrue(youtubeKiosks.isNotEmpty())
        assertTrue(peerTubeKiosks.isNotEmpty())
        MusiclessDefaults.apply(context)
        assertEquals(youtubeKiosks, MusiclessContentSettings.drawerKioskIds(context, youtube))
        assertEquals(peerTubeKiosks, MusiclessContentSettings.drawerKioskIds(context, peerTube))

        prefs.edit().putBoolean(context.getString(R.string.sawn_show_youtube_explore_key), false).commit()
        assertEquals(emptyList<String>(), MusiclessContentSettings.drawerKioskIds(context, youtube))
        assertEquals(peerTubeKiosks, MusiclessContentSettings.drawerKioskIds(context, peerTube))
    }

    @Test
    fun resettingTabsKeepsDefaultYouTubeExploreKiosk() {
        MusiclessDefaults.apply(context)
        val tabs = TabsManager.getManager(context)
        tabs.resetTabs()
        assertTrue(tabs.visibleTabs.any { it is Tab.DefaultKioskTab })
    }

    @Test
    fun userAndBackupValuesWinEvenWithoutMarker() {
        prefs.edit()
            .putBoolean(context.getString(R.string.sawn_show_youtube_explore_key), true)
            .putBoolean(context.getString(R.string.feed_show_shorts_items_key), true)
            .putStringSet(context.getString(R.string.show_channel_tabs_key), setOf(context.getString(R.string.show_channel_tabs_shorts)))
            .putStringSet(context.getString(R.string.feed_fetch_channel_tabs_key), setOf(context.getString(R.string.fetch_channel_tabs_shorts)))
            .putBoolean(context.getString(R.string.sawn_hide_youtube_shorts_key), false)
            .putBoolean(context.getString(R.string.remove_music_key), false)
            .putBoolean(context.getString(R.string.show_next_video_key), true)
            .putBoolean(context.getString(R.string.dearrow_enable_key), false)
            .putBoolean(context.getString(R.string.dearrow_thumbnails_key), false)
            .putBoolean(context.getString(R.string.prefer_original_video_titles_key), false)
            .putBoolean(context.getString(R.string.dearrow_titles_key), true)
            .putBoolean(context.getString(R.string.auto_queue_key), true)
            .putBoolean(context.getString(R.string.youtube_restricted_mode_enabled), false)
            .putString(context.getString(R.string.content_language_key), "fr")
            .putBoolean(context.getString(R.string.show_age_restricted_content), true)
            .putString(context.getString(R.string.default_resolution_key), "auto_resolution")
            .putString(context.getString(R.string.content_country_key), "FR")
            .putBoolean(context.getString(R.string.sponsor_block_enable_key), false)
            .putBoolean(context.getString(R.string.sponsor_block_category_self_promo_key), false)
            .putString(SponsorBlockCategoryConfig.SPONSOR.behaviorKey(), SponsorBlockBehavior.MANUAL.value)
            .putString(context.getString(R.string.app_language_key), "en")
            .putString(context.getString(R.string.theme_color_key), "blue")
            .putBoolean(context.getString(R.string.update_app_key), false)
            .putString(context.getString(R.string.saved_tabs_key), TabsJsonHelper.getJsonToSave(listOf(Tab.HistoryTab())))
            .commit()
        HomeStartupTab.save(context, Tab.HistoryTab())
        ServiceVisibility.showAll(context, ProfileManager.getActiveProfileId(context))
        val before = prefs.all
        MusiclessDefaults.apply(context)
        assertEquals(before, prefs.all - "musicless_defaults_applied")
        assertTrue(AppCompatDelegate.getApplicationLocales().isEmpty)
    }

    @Test
    fun initializedRestorePreservesAbsentSettings() {
        prefs.edit().putInt(context.getString(R.string.last_used_preferences_version), 1).commit()
        val before = prefs.all
        MusiclessDefaults.apply(context)
        assertEquals(before, prefs.all - "musicless_defaults_applied")
        assertFalse(MusiclessPrefs.isOn(context))
    }

    @Test
    fun secondRunDoesNotReapplyDefaultsEvenIfKeysWereRemoved() {
        MusiclessDefaults.apply(context)
        prefs.edit().remove(context.getString(R.string.show_next_video_key))
            .remove(context.getString(R.string.youtube_restricted_mode_enabled))
            .remove(context.getString(R.string.feed_fetch_channel_tabs_key))
            .putBoolean(context.getString(R.string.sawn_show_youtube_explore_key), true)
            .putBoolean(context.getString(R.string.feed_show_shorts_items_key), true)
            .remove(context.getString(R.string.content_language_key))
            .remove(context.getString(R.string.sponsor_block_enable_key))
            .remove(context.getString(R.string.sponsor_block_category_self_promo_key))
            .putString(context.getString(R.string.app_language_key), "fr").commit()
        val before = prefs.all
        MusiclessDefaults.apply(context)
        assertEquals(before, prefs.all)
    }

    @Test
    fun freshInstallShowsOnlyYouTube() {
        MusiclessDefaults.apply(context)
        val visible = ServiceVisibility.getEntries(context).filter { it.isVisible }.map { it.key }
        val expected = listOf("service:${ServiceList.YouTube.serviceId}")
        assertEquals(expected, visible)
        assertFalse(ServiceVisibility.isYoutubeMusicVisible(context))
    }

    @Test
    fun existingServiceSelectionIsNotReplaced() {
        val profile = ProfileManager.getActiveProfileId(context)
        ServiceVisibility.setVisible(context, profile, "service:${ServiceList.YouTube.serviceId}", false)
        val before = ServiceVisibility.getEntries(context).map { it.key to it.isVisible }
        MusiclessDefaults.apply(context)
        assertEquals(before, ServiceVisibility.getEntries(context).map { it.key to it.isVisible })
    }

    @Test
    fun markerPresentLeavesEverythingUntouched() {
        prefs.edit().putBoolean("musicless_defaults_applied", true).commit()
        val before = prefs.all
        MusiclessDefaults.apply(context)
        assertEquals(before, prefs.all)
        assertTrue(AppCompatDelegate.getApplicationLocales().isEmpty)
    }

    @Test
    fun explicitSystemLanguageIsNotReplaced() {
        val key = context.getString(R.string.app_language_key)
        val system = context.getString(R.string.default_localization_key)
        prefs.edit().putString(key, system).commit()
        MusiclessDefaults.apply(context)
        assertEquals(system, prefs.getString(key, null))
        assertTrue(AppCompatDelegate.getApplicationLocales().isEmpty)
    }

    @Test
    fun persistedAppCompatLanguageIsNotReplacedBeforeActivityLoadsIt() {
        context.openFileOutput(
            "androidx.appcompat.app.AppCompatDelegate.application_locales_record_file",
            0
        ).use { it.write("<locales application_locales=\"fr\" />".toByteArray()) }
        MusiclessDefaults.apply(context)
        assertTrue(AppCompatDelegate.getApplicationLocales().isEmpty)
        assertFalse(prefs.getString(context.getString(R.string.app_language_key), null) == "ar")
    }

    @Test
    @Config(sdk = [33])
    fun android13SetsFrameworkLocaleWithoutLegacyMigrationKey() {
        val manager = context.getSystemService(LocaleManager::class.java)
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        MusiclessDefaults.apply(context)
        // Reproduce first-activity sync before AppCompat has an active delegate/locale manager.
        AppCompatDelegate::class.java.getDeclaredMethod("syncLocalesToFramework", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context)
        assertEquals("ar", manager.applicationLocales.toLanguageTags())
        assertFalse(prefs.contains(context.getString(R.string.app_language_key)))
    }

    @Test
    @Config(sdk = [33])
    fun android13RestoredFrameworkLanguageWins() {
        val manager = context.getSystemService(LocaleManager::class.java)
        manager.applicationLocales = LocaleList.forLanguageTags("fr")
        MusiclessDefaults.apply(context)
        AppCompatDelegate::class.java.getDeclaredMethod("syncLocalesToFramework", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context)
        assertEquals("fr", manager.applicationLocales.toLanguageTags())
    }

    @Test
    @Config(sdk = [33])
    fun android13InitializedSystemLanguageIsNotReplaced() {
        val manager = context.getSystemService(LocaleManager::class.java)
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, "androidx.appcompat.app.AppLocalesMetadataHolderService"),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        MusiclessDefaults.apply(context)
        AppCompatDelegate::class.java.getDeclaredMethod("syncLocalesToFramework", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context)
        assertTrue(manager.applicationLocales.isEmpty)
    }

    @Test
    @Config(sdk = [23])
    fun unsupportedAndroidStillKeepsMusicRemovalOff() {
        assertFalse(MusiclessPrefs.isOn(context))
    }
}
