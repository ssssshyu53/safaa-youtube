package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.AppSettings
import com.example.data.NewPipeRepository
import com.example.data.VideoSearchResult
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.components.rememberSafaaWindowLayout
import com.example.vision.SafaaVisualShieldEngine
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
  viewModel: HomeViewModel,
  visualShieldEngine: SafaaVisualShieldEngine,
  settings: AppSettings,
  isDarkTheme: Boolean = true,
  activeDownloadsCount: Int = 0,
  totalDownloadsCount: Int = 0,
  onToggleTheme: (() -> Unit)? = null,
  onOpenDownloads: (() -> Unit)? = null,
  onOpenVideo: (videoUrl: String) -> Unit,
  onOpenShorts: (videoId: String) -> Unit,
  onOpenChannel: (channelUrl: String, channelName: String) -> Unit = { _, _ -> },
  onOpenWebSignIn: (() -> Unit)? = null,
  onShowToast: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val query by viewModel.query.collectAsStateWithLifecycle()
  val searchState by viewModel.searchState.collectAsStateWithLifecycle()
  val homeFeedState by viewModel.homeFeedState.collectAsStateWithLifecycle()
  val selectedCategoryId by viewModel.selectedCategoryId.collectAsStateWithLifecycle()
  val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
  val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()

  val clipboardManager = LocalClipboardManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val invalidClipboardText = stringResource(R.string.quick_paste_invalid)
  val windowLayout = rememberSafaaWindowLayout()
  val colors = MaterialTheme.colorScheme

  var isSearchExpanded by rememberSaveable { mutableStateOf(false) }

  fun dispatchResultClick(video: VideoSearchResult) {
    if (video.isShort || NewPipeRepository.isShortsUrl(video.url)) {
      onOpenShorts(video.videoId)
    } else {
      onOpenVideo(NewPipeRepository.normalizeYouTubeUrl(video.url))
    }
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(colors.background)
      .statusBarsPadding()
      .testTag("home_screen_root"),
  ) {
    // 1. Official YouTube Top App Bar (Logo + Paste Link + Theme Quick-Toggle + Search)
    if (isSearchExpanded) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            isSearchExpanded = false
            viewModel.clearQuery()
            keyboardController?.hide()
          },
          modifier = Modifier
            .size(48.dp)
            .testTag("home_close_search_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.back_content_desc),
            tint = colors.onBackground,
          )
        }
        OutlinedTextField(
          value = query,
          onValueChange = viewModel::onQueryChange,
          placeholder = {
            Text(
              text = stringResource(R.string.search_placeholder),
              color = colors.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          },
          singleLine = true,
          shape = RoundedCornerShape(999.dp),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
            focusedContainerColor = colors.surfaceVariant,
            unfocusedContainerColor = colors.surfaceVariant,
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
            cursorColor = colors.primary,
          ),
          trailingIcon = {
            if (query.isNotEmpty()) {
              IconButton(
                onClick = { viewModel.clearQuery() },
                modifier = Modifier.testTag("clear_search_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.Close,
                  contentDescription = stringResource(R.string.clear_search_desc),
                  tint = colors.onSurfaceVariant,
                )
              }
            }
          },
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          keyboardActions = KeyboardActions(
            onSearch = {
              keyboardController?.hide()
              viewModel.submitSearch { url, isShorts ->
                if (isShorts) {
                  NewPipeRepository.extractYouTubeVideoId(url)?.let(onOpenShorts)
                } else {
                  onOpenVideo(url)
                }
              }
            }
          ),
          modifier = Modifier
            .weight(1f)
            .testTag("search_input_field"),
        )
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
          onClick = {
            keyboardController?.hide()
            viewModel.submitSearch { url, isShorts ->
              if (isShorts) {
                NewPipeRepository.extractYouTubeVideoId(url)?.let(onOpenShorts)
              } else {
                onOpenVideo(url)
              }
            }
          },
          modifier = Modifier
            .size(48.dp)
            .testTag("search_submit_button"),
        ) {
          Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = stringResource(R.string.search_action),
            tint = colors.primary,
          )
        }
      }
    } else {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = if (windowLayout.isSmallPhone) 10.dp else 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        // Safaa Brand Identity
        Row(verticalAlignment = Alignment.CenterVertically) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = colors.primary,
            modifier = Modifier.size(32.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(20.dp),
              )
            }
          }
          Spacer(modifier = Modifier.width(10.dp))
          Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            color = colors.onBackground,
          )
          Spacer(modifier = Modifier.width(6.dp))
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = colors.primary.copy(alpha = 0.16f),
          ) {
            Text(
              text = "AI",
              color = colors.primary,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }

        // Right actions: Paste Link + Theme Quick Toggle + Search
        Row(verticalAlignment = Alignment.CenterVertically) {
          Surface(
            onClick = {
              val clipText = clipboardManager.getText()?.text?.trim().orEmpty()
              if (clipText.isNotBlank() && NewPipeRepository.isYouTubeUrlOrId(clipText)) {
                if (NewPipeRepository.isShortsUrl(clipText)) {
                  NewPipeRepository.extractYouTubeVideoId(clipText)?.let(onOpenShorts)
                } else {
                  onOpenVideo(NewPipeRepository.normalizeYouTubeUrl(clipText))
                }
              } else {
                onShowToast(invalidClipboardText)
              }
            },
            shape = RoundedCornerShape(999.dp),
            color = colors.surfaceVariant,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier.testTag("paste_link_button"),
          ) {
            Row(
              modifier = Modifier.padding(
                horizontal = if (windowLayout.isSmallPhone) 10.dp else 12.dp,
                vertical = 8.dp,
              ),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.ContentPaste,
                contentDescription = stringResource(R.string.paste_link_action),
                tint = colors.primary,
                modifier = Modifier.size(16.dp),
              )
              if (!windowLayout.isSmallPhone) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = stringResource(R.string.paste_link_action),
                  color = colors.onSurface,
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                )
              }
            }
          }

          if (onOpenDownloads != null) {
            val badgeCount = if (activeDownloadsCount > 0) activeDownloadsCount else totalDownloadsCount
            Box {
              IconButton(
                onClick = onOpenDownloads,
                modifier = Modifier
                  .size(44.dp)
                  .testTag("home_downloads_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.Download,
                  contentDescription = "التحميلات",
                  tint = if (activeDownloadsCount > 0) colors.primary else if (totalDownloadsCount > 0) colors.onBackground else colors.onSurfaceVariant,
                  modifier = Modifier.size(20.dp),
                )
              }
              if (badgeCount > 0) {
                Surface(
                  color = if (activeDownloadsCount > 0) colors.primary else colors.secondaryContainer,
                  shape = CircleShape,
                  modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(16.dp),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Text(
                      text = badgeCount.coerceAtMost(9).toString(),
                      color = if (activeDownloadsCount > 0) colors.onPrimary else colors.onSecondaryContainer,
                      fontSize = 9.sp,
                      fontWeight = FontWeight.Bold,
                    )
                  }
                }
              }
            }
          }

          if (onToggleTheme != null) {
            IconButton(
              onClick = onToggleTheme,
              modifier = Modifier
                .size(44.dp)
                .testTag("home_theme_toggle_button"),
            ) {
              Icon(
                imageVector = if (isDarkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                contentDescription = if (isDarkTheme) "الوضع النهاري" else "الوضع الليلي",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
              )
            }
          }

          IconButton(
            onClick = { isSearchExpanded = true },
            modifier = Modifier
              .size(44.dp)
              .testTag("home_open_search_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Search,
              contentDescription = stringResource(R.string.search_action),
              tint = colors.onBackground,
            )
          }
        }
      }
    }

    HorizontalDivider(color = colors.outline.copy(alpha = 0.65f))

    // 2. Active Search State vs Native YouTube Home Feed
    if (isSearchExpanded && searchState !is SearchUiState.Idle) {
      when (val s = searchState) {
        SearchUiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = colors.primary)
          }
        }

        is SearchUiState.Error -> {
          EmptyErrorState(
            message = s.message,
            onRetry = {
              viewModel.submitSearch { url, isShorts ->
                if (isShorts) {
                  NewPipeRepository.extractYouTubeVideoId(url)?.let(onOpenShorts)
                } else {
                  onOpenVideo(url)
                }
              }
            },
          )
        }

        is SearchUiState.Success -> {
          if (windowLayout.feedColumns >= 2) {
            LazyVerticalGrid(
              columns = GridCells.Fixed(windowLayout.feedColumns),
              modifier = Modifier
                .fillMaxSize()
                .testTag("search_results_list"),
              contentPadding = PaddingValues(12.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              gridItems(s.results, key = { it.videoId }) { item ->
                YouTubeFeedVideoCard(
                  video = item,
                  visualShieldEngine = visualShieldEngine,
                  visualShieldMode = settings.visualShieldMode,
                  visualShieldStrictness = settings.visualShieldStrictness,
                  coverStyle = settings.visualShieldCoverStyle,
                  nsfwEnabled = settings.modestyNsfwEnabled,
                  channelWhitelisted = settings.isChannelWhitelisted(item.uploaderName),
                  onOpenChannel = onOpenChannel,
                  onClick = { dispatchResultClick(item) },
                )
              }
            }
          } else {
            LazyColumn(
              modifier = Modifier
                .fillMaxSize()
                .testTag("search_results_list"),
              contentPadding = PaddingValues(bottom = 16.dp),
            ) {
              items(s.results, key = { it.videoId }) { item ->
                YouTubeFeedVideoCard(
                  video = item,
                  visualShieldEngine = visualShieldEngine,
                  visualShieldMode = settings.visualShieldMode,
                  visualShieldStrictness = settings.visualShieldStrictness,
                  coverStyle = settings.visualShieldCoverStyle,
                  nsfwEnabled = settings.modestyNsfwEnabled,
                  channelWhitelisted = settings.isChannelWhitelisted(item.uploaderName),
                  onOpenChannel = onOpenChannel,
                  onClick = { dispatchResultClick(item) },
                )
              }
            }
          }
        }

        SearchUiState.Idle -> Unit
      }
    } else if (isSearchExpanded && recentSearches.isNotEmpty() && query.isBlank()) {
      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
      ) {
        items(recentSearches) { recent ->
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable {
                keyboardController?.hide()
                viewModel.submitSearch(recent) { url, isShorts ->
                  if (isShorts) {
                    NewPipeRepository.extractYouTubeVideoId(url)?.let(onOpenShorts)
                  } else {
                    onOpenVideo(url)
                  }
                }
              }
              .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.History,
              contentDescription = null,
              tint = colors.onSurfaceVariant,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
              text = recent,
              color = colors.onBackground,
              style = MaterialTheme.typography.bodyLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    } else {
      // Category Chips Row
      LazyRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 10.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(viewModel.categories, key = { it.id }) { chip ->
          val selected = chip.id == selectedCategoryId
          Surface(
            onClick = { viewModel.selectCategory(chip) },
            shape = RoundedCornerShape(10.dp),
            color = if (selected) colors.onBackground else colors.surfaceVariant,
            modifier = Modifier.testTag("category_chip_${chip.id}"),
          ) {
            Text(
              text = chip.label,
              color = if (selected) colors.background else colors.onSurface,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
          }
        }
      }

      // Main 16:9 YouTube Home Feed with Pull-to-Refresh & Endless Pagination
      PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = { viewModel.refreshHomeFeed(forceRefresh = true) },
        modifier = Modifier.fillMaxSize(),
      ) {
        when (val feed = homeFeedState) {
          HomeFeedState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = colors.primary)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                  text = "جاري تحميل الفيديوهات...",
                  color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.bodyMedium,
                )
              }
            }
          }

          is HomeFeedState.SignInRequired -> {
            Column(
              modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Surface(
                shape = CircleShape,
                color = colors.primary.copy(alpha = 0.14f),
                modifier = Modifier.size(64.dp),
              ) {
                Box(contentAlignment = Alignment.Center) {
                  Icon(
                    imageVector = Icons.Filled.History,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(30.dp),
                  )
                }
              }
              Spacer(modifier = Modifier.height(14.dp))
              Text(
                text = feed.message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onBackground,
                textAlign = TextAlign.Center,
              )
              if (onOpenWebSignIn != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                  onClick = onOpenWebSignIn,
                  colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                  ),
                ) {
                  Text("فتح متصفح يوتيوب لتسجيل الدخول", fontWeight = FontWeight.Bold)
                }
              }
            }
          }

          is HomeFeedState.Error -> {
            EmptyErrorState(
              message = feed.message,
              onRetry = { viewModel.refreshHomeFeed(forceRefresh = true) },
            )
          }

          is HomeFeedState.Success -> {
            if (windowLayout.feedColumns >= 2) {
              val gridState = rememberLazyGridState()
              LaunchedEffect(gridState, feed.videos.size, feed.hasMore, feed.isLoadingMore) {
                snapshotFlow {
                  val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                  lastVisible >= (feed.videos.size - 4).coerceAtLeast(0)
                }
                  .distinctUntilChanged()
                  .collect { nearEnd ->
                    if (nearEnd && feed.hasMore && !feed.isLoadingMore) {
                      viewModel.loadMoreHomeFeed()
                    }
                  }
              }

              LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(windowLayout.feedColumns),
                modifier = Modifier
                  .fillMaxSize()
                  .testTag("home_feed_list"),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                if (feed.isPersonalized) {
                  item(key = "personalized_badge", span = { GridItemSpan(windowLayout.feedColumns) }) {
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                      ) {
                        Text(
                          text = "مخصّص لحسابك في يوتيوب ✓",
                          style = MaterialTheme.typography.labelMedium,
                          color = colors.primary,
                          fontWeight = FontWeight.Bold,
                          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                      }
                      IconButton(
                        onClick = { viewModel.refreshHomeFeed(forceRefresh = true) },
                        modifier = Modifier.size(34.dp),
                      ) {
                        Icon(
                          imageVector = Icons.Filled.Refresh,
                          contentDescription = "تحديث المقترحات",
                          tint = colors.primary,
                          modifier = Modifier.size(18.dp),
                        )
                      }
                    }
                  }
                }

                gridItems(feed.videos, key = { it.videoId }) { video ->
                  YouTubeFeedVideoCard(
                    video = video,
                    visualShieldEngine = visualShieldEngine,
                    visualShieldMode = settings.visualShieldMode,
                    visualShieldStrictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = settings.isChannelWhitelisted(video.uploaderName),
                    onOpenChannel = onOpenChannel,
                    onClick = { dispatchResultClick(video) },
                  )
                }

                if (feed.hasMore || feed.isLoadingMore) {
                  item(key = "home_load_more_footer", span = { GridItemSpan(windowLayout.feedColumns) }) {
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                      contentAlignment = Alignment.Center,
                    ) {
                      if (feed.isLoadingMore) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(26.dp),
                          color = colors.primary,
                          strokeWidth = 2.5.dp,
                        )
                      } else {
                        OutlinedButton(onClick = { viewModel.loadMoreHomeFeed() }) {
                          Text("تحميل المزيد من الفيديوهات", fontWeight = FontWeight.SemiBold)
                        }
                      }
                    }
                  }
                }
              }
            } else {
              val listState = rememberLazyListState()
              LaunchedEffect(listState, feed.videos.size, feed.hasMore, feed.isLoadingMore) {
                snapshotFlow {
                  val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                  lastVisible >= (feed.videos.size - 4).coerceAtLeast(0)
                }
                  .distinctUntilChanged()
                  .collect { nearEnd ->
                    if (nearEnd && feed.hasMore && !feed.isLoadingMore) {
                      viewModel.loadMoreHomeFeed()
                    }
                  }
              }

              LazyColumn(
                state = listState,
                modifier = Modifier
                  .fillMaxSize()
                  .testTag("home_feed_list"),
                contentPadding = PaddingValues(bottom = 20.dp),
              ) {
                if (feed.isPersonalized) {
                  item(key = "personalized_badge") {
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                      ) {
                        Text(
                          text = "مخصّص لحسابك في يوتيوب ✓",
                          style = MaterialTheme.typography.labelMedium,
                          color = colors.primary,
                          fontWeight = FontWeight.Bold,
                          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                      }
                      IconButton(
                        onClick = { viewModel.refreshHomeFeed(forceRefresh = true) },
                        modifier = Modifier.size(34.dp),
                      ) {
                        Icon(
                          imageVector = Icons.Filled.Refresh,
                          contentDescription = "تحديث المقترحات",
                          tint = colors.primary,
                          modifier = Modifier.size(18.dp),
                        )
                      }
                    }
                  }
                }

                items(feed.videos, key = { it.videoId }) { video ->
                  YouTubeFeedVideoCard(
                    video = video,
                    visualShieldEngine = visualShieldEngine,
                    visualShieldMode = settings.visualShieldMode,
                    visualShieldStrictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = settings.isChannelWhitelisted(video.uploaderName),
                    onOpenChannel = onOpenChannel,
                    onClick = { dispatchResultClick(video) },
                  )
                }

                if (feed.hasMore || feed.isLoadingMore) {
                  item(key = "home_load_more_footer") {
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                      contentAlignment = Alignment.Center,
                    ) {
                      if (feed.isLoadingMore) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(26.dp),
                          color = colors.primary,
                          strokeWidth = 2.5.dp,
                        )
                      } else {
                        OutlinedButton(onClick = { viewModel.loadMoreHomeFeed() }) {
                          Text("تحميل المزيد من الفيديوهات", fontWeight = FontWeight.SemiBold)
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun YouTubeFeedVideoCard(
  video: VideoSearchResult,
  visualShieldEngine: SafaaVisualShieldEngine,
  visualShieldMode: VisualShieldMode,
  visualShieldStrictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  coverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
  nsfwEnabled: Boolean = true,
  channelWhitelisted: Boolean,
  onOpenChannel: (channelUrl: String, channelName: String) -> Unit = { _, _ -> },
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Column(
    modifier = modifier
      .fillMaxWidth()
      .widthIn(max = 640.dp)
      .clickable(onClick = onClick)
      .padding(bottom = 18.dp)
      .testTag("video_card_${video.videoId}"),
  ) {
    // 16:9 Modesty / Blur-First Thumbnail with Duration / Shorts Badge
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(16f / 9f)
        .background(colors.surface),
    ) {
      VisualShieldThumbnail(
        imageUrl = video.thumbnailUrl,
        contentDescription = video.title,
        engine = visualShieldEngine,
        mode = visualShieldMode,
        strictness = visualShieldStrictness,
        coverStyle = coverStyle,
        nsfwEnabled = nsfwEnabled,
        channelWhitelisted = channelWhitelisted,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )

      if (video.isShort) {
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = colors.error.copy(alpha = 0.92f),
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(8.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.PlayArrow,
              contentDescription = null,
              tint = Color.White,
              modifier = Modifier.size(13.dp),
            )
            Spacer(modifier = Modifier.width(2.dp))
            Text(
              text = "Shorts",
              color = Color.White,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
            )
          }
        }
      } else if (video.durationSeconds > 0L) {
        Surface(
          shape = RoundedCornerShape(5.dp),
          color = Color.Black.copy(alpha = 0.84f),
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(8.dp),
        ) {
          Text(
            text = formatDurationSeconds(video.durationSeconds),
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }
    }

    // Channel Avatar + Title + Channel · Views
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.Top,
    ) {
      val canOpenChannel = video.channelUrl.isNotBlank() || video.uploaderName.isNotBlank()
      Box(
        modifier = Modifier
          .size(38.dp)
          .clip(CircleShape)
          .background(colors.surfaceVariant)
          .then(
            if (canOpenChannel) Modifier.clickable { onOpenChannel(video.channelUrl, video.uploaderName) }
            else Modifier
          ),
        contentAlignment = Alignment.Center,
      ) {
        if (video.channelAvatarUrl.isNotBlank()) {
          VisualShieldThumbnail(
            imageUrl = video.channelAvatarUrl,
            contentDescription = video.uploaderName,
            engine = visualShieldEngine,
            mode = visualShieldMode,
            strictness = visualShieldStrictness,
            coverStyle = coverStyle,
            nsfwEnabled = nsfwEnabled,
            channelWhitelisted = channelWhitelisted,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          Text(
            text = video.uploaderName.firstOrNull()?.toString() ?: "ص",
            color = colors.primary,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
          )
        }
      }
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = video.title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = colors.onBackground,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        val metaText = buildString {
          if (video.uploaderName.isNotBlank()) append(video.uploaderName)
          if (video.viewCount > 0L) {
            if (isNotEmpty()) append(" • ")
            append(formatViewsCount(video.viewCount))
          }
        }
        if (metaText.isNotBlank()) {
          Text(
            text = metaText,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

@Composable
private fun EmptyErrorState(
  message: String,
  onRetry: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(28.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Icon(
      imageVector = Icons.Filled.Warning,
      contentDescription = null,
      tint = colors.error,
      modifier = Modifier.size(44.dp),
    )
    Spacer(modifier = Modifier.height(12.dp))
    Text(
      text = message,
      style = MaterialTheme.typography.bodyMedium,
      color = colors.onBackground,
      textAlign = TextAlign.Center,
    )
    Spacer(modifier = Modifier.height(16.dp))
    Button(
      onClick = onRetry,
      colors = ButtonDefaults.buttonColors(
        containerColor = colors.primary,
        contentColor = colors.onPrimary,
      ),
    ) {
      Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(modifier = Modifier.width(6.dp))
      Text("إعادة المحاولة", fontWeight = FontWeight.Bold)
    }
  }
}

fun formatDurationSeconds(totalSec: Long): String {
  if (totalSec <= 0L) return "0:00"
  val h = totalSec / 3600
  val m = (totalSec % 3600) / 60
  val s = totalSec % 60
  return if (h > 0) {
    "%d:%02d:%02d".format(java.util.Locale.US, h, m, s)
  } else {
    "%d:%02d".format(java.util.Locale.US, m, s)
  }
}

fun formatViewsCount(views: Long): String = when {
  views >= 1_000_000L -> "%.1fM مشاهدة".format(java.util.Locale.US, views / 1_000_000.0)
  views >= 1_000L -> "%.1fK مشاهدة".format(java.util.Locale.US, views / 1_000.0)
  else -> "$views مشاهدة"
}
