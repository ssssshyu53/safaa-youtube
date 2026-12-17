package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.web.WebViewUserAgentMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.safaaDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "safaa_preferences"
)

enum class AppThemeMode(
  val id: String,
  val arabicLabel: String,
) {
  DARK(id = "dark", arabicLabel = "ليلي"),
  LIGHT(id = "light", arabicLabel = "نهاري"),
  SYSTEM(id = "system", arabicLabel = "تلقائي");

  companion object {
    fun fromId(id: String?): AppThemeMode =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DARK
  }
}

enum class AudioSeparationEngine(
  val id: String,
  val arabicTitle: String,
  val arabicDescription: String,
) {
  ON_DEVICE(
    id = "on_device",
    arabicTitle = "عزل محلي فوري (صَون ONNX - بدون سيرفر)",
    arabicDescription = "يعزل الموسيقى محلياً 100% على جهازك باستخدام Spleeter ONNX أثناء التشغيل الفوري (يتطلب ~36 MB عند أول تشغيل).",
  ),
  CLOUD_HLS(
    id = "cloud_hls",
    arabicTitle = "عزل سحابي (BS-RoFormer HLS)",
    arabicDescription = "يعتمد على الخادم السحابي لعزل الصوت وإرسال بث صوتي نقي عبر HLS بدون معالجة على المعالج.",
  );

  companion object {
    fun fromId(id: String?): AudioSeparationEngine =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: ON_DEVICE
  }
}

enum class LocalVocalModel(
  val id: String,
  val arabicLabel: String,
  val arabicDescription: String,
) {
  MDX_NET_HQ(
    id = "mdx_net_hq",
    arabicLabel = "UVR MDX-Net 9703 (الأقوى · 28 MB)",
    arabicDescription = "عزل محلي فائق النقاء (9.7 dB SDR) يزيل الإيقاعات والموسيقى الكثيفة بوضوح عالٍ.",
  ),
  SPLEETER_FAST(
    id = "spleeter_fast",
    arabicLabel = "Spleeter السريع (خفيف · 36 MB)",
    arabicDescription = "الأسرع على الأجهزة الاقتصادية والمتوسطة مع بدء تشغيل شبه فوري.",
  );

  companion object {
    fun fromId(id: String?): LocalVocalModel =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MDX_NET_HQ
  }
}

enum class MusicSuppressionStrength(
  val id: String,
  val arabicLabel: String,
  val arabicDescription: String,
  val exponent: Float,
) {
  BALANCED(
    id = "balanced",
    arabicLabel = "متوازن",
    arabicDescription = "يحافظ على دفء الصوت مع عزل قياسي للموسيقى.",
    exponent = 2.0f,
  ),
  STRONG(
    id = "strong",
    arabicLabel = "قوي (موصى به)",
    arabicDescription = "عزل أقوى للإيقاعات والخلفيات الموسيقية مع نقاء الكلام.",
    exponent = 2.6f,
  ),
  MAXIMUM(
    id = "maximum",
    arabicLabel = "أقصى عزل",
    arabicDescription = "يخمد بقايا الموسيقى بأعلى درجة ممكنة دون إبقاء أي نغم.",
    exponent = 3.2f,
  );

  companion object {
    fun fromId(id: String?): MusicSuppressionStrength =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: STRONG
  }
}

enum class VisualShieldCoverStyle(
  val id: String,
  val arabicLabel: String,
  val arabicDescription: String,
) {
  OUTLINE(
    id = "outline",
    arabicLabel = "شكل الشخص",
    arabicDescription = "يُظلّل حدود وجسم المرأة بدقة عبر YOLO11n-seg مع بقاء الخلفية واضحة.",
  ),
  BODY(
    id = "body",
    arabicLabel = "كامل الجسم",
    arabicDescription = "يُظلّل مربع الجسم كاملاً للأشخاص المشمولين بالحجب.",
  ),
  FACE(
    id = "face",
    arabicLabel = "الوجه فقط",
    arabicDescription = "يُظلّل الوجه فقط بدقة مع الإبقاء على باقي المشهد.",
  ),
  FRAME(
    id = "frame",
    arabicLabel = "الشاشة كاملة",
    arabicDescription = "يُظلّل كامل الشاشة عند ظهور أي شخص مشمول بالحجب أو محتوى غير لائق.",
  );

  companion object {
    fun fromId(id: String?): VisualShieldCoverStyle =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OUTLINE
  }
}

