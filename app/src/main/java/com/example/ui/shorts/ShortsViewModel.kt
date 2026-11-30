package com.example.ui.shorts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.CloudVocalRepository
import com.example.data.CloudVocalState
import com.example.data.ExtractedStreamBundle
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.VideoQualityOption
import com.example.data.VideoSearchResult
import com.example.player.AudioMode
import com.example.player.PlaybackController
import com.example.player.PlaybackUiSnapshot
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

sealed interface ShortsItemLoadState {
  data object Loading : ShortsItemLoadState
  data class Ready(val bundle: ExtractedStreamBundle) : ShortsItemLoadState
  data class Error(val message: String) : ShortsItemLoadState
}

/**
 * Dedicated ViewModel for the Full-Screen 9:16 VerticalPager Shorts experience:
 * - Supports opening directly on a specific [initialVideoId] (from link/WebView/Home) followed by
 *   an infinitely paginated native YouTube Shorts feed.
 * - Cancels previous Short's extraction & Cloud AI coroutine job immediately upon vertical swipe.
 * - Debounces 1.2s after settling on `currentIndex` to trigger:
 *   1. `POST /prefetch` for `currentIndex + 1` and `currentIndex + 2` (deduplicated).
 *   2. Background `NewPipeRepository.prefetchStreamBundle(nextId)` for `< 1s` swipe-up start.
 */
class ShortsViewModel(
  private val initialVideoId: String?,
  private val newPipeRepository: NewPipeRepository,
  private val cloudVocalRepository: CloudVocalRepository,
  private val settingsRepository: SettingsRepository,
  val playbackController: PlaybackController,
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

  val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

  private var nextPageIndex = 0
  private var isPaginating = false
  private var activeLoadJob: Job? = null
  private var prefetchDebounceJob: Job? = null
  private var currentLoadedVideoId: String? = null

  init {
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

      runCatching {
        newPipeRepository.fetchShortsFeed(
          pageIndex = nextPageIndex++,
          excludeIds = seeded.map { it.videoId }.toSet(),
        )
      }.onSuccess { more ->
        val merged = (seeded + more).distinctBy { it.videoId }
        _feed.value = merged
        _isFeedLoading.value = false
        if (cleanSeedId.isNullOrBlank() && merged.isNotEmpty()) {
          onPageSettled(0, forceReload = true)
        } else if (merged.isEmpty()) {
          _feedError.value = "لم يتم العثور على مقاطع ريلز حالياً. يرجى إعادة المحاولة."
        } else if (cleanSeedId != null) {
          // Seed was already active at index 0; now that index 1 & 2 arrived, schedule prefetch
          scheduleDebouncedPrefetch(0)
        }
      }.onFailure { err ->
        _isFeedLoading.value = false
        if (seeded.isEmpty()) {
          _feedError.value = err.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "تعذّر تحميل مقاطع الريلز. تحقق من الاتصال وأعد المحاولة."
        }
      }
    }
  }

  /**
   * Called whenever the `VerticalPager` settles on [index].
   * Immediately cancels any prior Short's extraction/Cloud AI work, starts playback for the new
   * Short, triggers pagination if near the end, and schedules the 1.2s debounced prefetch.
   */
  fun onPageSettled(index: Int, forceReload: Boolean = false) {
    val list = _feed.value
    if (index !in list.indices) return
    _activeIndex.value = index

    val item = list[index]
    if (!forceReload && currentLoadedVideoId == item.videoId &&
      playbackController.snapshot.value.currentBundle?.videoId == item.videoId
    ) {
      scheduleDebouncedPrefetch(index)
      return
    }

    // Cancel prior Short's extraction & Cloud AI immediately
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.cancelPendingCloudJob()
    playbackController.pause()

    currentLoadedVideoId = item.videoId
    _activeItemState.value = ShortsItemLoadState.Loading

    activeLoadJob = viewModelScope.launch {
      val currentSettings = settingsRepository.settingsFlow.first()
      val defaultAudioMode = if (currentSettings.aiVocalsByDefault) {
        AudioMode.AI_VOCALS
      } else {
        AudioMode.ORIGINAL
      }

      runCatching {
        newPipeRepository.extractStreamBundleResilient(
          urlOrId = item.videoId,
          forceFresh = forceReload,
        )
      }.onSuccess { bundle ->
        // Enrich seeded item title/uploader/thumbnail once extracted
        updateFeedItemMetadata(bundle)
        _activeItemState.value = ShortsItemLoadState.Ready(bundle)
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
      }.onFailure { err ->
        _activeItemState.value = ShortsItemLoadState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "تعذّر تشغيل هذا المقطع. اسحب للأعلى للمقطع التالي أو أعد المحاولة."
        )
      }
    }

    // Paginate ahead when within 3 items of the end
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

      // 1. Server-side CPU Basic Prefetch for next 2 Shorts (fire-and-forget, deduplicated)
      if (currentSettings.prefetchShortsEnabled) {
        launch {
          cloudVocalRepository.prefetchVideos(
            videoIds = upcomingIds,
            baseUrl = currentSettings.cloudApiBaseUrl,
            apiKey = currentSettings.cloudApiKey,
          )
        }
      }

      // 2. Client-side H.264 NewPipe stream pre-extraction for nextId1 (< 1s swipe start!)
      if (!nextId1.isNullOrBlank()) {
        launch {
          newPipeRepository.prefetchStreamBundle(nextId1)
        }
      }
    }
  }

  private fun loadMoreShorts() {
    if (isPaginating) return
    isPaginating = true
    viewModelScope.launch {
      try {
        val existingIds = _feed.value.map { it.videoId }.toSet()
        val more = runCatching {
          newPipeRepository.fetchShortsFeed(
            pageIndex = nextPageIndex++,
            excludeIds = existingIds,
          )
        }.getOrDefault(emptyList())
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
    )
    if (updated != existing) {
      val copy = current.toMutableList()
      copy[idx] = updated
      _feed.value = copy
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

  fun selectVideoQuality(option: VideoQualityOption) {
    playbackController.selectVideoQuality(option)
  }

  fun togglePlayPause() {
    playbackController.togglePlayPause()
  }

  fun onLeaveShorts() {
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.cancelPendingCloudJob()
    playbackController.setLooping(false)
    playbackController.pause()
  }

  override fun onCleared() {
    activeLoadJob?.cancel()
    prefetchDebounceJob?.cancel()
    playbackController.cancelPendingCloudJob()
    playbackController.setLooping(false)
    super.onCleared()
  }

  companion object {
    const val SHORTS_PREFETCH_DEBOUNCE_MS = 1_200L
  }

  class Factory(
    private val initialVideoId: String?,
    private val newPipeRepository: NewPipeRepository,
    private val cloudVocalRepository: CloudVocalRepository,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ShortsViewModel(
        initialVideoId = initialVideoId,
        newPipeRepository = newPipeRepository,
        cloudVocalRepository = cloudVocalRepository,
        settingsRepository = settingsRepository,
        playbackController = playbackController,
      ) as T
    }
  }
}
