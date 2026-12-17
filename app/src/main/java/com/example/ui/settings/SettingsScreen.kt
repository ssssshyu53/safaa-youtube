package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.AppThemeMode
import com.example.data.AudioSeparationEngine
import com.example.data.LocalVocalModel
import com.example.data.MusicSuppressionStrength
import com.example.data.SponsorCategory
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.update.SafaaUpdateState
import com.example.vision.modesty.ModelStoreState
import com.example.vision.modesty.VerifiedModelStore
import com.example.web.WebViewUserAgentMode

@Composable
fun SettingsScreen(
  viewModel: SettingsViewModel,
  onShowToast: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val feedback by viewModel.feedback.collectAsStateWithLifecycle()
  val musiclessModelState by viewModel.musiclessModelState.collectAsStateWithLifecycle()
  val mdxNetModelState by viewModel.mdxNetModelState.collectAsStateWithLifecycle()
  val modestyModelState by viewModel.modestyModelState.collectAsStateWithLifecycle()
  val updateState by viewModel.updateState.collectAsStateWithLifecycle()
  val colors = MaterialTheme.colorScheme

  var versionTapCount by remember { mutableIntStateOf(0) }
  var showDeveloperDialog by remember { mutableStateOf(false) }
  var showAddChannelDialog by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    viewModel.refreshCacheSize()
  }

  LaunchedEffect(feedback.statusMessage) {
    val msg = feedback.statusMessage ?: return@LaunchedEffect
    onShowToast(msg)
    viewModel.clearStatusMessage()
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(colors.background)
      .statusBarsPadding()
      .testTag("settings_screen_root"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(R.string.settings_title),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = colors.onBackground,
      )
    }

    HorizontalDivider(color = colors.outline.copy(alpha = 0.65f))

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // 0. App Appearance ("المظهر: الوضع الليلي / النهاري / التلقائي")
      item(key = "section_theme_mode") {
        SettingsSectionCard(
          icon = Icons.Filled.DarkMode,
          title = stringResource(R.string.theme_section_title),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            AppThemeMode.entries.forEach { mode ->
              QualityChip(
                label = mode.arabicLabel,
                selected = settings.themeMode == mode,
                onClick = { viewModel.setThemeMode(mode) },
                modifier = Modifier
                  .weight(1f)
                  .testTag("theme_mode_${mode.id}"),
              )
            }
          }
        }
      }

      // 1. Safaa Visual Shield ("صفاء البصري" — Sawn Surgical Modesty + HaramBlur Fallback)
      item(key = "section_visual_shield") {
        SettingsSectionCard(
          icon = Icons.Filled.VisibilityOff,
          title = stringResource(R.string.visual_shield_section_title),
        ) {
          ModelStatusBanner(
            readyTitle = "صَون البصري جاهز (YuNet + YOLO11n-seg + InsightFace + NSFW)",
            downloadingPrefix = "جاري تجهيز نماذج التظليل الدقيق",
            notDownloadedText = "يُظلّل النساء تلقائياً (أو استخدام المحرك المدمج حالاً)",
            state = modestyModelState,
            fallbackReady = viewModel.isDualAiVisualShieldReady,
            onDownloadOrRetry = { viewModel.retryModestyModelsDownload() },
          )

          VisualShieldMode.entries.forEachIndexed { index, mode ->
            UserAgentRadioRow(
              title = mode.arabicTitle,
              description = mode.arabicDescription,
              selected = settings.visualShieldMode == mode,
              onClick = { viewModel.setVisualShieldMode(mode) },
              testTag = "visual_shield_mode_${mode.id}",
            )
            if (index < VisualShieldMode.entries.lastIndex) {
              HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
            }
          }

          if (settings.visualShieldMode != VisualShieldMode.MANUAL_ONLY) {
            HorizontalDivider(
              color = colors.outline.copy(alpha = 0.6f),
              modifier = Modifier.padding(vertical = 10.dp),
            )

            // Cover Style ("شكل الشخص / كامل الجسم / الوجه فقط / الشاشة كاملة")
            Text(
              text = stringResource(R.string.cover_style_title),
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
              color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              VisualShieldCoverStyle.entries.take(2).forEach { style ->
                QualityChip(
                  label = style.arabicLabel,
                  selected = settings.visualShieldCoverStyle == style,
                  onClick = { viewModel.setVisualShieldCoverStyle(style) },
                  modifier = Modifier
                    .weight(1f)
                    .testTag("visual_cover_style_${style.id}"),
                )
              }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              VisualShieldCoverStyle.entries.drop(2).forEach { style ->
                QualityChip(
                  label = style.arabicLabel,
                  selected = settings.visualShieldCoverStyle == style,
                  onClick = { viewModel.setVisualShieldCoverStyle(style) },
                  modifier = Modifier
                    .weight(1f)
                    .testTag("visual_cover_style_${style.id}"),
                )
              }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = settings.visualShieldCoverStyle.arabicDescription,
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
            )

            HorizontalDivider(
              color = colors.outline.copy(alpha = 0.6f),
              modifier = Modifier.padding(vertical = 10.dp),
            )

            SettingsToggleRow(
              title = stringResource(R.string.modesty_nsfw_toggle_title),
              description = stringResource(R.string.modesty_nsfw_toggle_desc),
              checked = settings.modestyNsfwEnabled,
              onCheckedChange = viewModel::setModestyNsfwEnabled,
              testTag = "toggle_modesty_nsfw",
            )

            HorizontalDivider(
              color = colors.outline.copy(alpha = 0.6f),
              modifier = Modifier.padding(vertical = 10.dp),
            )

            Text(
              text = stringResource(R.string.visual_strictness_title),
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
              color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              VisualShieldStrictness.entries.forEach { level ->
                QualityChip(
                  label = level.arabicLabel,
                  selected = settings.visualShieldStrictness == level,
                  onClick = { viewModel.setVisualShieldStrictness(level) },
                  modifier = Modifier
                    .weight(1f)
                    .testTag("visual_strictness_${level.id}"),
                )
              }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = settings.visualShieldStrictness.arabicDescription,
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
            )
          }

          HorizontalDivider(
            color = colors.outline.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = 10.dp),
          )
          SettingsToggleRow(
            title = stringResource(R.string.whitelist_auto_original_title),
            description = stringResource(R.string.whitelist_auto_original_desc),
            checked = settings.whitelistAutoOriginalAudio,
            onCheckedChange = viewModel::setWhitelistAutoOriginalAudio,
            testTag = "toggle_whitelist_auto_original",
          )
        }
      }

      // 2. Trusted Channels Whitelist ("القائمة البيضاء للقنوات")
      item(key = "section_whitelist_channels") {
        SettingsSectionCard(
          icon = Icons.Filled.VerifiedUser,
          title = stringResource(R.string.whitelist_channels_section_title),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.whitelist_channels_desc),
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
              modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
              onClick = { showAddChannelDialog = true },
              border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.65f)),
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              modifier = Modifier.testTag("add_whitelist_channel_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("إضافة قناة", color = colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
          }

          if (settings.whitelistedChannels.isEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = stringResource(R.string.whitelist_channels_empty),
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant.copy(alpha = 0.7f),
            )
          } else {
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              settings.whitelistedChannels.sorted().forEach { channel ->
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = colors.surfaceVariant,
                  border = BorderStroke(1.dp, colors.outline),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      modifier = Modifier.weight(1f),
                    ) {
                      Icon(
                        imageVector = Icons.Filled.VerifiedUser,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(16.dp),
                      )
                      Spacer(modifier = Modifier.width(8.dp))
                      Text(
                        text = channel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                    IconButton(
                      onClick = { viewModel.removeWhitelistedChannel(channel) },
                      modifier = Modifier.size(36.dp),
                    ) {
                      Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "إزالة القناة",
                        tint = colors.error,
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }

      // 3. Audio & AI Isolation Preferences (On-Device Spleeter Primary + Cloud Fallback)
      item(key = "section_ai_audio") {
        SettingsSectionCard(
          icon = Icons.Filled.GraphicEq,
          title = stringResource(R.string.audio_preferences_section_title),
        ) {
          Text(
            text = stringResource(R.string.separation_engine_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
          )
          Spacer(modifier = Modifier.height(4.dp))
          AudioSeparationEngine.entries.forEachIndexed { index, engine ->
            UserAgentRadioRow(
              title = engine.arabicTitle,
              description = engine.arabicDescription,
              selected = settings.audioSeparationEngine == engine,
              onClick = { viewModel.setAudioSeparationEngine(engine) },
              testTag = "audio_engine_${engine.id}",
            )
            if (index < AudioSeparationEngine.entries.lastIndex) {
              HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
            }
          }

          if (settings.audioSeparationEngine == AudioSeparationEngine.ON_DEVICE) {
            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
            Text(
              text = "نموذج العزل المحلي (على الجهاز)",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = colors.onSurface,
              modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            LocalVocalModel.entries.forEachIndexed { index, vocalModel ->
              UserAgentRadioRow(
                title = vocalModel.arabicLabel,
                description = vocalModel.arabicDescription,
                selected = settings.localVocalModel == vocalModel,
                onClick = { viewModel.setLocalVocalModel(vocalModel) },
                testTag = "local_vocal_model_${vocalModel.id}",
              )
              if (index < LocalVocalModel.entries.lastIndex) {
                HorizontalDivider(color = colors.outline.copy(alpha = 0.4f))
              }
            }

            Spacer(modifier = Modifier.height(8.dp))
            if (settings.localVocalModel == LocalVocalModel.MDX_NET_HQ) {
              ModelStatusBanner(
                readyTitle = "نموذج UVR MDX-Net 9703 جاهز محلياً (عزل احترافي)",
                downloadingPrefix = "جاري تحميل نموذج MDX-Net (~28 MB)",
                notDownloadedText = "جاهز لتحميل نموذج MDX-Net الاحترافي (~28 MB)",
                state = mdxNetModelState,
                fallbackReady = false,
                onDownloadOrRetry = { viewModel.retryMusiclessModelsDownload() },
              )
            } else {
              ModelStatusBanner(
                readyTitle = "نماذج Spleeter ONNX جاهزة محلياً (عزل سريع)",
                downloadingPrefix = "جاري تحميل نماذج Spleeter (~36 MB)",
                notDownloadedText = "جاهز لتحميل نماذج Spleeter السريعة (~36 MB)",
                state = musiclessModelState,
                fallbackReady = false,
                onDownloadOrRetry = { viewModel.retryMusiclessModelsDownload() },
              )
            }
          }

          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          Text(
            text = "قوة عزل الموسيقى (Spleeter AI)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            MusicSuppressionStrength.entries.forEach { level ->
              QualityChip(
                label = level.arabicLabel,
                selected = settings.musicSuppressionStrength == level,
                onClick = { viewModel.setMusicSuppressionStrength(level) },
                modifier = Modifier
                  .weight(1f)
                  .testTag("music_strength_${level.id}"),
              )
            }
          }
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = settings.musicSuppressionStrength.arabicDescription,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
          )

          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = "إلغاء الدبلجة التلقائية (الصوت الأصلي دائماً)",
            description = "يختار اللغة الأصلية للفيديو عند توفر مسارات صوتية مدبلجة آلياً من يوتيوب.",
            checked = settings.disableAutoDubbing,
            onCheckedChange = viewModel::setDisableAutoDubbing,
            testTag = "toggle_disable_auto_dubbing",
          )

          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.ai_default_toggle_title),
            description = stringResource(R.string.ai_default_toggle_desc),
            checked = settings.aiVocalsByDefault,
            onCheckedChange = viewModel::setAiVocalsByDefault,
            testTag = "toggle_ai_vocals_default",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.prefetch_shorts_toggle_title),
            description = stringResource(R.string.prefetch_shorts_toggle_desc),
            checked = settings.prefetchShortsEnabled,
            onCheckedChange = viewModel::setPrefetchShortsEnabled,
            testTag = "toggle_prefetch_shorts",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.data_saver_toggle_title),
            description = stringResource(R.string.data_saver_toggle_desc),
            checked = settings.dataSaverEnabled,
            onCheckedChange = viewModel::setDataSaverEnabled,
            testTag = "toggle_data_saver",
          )
        }
      }

      // 4. Default Video Quality Selector
      item(key = "section_quality") {
        SettingsSectionCard(
          icon = Icons.Filled.HighQuality,
          title = stringResource(R.string.default_quality_section_title),
        ) {
          val options = listOf(
            0 to stringResource(R.string.quality_auto_label),
            720 to "720p HD (H.264)",
            480 to "480p متوسطة (H.264)",
            360 to "360p موفّرة للبيانات (H.264)",
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            options.take(2).forEach { (height, label) ->
              QualityChip(
                label = label,
                selected = settings.defaultVideoQualityHeight == height,
                onClick = { viewModel.setDefaultVideoQualityHeight(height) },
                modifier = Modifier
                  .weight(1f)
                  .testTag("default_quality_$height"),
              )
            }
          }
          Spacer(modifier = Modifier.height(8.dp))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            options.drop(2).forEach { (height, label) ->
              QualityChip(
                label = label,
                selected = settings.defaultVideoQualityHeight == height,
                onClick = { viewModel.setDefaultVideoQualityHeight(height) },
                modifier = Modifier
                  .weight(1f)
                  .testTag("default_quality_$height"),
              )
            }
          }
        }
      }

      // 5. SponsorBlock Categories
      item(key = "section_sponsorblock") {
        SettingsSectionCard(
          icon = Icons.Filled.Shield,
          title = stringResource(R.string.sponsorblock_title),
        ) {
          SettingsToggleRow(
            title = stringResource(R.string.sponsorblock_sponsor),
            checked = settings.skipSponsor,
            onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.SPONSOR, it) },
            testTag = "toggle_sponsorblock_sponsor",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.sponsorblock_selfpromo),
            checked = settings.skipSelfPromo,
            onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.SELF_PROMO, it) },
            testTag = "toggle_sponsorblock_selfpromo",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.sponsorblock_interaction),
            checked = settings.skipInteraction,
            onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.INTERACTION, it) },
            testTag = "toggle_sponsorblock_interaction",
          )
        }
      }

      // 6. Local Disk Cache (150 MB SimpleCache + Temp Uploads)
      item(key = "section_cache") {
        SettingsSectionCard(
          icon = Icons.Filled.Bolt,
          title = stringResource(R.string.local_cache_title),
        ) {
          val cacheMb = feedback.totalCacheBytes / (1024.0 * 1024.0)
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "المساحة المستخدمة حالياً: %.1f MB / 150 MB".format(java.util.Locale.US, cacheMb),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Medium,
              )
              Text(
                text = "تُسرّع تشغيل الفيديوهات ومقاطع الريلز وتُقلّل استهلاك البيانات.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            OutlinedButton(
              onClick = { viewModel.clearLocalCache() },
              border = BorderStroke(1.dp, colors.error.copy(alpha = 0.6f)),
              modifier = Modifier.testTag("clear_local_cache_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                tint = colors.error,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = "تفريغ",
                color = colors.error,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }

      // 7. Embedded Browser User-Agent & Account Safety
      item(key = "section_browser") {
        SettingsSectionCard(
          icon = Icons.Filled.Language,
          title = stringResource(R.string.hybrid_browser_section_title),
        ) {
          UserAgentRadioRow(
            title = stringResource(R.string.ua_chrome_title),
            description = stringResource(R.string.ua_chrome_desc),
            selected = settings.userAgentMode == WebViewUserAgentMode.CHROME_MOBILE,
            onClick = { viewModel.setUserAgentMode(WebViewUserAgentMode.CHROME_MOBILE) },
            testTag = "ua_chrome_option",
          )
          UserAgentRadioRow(
            title = stringResource(R.string.ua_firefox_title),
            description = stringResource(R.string.ua_firefox_desc),
            selected = settings.userAgentMode == WebViewUserAgentMode.FIREFOX_ANDROID,
            onClick = { viewModel.setUserAgentMode(WebViewUserAgentMode.FIREFOX_ANDROID) },
            testTag = "ua_firefox_option",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.pass_cookies_title),
            description = stringResource(R.string.pass_cookies_desc),
            checked = settings.passCookiesToExtractor,
            onCheckedChange = viewModel::setPassCookiesToExtractor,
            testTag = "toggle_pass_cookies",
          )
        }
      }

      // 7b. GitHub Releases Auto-Update & Mandatory Version Guard
      item(key = "section_updates") {
        SettingsSectionCard(
          icon = Icons.Filled.SystemUpdate,
          title = "التحديثات التلقائية (GitHub Releases)",
        ) {
          SettingsToggleRow(
            title = "التحقق والتنزيل التلقائي للتحديثات",
            description = "يفحص أحدث إصدار رسمي على GitHub عند تشغيل التطبيق ويُنزّله تلقائياً.",
            checked = settings.autoUpdateEnabled,
            onCheckedChange = viewModel::setAutoUpdateEnabled,
            testTag = "toggle_auto_update",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = "التحديث الإجباري عند توفر نسخة أحدث",
            description = "يُلزم بتثبيت النسخة الأحدث لضمان عمل محركات يوتيوب والعزل دون أعطال.",
            checked = settings.mandatoryUpdateEnforced,
            onCheckedChange = viewModel::setMandatoryUpdateEnforced,
            testTag = "toggle_mandatory_update",
          )
          HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
          Spacer(modifier = Modifier.height(6.dp))
          OutlinedButton(
            onClick = { viewModel.checkForUpdatesNow() },
            border = BorderStroke(1.dp, colors.primary),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("check_updates_now_button"),
          ) {
            Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = when (val st = updateState) {
                is SafaaUpdateState.Checking -> "جاري الفحص عن التحديثات..."
                is SafaaUpdateState.UpToDate -> "أنت على أحدث إصدار — فحص مجدداً"
                is SafaaUpdateState.Downloading -> "جاري التنزيل ${st.progressPercent}%..."
                is SafaaUpdateState.ReadyToInstall -> "تثبيت التحديث v${st.release.displayVersion}"
                is SafaaUpdateState.PermissionRequired -> "منح صلاحية التثبيت ثم المتابعة"
                is SafaaUpdateState.Available -> "تحديث متوفر v${st.release.displayVersion} — تنزيل"
                else -> "التحقق من التحديثات الآن"
              },
              color = colors.primary,
              fontWeight = FontWeight.Bold,
            )
          }
          if (updateState is SafaaUpdateState.Error) {
            val err = updateState as SafaaUpdateState.Error
            Spacer(Modifier.height(6.dp))
            Text(
              text = err.message,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.padding(horizontal = 4.dp),
            )
          }
        }
      }

      // 8. App Version Footer (7 consecutive taps unlocks hidden Developer Server dialog)
      item(key = "version_footer") {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = colors.surface,
          border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.6f)),
          modifier = Modifier
            .fillMaxWidth()
            .clickable {
              versionTapCount++
              if (versionTapCount >= 7) {
                versionTapCount = 0
                showDeveloperDialog = true
              }
            }
            .testTag("settings_version_footer"),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(
                imageVector = Icons.Filled.Security,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(10.dp))
              Text(
                text = stringResource(R.string.app_version_label),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
              )
            }
            Text(
              text = if (settings.hasDeveloperServerOverride) "مخصص" else "جاهز",
              style = MaterialTheme.typography.labelSmall,
              color = colors.onSurfaceVariant.copy(alpha = 0.7f),
            )
          }
        }
      }
    }
  }

  // Add Whitelisted Channel Dialog
  if (showAddChannelDialog) {
    var draftChannel by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { showAddChannelDialog = false },
      containerColor = colors.surface,
      titleContentColor = colors.onSurface,
      textContentColor = colors.onSurfaceVariant,
      title = { Text("إضافة قناة موثوقة", fontWeight = FontWeight.Bold) },
      text = {
        OutlinedTextField(
          value = draftChannel,
          onValueChange = { draftChannel = it },
          label = { Text("اسم القناة أو المعرّف (@handle)") },
          singleLine = true,
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
          ),
          modifier = Modifier.fillMaxWidth(),
        )
      },
      confirmButton = {
        Button(
          onClick = {
            if (draftChannel.isNotBlank()) {
              viewModel.addWhitelistedChannel(draftChannel)
              showAddChannelDialog = false
            }
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
          ),
        ) {
          Text("إضافة", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddChannelDialog = false }) {
          Text("إلغاء", color = colors.onSurfaceVariant)
        }
      },
    )
  }

  // Hidden 7-tap Developer Server Override Dialog
  if (showDeveloperDialog) {
    var draftUrl by remember(settings.cloudApiBaseUrl) { mutableStateOf(settings.cloudApiBaseUrl) }
    var draftKey by remember(settings.cloudApiKey) { mutableStateOf(settings.cloudApiKey) }

    AlertDialog(
      onDismissRequest = { showDeveloperDialog = false },
      containerColor = colors.surface,
      titleContentColor = colors.onSurface,
      textContentColor = colors.onSurfaceVariant,
      title = {
        Text(
          text = stringResource(R.string.developer_server_title),
          fontWeight = FontWeight.Bold,
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          OutlinedTextField(
            value = draftUrl,
            onValueChange = { draftUrl = it },
            label = { Text(stringResource(R.string.cloud_api_url_label)) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = colors.primary,
              unfocusedBorderColor = colors.outline,
              focusedTextColor = colors.onSurface,
              unfocusedTextColor = colors.onSurface,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("dev_worker_url_input"),
          )
          OutlinedTextField(
            value = draftKey,
            onValueChange = { draftKey = it },
            label = { Text(stringResource(R.string.cloud_api_key_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = colors.primary,
              unfocusedBorderColor = colors.outline,
              focusedTextColor = colors.onSurface,
              unfocusedTextColor = colors.onSurface,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("dev_worker_key_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.saveDeveloperServerOverride(draftUrl, draftKey)
            showDeveloperDialog = false
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
          ),
          modifier = Modifier.testTag("dev_server_save_button"),
        ) {
          Text(stringResource(R.string.cloud_api_save_button), fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        Row {
          TextButton(
            onClick = {
              viewModel.resetDeveloperServerOverride()
              showDeveloperDialog = false
            },
          ) {
            Text(stringResource(R.string.cloud_api_reset_button), color = colors.error)
          }
          TextButton(onClick = { showDeveloperDialog = false }) {
            Text("إغلاق", color = colors.onSurfaceVariant)
          }
        }
      },
    )
  }
}

@Composable
private fun ModelStatusBanner(
  readyTitle: String,
  downloadingPrefix: String,
  notDownloadedText: String,
  state: ModelStoreState,
  fallbackReady: Boolean,
  onDownloadOrRetry: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  when (state.status) {
    VerifiedModelStore.Status.READY -> {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.primary.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.Shield,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = readyTitle,
            style = MaterialTheme.typography.labelSmall,
            color = colors.primary,
            fontWeight = FontWeight.Bold,
          )
        }
      }
    }

    VerifiedModelStore.Status.DOWNLOADING -> {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.primary.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 10.dp),
      ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
          Text(
            text = "$downloadingPrefix (${state.progressPercent}%)",
            style = MaterialTheme.typography.labelSmall,
            color = colors.primary,
            fontWeight = FontWeight.Bold,
          )
          Spacer(modifier = Modifier.height(6.dp))
          LinearProgressIndicator(
            progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier
              .fillMaxWidth()
              .height(4.dp)
              .clip(RoundedCornerShape(999.dp)),
            color = colors.primary,
            trackColor = colors.surfaceVariant,
          )
        }
      }
    }

    VerifiedModelStore.Status.FAILED -> {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.error.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = state.error ?: "تعذّر تحميل النماذج المحلية",
            style = MaterialTheme.typography.labelSmall,
            color = colors.error,
            modifier = Modifier.weight(1f),
          )
          Spacer(modifier = Modifier.width(8.dp))
          TextButton(onClick = onDownloadOrRetry) {
            Text(stringResource(R.string.retry_download_models), color = colors.primary, fontSize = 11.sp)
          }
        }
      }
    }

    VerifiedModelStore.Status.NOT_DOWNLOADED -> {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.surfaceVariant,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = if (fallbackReady) {
              "المحرك الاحتياطي المدمج نشط (NudeNet v3) — اضغط لتحميل التظليل الدقيق"
            } else {
              notDownloadedText
            },
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
          )
          Spacer(modifier = Modifier.width(8.dp))
          OutlinedButton(
            onClick = onDownloadOrRetry,
            border = BorderStroke(1.dp, colors.primary),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
          ) {
            Icon(Icons.Filled.Download, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("تحميل", color = colors.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
          }
        }
      }
    }
  }
}

