package com.example.ui.channel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.ChannelDetails
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.vision.SafaaVisualShieldEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ChannelUiState {
  data object Loading : ChannelUiState
  data class Ready(val details: ChannelDetails) : ChannelUiState
  data class Error(val message: String) : ChannelUiState
}

class ChannelViewModel(
  private val channelUrl: String,
  private val initialChannelName: String,
  private val repository: NewPipeRepository,
  private val settingsRepository: SettingsRepository,
  val visualShieldEngine: SafaaVisualShieldEngine,
) : ViewModel() {

  private val _uiState = MutableStateFlow<ChannelUiState>(ChannelUiState.Loading)
  val uiState: StateFlow<ChannelUiState> = _uiState.asStateFlow()

  val settings = settingsRepository.settingsFlow.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000),
    initialValue = com.example.data.AppSettings(),
  )

  init {
    loadChannel()
  }

  fun loadChannel() {
    _uiState.value = ChannelUiState.Loading
    viewModelScope.launch {
      val result = repository.fetchChannelDetails(channelUrl, initialChannelName)
      result.fold(
        onSuccess = { details -> _uiState.value = ChannelUiState.Ready(details) },
        onFailure = { error ->
          if (error is CancellationException) throw error
          _uiState.value = ChannelUiState.Error(error.message ?: "تعذر تحميل بيانات القناة")
        },
      )
    }
  }

  fun toggleWhitelist(channelName: String) {
    if (channelName.isBlank()) return
    viewModelScope.launch {
      val current = settings.value
      if (current.isChannelWhitelisted(channelName)) {
        settingsRepository.removeWhitelistedChannel(channelName)
      } else {
        settingsRepository.addWhitelistedChannel(channelName)
      }
    }
  }

  class Factory(
    private val channelUrl: String,
    private val initialChannelName: String,
    private val repository: NewPipeRepository,
    private val settingsRepository: SettingsRepository,
    private val visualShieldEngine: SafaaVisualShieldEngine,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ChannelViewModel(
        channelUrl = channelUrl,
        initialChannelName = initialChannelName,
        repository = repository,
        settingsRepository = settingsRepository,
        visualShieldEngine = visualShieldEngine,
      ) as T
    }
  }
}
