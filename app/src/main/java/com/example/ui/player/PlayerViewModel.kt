package com.example.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.CloudVocalState
import com.example.data.AudioTrackOption
import com.example.data.ExtractedStreamBundle
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.SponsorBlockManager
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.data.asCancellationException
import com.example.data.isCoroutineCancellation
import com.example.player.AudioMode
import com.example.player.OnDeviceVocalState
import com.example.player.PlaybackController
import com.example.player.PlaybackUiSnapshot
import com.example.vision.SafaaVisualShieldEngine
import com.example.vision.modesty.ModelStoreState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
  initialVideoUrl: String,
  private val newPipeRepository: NewPipeRepository,
  private val sponsorBlockManager: SponsorBlockManager,
  private val settingsRepository: SettingsRepository,
  val playbackController: PlaybackController,
  val visualShieldEngine: SafaaVisualShieldEngine,
) : ViewModel() {

  private var currentVideoUrl: String = initialVideoUrl

  private val _loadState = MutableStateFlow<StreamLoadState>(StreamLoadState.Loading)
  val loadState: StateFlow<StreamLoadState> = _loadState.asStateFlow()

  private val _relatedVideos = MutableStateFlow<List<VideoSearchResult>>(emptyList())
  val relatedVideos: StateFlow<List<VideoSearchResult>> = _relatedVideos.asStateFlow()

  val playbackSnapshot: StateFlow<PlaybackUiSnapshot> = playbackController.snapshot
  val cloudVocalState: StateFlow<CloudVocalState> = playbackController.cloudVocalState
  val onDeviceVocalState: StateFlow<OnDeviceVocalState> = playbackController.onDeviceVocalState
  val modestyModelState: StateFlow<ModelStoreState> = playbackController.modestyModelState

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  private var loadJob: Job? = null
  private var autoRecoveryAttemptsForVideo: Int = 0
  private var autoRecoveryVideoId: String? = null

  init {
    playbackController.onPlaybackSourceError = { videoId, httpStatus, _ ->
      if ((httpStatus == 403 || httpStatus == 410) &&
        playbackController.snapshot.value.currentBundle?.videoId == videoId &&
        !playbackController.snapshot.value.isShortsMode
      ) {
        val attempts = if (autoRecoveryVideoId == videoId) autoRecoveryAttemptsForVideo else 0
        if (attempts < 2) {
          autoRecoveryVideoId = videoId
          autoRecoveryAttemptsForVideo = attempts + 1
          newPipeRepository.invalidateCachedBundle(videoId)
          loadVideo(
            url = currentVideoUrl,
            forceReload = true,
            skipNewPipe = attempts >= 1,
          )
        }
      }
    }
    loadVideoIfNeeded(currentVideoUrl)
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

  fun openAnotherVideo(videoUrl: String) {
    autoRecoveryAttemptsForVideo = 0
    currentVideoUrl = videoUrl
    loadVideo(url = videoUrl, forceReload = false)
  }

  fun retryLoad() {
    autoRecoveryAttemptsForVideo = 0
    loadVideo(url = currentVideoUrl, forceReload = true)
  }

  private fun loadVideoIfNeeded(url: String) {
    val existing = playbackController.snapshot.value.currentBundle
    val requestedId = NewPipeRepository.extractYouTubeVideoId(url)
    if (existing != null && requestedId != null && existing.videoId == requestedId &&
      !playbackController.snapshot.value.isShortsMode &&
      playbackController.isReadyOrPreparing() &&
      playbackController.snapshot.value.playerErrorMessage == null
    ) {
      _loadState.value = StreamLoadState.Ready(existing)
      populateRelatedVideos(existing)
      return
    }
    loadVideo(url = url, forceReload = false)
  }

  private fun loadVideo(
    url: String,
    forceReload: Boolean,
    skipNewPipe: Boolean = false,
  ) {
    loadJob?.cancel()
    playbackController.resetForNewMedia()

    loadJob = viewModelScope.launch {
      _loadState.value = StreamLoadState.Loading
      val currentSettings = settingsRepository.settingsFlow.first()

      try {
        val bundle = newPipeRepository.extractStreamBundleResilient(
          urlOrId = url,
          skipNewPipe = skipNewPipe,
          forceFresh = forceReload,
        )
        _loadState.value = StreamLoadState.Ready(bundle)
        val isWhitelisted = currentSettings.isChannelWhitelisted(bundle.uploaderName)
        val defaultAudioMode = when {
          isWhitelisted && currentSettings.whitelistAutoOriginalAudio -> AudioMode.ORIGINAL
          currentSettings.aiVocalsByDefault -> AudioMode.AI_VOCALS
          else -> AudioMode.ORIGINAL
        }
        val preferredQuality = NewPipeRepository.selectVideoForPreferredHeight(
          options = bundle.videoOptions,
          preferredHeight = currentSettings.defaultVideoQualityHeight,
        )
        playbackController.loadStreamBundle(
          bundle = bundle,
          qualityOption = preferredQuality,
          preserveAudioMode = forceReload,
          defaultAudioMode = defaultAudioMode,
          isShortsMode = false,
        )

        populateRelatedVideos(bundle)

        // Fetch SponsorBlock skip segments asynchronously without delaying video start
        launch {
          val allSegments = sponsorBlockManager.fetchSegments(
            bundle.videoId,
            com.example.data.SponsorCategory.entries.toSet(),
          )
          val enabled = settingsRepository.settingsFlow.first().enabledSponsorCategories()
          playbackController.setFetchedSponsorSegments(allSegments, enabled)
        }
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        _loadState.value = StreamLoadState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() && !it.contains("Coroutine", ignoreCase = true) }
            ?: "تعذّر استخراج روابط الفيديو. جرّب فيديو آخر أو أعد المحاولة."
        )
      }
    }
  }

  private fun populateRelatedVideos(bundle: ExtractedStreamBundle) {
    if (bundle.relatedVideos.isNotEmpty()) {
      _relatedVideos.value = bundle.relatedVideos.filter { it.videoId != bundle.videoId }
      return
    }
    viewModelScope.launch {
      val query = bundle.uploaderName.ifBlank { bundle.title.take(36) }
      if (query.isBlank()) return@launch
      val fallback = runCatching { newPipeRepository.searchVideos(query) }
        .onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
        .getOrDefault(emptyList())
        .filter { it.videoId != bundle.videoId }
        .take(15)
      if (fallback.isNotEmpty()) {
        _relatedVideos.value = fallback
      }
    }
  }

  fun toggleWhitelistChannel(channelName: String) {
    if (channelName.isBlank()) return
    viewModelScope.launch {
      val nowWhitelisted = settingsRepository.toggleWhitelistedChannel(channelName)
      visualShieldEngine.clearThumbnailCache()
      com.example.vision.modesty.SafaaThumbnailsCensor.clearCache()
      if (nowWhitelisted && settings.value.whitelistAutoOriginalAudio) {
        playbackController.setAudioMode(AudioMode.ORIGINAL)
      }
    }
  }

  fun setAudioMode(mode: AudioMode) {
    playbackController.setAudioMode(mode)
  }

  fun retryCloudVocalSeparation() {
    playbackController.retryCloudVocalSeparation()
  }

  fun retryOnDeviceVocalModels() {
    playbackController.retryOnDeviceVocalModels()
  }

  fun confirmLargeFallbackUpload() {
    playbackController.confirmLargeFallbackUpload()
  }

  fun selectVideoQuality(option: VideoQualityOption) {
    playbackController.selectVideoQuality(option)
  }

  fun selectAudioTrack(track: AudioTrackOption) {
    playbackController.selectAudioTrack(track)
  }

  fun setDisableAutoDubbing(disabled: Boolean) {
    viewModelScope.launch {
      settingsRepository.setDisableAutoDubbing(disabled)
      val tracks = playbackController.snapshot.value.currentBundle?.audioTracks.orEmpty()
      val chosen = NewPipeRepository.selectPreferredAudioTrack(tracks, disabled)
      if (chosen != null) {
        playbackController.selectAudioTrack(chosen)
      }
    }
  }

  fun togglePlayPause() = playbackController.togglePlayPause()
  fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
  fun seekBy(deltaMs: Long) = playbackController.seekBy(deltaMs)
  fun undoSponsorSkip() = playbackController.undoLastSponsorSkip()
  fun dismissSponsorSkipBanner() = playbackController.dismissSponsorUndoBanner()

  override fun onCleared() {
    loadJob?.cancel()
    playbackController.onPlaybackSourceError = null
    super.onCleared()
  }

  class Factory(
    private val videoUrl: String,
    private val newPipeRepository: NewPipeRepository,
    private val sponsorBlockManager: SponsorBlockManager,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
    private val visualShieldEngine: SafaaVisualShieldEngine,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return PlayerViewModel(
        initialVideoUrl = videoUrl,
        newPipeRepository = newPipeRepository,
        sponsorBlockManager = sponsorBlockManager,
        settingsRepository = settingsRepository,
        playbackController = playbackController,
        visualShieldEngine = visualShieldEngine,
      ) as T
    }
  }
}
