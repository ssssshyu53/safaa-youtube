package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.audio.SeparationQuality
import com.example.web.WebViewUserAgentMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.safaaDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "safaa_preferences"
)

data class AppSettings(
  val skipSponsor: Boolean = true,
  val skipSelfPromo: Boolean = true,
  val skipInteraction: Boolean = true,
  val separationQuality: SeparationQuality = SeparationQuality.HIGH_OVERLAP,
  val userAgentMode: WebViewUserAgentMode = WebViewUserAgentMode.CHROME_MOBILE,
  val passCookiesToExtractor: Boolean = false,
  val recentSearches: List<String> = emptyList(),
) {
  fun enabledSponsorCategories(): Set<SponsorCategory> = buildSet {
    if (skipSponsor) add(SponsorCategory.SPONSOR)
    if (skipSelfPromo) add(SponsorCategory.SELF_PROMO)
    if (skipInteraction) add(SponsorCategory.INTERACTION)
  }
}

class SettingsRepository(private val context: Context) {

  val settingsFlow: Flow<AppSettings> = context.safaaDataStore.data.map { prefs ->
    val recentRaw = prefs[KEY_RECENT_SEARCHES].orEmpty()
    val recentList = if (recentRaw.isBlank()) {
      emptyList()
    } else {
      recentRaw.split(RECENT_SEPARATOR).filter { it.isNotBlank() }
    }
    AppSettings(
      skipSponsor = prefs[KEY_SKIP_SPONSOR] ?: true,
      skipSelfPromo = prefs[KEY_SKIP_SELF_PROMO] ?: true,
      skipInteraction = prefs[KEY_SKIP_INTERACTION] ?: true,
      separationQuality = SeparationQuality.fromId(prefs[KEY_SEPARATION_QUALITY]),
      userAgentMode = WebViewUserAgentMode.fromId(prefs[KEY_USER_AGENT_MODE]),
      passCookiesToExtractor = prefs[KEY_PASS_COOKIES_TO_EXTRACTOR] ?: false,
      recentSearches = recentList,
    )
  }

  suspend fun setSponsorCategoryEnabled(category: SponsorCategory, enabled: Boolean) {
    val key = when (category) {
      SponsorCategory.SPONSOR -> KEY_SKIP_SPONSOR
      SponsorCategory.SELF_PROMO -> KEY_SKIP_SELF_PROMO
      SponsorCategory.INTERACTION -> KEY_SKIP_INTERACTION
    }
    context.safaaDataStore.edit { it[key] = enabled }
  }

  suspend fun setSeparationQuality(quality: SeparationQuality) {
    context.safaaDataStore.edit { it[KEY_SEPARATION_QUALITY] = quality.id }
  }

  suspend fun setUserAgentMode(mode: WebViewUserAgentMode) {
    context.safaaDataStore.edit { it[KEY_USER_AGENT_MODE] = mode.id }
  }

  suspend fun setPassCookiesToExtractor(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_PASS_COOKIES_TO_EXTRACTOR] = enabled }
  }

  suspend fun addRecentSearch(query: String) {
    val trimmed = query.trim()
    if (trimmed.isBlank()) return
    context.safaaDataStore.edit { prefs ->
      val current = prefs[KEY_RECENT_SEARCHES].orEmpty()
        .split(RECENT_SEPARATOR)
        .filter { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
      val updated = (listOf(trimmed) + current).take(8)
      prefs[KEY_RECENT_SEARCHES] = updated.joinToString(RECENT_SEPARATOR)
    }
  }

  suspend fun clearRecentSearches() {
    context.safaaDataStore.edit { it.remove(KEY_RECENT_SEARCHES) }
  }

  companion object {
    private val KEY_SKIP_SPONSOR = booleanPreferencesKey("skip_sponsor")
    private val KEY_SKIP_SELF_PROMO = booleanPreferencesKey("skip_self_promo")
    private val KEY_SKIP_INTERACTION = booleanPreferencesKey("skip_interaction")
    private val KEY_SEPARATION_QUALITY = stringPreferencesKey("separation_quality")
    private val KEY_USER_AGENT_MODE = stringPreferencesKey("webview_user_agent_mode")
    private val KEY_PASS_COOKIES_TO_EXTRACTOR = booleanPreferencesKey("pass_cookies_to_extractor")
    private val KEY_RECENT_SEARCHES = stringPreferencesKey("recent_searches")
    private const val RECENT_SEPARATOR = "\u001F"
  }
}
