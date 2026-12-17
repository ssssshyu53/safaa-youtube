package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.BuildConfig
import com.example.update.SafaaUpdateManager
import com.example.update.SafaaUpdateState

/**
 * Enforces mandatory GitHub Release upgrades inside Safaa: blocks navigation when an official
 * mandatory update is available/downloading/ready and handles Unknown Sources permission + APK launch.
 */
@Composable
fun MandatoryUpdateOverlay(
  state: SafaaUpdateState,
  updateManager: SafaaUpdateManager,
) {
  val isVisible = when (state) {
    is SafaaUpdateState.Available -> true
    is SafaaUpdateState.Downloading -> true
    is SafaaUpdateState.PermissionRequired -> true
    is SafaaUpdateState.ReadyToInstall -> true
    is SafaaUpdateState.Error -> state.isBlocking
    else -> false
  }
  if (!isVisible) return

  val isMandatory = when (state) {
    is SafaaUpdateState.Available -> state.mandatory
    is SafaaUpdateState.Downloading -> state.mandatory
    is SafaaUpdateState.PermissionRequired -> state.mandatory
    is SafaaUpdateState.ReadyToInstall -> state.mandatory
    is SafaaUpdateState.Error -> state.mandatory && state.isBlocking
    else -> false
  }

  val context = LocalContext.current
  val colors = MaterialTheme.colorScheme

  BackHandler(enabled = isMandatory) {
    // Non-dismissible when mandatory update is active
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .zIndex(99f)
      .background(Color.Black.copy(alpha = 0.84f))
      .padding(20.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      color = colors.surface,
      shape = RoundedCornerShape(22.dp),
      border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
      tonalElevation = 8.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Icon(
          imageVector = when (state) {
            is SafaaUpdateState.Error -> Icons.Rounded.ErrorOutline
            is SafaaUpdateState.PermissionRequired -> Icons.Rounded.Security
            is SafaaUpdateState.ReadyToInstall -> Icons.Rounded.Download
            else -> Icons.Rounded.SystemUpdate
          },
          contentDescription = null,
          tint = if (state is SafaaUpdateState.Error) colors.error else colors.primary,
          modifier = Modifier.size(48.dp),
        )

        Text(
          text = when {
            state is SafaaUpdateState.Error -> "تعذر إكمال التحديث التلقائي"
            isMandatory -> "تحديث إلزامي متوفر لتطبيق صفاء"
            else -> "تحديث جديد متوفر لتطبيق صفاء"
          },
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.ExtraBold,
          color = colors.onSurface,
          textAlign = TextAlign.Center,
        )

        val release = when (state) {
          is SafaaUpdateState.Available -> state.release
          is SafaaUpdateState.Downloading -> state.release
          is SafaaUpdateState.PermissionRequired -> state.release
          is SafaaUpdateState.ReadyToInstall -> state.release
          else -> null
        }

        if (release != null) {
          Text(
            text = "الإصدار الحالي: ${BuildConfig.VERSION_NAME}  ←  الجديد: ${release.tagName}",
            style = MaterialTheme.typography.labelLarge,
            color = colors.primary,
            fontWeight = FontWeight.Bold,
          )
          if (release.releaseNotes.isNotBlank()) {
            Surface(
              color = colors.surfaceVariant,
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = release.releaseNotes.take(420),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
              )
            }
          }
        }

        when (state) {
          is SafaaUpdateState.Available -> {
            Button(
              onClick = { updateManager.startDownloadAndInstall(state.release, state.mandatory) },
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
              colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
            ) {
              Text("تنزيل وتثبيت التحديث الآن", fontWeight = FontWeight.Bold)
            }
          }

          is SafaaUpdateState.Downloading -> {
            Column(
              modifier = Modifier.fillMaxWidth(),
              verticalArrangement = Arrangement.spacedBy(6.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              LinearProgressIndicator(
                progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(8.dp)
                  .clip(RoundedCornerShape(4.dp)),
                color = colors.primary,
                trackColor = colors.surfaceVariant,
              )
              Text(
                text = "جاري تنزيل الإصدار الجديد من GitHub... ${state.progressPercent}%",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
              )
            }
          }

          is SafaaUpdateState.PermissionRequired -> {
            Text(
              text = "يرجى تفعيل خيار «السماح بتثبيت التطبيقات من هذا المصدر» ثم العودة لإكمال التثبيت تلقائياً.",
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
              textAlign = TextAlign.Center,
            )
            Button(
              onClick = { updateManager.openInstallPermissionSettings(context) },
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
              colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
            ) {
              Text("فتح إذن التثبيت", fontWeight = FontWeight.Bold)
            }
          }

          is SafaaUpdateState.ReadyToInstall -> {
            Text(
              text = "إذا ظهرت رسالة Google Play Protect فاختر «التثبيت على أي حال / Install without scanning» لإكمال تحديث صفاء.",
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
              textAlign = TextAlign.Center,
              lineHeight = 18.sp,
            )
            Button(
              onClick = { updateManager.launchApkInstaller(context, state.apkFile) },
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
              colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
            ) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("تثبيت التحديث الآن", fontWeight = FontWeight.Bold)
              }
            }
            TextButton(onClick = { updateManager.openReleaseInBrowser(context, state.release.releasePageUrl) }) {
              Text("أو التحميل عبر المتصفح", color = colors.primary)
            }
          }

          is SafaaUpdateState.Error -> {
            Text(
              text = state.message,
              style = MaterialTheme.typography.bodySmall,
              color = colors.error,
              textAlign = TextAlign.Center,
            )
            OutlinedButton(
              onClick = { updateManager.checkForUpdates(autoDownload = true, mandatory = state.mandatory) },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text("إعادة المحاولة الآن", fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { updateManager.openReleaseInBrowser(context) }) {
              Text("التحميل اليدوي من GitHub", color = colors.primary)
            }
          }

          else -> Unit
        }

        if (!isMandatory && state !is SafaaUpdateState.Downloading) {
          TextButton(onClick = { updateManager.dismissNonMandatory() }) {
            Text("لاحقاً", color = colors.onSurfaceVariant)
          }
        }
      }
    }
  }
}
