package com.example.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.VideoSearchResult
import com.example.data.asCancellationException
import com.example.data.isCoroutineCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeCategoryChip(
  val id: String,
  val label: String,
  val query: String?, // null = YouTube Trending/Home feed
)

sealed interface HomeFeedState {
  data object Loading : HomeFeedState
  data class Success(
    val videos: List<VideoSearchResult>,
    val isPersonalized: Boolean = false,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
  ) : HomeFeedState
  data class SignInRequired(val message: String) : HomeFeedState
  data class Error(val message: String) : HomeFeedState
}

sealed interface SearchUiState {
  data object Idle : SearchUiState
  data object Loading : SearchUiState
  data class Success(val query: String, val results: List<VideoSearchResult>) : SearchUiState
  data class Error(val message: String) : SearchUiState
}

class HomeViewModel(
  private val repository: NewPipeRepository,
  private val settingsRepository: SettingsRepository,
) : ViewModel() {

  val categories: List<HomeCategoryChip> = listOf(
    HomeCategoryChip(id = "all", label = "الكل", query = null),
    HomeCategoryChip(id = "subscriptions", label = "الاشتراكات", query = null),
    HomeCategoryChip(id = "history", label = "السجل", query = null),
    HomeCategoryChip(id = "quran", label = "قرآن وتلاوات", query = "تلاوات خاشعة القرآن الكريم"),
    HomeCategoryChip(id = "podcast", label = "بودكاست", query = "بودكاست عربي ثمانية فنجان"),
    HomeCategoryChip(id = "tech", label = "تقنية", query = "مراجعة تقنية ذكاء اصطناعي"),
    HomeCategoryChip(id = "docs", label = "وثائقيات", query = "أفلام وثائقية عربية"),
    HomeCategoryChip(id = "lectures", label = "محاضرات", query = "دروس ومحاضرات نافعة"),
  )

  private val _selectedCategoryId = MutableStateFlow("all")
  val selectedCategoryId: StateFlow<String> = _selectedCategoryId.asStateFlow()

  private val _homeFeedState = MutableStateFlow<HomeFeedState>(HomeFeedState.Loading)
  val homeFeedState: StateFlow<HomeFeedState> = _homeFeedState.asStateFlow()

  private val _isRefreshing = MutableStateFlow(false)
  val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

  private val _query = MutableStateFlow("")
  val query: StateFlow<String> = _query.asStateFlow()

  private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
  val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

  val recentSearches: StateFlow<List<String>> = settingsRepository.settingsFlow
    .map { it.recentSearches }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  private var feedJob: Job? = null
  private var loadMoreJob: Job? = null
  private var searchJob: Job? = null

  init {
    loadHomeFeed(categories.first(), forceRefresh = false)
  }

  fun selectCategory(chip: HomeCategoryChip) {
    if (_selectedCategoryId.value == chip.id && _homeFeedState.value is HomeFeedState.Success) {
      refreshHomeFeed(forceRefresh = true)
      return
    }
    _selectedCategoryId.value = chip.id
    loadHomeFeed(chip, forceRefresh = false)
  }

  fun refreshHomeFeed(forceRefresh: Boolean = true) {
    val activeChip = categories.firstOrNull { it.id == _selectedCategoryId.value } ?: categories.first()
    loadHomeFeed(activeChip, forceRefresh = forceRefresh)
  }

  /** Called right after Google Sign-In completes in the embedded browser so personalized feeds load immediately. */
  fun onAuthCookiesUpdated() {
    repository.invalidateFeedStateForAuthChange()
    refreshHomeFeed(forceRefresh = true)
  }

  private fun loadHomeFeed(chip: HomeCategoryChip, forceRefresh: Boolean = false) {
    feedJob?.cancel()
    loadMoreJob?.cancel()
    feedJob = viewModelScope.launch {
      if (chip.id in setOf("subscriptions", "history") && !repository.isUserSignedIn()) {
        _isRefreshing.value = false
        _homeFeedState.value = HomeFeedState.SignInRequired(
          if (chip.id == "subscriptions") {
            "سجّل الدخول بحسابك في تبويب \"متصفح يوتيوب\" لعرض فيديوهات القنوات المشترك بها هنا."
          } else {
            "سجّل الدخول بحسابك في تبويب \"متصفح يوتيوب\" لعرض سجل مشاهداتك هنا."
          }
        )
        return@launch
      }

      val cached = if (!forceRefresh) {
        repository.getCachedHomeFeed(categoryQuery = chip.query, categoryId = chip.id)
      } else {
        emptyList()
      }
      if (cached.isNotEmpty()) {
        _homeFeedState.value = HomeFeedState.Success(
          videos = cached,
          isPersonalized = repository.isUserSignedIn() && chip.id in setOf("all", "subscriptions", "history"),
          hasMore = true,
        )
      } else if (!forceRefresh || _homeFeedState.value !is HomeFeedState.Success) {
        _homeFeedState.value = HomeFeedState.Loading
      }
      if (forceRefresh) {
        _isRefreshing.value = true
      }

      try {
        val page = repository.fetchHomeFeedPage(
          categoryId = chip.id,
          categoryQuery = chip.query,
          forceRefresh = forceRefresh,
          loadMore = false,
        )
        if (page.videos.isNotEmpty()) {
          _homeFeedState.value = HomeFeedState.Success(
            videos = page.videos,
            isPersonalized = page.isPersonalized,
            hasMore = page.hasMore,
          )
        } else if (chip.id in setOf("subscriptions", "history") && !repository.isUserSignedIn()) {
          _homeFeedState.value = HomeFeedState.SignInRequired(
            "سجّل الدخول بحسابك في يوتيوب لعرض هذا القسم."
          )
        } else if (cached.isEmpty()) {
          _homeFeedState.value = HomeFeedState.Error("تعذّر تحميل الفيديوهات المقترحة حالياً.")
        }
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        if (cached.isEmpty()) {
          _homeFeedState.value = HomeFeedState.Error(
            err.localizedMessage?.takeIf { it.isNotBlank() && !it.contains("Coroutine", ignoreCase = true) }
              ?: "تعذّر الاتصال بيوتيوب. تحقق من الإنترنت وحاول مجدداً."
          )
        }
      } finally {
        _isRefreshing.value = false
      }
    }
  }

  fun loadMoreHomeFeed() {
    val current = _homeFeedState.value as? HomeFeedState.Success ?: return
    if (current.isLoadingMore || !current.hasMore) return
    val activeChip = categories.firstOrNull { it.id == _selectedCategoryId.value } ?: categories.first()
    _homeFeedState.value = current.copy(isLoadingMore = true)
    loadMoreJob?.cancel()
    loadMoreJob = viewModelScope.launch {
      try {
        val existingIds = current.videos.map { it.videoId }.toSet()
        val page = repository.fetchHomeFeedPage(
          categoryId = activeChip.id,
          categoryQuery = activeChip.query,
          forceRefresh = false,
          loadMore = true,
          excludeIds = existingIds,
        )
        val latest = _homeFeedState.value as? HomeFeedState.Success ?: return@launch
        val merged = (latest.videos + page.videos).distinctBy { it.videoId }
        _homeFeedState.value = latest.copy(
          videos = merged,
          hasMore = page.hasMore && merged.size > latest.videos.size,
          isLoadingMore = false,
        )
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        val latest = _homeFeedState.value as? HomeFeedState.Success ?: return@launch
        _homeFeedState.value = latest.copy(isLoadingMore = false)
      }
    }
  }

  fun onQueryChange(value: String) {
    _query.value = value
    if (value.isBlank()) {
      _searchState.value = SearchUiState.Idle
    }
  }

  fun clearQuery() {
    searchJob?.cancel()
    _query.value = ""
    _searchState.value = SearchUiState.Idle
  }

  fun submitSearch(
    input: String = _query.value,
    onDirectVideoDetected: (url: String, isShorts: Boolean) -> Unit,
  ) {
    val trimmed = input.trim()
    if (trimmed.isBlank()) return
    _query.value = trimmed

    if (NewPipeRepository.isYouTubeUrlOrId(trimmed)) {
      val isShorts = NewPipeRepository.isShortsUrl(trimmed)
      val normalized = NewPipeRepository.normalizePreservingShorts(trimmed)
      onDirectVideoDetected(normalized, isShorts)
      return
    }

    searchJob?.cancel()
    searchJob = viewModelScope.launch {
      _searchState.value = SearchUiState.Loading
      settingsRepository.addRecentSearch(trimmed)
      try {
        val list = repository.searchVideos(trimmed)
        if (list.isEmpty()) {
          _searchState.value = SearchUiState.Error("لم يتم العثور على نتائج مطابقة لـ \"$trimmed\"")
        } else {
          _searchState.value = SearchUiState.Success(query = trimmed, results = list)
        }
      } catch (err: Throwable) {
        if (err.isCoroutineCancellation()) throw err.asCancellationException()
        _searchState.value = SearchUiState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() && !it.contains("Coroutine", ignoreCase = true) }
            ?: "تعذّر الاتصال بيوتيوب. تحقق من اتصال الإنترنت وحاول مجدداً."
        )
      }
    }
  }

  class Factory(
    private val repository: NewPipeRepository,
    private val settingsRepository: SettingsRepository,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return HomeViewModel(repository, settingsRepository) as T
    }
  }
}
