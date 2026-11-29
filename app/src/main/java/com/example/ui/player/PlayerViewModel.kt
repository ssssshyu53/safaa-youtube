package com.example.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.SeparationTelemetry
import com.example.data.AppSettings
import com.example.data.ExtractedStreamBundle
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.data.VideoQualityOption
import com.example.player.AudioMode
import com.example.player.PlaybackController
import com.example.player.PlaybackUiSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface StreamLoadState {
  data object Loading : StreamLoadState
  data class Ready(val bundle: ExtractedStreamBundle) : StreamLoadState
  data class Error(val message: String) : StreamLoadState
}

class PlayerViewModel(
  private val videoUrl: String,
  private val newPipeRepository: NewPipeRepository,
  private val sponsorBlockManager: SponsorBlockManager,
  private val settingsRepository: SettingsRepository,
  val playbackController: PlaybackController,
) : ViewModel() {

  private val _loadState = MutableStateFlow<StreamLoadState>(StreamLoadState.Loading)
  val loadState: StateFlow<StreamLoadState> = _loadState.asStateFlow()

  val playbackSnapshot: StateFlow<PlaybackUiSnapshot> = playbackController.snapshot
  val separationTelemetry: StateFlow<SeparationTelemetry> = playbackController.telemetry

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  init {
    loadVideoIfNeeded()
    startProgressTicker()
  }

  private fun startProgressTicker() {
    viewModelScope.launch {
      while (isActive) {
        playbackController.pollPlaybackProgress()
        delay(250L)
      }
    }
  }

  fun retryLoad() {
    loadVideo(forceReload = true)
  }

  private fun loadVideoIfNeeded() {
    val existing = playbackController.snapshot.value.currentBundle
    val requestedId = NewPipeRepository.extractYouTubeVideoId(videoUrl)
    if (existing != null && requestedId != null && existing.videoId == requestedId) {
      _loadState.value = StreamLoadState.Ready(existing)
      return
    }
    loadVideo(forceReload = false)
  }

  private fun loadVideo(forceReload: Boolean) {
    viewModelScope.launch {
      _loadState.value = StreamLoadState.Loading
      val currentSettings = settingsRepository.settingsFlow.first()

      runCatching {
        newPipeRepository.extractStreamBundleResilient(videoUrl)
      }.onSuccess { bundle ->
        _loadState.value = StreamLoadState.Ready(bundle)
        playbackController.loadStreamBundle(
          bundle = bundle,
          qualityOption = bundle.selectedVideo,
          separationQuality = currentSettings.separationQuality,
          preserveAudioMode = forceReload && playbackController.snapshot.value.audioMode == AudioMode.AI_VOCALS,
        )

        // Fetch SponsorBlock skip segments asynchronously without delaying video start
        launch {
          val categories = currentSettings.enabledSponsorCategories()
          val segments = sponsorBlockManager.fetchSegments(bundle.videoId, categories)
          playbackController.applySponsorSegments(segments)
        }
      }.onFailure { err ->
        _loadState.value = StreamLoadState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "تعذّر استخراج روابط الفيديو. جرّب فيديو آخر أو أعد المحاولة."
        )
      }
    }
  }

  fun setAudioMode(mode: AudioMode) {
    playbackController.setAudioMode(mode)
  }

  fun selectVideoQuality(option: VideoQualityOption) {
    val quality = settings.value.separationQuality
    playbackController.selectVideoQuality(option, quality)
  }

  fun togglePlayPause() = playbackController.togglePlayPause()
  fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
  fun seekBy(deltaMs: Long) = playbackController.seekBy(deltaMs)
  fun undoSponsorSkip() = playbackController.undoLastSponsorSkip()
  fun dismissSponsorSkipBanner() = playbackController.dismissSponsorUndoBanner()

  class Factory(
    private val videoUrl: String,
    private val newPipeRepository: NewPipeRepository,
    private val sponsorBlockManager: SponsorBlockManager,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return PlayerViewModel(
        videoUrl = videoUrl,
        newPipeRepository = newPipeRepository,
        sponsorBlockManager = sponsorBlockManager,
        settingsRepository = settingsRepository,
        playbackController = playbackController,
      ) as T
    }
  }
}
