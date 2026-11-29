package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioChunkPipeline
import com.example.audio.AudioDiskLruCache
import com.example.audio.MdxNetVocalSeparator
import com.example.audio.ModelConfig
import com.example.audio.SeparationQuality
import com.example.data.AppSettings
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

data class CacheDiagnostics(
  val usedBytes: Long = 0L,
  val maxBytes: Long = AudioDiskLruCache.DEFAULT_MAX_BYTES,
  val clearedMessage: String? = null,
)

class SettingsViewModel(
  private val settingsRepository: SettingsRepository,
  private val diskCache: AudioDiskLruCache,
  private val pipeline: AudioChunkPipeline,
  private val separator: MdxNetVocalSeparator,
) : ViewModel() {

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  val modelConfig: ModelConfig = separator.config
  val isModelBundled: Boolean = separator.isModelBundled

  private val _cacheDiagnostics = MutableStateFlow(CacheDiagnostics())
  val cacheDiagnostics: StateFlow<CacheDiagnostics> = _cacheDiagnostics.asStateFlow()

  init {
    refreshCacheSize()
  }

  fun refreshCacheSize() {
    viewModelScope.launch {
      val bytes = withContext(Dispatchers.IO) { diskCache.totalSizeBytes() }
      _cacheDiagnostics.value = _cacheDiagnostics.value.copy(usedBytes = bytes)
    }
  }

  fun setSponsorCategory(category: SponsorCategory, enabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setSponsorCategoryEnabled(category, enabled)
    }
  }

  fun setSeparationQuality(quality: SeparationQuality) {
    viewModelScope.launch {
      settingsRepository.setSeparationQuality(quality)
      pipeline.updateQuality(quality)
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

  fun clearDiskCache() {
    viewModelScope.launch {
      val freed = withContext(Dispatchers.IO) { diskCache.clear() }
      val mb = freed / (1024.0 * 1024.0)
      _cacheDiagnostics.value = CacheDiagnostics(
        usedBytes = 0L,
        maxBytes = AudioDiskLruCache.DEFAULT_MAX_BYTES,
        clearedMessage = if (freed > 0) {
          "تم تحرير %.1f ميجابايت من ذاكرة العزل المؤقتة".format(mb)
        } else {
          "ذاكرة العزل المؤقتة فارغة بالفعل"
        },
      )
    }
  }

  fun clearStatusMessage() {
    _cacheDiagnostics.value = _cacheDiagnostics.value.copy(clearedMessage = null)
  }

  class Factory(
    private val settingsRepository: SettingsRepository,
    private val diskCache: AudioDiskLruCache,
    private val pipeline: AudioChunkPipeline,
    private val separator: MdxNetVocalSeparator,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SettingsViewModel(settingsRepository, diskCache, pipeline, separator) as T
    }
  }
}
