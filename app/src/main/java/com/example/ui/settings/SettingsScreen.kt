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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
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
import com.example.data.SponsorCategory
import com.example.data.VisualStrictness
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SponsorAmber
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.vision.VisualModelState
import com.example.web.WebViewUserAgentMode

@Composable
fun SettingsScreen(
  viewModel: SettingsViewModel,
  onShowToast: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val feedback by viewModel.feedback.collectAsStateWithLifecycle()
  val visualModelState by viewModel.visualModelState.collectAsStateWithLifecycle()

  // Hidden developer server dialog triggered ONLY after 7 consecutive taps on version footer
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
      .background(ObsidianBackground)
      .statusBarsPadding()
      .testTag("settings_screen_root"),
  ) {
    // Clean YouTube Dark Header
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
        color = TextPrimary,
      )
    }

    HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.65f))

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // 1. Safaa Visual Shield ("صفاء البصري" — 100% On-Device HaramBlur-Style Filtering)
      item(key = "section_visual_shield") {
        SettingsSectionCard(
          icon = Icons.Filled.VisibilityOff,
          title = stringResource(R.string.visual_shield_section_title),
        ) {
          SettingsToggleRow(
            title = stringResource(R.string.visual_shield_toggle_title),
            description = stringResource(R.string.visual_shield_toggle_desc),
            checked = settings.visualShieldEnabled,
            onCheckedChange = viewModel::setVisualShieldEnabled,
            testTag = "toggle_visual_shield",
          )

          if (settings.visualShieldEnabled) {
            HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))
            Spacer(modifier = Modifier.height(10.dp))

            Text(
              text = stringResource(R.string.visual_strictness_title),
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.Bold,
              color = TextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              VisualStrictness.entries.forEach { level ->
                QualityChip(
                  label = level.arabicLabel,
                  selected = settings.visualStrictness == level,
                  onClick = { viewModel.setVisualStrictness(level) },
                  modifier = Modifier
                    .weight(1f)
                    .testTag("visual_strictness_${level.id}"),
                )
              }
            }

            Spacer(modifier = Modifier.height(12.dp))
            VisualModelStatusCard(
              modelState = visualModelState,
              onDownloadOrRetry = { viewModel.downloadOrRetryVisualModel() },
            )
          }

          HorizontalDivider(
            color = ObsidianBorder.copy(alpha = 0.6f),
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
              color = TextSecondary,
              modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
              onClick = { showAddChannelDialog = true },
              border = BorderStroke(1.dp, AcousticEmerald.copy(alpha = 0.65f)),
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              modifier = Modifier.testTag("add_whitelist_channel_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, tint = AcousticEmerald, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("إضافة قناة", color = AcousticEmerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
          }

          if (settings.whitelistedChannels.isEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = stringResource(R.string.whitelist_channels_empty),
              style = MaterialTheme.typography.bodySmall,
              color = TextMuted,
            )
          } else {
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              settings.whitelistedChannels.sorted().forEach { channel ->
                Surface(
                  shape = RoundedCornerShape(10.dp),
                  color = ObsidianSurfaceElevated,
                  border = BorderStroke(1.dp, ObsidianBorder),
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
                        tint = AcousticEmerald,
                        modifier = Modifier.size(16.dp),
                      )
                      Spacer(modifier = Modifier.width(8.dp))
                      Text(
                        text = channel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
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
                        tint = StudioCoral,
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

      // 3. Audio & AI Isolation Preferences
      item(key = "section_ai_audio") {
        SettingsSectionCard(
          icon = Icons.Filled.GraphicEq,
          title = stringResource(R.string.audio_preferences_section_title),
        ) {
          SettingsToggleRow(
            title = stringResource(R.string.ai_default_toggle_title),
            description = stringResource(R.string.ai_default_toggle_desc),
            checked = settings.aiVocalsByDefault,
            onCheckedChange = viewModel::setAiVocalsByDefault,
            testTag = "toggle_ai_vocals_default",
          )
          HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.prefetch_shorts_toggle_title),
            description = stringResource(R.string.prefetch_shorts_toggle_desc),
            checked = settings.prefetchShortsEnabled,
            onCheckedChange = viewModel::setPrefetchShortsEnabled,
            testTag = "toggle_prefetch_shorts",
          )
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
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
          HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.sponsorblock_selfpromo),
            checked = settings.skipSelfPromo,
            onCheckedChange = { viewModel.setSponsorCategory(SponsorCategory.SELF_PROMO, it) },
            testTag = "toggle_sponsorblock_selfpromo",
          )
          HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))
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
                text = "المساحة المستخدمة حالياً: %.1f MB / 150 MB".format(cacheMb),
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Medium,
              )
              Text(
                text = "تُسرّع تشغيل الفيديوهات ومقاطع الريلز وتُقلّل استهلاك البيانات.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            OutlinedButton(
              onClick = { viewModel.clearLocalCache() },
              border = BorderStroke(1.dp, StudioCoral.copy(alpha = 0.6f)),
              modifier = Modifier.testTag("clear_local_cache_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                tint = StudioCoral,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = "تفريغ",
                color = StudioCoral,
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
          HorizontalDivider(color = ObsidianBorder.copy(alpha = 0.6f))
          SettingsToggleRow(
            title = stringResource(R.string.pass_cookies_title),
            description = stringResource(R.string.pass_cookies_desc),
            checked = settings.passCookiesToExtractor,
            onCheckedChange = viewModel::setPassCookiesToExtractor,
            testTag = "toggle_pass_cookies",
          )
        }
      }

      // 8. App Version Footer (7 consecutive taps unlocks hidden Developer Server dialog)
      item(key = "version_footer") {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = ObsidianSurface,
          border = BorderStroke(1.dp, ObsidianBorder.copy(alpha = 0.6f)),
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
                tint = AcousticEmerald,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(10.dp))
              Text(
                text = stringResource(R.string.app_version_label),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                fontWeight = FontWeight.Medium,
              )
            }
            Text(
              text = if (settings.hasDeveloperServerOverride) "مخصص" else "جاهز",
              style = MaterialTheme.typography.labelSmall,
              color = TextMuted,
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
      containerColor = ObsidianSurface,
      titleContentColor = TextPrimary,
      textContentColor = TextSecondary,
      title = { Text("إضافة قناة موثوقة", fontWeight = FontWeight.Bold) },
      text = {
        OutlinedTextField(
          value = draftChannel,
          onValueChange = { draftChannel = it },
          label = { Text("اسم القناة أو المعرّف (@handle)") },
          singleLine = true,
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AcousticEmerald,
            unfocusedBorderColor = ObsidianBorder,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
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
            containerColor = AcousticEmerald,
            contentColor = AcousticEmeraldDark,
          ),
        ) {
          Text("إضافة", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddChannelDialog = false }) {
          Text("إلغاء", color = TextSecondary)
        }
      },
    )
  }

  // Hidden 7-tap Developer Server Override Dialog (never visible to normal users)
  if (showDeveloperDialog) {
    var draftUrl by remember(settings.cloudApiBaseUrl) { mutableStateOf(settings.cloudApiBaseUrl) }
    var draftKey by remember(settings.cloudApiKey) { mutableStateOf(settings.cloudApiKey) }

    AlertDialog(
      onDismissRequest = { showDeveloperDialog = false },
      containerColor = ObsidianSurface,
      titleContentColor = TextPrimary,
      textContentColor = TextSecondary,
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
              focusedBorderColor = AcousticEmerald,
              unfocusedBorderColor = ObsidianBorder,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary,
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
              focusedBorderColor = AcousticEmerald,
              unfocusedBorderColor = ObsidianBorder,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary,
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
            containerColor = AcousticEmerald,
            contentColor = AcousticEmeraldDark,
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
            Text(stringResource(R.string.cloud_api_reset_button), color = StudioCoral)
          }
          TextButton(onClick = { showDeveloperDialog = false }) {
            Text("إغلاق", color = TextSecondary)
          }
        }
      },
    )
  }
}