enum class VisualShieldMode(
  val id: String,
  val arabicTitle: String,
  val arabicDescription: String,
) {
  WOMEN_ONLY(
    id = "women_only",
    arabicTitle = "حجب النساء والمشاهد غير اللائقة (ذكاء اصطناعي)",
    arabicDescription = "يموّه صور ومقاطع النساء والمشاهد غير اللائقة تلقائياً 100% محلياً عبر NudeNet v3 + InsightFace + ML Kit، مع إبقاء وجوه الرجال والمشايخ واضحة.",
  ),
  ALL_FACES(
    id = "all_faces",
    arabicTitle = "حجب جميع الوجوه والمشاهد (متشدد)",
    arabicDescription = "يطمس جميع الوجوه البشرية وأي مشهد نسائي أو غير لائق تلقائياً على جهازك، مع استثناء القنوات الموثوقة.",
  ),
  MANUAL_ONLY(
    id = "manual_only",
    arabicTitle = "تمويه يدوي فقط (زر العين)",
    arabicDescription = "بدون تمويه تلقائي للصور أو الفيديوهات. يمكنك تشغيل التمويه يدوياً في أي لحظة عبر زر العين داخل المشغل.",
  );

  companion object {
    fun fromId(id: String?): VisualShieldMode =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: WOMEN_ONLY
  }
}

enum class VisualShieldStrictness(
  val id: String,
  val arabicLabel: String,
  val arabicDescription: String,
) {
  BALANCED(
    id = "balanced",
    arabicLabel = "متوازن",
    arabicDescription = "دقة عالية مع أقل نسبة خطأ على وجوه الرجال",
  ),
  STRICT(
    id = "strict",
    arabicLabel = "صارم (HaramBlur)",
    arabicDescription = "حجب فوري للنساء من الوجه أو الجسم مع حماية قوية للصور والفيديو",
  ),
  ULTRA(
    id = "ultra",
    arabicLabel = "أقصى تشدد",
    arabicDescription = "أقل عتبة حساسية لحجب أي اشتباه فوري بدون تساهل",
  );

  companion object {
    fun fromId(id: String?): VisualShieldStrictness =
      entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: STRICT
  }
}

