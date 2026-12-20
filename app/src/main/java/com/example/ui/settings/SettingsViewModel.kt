package com.example.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.MusiclessModelHolder
import com.example.data.AppSettings
import com.example.data.AppThemeMode
import com.example.data.AudioSeparationEngine
import com.example.data.CloudVocalRepository
import com.example.data.LocalVocalModel
import com.example.data.MusicSuppressionStrength
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorCategory
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.player.PlaybackController
import com.example.update.SafaaUpdateManager
import com.example.update.SafaaUpdateState
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.modesty.ModelStoreState
import com.example.vision.modesty.SafaaThumbnailsCensor
import com.example.web.WebViewUserAgentMode
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsFeedbackState(
  val totalCacheBytes: Long = 0L,
  val vocalModelsBytes: Long = 0L,
  val modestyModelsBytes: Long = 0L,
  val statusMessage: String? = null,
)

class SettingsViewModel(
  private val settingsRepository: SettingsRepository,
  private val cloudVocalRepository: CloudVocalRepository,
  private val playbackController: PlaybackController,
  private val visualShieldEngine: SafaaVisualShieldEngine,
  private val updateManager: SafaaUpdateManager? = null,
) : ViewModel() {

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  val musiclessModelState: StateFlow<ModelStoreState> = playbackController.musiclessModelState
  val mdxNetModelState: StateFlow<ModelStoreState> = playbackController.mdxNetModelState
  val modestyModelState: StateFlow<ModelStoreState> = playbackController.modestyModelState
  val updateState: StateFlow<SafaaUpdateState> =
    updateManager?.state ?: MutableStateFlow(SafaaUpdateState.Idle)

  private val _feedback = MutableStateFlow(SettingsFeedbackState())
  val feedback: StateFlow<SettingsFeedbackState> = _feedback.asStateFlow()

  val isDualAiVisualShieldReady: Boolean
    get() = visualShieldEngine.isDualAiModelReady

  init {
    refreshCacheSize()
  }

  fun refreshCacheSize() {
    viewModelScope.launch {
      val (cacheBytes, vocalBytes, modestyBytes) = withContext(Dispatchers.IO) {
        Triple(
          playbackController.mediaCacheSizeBytes() + cloudVocalRepository.uploadCacheSizeBytes(),
          playbackController.vocalModelsDiskBytes(),
          playbackController.modestyModelsDiskBytes(),
        )
      }
      _feedback.value = _feedback.value.copy(
        totalCacheBytes = cacheBytes,
        vocalModelsBytes = vocalBytes,
        modestyModelsBytes = modestyBytes,
      )
    }
  }

  fun setThemeMode(mode: AppThemeMode) {
    viewModelScope.launch {
      settingsRepository.setThemeMode(mode)
    }
  }

  fun setAudioSeparationEngine(engine: AudioSeparationEngine) {
    viewModelScope.launch {
      settingsRepository.setAudioSeparationEngine(engine)
      if (engine == AudioSeparationEngine.ON_DEVICE) {
        playbackController.retryOnDeviceVocalModels()
      }
    }
  }

  fun setLocalVocalModel(model: LocalVocalModel) {
    viewModelScope.launch {
      settingsRepository.setLocalVocalModel(model)
      if (settings.value.audioSeparationEngine == AudioSeparationEngine.ON_DEVICE) {
        playbackController.retryOnDeviceVocalModels()
      }
    }
  }

  fun setMusicSuppressionStrength(strength: MusicSuppressionStrength) {
    MusiclessModelHolder.setMusicWeight(strength.exponent)
    viewModelScope.launch {
      settingsRepository.setMusicSuppressionStrength(strength)
      _feedback.value = _feedback.value.copy(
        statusMessage = "تم تطبيق قوة العزل: ${strength.arabicLabel}",
      )
    }
  }

  fun setDisableAutoDubbing(disabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setDisableAutoDubbing(disabled)
    }
  }

  fun setAutoUpdateEnabled(enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setAutoUpdateEnabled(enabled)
    }
  }

  fun setMandatoryUpdateEnforced(enforced: Boolean) {
    viewModelScope.launch {
      settingsRepository.setMandatoryUpdateEnforced(enforced)
    }
  }

  fun checkForUpdatesNow() {
    val cur = settings.value
    updateManager?.checkForUpdates(
      autoDownload = true,
      mandatory = cur.mandatoryUpdateEnforced,
    )
  }

  fun onPrimaryUpdateAction(context: Context) {
    val manager = updateManager ?: return
    val cur = settings.value
    when (val st = updateState.value) {
      is SafaaUpdateState.ReadyToInstall -> {
        val launched = manager.launchApkInstaller(context, st.apkFile)
        if (!launched) {
          manager.openInstallPermissionSettings(context)
        }
      }
      is SafaaUpdateState.PermissionRequired -> {
        manager.openInstallPermissionSettings(context)
      }
      is SafaaUpdateState.Available -> {
        manager.startDownloadAndInstall(st.release, st.mandatory)
      }
      else -> {
        manager.checkForUpdates(
          autoDownload = true,
          mandatory = cur.mandatoryUpdateEnforced,
        )
      }
    }
  }

  fun retryMusiclessModelsDownload() {
    playbackController.retryOnDeviceVocalModels()
  }

  fun resetMusiclessModelsDownload() {
    playbackController.resetOnDeviceVocalModels()
    _feedback.value = _feedback.value.copy(statusMessage = "جاري إعادة تحميل ملفات عزل الموسيقى...")
    refreshCacheSize()
  }

  fun retryModestyModelsDownload() {
    playbackController.retryModestyModels()
  }

  fun resetModestyModelsDownload() {
    playbackController.resetModestyModels()
    _feedback.value = _feedback.value.copy(statusMessage = "جاري إعادة تحميل ملفات الحجب البصري...")
    refreshCacheSize()
  }

  fun setVisualShieldMode(mode: VisualShieldMode) {
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.setVisualShieldMode(mode)
    }
  }

  fun setVisualShieldStrictness(strictness: VisualShieldStrictness) {
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.setVisualShieldStrictness(strictness)
    }
  }

  fun setVisualShieldCoverStyle(style: VisualShieldCoverStyle) {
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.setVisualShieldCoverStyle(style)
    }
  }

  fun setModestyNsfwEnabled(enabled: Boolean) {
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.setModestyNsfwEnabled(enabled)
    }
  }

  fun setWhitelistAutoOriginalAudio(enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setWhitelistAutoOriginalAudio(enabled)
    }
  }

  fun addWhitelistedChannel(channelName: String) {
    val clean = channelName.trim()
    if (clean.isBlank()) return
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.addWhitelistedChannel(clean)
      _feedback.value = _feedback.value.copy(statusMessage = "تمت إضافة «$clean» إلى القنوات الموثوقة")
    }
  }

  fun removeWhitelistedChannel(channelName: String) {
    viewModelScope.launch {
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      settingsRepository.removeWhitelistedChannel(channelName)
      _feedback.value = _feedback.value.copy(statusMessage = "تمت إزالة «$channelName» من القائمة البيضاء")
    }
  }

  fun setAiVocalsByDefault(enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setAiVocalsByDefault(enabled)
    }
  }

  fun setDefaultVideoQualityHeight(height: Int) {
    viewModelScope.launch {
      settingsRepository.setDefaultVideoQualityHeight(height)
    }
  }

  fun setPrefetchShortsEnabled(enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setPrefetchShortsEnabled(enabled)
    }
  }

  fun setDataSaverEnabled(enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setDataSaverEnabled(enabled)
    }
  }

  fun setSponsorCategory(category: SponsorCategory, enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setSponsorCategoryEnabled(category, enabled)
    }
  }

  fun setUserAgentMode(mode: WebViewUserAgentMode) {
    viewModelScope.launch {
      settingsRepository.setUserAgentMode(mode)
    }
  }

  fun setPassCookiesToExtractor(enabled: Boolean) {
    OkHttpDownloader.getInstance().enableAccountCookies = enabled
    viewModelScope.launch {
      settingsRepository.setPassCookiesToExtractor(enabled)
    }
  }

  /** Hidden 7-tap developer override for server URL & API key. */
  fun saveDeveloperServerOverride(baseUrl: String, apiKey: String) {
    val cleanUrl = baseUrl.trim()
    if (cleanUrl.isNotBlank() && CloudVocalRepository.normalizeValidHttpsBaseUrl(cleanUrl) == null) {
      _feedback.value = _feedback.value.copy(
        statusMessage = "رابط الخادم غير صالح — يجب أن يبدأ بـ https://",
      )
      return
    }
    viewModelScope.launch {
      settingsRepository.setCloudApiConfig(cleanUrl, apiKey)
      _feedback.value = _feedback.value.copy(
        statusMessage = "تم حفظ إعدادات المطور بنجاح",
      )
    }
  }

  fun resetDeveloperServerOverride() {
    viewModelScope.launch {
      settingsRepository.resetCloudApiConfig()
      _feedback.value = _feedback.value.copy(
        statusMessage = "تمت استعادة الإعدادات الافتراضية المدمجة",
      )
    }
  }

  fun clearLocalCache() {
    viewModelScope.launch {
      val freed = withContext(Dispatchers.IO) {
        playbackController.clearMediaCache() + cloudVocalRepository.clearUploadCache()
      }
      visualShieldEngine.clearThumbnailCache()
      SafaaThumbnailsCensor.clearCache()
      val mb = freed / (1024.0 * 1024.0)
      val (remaining, vocalBytes, modestyBytes) = withContext(Dispatchers.IO) {
        Triple(
          playbackController.mediaCacheSizeBytes() + cloudVocalRepository.uploadCacheSizeBytes(),
          playbackController.vocalModelsDiskBytes(),
          playbackController.modestyModelsDiskBytes(),
        )
      }
      _feedback.value = SettingsFeedbackState(
        totalCacheBytes = remaining,
        vocalModelsBytes = vocalBytes,
        modestyModelsBytes = modestyBytes,
        statusMessage = if (freed > 0L) {
          "تم تحرير %.1f ميجابايت من الذاكرة المؤقتة".format(Locale.US, mb)
        } else {
          "الذاكرة المؤقتة فارغة بالفعل"
        },
      )
    }
  }

  fun clearStatusMessage() {
    _feedback.value = _feedback.value.copy(statusMessage = null)
  }

  class Factory(
    private val settingsRepository: SettingsRepository,
    private val cloudVocalRepository: CloudVocalRepository,
    private val playbackController: PlaybackController,
    private val visualShieldEngine: SafaaVisualShieldEngine,
    private val updateManager: SafaaUpdateManager? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SettingsViewModel(
        settingsRepository = settingsRepository,
        cloudVocalRepository = cloudVocalRepository,
        playbackController = playbackController,
        visualShieldEngine = visualShieldEngine,
        updateManager = updateManager,
      ) as T
    }
  }
}