@Composable
private fun SettingsSectionCard(
  icon: ImageVector,
  title: String,
  content: @Composable () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = colors.surface,
    border = BorderStroke(1.dp, colors.outline),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = colors.primary,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = colors.onSurface,
        )
      }
      Spacer(modifier = Modifier.height(12.dp))
      content()
    }
  }
}

@Composable
private fun SettingsToggleRow(
  title: String,
  description: String? = null,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable { onCheckedChange(!checked) }
      .padding(vertical = 8.dp)
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurface,
        fontWeight = FontWeight.Medium,
      )
      if (!description.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = description,
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
        )
      }
    }
    Spacer(modifier = Modifier.width(12.dp))
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      colors = SwitchDefaults.colors(
        checkedThumbColor = colors.onPrimary,
        checkedTrackColor = colors.primary,
        uncheckedTrackColor = colors.surfaceVariant,
      ),
    )
  }
}

@Composable
private fun QualityChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(10.dp),
    color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant,
    border = BorderStroke(1.dp, if (selected) colors.primary else colors.outline),
    modifier = modifier.height(44.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 8.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        color = if (selected) colors.primary else colors.onSurface,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun UserAgentRadioRow(
  title: String,
  description: String,
  selected: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(vertical = 6.dp)
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(
      selected = selected,
      onClick = onClick,
      colors = RadioButtonDefaults.colors(
        selectedColor = colors.primary,
        unselectedColor = colors.onSurfaceVariant,
      ),
    )
    Spacer(modifier = Modifier.width(6.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = colors.onSurface,
      )
      Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
    }
  }
}
