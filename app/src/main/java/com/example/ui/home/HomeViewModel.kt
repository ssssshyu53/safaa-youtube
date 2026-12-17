package com.example.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.VideoSearchResult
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
  data class Success(val videos: List<VideoSearchResult>) : HomeFeedState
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

  private val _query = MutableStateFlow("")
  val query: StateFlow<String> = _query.asStateFlow()

  private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
  val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

  val recentSearches: StateFlow<List<String>> = settingsRepository.settingsFlow
    .map { it.recentSearches }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  private var feedJob: Job? = null
  private var searchJob: Job? = null

  init {
    loadHomeFeed()
  }

  fun selectCategory(chip: HomeCategoryChip) {
    if (_selectedCategoryId.value == chip.id && _homeFeedState.value is HomeFeedState.Success) return
    _selectedCategoryId.value = chip.id
    loadHomeFeed(chip.query)
  }

  fun refreshHomeFeed() {
    val activeChip = categories.firstOrNull { it.id == _selectedCategoryId.value }
    loadHomeFeed(activeChip?.query)
  }

  private fun loadHomeFeed(categoryQuery: String? = null) {
    feedJob?.cancel()
    feedJob = viewModelScope.launch {
      val cached = repository.getCachedHomeFeed(categoryQuery)
      if (cached.isNotEmpty()) {
        _homeFeedState.value = HomeFeedState.Success(cached)
      } else {
        _homeFeedState.value = HomeFeedState.Loading
      }
      try {
        val list = repository.fetchHomeFeed(categoryQuery)
        if (list.isNotEmpty()) {
          _homeFeedState.value = HomeFeedState.Success(list)
        } else if (cached.isEmpty()) {
          _homeFeedState.value = HomeFeedState.Error("تعذّر تحميل الفيديوهات المقترحة حالياً.")
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (err: Throwable) {
        if (cached.isEmpty()) {
          _homeFeedState.value = HomeFeedState.Error(
            err.localizedMessage?.takeIf { it.isNotBlank() }
              ?: "تعذّر الاتصال بيوتيوب. تحقق من الإنترنت وحاول مجدداً."
          )
        }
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
      } catch (ce: CancellationException) {
        throw ce
      } catch (err: Throwable) {
        _searchState.value = SearchUiState.Error(
          err.localizedMessage?.takeIf { it.isNotBlank() }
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
