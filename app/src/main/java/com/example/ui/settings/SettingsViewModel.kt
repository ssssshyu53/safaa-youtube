package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.CloudVocalRepository
import com.example.data.OkHttpDownloader
import com.example.data.SettingsRepository
import com.example.data.SponsorCategory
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
  val uploadCacheBytes: Long = 0L,
  val statusMessage: String? = null,
)

class SettingsViewModel(
  private val settingsRepository: SettingsRepository,
  private val cloudVocalRepository: CloudVocalRepository,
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
      val bytes = withContext(Dispatchers.IO) { cloudVocalRepository.uploadCacheSizeBytes() }
      _feedback.value = _feedback.value.copy(uploadCacheBytes = bytes)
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

  fun saveCloudApiConfig(baseUrl: String, apiKey: String) {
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
        statusMessage = "تم حفظ إعدادات خادم العزل السحابي بنجاح",
      )
    }
  }

  fun resetCloudApiConfig() {
    viewModelScope.launch {
      settingsRepository.resetCloudApiConfig()
      _feedback.value = _feedback.value.copy(
        statusMessage = "تمت استعادة الإعدادات الافتراضية للخادم السحابي",
      )
    }
  }

  fun clearUploadCache() {
    viewModelScope.launch {
      val freed = withContext(Dispatchers.IO) { cloudVocalRepository.clearUploadCache() }
      val mb = freed / (1024.0 * 1024.0)
      _feedback.value = SettingsFeedbackState(
        uploadCacheBytes = 0L,
        statusMessage = if (freed > 0) {
          "تم تحرير %.1f ميجابايت من ملفات الرفع المؤقتة".format(mb)
        } else {
          "ملفات الرفع المؤقتة فارغة بالفعل"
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
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SettingsViewModel(settingsRepository, cloudVocalRepository) as T
    }
  }
}
