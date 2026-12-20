package com.example.ui.shorts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.AudioSeparationEngine
import com.example.data.CloudVocalRepository
import com.example.data.CloudVocalState
import com.example.data.ExtractedStreamBundle
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface ShortsItemLoadState {
  data object Loading : ShortsItemLoadState
  data class Ready(val bundle: ExtractedStreamBundle) : ShortsItemLoadState
  data class Error(val message: String) : ShortsItemLoadState
}

/**
 * V4 Dedicated ViewModel for the Full-Screen 9:16 VerticalPager Shorts experience:
 * - Zero audio/video overlap & anti-freeze: explicitly calls `playbackController.resetForNewMedia()`
 *   (`stop()` + `clearMediaItems()`) and cancels prior extraction/polling Jobs on every swipe.
 * - Debounces **1.0s** after settling on `currentIndex` to trigger a silent `POST /prefetch`
 *   for `[nextId1, nextId2]` plus background H.264 stream pre-extraction for `< 1s` swipe-up start.
 * - Honors Whitelisted Channels (skips cloud AI when `whitelistAutoOriginalAudio` is enabled).
 */
class ShortsViewModel(
  private val initialVideoId: String?,
  private val newPipeRepository: NewPipeRepository,
  private val cloudVocalRepository: CloudVocalRepository,
  private val settingsRepository: SettingsRepository,
  val playbackController: PlaybackController,
  val visualShieldEngine: SafaaVisualShieldEngine,
  private val isOnMeteredNetwork: () -> Boolean = { false },
) : ViewModel() {

  private val _feed = MutableStateFlow<List<VideoSearchResult>>(emptyList())
  val feed: StateFlow<List<VideoSearchResult>> = _feed.asStateFlow()

  private val _isFeedLoading = MutableStateFlow(true)
  val isFeedLoading: StateFlow<Boolean> = _isFeedLoading.asStateFlow()

  private val _feedError = MutableStateFlow<String?>(null)
  val feedError: StateFlow<String?> = _feedError.asStateFlow()

  private val _activeIndex = MutableStateFlow(0)
  val activeIndex: StateFlow<Int> = _activeIndex.asStateFlow()

  private val _activeItemState = MutableStateFlow<ShortsItemLoadState>(ShortsItemLoadState.Loading)
  val activeItemState: StateFlow<ShortsItemLoadState> = _activeItemState.asStateFlow()

  val playbackSnapshot: StateFlow<PlaybackUiSnapshot> = playbackController.snapshot
  val cloudVocalState: StateFlow<CloudVocalState> = playbackController.cloudVocalState
  val onDeviceVocalState: StateFlow<OnDeviceVocalState> = playbackController.onDeviceVocalState
  val modestyModelState: StateFlow<ModelStoreState> = playbackController.modestyModelState

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  private var nextPageIndex = 0
  private var isPaginating = false
  private var activeLoadJob: Job? = null
  private var prefetchDebounceJob: Job? = null
  private var currentLoadedVideoId: String? = null
  private var autoRecoveryVideoId: String? = null
  private var autoRecoveryAttempts: Int = 0

  init {
    playbackController.onPlaybackSourceError = { videoId, httpStatus, _ ->
      val idx = _activeIndex.value
      val activeItem = _feed.value.getOrNull(idx)
      if ((httpStatus == 403 || httpStatus == 410) &&
        activeItem?.videoId == videoId &&
        playbackController.snapshot.value.isShortsMode
      ) {
        val attempts = if (autoRecoveryVideoId == videoId) autoRecoveryAttempts else 0
        if (attempts < 2) {
          autoRecoveryVideoId = videoId
          autoRecoveryAttempts = attempts + 1
          newPipeRepository.invalidateCachedBundle(videoId)
          onPageSettled(idx, forceReload = true, skipNewPipe = attempts >= 1)
        }
      }
    }
    bootstrapFeed()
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

  fun bootstrapFeed() {
    viewModelScope.launch {
      _isFeedLoading.value = true
      _feedError.value = null
      nextPageIndex = 0

      val seeded = mutableListOf<VideoSearchResult>()
      val cleanSeedId = initialVideoId?.let { NewPipeRepository.extractYouTubeVideoId(it) }
      if (!cleanSeedId.isNullOrBlank()) {
        seeded.add(
          VideoSearchResult(
            videoId = cleanSeedId,
            url = "https://www.youtube.com/shorts/$cleanSeedId",
            title = "جاري تحميل المقطع...",
            uploaderName = "",
            thumbnailUrl = "https://i.ytimg.com/vi/$cleanSeedId/hqdefault.jpg",
            durationSeconds = 0L,
            viewCount = 0L,
            isShort = true,
          )
        )
        _feed.value = seeded.toList()
        _isFeedLoading.value = false
        onPageSettled(0, forceReload = true)
      }

      try {
        val more = newPipeRepository.fetchShortsFeed(
          pageIndex = nextPageIndex++,
          excludeIds = seeded.map { it.videoId }.toSet(),
          seedVideoId = cleanSeedId,
          forceRefresh = true,
        )
        val merged = (seeded + more).distinctBy { it.videoId }
        _feed.value = merged
        _isFeedLoading.value = false
        if (cleanSeedId.isNullOrBlank() && merged.isNotEmpty()) {
          onPageSettled(0, forceReload = true)
        } else if (merged.isEmpty()) {
          _feedError.value = "لم يتم العثور على مقاطع ريلز حالياً. يرجى إعادة المحاولة."
        } else if (cleanSeedId != null) {
          scheduleDebouncedPrefetch(0)
        }
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        _isFeedLoading.value = false
        if (seeded.isEmpty()) {
          _feedError.value = err.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "تعذّر تحميل مقاطع الريلز. تحقق من الاتصال وأعد المحاولة."
        }
      }
    }
  }

  fun onPageSettled(
    index: Int,
    forceReload: Boolean = false,
    skipNewPipe: Boolean = false,
  ) {
    val list = _feed.value
    if (index !in list.indices) return
    _activeIndex.value = index

    val item = list[index]
    if (!forceReload && currentLoadedVideoId == item.videoId &&
      playbackController.snapshot.value.currentBundle?.videoId == item.videoId &&
      playbackController.isReadyOrPreparing()
    ) {
      scheduleDebouncedPrefetch(index)
      return
    }

    // Cancel prior Short's extraction/polling & immediately stop+clear ExoPlayer to prevent overlap/freeze
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.resetForNewMedia()

    currentLoadedVideoId = item.videoId
    _activeItemState.value = ShortsItemLoadState.Loading

    activeLoadJob = viewModelScope.launch {
      val currentSettings = settingsRepository.settingsFlow.first()

      try {
        val bundle = newPipeRepository.extractStreamBundleResilient(
          urlOrId = item.videoId,
          skipNewPipe = skipNewPipe,
          forceFresh = forceReload,
        )
        updateFeedItemMetadata(bundle)
        _activeItemState.value = ShortsItemLoadState.Ready(bundle)

        val isWhitelisted = currentSettings.isChannelWhitelisted(bundle.uploaderName)
        val defaultAudioMode = when {
          isWhitelisted && currentSettings.whitelistAutoOriginalAudio -> AudioMode.ORIGINAL
          currentSettings.aiVocalsByDefault -> AudioMode.AI_VOCALS
          else -> AudioMode.ORIGINAL
        }
        val chosenQuality = NewPipeRepository.selectVideoForPreferredHeight(
          options = bundle.videoOptions,
          preferredHeight = currentSettings.defaultVideoQualityHeight,
        )
        playbackController.loadStreamBundle(
          bundle = bundle,
          qualityOption = chosenQuality,
          startPositionMs = 0L,
          preserveAudioMode = false,
          defaultAudioMode = defaultAudioMode,
          isShortsMode = true,
        )
        scheduleDebouncedPrefetch(index)
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        _activeItemState.value = ShortsItemLoadState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() && !it.contains("Coroutine", ignoreCase = true) }
            ?: "تعذّر تشغيل هذا المقطع. اسحب للأعلى للمقطع التالي أو أعد المحاولة."
        )
      }
    }

    if (index >= list.size - 3) {
      loadMoreShorts()
    }
  }

  private fun scheduleDebouncedPrefetch(settledIndex: Int) {
    prefetchDebounceJob?.cancel()
    prefetchDebounceJob = viewModelScope.launch {
      delay(SHORTS_PREFETCH_DEBOUNCE_MS)
      val list = _feed.value
      val nextId1 = list.getOrNull(settledIndex + 1)?.videoId
      val nextId2 = list.getOrNull(settledIndex + 2)?.videoId
      val upcomingIds = listOfNotNull(nextId1, nextId2)
      if (upcomingIds.isEmpty()) return@launch

      val currentSettings = settingsRepository.settingsFlow.first()
      if (!currentSettings.prefetchShortsEnabled) return@launch

      // Respect Data Saver ("توفير الباقة"): skip background prefetch completely on metered cellular data
      if (CloudVocalRepository.shouldSkipPrefetchForDataSaver(
          dataSaverEnabled = currentSettings.dataSaverEnabled,
          isMeteredNetwork = isOnMeteredNetwork(),
        )
      ) {
        return@launch
      }

      // Sequentially pre-extract H.264 stream (for <1s swipe start) and, in Cloud HLS mode only,
      // upload tiny Opus audio via POST /prefetch for the next 1-2 Shorts.
      for (nextId in upcomingIds) {
        currentCoroutineContext().ensureActive()
        val bundle = newPipeRepository.prefetchAndReturnStreamBundle(nextId) ?: continue
        currentCoroutineContext().ensureActive()
        if (currentSettings.audioSeparationEngine == AudioSeparationEngine.CLOUD_HLS) {
          cloudVocalRepository.prefetchVideoWithClientAudio(
            bundle = bundle,
            baseUrl = currentSettings.cloudApiBaseUrl,
            apiKey = currentSettings.cloudApiKey,
          )
        }
      }
    }
  }

  fun refreshFeed() {
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.resetForNewMedia()
    currentLoadedVideoId = null
    _activeIndex.value = 0
    bootstrapFeed()
  }

  private fun loadMoreShorts() {
    if (isPaginating) return
    isPaginating = true
    viewModelScope.launch {
      try {
        val existingIds = _feed.value.map { it.videoId }.toSet()
        val lastId = _feed.value.lastOrNull()?.videoId
        val more = runCatching {
          newPipeRepository.fetchShortsFeed(
            pageIndex = nextPageIndex++,
            excludeIds = existingIds,
            seedVideoId = lastId,
          )
        }.onFailure { if (it.isCoroutineCancellation()) throw it.asCancellationException() }
          .getOrDefault(emptyList())
        if (more.isNotEmpty()) {
          _feed.value = (_feed.value + more).distinctBy { it.videoId }
        }
      } finally {
        isPaginating = false
      }
    }
  }

  private fun updateFeedItemMetadata(bundle: ExtractedStreamBundle) {
    val current = _feed.value
    val idx = current.indexOfFirst { it.videoId == bundle.videoId }
    if (idx < 0) return
    val existing = current[idx]
    val updated = existing.copy(
      title = bundle.title.ifBlank { existing.title },
      uploaderName = bundle.uploaderName.ifBlank { existing.uploaderName },
      thumbnailUrl = bundle.thumbnailUrl.ifBlank { existing.thumbnailUrl },
      channelUrl = bundle.channelUrl.ifBlank { existing.channelUrl },
      channelAvatarUrl = bundle.channelAvatarUrl.ifBlank { existing.channelAvatarUrl },
    )
    if (updated != existing) {
      val copy = current.toMutableList()
      copy[idx] = updated
      _feed.value = copy
    }
  }

  fun toggleWhitelistChannel(channelName: String) {
    if (channelName.isBlank()) return
    viewModelScope.launch {
      val nowWhitelisted = settingsRepository.toggleWhitelistedChannel(channelName)
      if (nowWhitelisted && settings.value.whitelistAutoOriginalAudio) {
        playbackController.setAudioMode(AudioMode.ORIGINAL)
      }
    }
  }

  fun retryCurrentShort() {
    onPageSettled(_activeIndex.value, forceReload = true)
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

  fun togglePlayPause() {
    playbackController.togglePlayPause()
  }

  fun onLeaveShorts() {
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    currentLoadedVideoId = null
    playbackController.resetForNewMedia()
    playbackController.setLooping(false)
  }

  override fun onCleared() {
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.onPlaybackSourceError = null
    playbackController.cancelPendingCloudJob()
    playbackController.setLooping(false)
    super.onCleared()
  }

  companion object {
    const val SHORTS_PREFETCH_DEBOUNCE_MS = 1_000L
  }

  class Factory(
    private val initialVideoId: String?,
    private val newPipeRepository: NewPipeRepository,
    private val cloudVocalRepository: CloudVocalRepository,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
    private val visualShieldEngine: SafaaVisualShieldEngine,
    private val isOnMeteredNetwork: () -> Boolean = { false },
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ShortsViewModel(
        initialVideoId = initialVideoId,
        newPipeRepository = newPipeRepository,
        cloudVocalRepository = cloudVocalRepository,
        settingsRepository = settingsRepository,
        playbackController = playbackController,
        visualShieldEngine = visualShieldEngine,
        isOnMeteredNetwork = isOnMeteredNetwork,
      ) as T
    }
  }
}
