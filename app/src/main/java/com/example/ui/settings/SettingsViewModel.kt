package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.CloudVocalRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorCategory
import com.example.player.PlaybackController
import com.example.web.WebViewUserAgentMode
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
  val statusMessage: String? = null,
)

class SettingsViewModel(
  private val settingsRepository: SettingsRepository,
  private val cloudVocalRepository: CloudVocalRepository,
  private val playbackController: PlaybackController,
) : ViewModel() {

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  private val _feedback = MutableStateFlow(SettingsFeedbackState())
  val feedback: StateFlow<SettingsFeedbackState> = _feedback.asStateFlow()

  init {
    refreshCacheSize()
  }

  fun refreshCacheSize() {
    viewModelScope.launch {
      val bytes = withContext(Dispatchers.IO) {
        playbackController.mediaCacheSizeBytes() + cloudVocalRepository.uploadCacheSizeBytes()
      }
      _feedback.value = _feedback.value.copy(totalCacheBytes = bytes)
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
      val mb = freed / (1024.0 * 1024.0)
      val remaining = withContext(Dispatchers.IO) {
        playbackController.mediaCacheSizeBytes() + cloudVocalRepository.uploadCacheSizeBytes()
      }
      _feedback.value = SettingsFeedbackState(
        totalCacheBytes = remaining,
        statusMessage = if (freed > 0L) {
          "تم تحرير %.1f ميجابايت من الذاكرة المؤقتة".format(mb)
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
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SettingsViewModel(settingsRepository, cloudVocalRepository, playbackController) as T
    }
  }
}
