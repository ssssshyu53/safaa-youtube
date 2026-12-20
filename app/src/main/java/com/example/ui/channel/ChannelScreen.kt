package com.example.ui.channel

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ChannelDetails
import com.example.data.NewPipeRepository
import com.example.ui.components.VisualShieldThumbnail
import com.example.ui.components.rememberSafaaWindowLayout
import com.example.ui.home.YouTubeFeedVideoCard
import com.example.ui.home.formatViewsCount
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun ChannelScreen(
  viewModel: ChannelViewModel,
  initialChannelName: String,
  onNavigateBack: () -> Unit,
  onOpenVideo: (String) -> Unit,
  onOpenShorts: (String) -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val windowLayout = rememberSafaaWindowLayout()
  val colors = MaterialTheme.colorScheme
  var selectedTab by rememberSaveable { mutableIntStateOf(0) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // Top Navigation Bar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onNavigateBack) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.ArrowBack,
          contentDescription = "رجوع",
          tint = colors.onBackground,
        )
      }
      val titleText = (uiState as? ChannelUiState.Ready)?.details?.name?.ifBlank { initialChannelName }
        ?: initialChannelName.ifBlank { "القناة" }
      Text(
        text = titleText,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = colors.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
    }

    HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

    when (val state = uiState) {
      ChannelUiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = colors.primary)
            Spacer(Modifier.height(10.dp))
            Text("جاري تحميل محتوى القناة...", color = colors.onSurfaceVariant)
          }
        }
      }

      is ChannelUiState.Error -> {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.message, color = colors.onSurfaceVariant)
            Button(
              onClick = { viewModel.loadChannel() },
              colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
            ) {
              Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("إعادة المحاولة", fontWeight = FontWeight.Bold)
            }
          }
        }
      }

      is ChannelUiState.Ready -> {
        val details: ChannelDetails = state.details
        val channelName = details.name.ifBlank { initialChannelName }
        val whitelisted = settings.isChannelWhitelisted(channelName)

        // Channel Header
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            if (details.avatarUrl.isNotBlank()) {
              VisualShieldThumbnail(
                imageUrl = details.avatarUrl,
                contentDescription = channelName,
                engine = viewModel.visualShieldEngine,
                mode = settings.visualShieldMode,
                strictness = settings.visualShieldStrictness,
                coverStyle = settings.visualShieldCoverStyle,
                nsfwEnabled = settings.modestyNsfwEnabled,
                channelWhitelisted = whitelisted,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                  .size(64.dp)
                  .clip(CircleShape)
                  .background(colors.surfaceVariant),
              )
            } else {
              Box(
                modifier = Modifier
                  .size(64.dp)
                  .clip(CircleShape)
                  .background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = channelName.firstOrNull()?.toString() ?: "ص",
                  color = colors.primary,
                  fontSize = 24.sp,
                  fontWeight = FontWeight.ExtraBold,
                )
              }
            }

            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = channelName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              val meta = buildString {
                if (details.handle.isNotBlank()) append(details.handle)
                if (details.subscriberCount > 0L) {
                  if (isNotEmpty()) append(" • ")
                  append(formatSubscribersArabic(details.subscriberCount))
                }
              }
              if (meta.isNotBlank()) {
                Text(
                  text = meta,
                  style = MaterialTheme.typography.bodySmall,
                  color = colors.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }

          if (details.description.isNotBlank()) {
            Text(
              text = details.description,
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }

          Surface(
            onClick = { viewModel.toggleWhitelist(channelName) },
            shape = RoundedCornerShape(999.dp),
            color = if (whitelisted) colors.primaryContainer else colors.surfaceVariant,
            border = BorderStroke(1.dp, if (whitelisted) colors.primary else colors.outline),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.Center,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = if (whitelisted) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
              Spacer(Modifier.width(8.dp))
              Text(
                text = if (whitelisted) "قناة موثوقة (مستثناة من الحجب البصري)" else "إضافة إلى القنوات الموثوقة (إيقاف التمويه لهذه القناة)",
                style = MaterialTheme.typography.labelLarge,
                color = if (whitelisted) colors.primary else colors.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }

        // Videos & Shorts Tabs
        TabRow(
          selectedTabIndex = selectedTab,
          containerColor = colors.background,
          contentColor = colors.primary,
          indicator = { tabPositions ->
            SecondaryIndicator(
              modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
              color = colors.primary,
            )
          },
        ) {
          Tab(
            selected = selectedTab == 0,
            onClick = { selectedTab = 0 },
            text = {
              Text(
                "الفيديوهات (${details.videos.size}${if (details.hasMoreVideos) "+" else ""})",
                fontWeight = FontWeight.Bold,
              )
            },
          )
          Tab(
            selected = selectedTab == 1,
            onClick = { selectedTab = 1 },
            text = {
              Text(
                "الريلز (${details.shorts.size}${if (details.hasMoreShorts) "+" else ""})",
                fontWeight = FontWeight.Bold,
              )
            },
          )
        }

        if (selectedTab == 0) {
          if (details.videos.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Text("لا توجد فيديوهات ظاهرة حالياً", color = colors.onSurfaceVariant)
            }
          } else {
            if (windowLayout.feedColumns >= 2) {
              val videoGridState = rememberLazyGridState()
              LaunchedEffect(videoGridState, details.videos.size, details.hasMoreVideos, state.isLoadingMoreVideos) {
                snapshotFlow {
                  val lastVisible = videoGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                  lastVisible >= (details.videos.size - 4).coerceAtLeast(0)
                }
                  .distinctUntilChanged()
                  .collect { nearEnd ->
                    if (nearEnd && details.hasMoreVideos && !state.isLoadingMoreVideos) {
                      viewModel.loadMoreVideos()
                    }
                  }
              }
              LazyVerticalGrid(
                state = videoGridState,
                columns = GridCells.Fixed(windowLayout.feedColumns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                items(details.videos, key = { it.videoId }) { video ->
                  YouTubeFeedVideoCard(
                    video = video,
                    visualShieldEngine = viewModel.visualShieldEngine,
                    visualShieldMode = settings.visualShieldMode,
                    visualShieldStrictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = whitelisted,
                    onClick = {
                      if (video.isShort || NewPipeRepository.isShortsUrl(video.url)) {
                        onOpenShorts(video.videoId)
                      } else {
                        onOpenVideo(NewPipeRepository.normalizeYouTubeUrl(video.url))
                      }
                    },
                  )
                }
                if (details.hasMoreVideos || state.isLoadingMoreVideos) {
                  item(key = "channel_videos_footer", span = { GridItemSpan(windowLayout.feedColumns) }) {
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                      contentAlignment = Alignment.Center,
                    ) {
                      if (state.isLoadingMoreVideos) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(26.dp),
                          color = colors.primary,
                          strokeWidth = 2.5.dp,
                        )
                      } else {
                        OutlinedButton(onClick = { viewModel.loadMoreVideos() }) {
                          Text("تحميل المزيد من الفيديوهات", fontWeight = FontWeight.SemiBold)
                        }
                      }
                    }
                  }
                }
              }
            } else {
              val videoListState = rememberLazyListState()
              LaunchedEffect(videoListState, details.videos.size, details.hasMoreVideos, state.isLoadingMoreVideos) {
                snapshotFlow {
                  val lastVisible = videoListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                  lastVisible >= (details.videos.size - 4).coerceAtLeast(0)
                }
                  .distinctUntilChanged()
                  .collect { nearEnd ->
                    if (nearEnd && details.hasMoreVideos && !state.isLoadingMoreVideos) {
                      viewModel.loadMoreVideos()
                    }
                  }
              }

              LazyColumn(
                state = videoListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
              ) {
                items(details.videos, key = { it.videoId }) { video ->
                  YouTubeFeedVideoCard(
                    video = video,
                    visualShieldEngine = viewModel.visualShieldEngine,
                    visualShieldMode = settings.visualShieldMode,
                    visualShieldStrictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = whitelisted,
                    onClick = {
                      if (video.isShort || NewPipeRepository.isShortsUrl(video.url)) {
                        onOpenShorts(video.videoId)
                      } else {
                        onOpenVideo(NewPipeRepository.normalizeYouTubeUrl(video.url))
                      }
                    },
                  )
                }

                if (details.hasMoreVideos || state.isLoadingMoreVideos) {
                  item(key = "channel_videos_footer") {
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                      contentAlignment = Alignment.Center,
                    ) {
                      if (state.isLoadingMoreVideos) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(26.dp),
                          color = colors.primary,
                          strokeWidth = 2.5.dp,
                        )
                      } else {
                        OutlinedButton(onClick = { viewModel.loadMoreVideos() }) {
                          Text("تحميل المزيد من الفيديوهات", fontWeight = FontWeight.SemiBold)
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        } else {
          if (details.shorts.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Text("لا توجد مقاطع قصيرة (Shorts) حالياً", color = colors.onSurfaceVariant)
            }
          } else {
            val shortsGridState = rememberLazyGridState()
            LaunchedEffect(shortsGridState, details.shorts.size, details.hasMoreShorts, state.isLoadingMoreShorts) {
              snapshotFlow {
                val lastVisible = shortsGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= (details.shorts.size - 4).coerceAtLeast(0)
              }
                .distinctUntilChanged()
                .collect { nearEnd ->
                  if (nearEnd && details.hasMoreShorts && !state.isLoadingMoreShorts) {
                    viewModel.loadMoreShorts()
                  }
                }
            }

            LazyVerticalGrid(
              state = shortsGridState,
              columns = GridCells.Fixed(windowLayout.shortsGridColumns),
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(12.dp),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              items(details.shorts, key = { it.videoId }) { shortItem ->
                Box(
                  modifier = Modifier
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceVariant)
                    .clickable { onOpenShorts(shortItem.videoId) },
                ) {
                  VisualShieldThumbnail(
                    imageUrl = shortItem.thumbnailUrl,
                    contentDescription = shortItem.title,
                    engine = viewModel.visualShieldEngine,
                    mode = settings.visualShieldMode,
                    strictness = settings.visualShieldStrictness,
                    coverStyle = settings.visualShieldCoverStyle,
                    nsfwEnabled = settings.modestyNsfwEnabled,
                    channelWhitelisted = whitelisted,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                  )
                  Surface(
                    color = Color.Black.copy(alpha = 0.58f),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                  ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                      Text(
                        text = shortItem.title,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                      )
                      if (shortItem.viewCount > 0L) {
                        Text(
                          text = formatViewsCount(shortItem.viewCount),
                          color = Color.White.copy(alpha = 0.78f),
                          style = MaterialTheme.typography.labelSmall,
                        )
                      }
                    }
                  }
                  Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier
                      .align(Alignment.TopEnd)
                      .padding(8.dp)
                      .size(22.dp),
                  )
                }
              }

              if (details.hasMoreShorts || state.isLoadingMoreShorts) {
                item(key = "channel_shorts_footer", span = { GridItemSpan(windowLayout.shortsGridColumns) }) {
                  Box(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    if (state.isLoadingMoreShorts) {
                      CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        color = colors.primary,
                        strokeWidth = 2.5.dp,
                      )
                    } else {
                      OutlinedButton(onClick = { viewModel.loadMoreShorts() }) {
                        Text("تحميل المزيد من الريلز", fontWeight = FontWeight.SemiBold)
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

private fun formatSubscribersArabic(count: Long): String = when {
  count >= 1_000_000L -> "%.1fM مشترك".format(java.util.Locale.US, count / 1_000_000.0)
  count >= 1_000L -> "%.1fK مشترك".format(java.util.Locale.US, count / 1_000.0)
  else -> "$count مشترك"
}