data class AppSettings(
  val themeMode: AppThemeMode = AppThemeMode.DARK,
  val audioSeparationEngine: AudioSeparationEngine = AudioSeparationEngine.ON_DEVICE,
  val localVocalModel: LocalVocalModel = LocalVocalModel.MDX_NET_HQ,
  val musicSuppressionStrength: MusicSuppressionStrength = MusicSuppressionStrength.STRONG,
  val aiVocalsByDefault: Boolean = true,
  val disableAutoDubbing: Boolean = true,
  val defaultVideoQualityHeight: Int = 0, // 0 = Auto (720p H.264), 720, 480, 360
  val prefetchShortsEnabled: Boolean = true,
  val dataSaverEnabled: Boolean = false,
  val visualShieldMode: VisualShieldMode = VisualShieldMode.WOMEN_ONLY,
  val visualShieldStrictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  val visualShieldCoverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
  val modestyNsfwEnabled: Boolean = true,
  val whitelistedChannels: Set<String> = emptySet(),
  val whitelistAutoOriginalAudio: Boolean = true,
  val skipSponsor: Boolean = true,
  val skipSelfPromo: Boolean = true,
  val skipInteraction: Boolean = true,
  val userAgentMode: WebViewUserAgentMode = WebViewUserAgentMode.CHROME_MOBILE,
  val passCookiesToExtractor: Boolean = false,
  val autoUpdateEnabled: Boolean = true,
  val mandatoryUpdateEnforced: Boolean = true,
  val cloudApiBaseUrl: String = SafaaSecureConfig.defaultWorkerBaseUrl(),
  val cloudApiKey: String = SafaaSecureConfig.defaultApiKey(),
  val hasDeveloperServerOverride: Boolean = false,
  val recentSearches: List<String> = emptyList(),
) {
  val isAutoVisualShieldActive: Boolean
    get() = visualShieldMode != VisualShieldMode.MANUAL_ONLY

  fun enabledSponsorCategories(): Set<SponsorCategory> = buildSet {
    if (skipSponsor) add(SponsorCategory.SPONSOR)
    if (skipSelfPromo) add(SponsorCategory.SELF_PROMO)
    if (skipInteraction) add(SponsorCategory.INTERACTION)
  }

  fun isChannelWhitelisted(channelNameOrHandle: String?): Boolean {
    val normalized = normalizeChannelKey(channelNameOrHandle)
    if (normalized.isBlank()) return false
    return whitelistedChannels.any { normalizeChannelKey(it) == normalized }
  }

  companion object {
    fun normalizeChannelKey(raw: String?): String =
      raw.orEmpty().trim().removePrefix("@").lowercase()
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
    val savedBaseUrl = prefs[KEY_CLOUD_API_BASE_URL]?.trim().orEmpty()
    val savedApiKey = prefs[KEY_CLOUD_API_KEY]?.trim().orEmpty()
    AppSettings(
      themeMode = AppThemeMode.fromId(prefs[KEY_THEME_MODE]),
      audioSeparationEngine = AudioSeparationEngine.fromId(prefs[KEY_AUDIO_SEPARATION_ENGINE]),
      localVocalModel = LocalVocalModel.fromId(prefs[KEY_LOCAL_VOCAL_MODEL]),
      musicSuppressionStrength = MusicSuppressionStrength.fromId(prefs[KEY_MUSIC_SUPPRESSION_STRENGTH]),
      aiVocalsByDefault = prefs[KEY_AI_VOCALS_BY_DEFAULT] ?: true,
      disableAutoDubbing = prefs[KEY_DISABLE_AUTO_DUBBING] ?: true,
      defaultVideoQualityHeight = prefs[KEY_DEFAULT_VIDEO_QUALITY_HEIGHT] ?: 0,
      prefetchShortsEnabled = prefs[KEY_PREFETCH_SHORTS_ENABLED] ?: true,
      dataSaverEnabled = prefs[KEY_DATA_SAVER_ENABLED] ?: false,
      visualShieldMode = VisualShieldMode.fromId(prefs[KEY_VISUAL_SHIELD_MODE]),
      visualShieldStrictness = VisualShieldStrictness.fromId(prefs[KEY_VISUAL_SHIELD_STRICTNESS]),
      visualShieldCoverStyle = VisualShieldCoverStyle.fromId(prefs[KEY_VISUAL_SHIELD_COVER_STYLE]),
      modestyNsfwEnabled = prefs[KEY_MODESTY_NSFW_ENABLED] ?: true,
      whitelistedChannels = prefs[KEY_WHITELISTED_CHANNELS] ?: emptySet(),
      whitelistAutoOriginalAudio = prefs[KEY_WHITELIST_AUTO_ORIGINAL_AUDIO] ?: true,
      skipSponsor = prefs[KEY_SKIP_SPONSOR] ?: true,
      skipSelfPromo = prefs[KEY_SKIP_SELF_PROMO] ?: true,
      skipInteraction = prefs[KEY_SKIP_INTERACTION] ?: true,
      userAgentMode = WebViewUserAgentMode.fromId(prefs[KEY_USER_AGENT_MODE]),
      passCookiesToExtractor = prefs[KEY_PASS_COOKIES_TO_EXTRACTOR] ?: false,
      autoUpdateEnabled = prefs[KEY_AUTO_UPDATE_ENABLED] ?: true,
      mandatoryUpdateEnforced = prefs[KEY_MANDATORY_UPDATE_ENFORCED] ?: true,
      cloudApiBaseUrl = SafaaSecureConfig.resolveWorkerBaseUrl(savedBaseUrl),
      cloudApiKey = SafaaSecureConfig.resolveApiKey(savedApiKey),
      hasDeveloperServerOverride = savedBaseUrl.isNotBlank() || savedApiKey.isNotBlank(),
      recentSearches = recentList,
    )
  }

  suspend fun setThemeMode(mode: AppThemeMode) {
    context.safaaDataStore.edit { it[KEY_THEME_MODE] = mode.id }
  }

  suspend fun setAudioSeparationEngine(engine: AudioSeparationEngine) {
    context.safaaDataStore.edit { it[KEY_AUDIO_SEPARATION_ENGINE] = engine.id }
  }

  suspend fun setLocalVocalModel(model: LocalVocalModel) {
    context.safaaDataStore.edit { it[KEY_LOCAL_VOCAL_MODEL] = model.id }
  }

  suspend fun setMusicSuppressionStrength(strength: MusicSuppressionStrength) {
    context.safaaDataStore.edit { it[KEY_MUSIC_SUPPRESSION_STRENGTH] = strength.id }
  }

  suspend fun setAiVocalsByDefault(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_AI_VOCALS_BY_DEFAULT] = enabled }
  }

  suspend fun setDisableAutoDubbing(disabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_DISABLE_AUTO_DUBBING] = disabled }
  }

  suspend fun setDefaultVideoQualityHeight(height: Int) {
    val sanitized = if (height in setOf(0, 360, 480, 720)) height else 0
    context.safaaDataStore.edit { it[KEY_DEFAULT_VIDEO_QUALITY_HEIGHT] = sanitized }
  }

  suspend fun setPrefetchShortsEnabled(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_PREFETCH_SHORTS_ENABLED] = enabled }
  }

  suspend fun setDataSaverEnabled(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_DATA_SAVER_ENABLED] = enabled }
  }

  suspend fun setVisualShieldMode(mode: VisualShieldMode) {
    context.safaaDataStore.edit { it[KEY_VISUAL_SHIELD_MODE] = mode.id }
  }

  suspend fun setVisualShieldStrictness(strictness: VisualShieldStrictness) {
    context.safaaDataStore.edit { it[KEY_VISUAL_SHIELD_STRICTNESS] = strictness.id }
  }

  suspend fun setVisualShieldCoverStyle(style: VisualShieldCoverStyle) {
    context.safaaDataStore.edit { it[KEY_VISUAL_SHIELD_COVER_STYLE] = style.id }
  }

  suspend fun setModestyNsfwEnabled(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_MODESTY_NSFW_ENABLED] = enabled }
  }

  suspend fun setWhitelistAutoOriginalAudio(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_WHITELIST_AUTO_ORIGINAL_AUDIO] = enabled }
  }

  suspend fun addWhitelistedChannel(channelName: String) {
    val clean = channelName.trim()
    if (clean.isBlank()) return
    val targetKey = AppSettings.normalizeChannelKey(clean)
    context.safaaDataStore.edit { prefs ->
      val existing = prefs[KEY_WHITELISTED_CHANNELS] ?: emptySet()
      val updated = existing.filterNot { AppSettings.normalizeChannelKey(it) == targetKey }.toSet() + clean
      prefs[KEY_WHITELISTED_CHANNELS] = updated
    }
  }

  suspend fun removeWhitelistedChannel(channelName: String) {
    val targetKey = AppSettings.normalizeChannelKey(channelName)
    if (targetKey.isBlank()) return
    context.safaaDataStore.edit { prefs ->
      val existing = prefs[KEY_WHITELISTED_CHANNELS] ?: emptySet()
      prefs[KEY_WHITELISTED_CHANNELS] = existing
        .filterNot { AppSettings.normalizeChannelKey(it) == targetKey }
        .toSet()
    }
  }

  suspend fun toggleWhitelistedChannel(channelName: String): Boolean {
    val clean = channelName.trim()
    if (clean.isBlank()) return false
    val targetKey = AppSettings.normalizeChannelKey(clean)
    var addedNow = false
    context.safaaDataStore.edit { prefs ->
      val existing = prefs[KEY_WHITELISTED_CHANNELS] ?: emptySet()
      val alreadyExists = existing.any { AppSettings.normalizeChannelKey(it) == targetKey }
      prefs[KEY_WHITELISTED_CHANNELS] = if (alreadyExists) {
        addedNow = false
        existing.filterNot { AppSettings.normalizeChannelKey(it) == targetKey }.toSet()
      } else {
        addedNow = true
        existing + clean
      }
    }
    return addedNow
  }

  suspend fun setSponsorCategoryEnabled(category: SponsorCategory, enabled: Boolean) {
    val key = when (category) {
      SponsorCategory.SPONSOR -> KEY_SKIP_SPONSOR
      SponsorCategory.SELF_PROMO -> KEY_SKIP_SELF_PROMO
      SponsorCategory.INTERACTION -> KEY_SKIP_INTERACTION
    }
    context.safaaDataStore.edit { it[key] = enabled }
  }

  suspend fun setUserAgentMode(mode: WebViewUserAgentMode) {
    context.safaaDataStore.edit { it[KEY_USER_AGENT_MODE] = mode.id }
  }

  suspend fun setPassCookiesToExtractor(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_PASS_COOKIES_TO_EXTRACTOR] = enabled }
  }

  suspend fun setAutoUpdateEnabled(enabled: Boolean) {
    context.safaaDataStore.edit { it[KEY_AUTO_UPDATE_ENABLED] = enabled }
  }

  suspend fun setMandatoryUpdateEnforced(enforced: Boolean) {
    context.safaaDataStore.edit { it[KEY_MANDATORY_UPDATE_ENFORCED] = enforced }
  }

  suspend fun setCloudApiConfig(baseUrl: String, apiKey: String) {
    context.safaaDataStore.edit { prefs ->
      val cleanUrl = baseUrl.trim().trimEnd('/')
      val cleanKey = apiKey.trim()
      if (cleanUrl.isBlank()) {
        prefs.remove(KEY_CLOUD_API_BASE_URL)
      } else {
        prefs[KEY_CLOUD_API_BASE_URL] = cleanUrl
      }
      if (cleanKey.isBlank()) {
        prefs.remove(KEY_CLOUD_API_KEY)
      } else {
        prefs[KEY_CLOUD_API_KEY] = cleanKey
      }
    }
  }

  suspend fun resetCloudApiConfig() {
    context.safaaDataStore.edit { prefs ->
      prefs.remove(KEY_CLOUD_API_BASE_URL)
      prefs.remove(KEY_CLOUD_API_KEY)
    }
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
    private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
    private val KEY_AUDIO_SEPARATION_ENGINE = stringPreferencesKey("audio_separation_engine")
    private val KEY_LOCAL_VOCAL_MODEL = stringPreferencesKey("local_vocal_model")
    private val KEY_MUSIC_SUPPRESSION_STRENGTH = stringPreferencesKey("music_suppression_strength")
    private val KEY_AI_VOCALS_BY_DEFAULT = booleanPreferencesKey("ai_vocals_by_default")
    private val KEY_DISABLE_AUTO_DUBBING = booleanPreferencesKey("disable_auto_dubbing")
    private val KEY_DEFAULT_VIDEO_QUALITY_HEIGHT = intPreferencesKey("default_video_quality_height")
    private val KEY_PREFETCH_SHORTS_ENABLED = booleanPreferencesKey("prefetch_shorts_enabled")
    private val KEY_DATA_SAVER_ENABLED = booleanPreferencesKey("data_saver_enabled")
    private val KEY_VISUAL_SHIELD_MODE = stringPreferencesKey("visual_shield_mode")
    private val KEY_VISUAL_SHIELD_STRICTNESS = stringPreferencesKey("visual_shield_strictness")
    private val KEY_VISUAL_SHIELD_COVER_STYLE = stringPreferencesKey("visual_shield_cover_style")
    private val KEY_MODESTY_NSFW_ENABLED = booleanPreferencesKey("modesty_nsfw_enabled")
    private val KEY_WHITELISTED_CHANNELS = stringSetPreferencesKey("whitelisted_channels")
    private val KEY_WHITELIST_AUTO_ORIGINAL_AUDIO = booleanPreferencesKey("whitelist_auto_original_audio")
    private val KEY_SKIP_SPONSOR = booleanPreferencesKey("skip_sponsor")
    private val KEY_SKIP_SELF_PROMO = booleanPreferencesKey("skip_self_promo")
    private val KEY_SKIP_INTERACTION = booleanPreferencesKey("skip_interaction")
    private val KEY_USER_AGENT_MODE = stringPreferencesKey("webview_user_agent_mode")
    private val KEY_PASS_COOKIES_TO_EXTRACTOR = booleanPreferencesKey("pass_cookies_to_extractor")
    private val KEY_AUTO_UPDATE_ENABLED = booleanPreferencesKey("auto_update_enabled")
    private val KEY_MANDATORY_UPDATE_ENFORCED = booleanPreferencesKey("mandatory_update_enforced")
    private val KEY_CLOUD_API_BASE_URL = stringPreferencesKey("cloud_api_base_url")
    private val KEY_CLOUD_API_KEY = stringPreferencesKey("cloud_api_key")
    private val KEY_RECENT_SEARCHES = stringPreferencesKey("recent_searches")
    private const val RECENT_SEPARATOR = "\u001F"
  }
}
