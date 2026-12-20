package com.example.ui.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AudioTrackOption
import com.example.data.ExtractedStreamBundle
import com.example.data.VideoQualityOption
import com.example.download.DownloadStatus
import com.example.download.SafaaDownloadManager
import com.example.download.SafaaDownloadTask

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadOptionsSheet(
  bundle: ExtractedStreamBundle,
  initialRemoveMusic: Boolean = true,
  onStartDownload: (
    selectedVideo: VideoQualityOption?,
    selectedAudio: AudioTrackOption?,
    audioOnly: Boolean,
    removeMusic: Boolean,
  ) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var removeMusic by remember(bundle.videoId) { mutableStateOf(initialRemoveMusic) }
  var audioOnly by remember(bundle.videoId) { mutableStateOf(false) }
  val videoOptions = remember(bundle.videoOptions) {
    SafaaDownloadManager.selectableVideoOptions(bundle.videoOptions)
  }
  var chosenVideo by remember(bundle.videoId, videoOptions) {
    mutableStateOf(
      videoOptions.firstOrNull { it.resolutionHeight == bundle.selectedVideo.resolutionHeight }
        ?: videoOptions.firstOrNull()
        ?: bundle.selectedVideo,
    )
  }
  var chosenAudioTrack by remember(bundle.videoId, bundle.audioTracks) {
    mutableStateOf(bundle.selectedAudioTrack)
  }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surface,
    contentColor = MaterialTheme.colorScheme.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = "تحميل بدون إعلانات وبأعلى جودة",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = bundle.title,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )

      // Toggle Music-Free Download
      Surface(
        color = if (removeMusic) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
          1.dp,
          if (removeMusic) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .clickable { removeMusic = !removeMusic },
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Rounded.MusicOff,
            contentDescription = null,
            tint = if (removeMusic) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "تحميل بدون موسيقى",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "عزل الموسيقى تلقائياً قبل حفظ الملف في التنزيلات",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(
            checked = removeMusic,
            onCheckedChange = { removeMusic = it },
            colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.primary),
          )
        }
      }

      // Video vs Audio mode selector
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FormatTypeChip(
          selected = !audioOnly,
          label = "فيديو",
          icon = Icons.Rounded.VideoFile,
          modifier = Modifier.weight(1f),
          onClick = { audioOnly = false },
        )
        FormatTypeChip(
          selected = audioOnly,
          label = "صوت فقط",
          icon = Icons.Rounded.AudioFile,
          modifier = Modifier.weight(1f),
          onClick = { audioOnly = true },
        )
      }

      if (!audioOnly && videoOptions.isNotEmpty()) {
        Text(
          text = "اختر الدقة:",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          videoOptions.take(5).forEach { option ->
            val selected = option.url == chosenVideo.url
            Surface(
              color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
              ),
              modifier = Modifier
                .fillMaxWidth()
                .clickable { chosenVideo = option },
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = option.label,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = if (option.resolutionHeight >= 720) "HD" else "عادي",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }
      } else if (audioOnly) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "صوت عالي الجودة",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
            )
            Text(
              text = if (removeMusic) "سيتم استخراج الصوت بدون موسيقى وحفظه في مجلد التنزيلات (Downloads/Safaa)"
              else "سيتم حفظ المسار الصوتي الأصلي في مجلد التنزيلات (Downloads/Safaa)",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      if (bundle.audioTracks.size > 1) {
        Text(
          text = "مسار الصوت / الدبلجة:",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          bundle.audioTracks.take(3).forEach { track ->
            val selected = chosenAudioTrack?.id == track.id
            Surface(
              color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier
                .weight(1f)
                .clickable { chosenAudioTrack = track },
            ) {
              Text(
                text = track.displayName,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
              )
            }
          }
        }
      }

      Button(
        onClick = {
          onDismiss()
          onStartDownload(
            if (audioOnly) null else chosenVideo,
            chosenAudioTrack,
            audioOnly,
            removeMusic,
          )
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(50.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
      ) {
        Icon(Icons.Rounded.Download, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(
          text = if (removeMusic) "بدء التحميل بدون موسيقى" else "بدء التحميل الآن",
          fontWeight = FontWeight.Bold,
        )
      }
    }
  }
}

@Composable
private fun FormatTypeChip(
  selected: Boolean,
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Surface(
    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    shape = RoundedCornerShape(12.dp),
    border = BorderStroke(
      1.dp,
      if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
    ),
    modifier = modifier.clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(Modifier.width(6.dp))
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsManagerSheet(
  tasks: List<SafaaDownloadTask>,
  onCancel: (String) -> Unit,
  onRemove: (String) -> Unit,
  onOpen: (SafaaDownloadTask) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surface,
    contentColor = MaterialTheme.colorScheme.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = "التحميلات المحفوظة (${tasks.size})",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = "تُحفظ الملفات مباشرة في مجلد التنزيلات (Downloads/Safaa)",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (tasks.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "لا توجد تحميلات حتى الآن.\nاضغط زر التحميل في أي فيديو أو ريلز لحفظه فيديو أو صوت بدون موسيقى.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          items(tasks, key = { it.id }) { task ->
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(
                    imageVector = when (task.status) {
                      DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
                      DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
                      else -> if (task.isAudioOnly) Icons.Rounded.AudioFile else Icons.Rounded.VideoFile
                    },
                    contentDescription = null,
                    tint = when (task.status) {
                      DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                      DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                      else -> MaterialTheme.colorScheme.secondary
                    },
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = task.title,
                      style = MaterialTheme.typography.labelLarge,
                      fontWeight = FontWeight.Bold,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                      text = task.formatLabel,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  when (task.status) {
                    DownloadStatus.COMPLETED -> {
                      IconButton(onClick = { onOpen(task) }) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = "فتح الملف", tint = MaterialTheme.colorScheme.primary)
                      }
                      IconButton(onClick = { onRemove(task.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "حذف من القائمة")
                      }
                    }
                    DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                      IconButton(onClick = { onRemove(task.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "إزالة")
                      }
                    }
                    else -> {
                      IconButton(onClick = { onCancel(task.id) }) {
                        Icon(Icons.Rounded.Close, contentDescription = "إلغاء")
                      }
                    }
                  }
                }
                if (task.status != DownloadStatus.COMPLETED && task.status != DownloadStatus.FAILED && task.status != DownloadStatus.CANCELLED) {
                  LinearProgressIndicator(
                    progress = { (task.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                      .fillMaxWidth()
                      .height(6.dp)
                      .clip(RoundedCornerShape(3.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.background,
                  )
                }
                val statusLabel = when (task.status) {
                  DownloadStatus.QUEUED -> "في الانتظار..."
                  DownloadStatus.DOWNLOADING -> "جاري التحميل... ${task.progressPercent}%"
                  DownloadStatus.SEPARATING_MUSIC -> "جاري عزل الموسيقى... ${task.progressPercent}%"
                  DownloadStatus.MUXING -> "جاري تجهيز ودمج الملف... ${task.progressPercent}%"
                  DownloadStatus.COMPLETED -> "تم الحفظ: ${task.savedFileName ?: "جاهز للتشغيل"}"
                  DownloadStatus.FAILED -> task.errorMessage ?: "فشل التحميل"
                  DownloadStatus.CANCELLED -> "تم الإلغاء"
                }
                Text(
                  text = statusLabel,
                  style = MaterialTheme.typography.labelSmall,
                  color = if (task.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }
  }
}
