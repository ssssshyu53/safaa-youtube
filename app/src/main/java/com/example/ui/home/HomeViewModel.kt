package com.example.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.NewPipeRepository
import com.example.data.SettingsRepository
import com.example.data.VideoSearchResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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

  private val _query = MutableStateFlow("")
  val query: StateFlow<String> = _query.asStateFlow()

  private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
  val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

  val recentSearches: StateFlow<List<String>> = settingsRepository.settingsFlow
    .map { it.recentSearches }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  private var searchJob: Job? = null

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
    onDirectVideoDetected: (String) -> Unit,
  ) {
    val trimmed = input.trim()
    if (trimmed.isBlank()) return
    _query.value = trimmed

    if (NewPipeRepository.isYouTubeUrlOrId(trimmed)) {
      onDirectVideoDetected(NewPipeRepository.normalizeYouTubeUrl(trimmed))
      return
    }

    searchJob?.cancel()
    searchJob = viewModelScope.launch {
      _searchState.value = SearchUiState.Loading
      settingsRepository.addRecentSearch(trimmed)
      runCatching {
        repository.searchVideos(trimmed)
      }.onSuccess { list ->
        if (list.isEmpty()) {
          _searchState.value = SearchUiState.Error("لم يتم العثور على نتائج مطابقة لـ \"$trimmed\"")
        } else {
          _searchState.value = SearchUiState.Success(query = trimmed, results = list)
        }
      }.onFailure { err ->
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