@Composable
private fun VisualModelStatusCard(
  modelState: VisualModelState,
  onDownloadOrRetry: () -> Unit,
) {
  val colorScheme = MaterialTheme.colorScheme
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = colorScheme.surfaceVariant,
    border = BorderStroke(
      width = 1.dp,
      color = when (modelState) {
        VisualModelState.Ready -> colorScheme.primary.copy(alpha = 0.40f)
        is VisualModelState.FallbackMode -> colorScheme.tertiary.copy(alpha = 0.45f)
        else -> colorScheme.outline
      },
    ),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "نموذج الذكاء البصري المحلي (On-Device ONNX)",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface,
          )
          Spacer(modifier = Modifier.height(2.dp))
          val subtitle = when (modelState) {
            VisualModelState.Ready -> "جاهز ويعمل 100% محلياً على جهازك (ONNX)"
            is VisualModelState.Downloading -> "جاري التحميل لمرة واحدة (${modelState.progressPercent}%)..."
            is VisualModelState.FallbackMode -> modelState.reason
            VisualModelState.NotDownloaded -> "غير محمّل بعد — يُحمّل تلقائياً لمرة واحدة بالخلفية"
          }
          Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = when (modelState) {
              VisualModelState.Ready -> colorScheme.primary
              is VisualModelState.FallbackMode -> colorScheme.tertiary
              else -> colorScheme.onSurfaceVariant
            },
          )
        }

        if (modelState is VisualModelState.NotDownloaded || modelState is VisualModelState.FallbackMode) {
          Spacer(modifier = Modifier.width(8.dp))
          OutlinedButton(
            onClick = onDownloadOrRetry,
            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.65f)),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.testTag("download_visual_model_button"),
          ) {
            Icon(Icons.Filled.CloudDownload, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("تحميل", color = colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
          }
        }
      }

      if (modelState is VisualModelState.Downloading) {
        Spacer(modifier = Modifier.height(8.dp))
        LinearProgressIndicator(
          progress = { (modelState.progressPercent / 100f).coerceIn(0f, 1f) },
          modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(999.dp)),
          color = colorScheme.primary,
          trackColor = colorScheme.surface,
        )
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
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = ObsidianSurface,
    border = BorderStroke(1.dp, ObsidianBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = AcousticEmerald,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = TextPrimary,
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
        color = TextPrimary,
        fontWeight = FontWeight.Medium,
      )
      if (!description.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = description,
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary,
        )
      }
    }
    Spacer(modifier = Modifier.width(12.dp))
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      colors = SwitchDefaults.colors(
        checkedThumbColor = AcousticEmeraldDark,
        checkedTrackColor = AcousticEmerald,
        uncheckedTrackColor = ObsidianSurfaceElevated,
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
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(10.dp),
    color = if (selected) AcousticEmerald.copy(alpha = 0.16f) else ObsidianSurfaceElevated,
    border = BorderStroke(1.dp, if (selected) AcousticEmerald else ObsidianBorder),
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
        color = if (selected) AcousticEmerald else TextPrimary,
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
        selectedColor = AcousticEmerald,
        unselectedColor = TextSecondary,
      ),
    )
    Spacer(modifier = Modifier.width(6.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
      )
      Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
      )
    }
  }
}
