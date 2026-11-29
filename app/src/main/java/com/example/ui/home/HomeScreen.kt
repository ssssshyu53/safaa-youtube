package com.example.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.NewPipeRepository
import com.example.data.VideoSearchResult
import com.example.player.AudioMode
import com.example.player.PlaybackUiSnapshot
import com.example.ui.components.formatDurationSeconds
import com.example.ui.components.formatViewCountArabic
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
  viewModel: HomeViewModel,
  playbackSnapshot: PlaybackUiSnapshot,
  isModelBundled: Boolean,
  modelPrecision: String,
  onOpenVideo: (String) -> Unit,
  onOpenSettings: () -> Unit,
  onToggleMiniPlayPause: () -> Unit,
  showEmbeddedMode: Boolean = false,
) {
  val query by viewModel.query.collectAsStateWithLifecycle()
  val searchState by viewModel.searchState.collectAsStateWithLifecycle()
  val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
  val clipboardManager = LocalClipboardManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val snackbarHostState = remember { SnackbarHostState() }
  val coroutineScope = rememberCoroutineScope()
  val invalidPasteText = stringResource(R.string.quick_paste_invalid)

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = ObsidianBackground,
    contentWindowInsets = if (showEmbeddedMode) WindowInsets(0) else WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    bottomBar = {
      AnimatedVisibility(visible = !showEmbeddedMode && playbackSnapshot.currentBundle != null) {
        playbackSnapshot.currentBundle?.let { activeBundle ->
          MiniNowPlayingBar(
            title = activeBundle.title,
            uploader = activeBundle.uploaderName,
            thumbnailUrl = activeBundle.thumbnailUrl,
            isPlaying = playbackSnapshot.isPlaying,
            isAiVocals = playbackSnapshot.audioMode == AudioMode.AI_VOCALS,
            onTogglePlayPause = onToggleMiniPlayPause,
            onExpand = { onOpenVideo(activeBundle.canonicalUrl) },
          )
        }
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 720.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        item(key = "studio_hero") {
          StudioHeroHeader(
            isModelBundled = isModelBundled,
            modelPrecision = modelPrecision,
            onOpenSettings = onOpenSettings,
          )
        }

        item(key = "search_bar") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
              value = query,
              onValueChange = viewModel::onQueryChange,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("youtube_search_input"),
              placeholder = {
                Text(
                  text = stringResource(R.string.search_placeholder),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Filled.Search,
                  contentDescription = stringResource(R.string.search_action),
                  tint = AcousticEmerald,
                )
              },
              trailingIcon = {
                if (query.isNotBlank()) {
                  IconButton(
                    onClick = viewModel::clearQuery,
                    modifier = Modifier.testTag("clear_search_button"),
                  ) {
                    Icon(
                      imageVector = Icons.Filled.Close,
                      contentDescription = stringResource(R.string.clear_search_desc),
                    )
                  }
                }
              },
              singleLine = true,
              shape = RoundedCornerShape(16.dp),
              colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ObsidianSurfaceElevated,
                unfocusedContainerColor = ObsidianSurface,
                focusedBorderColor = AcousticEmerald,
                unfocusedBorderColor = ObsidianBorder,
              ),
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(
                onSearch = {
                  keyboardController?.hide()
                  viewModel.submitSearch(onDirectVideoDetected = onOpenVideo)
                }
              ),
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Button(
                onClick = {
                  keyboardController?.hide()
                  viewModel.submitSearch(onDirectVideoDetected = onOpenVideo)
                },
                modifier = Modifier
                  .weight(1f)
                  .height(48.dp)
                  .testTag("search_submit_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                  containerColor = AcousticEmerald,
                  contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
              ) {
                Icon(
                  imageVector = Icons.Filled.Search,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.search_action),
                  style = MaterialTheme.typography.labelLarge,
                )
              }

              FilledTonalButton(
                onClick = {
                  val clipText = clipboardManager.getText()?.text?.trim().orEmpty()
                  if (NewPipeRepository.isYouTubeUrlOrId(clipText)) {
                    val normalized = NewPipeRepository.normalizeYouTubeUrl(clipText)
                    viewModel.onQueryChange(normalized)
                    onOpenVideo(normalized)
                  } else if (clipText.isNotBlank()) {
                    viewModel.onQueryChange(clipText)
                    coroutineScope.launch {
                      snackbarHostState.showSnackbar(invalidPasteText)
                    }
                  } else {
                    coroutineScope.launch {
                      snackbarHostState.showSnackbar(invalidPasteText)
                    }
                  }
                },
                modifier = Modifier
                  .height(48.dp)
                  .testTag("paste_link_button"),
                shape = RoundedCornerShape(14.dp),
              ) {
                Icon(
                  imageVector = Icons.Filled.ContentPaste,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                  text = stringResource(R.string.paste_link_action),
                  style = MaterialTheme.typography.labelLarge,
                )
              }
            }
          }
        }

        if (recentSearches.isNotEmpty() && searchState is SearchUiState.Idle) {
          item(key = "recent_searches") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(
                text = "عمليات البحث الأخيرة",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recentSearches) { recent ->
                  AssistChip(
                    onClick = {
                      keyboardController?.hide()
                      viewModel.submitSearch(recent, onDirectVideoDetected = onOpenVideo)
                    },
                    label = { Text(recent, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                      Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = AcousticEmerald,
                      )
                    },
                    colors = AssistChipDefaults.assistChipColors(
                      containerColor = ObsidianSurfaceElevated,
                    ),
                    border = BorderStroke(1.dp, ObsidianBorder),
                  )
                }
              }
            }
          }
        }

        when (val state = searchState) {
          SearchUiState.Idle -> {
            item(key = "empty_studio_guide") {
              EmptyStudioFeatureGrid()
            }
          }
          SearchUiState.Loading -> {
            item(key = "loading_results") {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  CircularProgressIndicator(color = AcousticEmerald)
                  Text(
                    text = "جاري البحث المباشر بدون إعلانات…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
          is SearchUiState.Error -> {
            item(key = "error_results") {
              Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ObsidianSurfaceElevated),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
              ) {
                Row(
                  modifier = Modifier.padding(16.dp),
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                  )
                  Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                }
              }
            }
          }
          is SearchUiState.Success -> {
            item(key = "results_header") {
              Text(
                text = "نتائج البحث (${state.results.size})",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
            items(
              items = state.results,
              key = { it.url },
            ) { item ->
              VideoResultCard(
                item = item,
                onClick = { onOpenVideo(item.url) },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun StudioHeroHeader(
  isModelBundled: Boolean,
  modelPrecision: String,
  onOpenSettings: () -> Unit,
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(22.dp),
    border = BorderStroke(1.dp, ObsidianBorder),
    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(168.dp),
    ) {
      Image(
        painter = painterResource(id = R.drawable.img_studio_wave_banner),
        contentDescription = stringResource(R.string.app_subtitle),
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(
            Brush.verticalGradient(
              colors = listOf(
                ObsidianBackground.copy(alpha = 0.30f),
                ObsidianBackground.copy(alpha = 0.88f),
              )
            )
          )
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(14.dp)
          .align(Alignment.TopCenter),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          shape = RoundedCornerShape(50),
          color = ObsidianBackground.copy(alpha = 0.72f),
          border = BorderStroke(1.dp, AcousticEmerald.copy(alpha = 0.45f)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.GraphicEq,
              contentDescription = null,
              tint = AcousticEmerald,
              modifier = Modifier.size(15.dp),
            )
            Text(
              text = if (isModelBundled) {
                "Kim_Vocal_2 · $modelPrecision محلي"
              } else {
                "عزل فوري نشط · STFT DSP"
              },
              style = MaterialTheme.typography.labelSmall,
              color = AcousticEmerald,
            )
          }
        }

        FilledTonalIconButton(
          onClick = onOpenSettings,
          modifier = Modifier
            .size(48.dp)
            .testTag("open_settings_button"),
          colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = ObsidianBackground.copy(alpha = 0.75f),
            contentColor = MaterialTheme.colorScheme.onSurface,
          ),
        ) {
          Icon(
            imageVector = Icons.Filled.Settings,
            contentDescription = stringResource(R.string.settings_title),
          )
        }
      }

      Column(
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = stringResource(R.string.app_name),
          style = MaterialTheme.typography.headlineMedium,
          color = Color.White,
        )
        Text(
          text = stringResource(R.string.app_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = Color.White.copy(alpha = 0.85f),
        )
      }
    }
  }
}

@Composable
private fun EmptyStudioFeatureGrid() {
  Card(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
    border = BorderStroke(1.dp, ObsidianBorder),
  ) {
    Column(
      modifier = Modifier.padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = stringResource(R.string.empty_search_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = stringResource(R.string.empty_search_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        FeatureHighlightPill(
          icon = Icons.Filled.GraphicEq,
          title = "عزل محلي 100%",
          subtitle = "MDX-Net + XNNPACK",
          modifier = Modifier.weight(1f),
        )
        FeatureHighlightPill(
          icon = Icons.Filled.Shield,
          title = "بدون إعلانات",
          subtitle = "تخطي SponsorBlock",
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}

@Composable
private fun FeatureHighlightPill(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(14.dp),
    color = ObsidianSurfaceElevated,
    border = BorderStroke(1.dp, ObsidianBorder),
  ) {
    Row(
      modifier = Modifier.padding(12.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .size(36.dp)
          .clip(CircleShape)
          .background(AcousticEmerald.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = AcousticEmerald,
          modifier = Modifier.size(18.dp),
        )
      }
      Column {
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun VideoResultCard(
  item: VideoSearchResult,
  onClick: () -> Unit,
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("video_result_${item.videoId}")
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
    border = BorderStroke(1.dp, ObsidianBorder.copy(alpha = 0.7f)),
  ) {
    Column {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(16f / 9f)
          .background(ObsidianSurfaceElevated),
      ) {
        AsyncImage(
          model = item.thumbnailUrl,
          contentDescription = item.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
        Surface(
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(8.dp),
          shape = RoundedCornerShape(8.dp),
          color = Color.Black.copy(alpha = 0.80f),
        ) {
          Text(
            text = formatDurationSeconds(item.durationSeconds),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = Color.White,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
          )
        }
      }

      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = item.title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val viewsText = formatViewCountArabic(item.viewCount)
        Text(
          text = buildString {
            append(item.uploaderName)
            if (viewsText.isNotBlank()) {
              append(" · ")
              append(viewsText)
            }
          },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun MiniNowPlayingBar(
  title: String,
  uploader: String,
  thumbnailUrl: String,
  isPlaying: Boolean,
  isAiVocals: Boolean,
  onTogglePlayPause: () -> Unit,
  onExpand: () -> Unit,
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .navigationBarsPadding()
      .padding(horizontal = 12.dp, vertical = 8.dp)
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onExpand)
      .testTag("mini_player_bar"),
    shape = RoundedCornerShape(16.dp),
    color = ObsidianSurfaceElevated,
    border = BorderStroke(
      width = 1.dp,
      color = if (isAiVocals) AcousticEmerald.copy(alpha = 0.65f) else ObsidianBorder,
    ),
    tonalElevation = 6.dp,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      AsyncImage(
        model = thumbnailUrl,
        contentDescription = title,
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(width = 64.dp, height = 42.dp)
          .clip(RoundedCornerShape(10.dp)),
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = if (isAiVocals) "بدون موسيقى (AI) · $uploader" else uploader,
          style = MaterialTheme.typography.bodySmall,
          color = if (isAiVocals) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onTogglePlayPause,
        modifier = Modifier.size(48.dp),
      ) {
        Icon(
          imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
          contentDescription = stringResource(R.string.play_pause_desc),
          tint = AcousticEmerald,
        )
      }
    }
  }
}
