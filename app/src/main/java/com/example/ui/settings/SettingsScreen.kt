package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.SeparationQuality
import com.example.data.SponsorCategory
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldContainer
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TelemetryCyan
import com.example.web.WebViewUserAgentMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
  viewModel: SettingsViewModel,
  onNavigateBack: () -> Unit,
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val cacheDiag by viewModel.cacheDiagnostics.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(Unit) {
    viewModel.refreshCacheSize()
  }

  LaunchedEffect(cacheDiag.clearedMessage) {
    val msg = cacheDiag.clearedMessage ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(msg)
    viewModel.clearStatusMessage()
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = ObsidianBackground,
    contentWindowInsets = WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.titleLarge,
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier
              .size(48.dp)
              .testTag("settings_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.back_content_desc),
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = ObsidianBackground,
          titleContentColor = MaterialTheme.colorScheme.onBackground,
        ),
      )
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
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // Section 1: Hybrid Browser User-Agent (403 disallowed_useragent bypass)
        item(key = "hybrid_browser_section") {
          SettingsSectionCard(
            icon = Icons.Filled.Language,
            title = stringResource(R.string.hybrid_browser_section_title),
            accent = TelemetryCyan,
          ) {
            QualityModeOption(
              title = stringResource(R.string.ua_chrome_title),
              subtitle = stringResource(R.string.ua_chrome_desc),
              selected = settings.userAgentMode == WebViewUserAgentMode.CHROME_MOBILE,
              testTag = "ua_chrome_option",
              onClick = { viewModel.setUserAgentMode(WebViewUserAgentMode.CHROME_MOBILE) },
            )
            Spacer(Modifier.height(8.dp))
            QualityModeOption(
              title = stringResource(R.string.ua_firefox_title),
              subtitle = stringResource(R.string.ua_firefox_desc),
              selected = settings.userAgentMode == WebViewUserAgentMode.FIREFOX_ANDROID,
              testTag = "ua_firefox_option",
              onClick = { viewModel.setUserAgentMode(WebViewUserAgentMode.FIREFOX_ANDROID) },
            )
          }
        }

        // Section 2: Google Account Safety (NewPipe Cookie Isolation)
        item(key = "account_safety_section") {
          SettingsSectionCard(
            icon = Icons.Filled.Lock,
            title = stringResource(R.string.account_safety_title),
            accent = AcousticEmerald,
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                  text = stringResource(R.string.pass_cookies_title),
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                  text = stringResource(R.string.pass_cookies_desc),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = settings.passCookiesToExtractor,
                onCheckedChange = viewModel::setPassCookiesToExtractor,
                modifier = Modifier.testTag("switch_pass_cookies_extractor"),
                colors = SwitchDefaults.colors(
                  checkedThumbColor = AcousticEmeraldDark,
                  checkedTrackColor = AcousticEmerald,
                ),
              )
            }
          }
        }

        // Section 3: SponsorBlock Categories
        item(key = "sponsorblock_section") {
          SettingsSectionCard(
            icon = Icons.Filled.Shield,
            title = stringResource(R.string.sponsorblock_title),
            accent = SponsorAmber,
          ) {
            SponsorToggleRow(
              category = SponsorCategory.SPONSOR,
              title = stringResource(R.string.sponsorblock_sponsor),
              checked = settings.skipSponsor,
              testTag = "switch_sponsor_category",
              onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.SPONSOR, it) },
            )
            SponsorToggleRow(
              category = SponsorCategory.SELF_PROMO,
              title = stringResource(R.string.sponsorblock_selfpromo),
              checked = settings.skipSelfPromo,
              testTag = "switch_selfpromo_category",
              onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.SELF_PROMO, it) },
            )
            SponsorToggleRow(
              category = SponsorCategory.INTERACTION,
              title = stringResource(R.string.sponsorblock_interaction),
              checked = settings.skipInteraction,
              testTag = "switch_interaction_category",
              onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.INTERACTION, it) },
            )
          }
        }

        // Section 4: MDX-Net Quality & Overlap
        item(key = "ai_quality_section") {
          SettingsSectionCard(
            icon = Icons.Filled.GraphicEq,
            title = stringResource(R.string.ai_quality_title),
            accent = AcousticEmerald,
          ) {
            QualityModeOption(
              title = stringResource(R.string.ai_quality_ultra_fast),
              subtitle = stringResource(R.string.ai_quality_ultra_fast_desc),
              selected = settings.separationQuality == SeparationQuality.ULTRA_FAST,
              testTag = "quality_ultra_fast_option",
              onClick = { viewModel.setSeparationQuality(SeparationQuality.ULTRA_FAST) },
            )
            Spacer(Modifier.height(8.dp))
            QualityModeOption(
              title = stringResource(R.string.ai_quality_eco),
              subtitle = stringResource(R.string.ai_quality_eco_desc),
              selected = settings.separationQuality == SeparationQuality.ECO_FAST,
              testTag = "quality_eco_fast_option",
              onClick = { viewModel.setSeparationQuality(SeparationQuality.ECO_FAST) },
            )
            Spacer(Modifier.height(8.dp))
            QualityModeOption(
              title = stringResource(R.string.ai_quality_high),
              subtitle = stringResource(R.string.ai_quality_high_desc),
              selected = settings.separationQuality == SeparationQuality.HIGH_OVERLAP,
              testTag = "quality_high_overlap_option",
              onClick = { viewModel.setSeparationQuality(SeparationQuality.HIGH_OVERLAP) },
            )
          }
        }

        // Section 5: Disk LRU Cache
        item(key = "cache_section") {
          val usedMb = cacheDiag.usedBytes / (1024.0 * 1024.0)
          val maxMb = cacheDiag.maxBytes / (1024.0 * 1024.0)
          val fraction = (cacheDiag.usedBytes.toFloat() / cacheDiag.maxBytes.toFloat()).coerceIn(0f, 1f)

          SettingsSectionCard(
            icon = Icons.Filled.Storage,
            title = stringResource(R.string.cache_title),
            accent = MaterialTheme.colorScheme.secondary,
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = "المساحة المستخدمة للمقاطع المعزولة",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text = "%.1f / %.0f MB".format(usedMb, maxMb),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
              progress = { fraction },
              modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
              color = AcousticEmerald,
              trackColor = ObsidianSurfaceElevated,
            )
            Spacer(Modifier.height(12.dp))
            Button(
              onClick = viewModel::clearDiskCache,
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("clear_cache_button"),
              shape = RoundedCornerShape(12.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = StudioCoral.copy(alpha = 0.16f),
                contentColor = StudioCoral,
              ),
            ) {
              Icon(Icons.Filled.DeleteSweep, contentDescription = null)
              Spacer(Modifier.width(8.dp))
              Text(stringResource(R.string.cache_clear_button))
            }
          }
        }

        // Section 6: Bundled Model Configuration Diagnostics
        item(key = "model_diagnostics_section") {
          val cfg = viewModel.modelConfig
          SettingsSectionCard(
            icon = Icons.Filled.Memory,
            title = stringResource(R.string.model_info_title),
            accent = AcousticEmerald,
          ) {
            DiagnosticLine("النموذج", cfg.modelName)
            DiagnosticLine(
              "حالة المحرك",
              if (viewModel.isModelBundled) "Kim_Vocal_2.onnx مضمّن وجاهز محلياً" else "العزل الطيفي الفوري نشط (STFT DSP) · جاهز لـ ONNX",
            )
            DiagnosticLine("الدقة المختارة", cfg.precision)
            if (cfg.qualityGate.cpuSpeedX > 0.0) {
              DiagnosticLine(
                "سرعة CPU المقاسة",
                "%.2fx (RTF %.2f)".format(cfg.qualityGate.cpuSpeedX, cfg.qualityGate.cpuRtf),
              )
            }
            DiagnosticLine("أبعاد STFT", "n_fft=${cfg.nFft} · hop=${cfg.hopLength}")
            DiagnosticLine("أبعاد Tensor", "[1, 4, ${cfg.dimF}, ${cfg.dimT}]")
            DiagnosticLine("التردد والمعامل", "${cfg.sampleRate}Hz Stereo · compensate=${cfg.compensate}")
          }
        }
      }
    }
  }
}

@Composable
private fun SettingsSectionCard(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  accent: Color,
  content: @Composable () -> Unit,
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = ObsidianSurface),
    border = BorderStroke(1.dp, ObsidianBorder),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(
          modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.14f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
          )
        }
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      Spacer(Modifier.height(14.dp))
      content()
    }
  }
}

@Composable
private fun SponsorToggleRow(
  category: SponsorCategory,
  title: String,
  checked: Boolean,
  testTag: String,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.weight(1f),
    ) {
      Box(
        modifier = Modifier
          .size(10.dp)
          .clip(CircleShape)
          .background(Color(category.colorHex)),
      )
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(testTag),
      colors = SwitchDefaults.colors(
        checkedThumbColor = AcousticEmeraldDark,
        checkedTrackColor = AcousticEmerald,
      ),
    )
  }
}

@Composable
private fun QualityModeOption(
  title: String,
  subtitle: String,
  selected: Boolean,
  testTag: String,
  onClick: () -> Unit,
) {
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .clickable(onClick = onClick)
      .testTag(testTag),
    shape = RoundedCornerShape(14.dp),
    color = if (selected) AcousticEmeraldContainer.copy(alpha = 0.7f) else ObsidianSurfaceElevated,
    border = BorderStroke(1.dp, if (selected) AcousticEmerald else ObsidianBorder),
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
        contentDescription = null,
        tint = if (selected) AcousticEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}
