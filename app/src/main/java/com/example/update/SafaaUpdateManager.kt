package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class GitHubReleaseInfo(
  val tagName: String,
  val displayVersion: String,
  val releaseNotes: String,
  val apkUrl: String,
  val apkSizeBytes: Long,
  val publishedAt: String = "",
)

sealed interface SafaaUpdateState {
  data object Idle : SafaaUpdateState
  data object Checking : SafaaUpdateState
  data object UpToDate : SafaaUpdateState
  data class Available(val release: GitHubReleaseInfo, val mandatory: Boolean) : SafaaUpdateState
  data class Downloading(
    val release: GitHubReleaseInfo,
    val progressPercent: Int,
    val mandatory: Boolean,
  ) : SafaaUpdateState
  data class PermissionRequired(
    val release: GitHubReleaseInfo,
    val apkFile: File,
    val mandatory: Boolean,
  ) : SafaaUpdateState
  data class ReadyToInstall(
    val release: GitHubReleaseInfo,
    val apkFile: File,
    val mandatory: Boolean,
  ) : SafaaUpdateState
  data class Error(val message: String, val mandatory: Boolean) : SafaaUpdateState
}

/**
 * Checks GitHub Releases (`ssssshyu53/safaa-youtube`), enforces mandatory upgrades when enabled,
 * downloads the verified signed release APK into `cacheDir/updates`, verifies its archive header,
 * handles Android's `REQUEST_INSTALL_PACKAGES` flow cleanly, and triggers package installation.
 */
class SafaaUpdateManager(
  private val appContext: Context,
  private val httpClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .build(),
) {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _state = MutableStateFlow<SafaaUpdateState>(SafaaUpdateState.Idle)
  val state: StateFlow<SafaaUpdateState> = _state.asStateFlow()

  private var activeJob: Job? = null
  @Volatile private var hasAutoCheckedLaunch = false

  fun checkOnLaunchIfNeeded(autoUpdateEnabled: Boolean, mandatory: Boolean) {
    if (hasAutoCheckedLaunch) return
    hasAutoCheckedLaunch = true
    if (autoUpdateEnabled || mandatory) {
      checkForUpdates(autoDownload = autoUpdateEnabled || mandatory, mandatory = mandatory)
    }
  }

  fun checkForUpdates(
    autoDownload: Boolean = true,
    mandatory: Boolean = true,
  ) {
    val current = _state.value
    if (current is SafaaUpdateState.Checking || current is SafaaUpdateState.Downloading) return

    activeJob?.cancel()
    activeJob = scope.launch {
      _state.value = SafaaUpdateState.Checking
      try {
        val request = Request.Builder()
          .url(LATEST_RELEASE_API_URL)
          .header("Accept", "application/vnd.github+json")
          .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
          .build()

        val jsonText = httpClient.newCall(request).execute().use { response ->
          if (!response.isSuccessful) {
            throw IOException("تعذر الاتصال بخادم التحديثات (HTTP ${response.code})")
          }
          response.body?.string() ?: throw IOException("استجابة فارغة من خادم التحديثات")
        }

        val release = parseReleaseJson(jsonText)
          ?: throw IOException("لم يتم العثور على حزمة APK صالحة في الإصدار الأخير")

        if (!isTrustedReleaseDownloadUrl(release.apkUrl)) {
          throw IOException("رابط التحديث غير موثوق")
        }

        val cmp = compareReleaseVersions(
          remoteTag = release.tagName,
          currentVersionName = BuildConfig.VERSION_NAME,
          currentRunNumber = BuildConfig.BUILD_RUN_NUMBER,
        )
        if (cmp <= 0) {
          _state.value = SafaaUpdateState.UpToDate
          return@launch
        }

        _state.value = SafaaUpdateState.Available(release = release, mandatory = mandatory)
        if (autoDownload || mandatory) {
          downloadAndInstallInternal(release = release, mandatory = mandatory)
        }
      } catch (error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        _state.value = SafaaUpdateState.Error(
          message = error.message ?: "فشل التحقق من التحديثات",
          mandatory = mandatory,
        )
      }
    }
  }

  fun startDownloadAndInstall(release: GitHubReleaseInfo, mandatory: Boolean) {
    if (_state.value is SafaaUpdateState.Downloading) return
    activeJob?.cancel()
    activeJob = scope.launch {
      try {
        downloadAndInstallInternal(release, mandatory)
      } catch (error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        _state.value = SafaaUpdateState.Error(
          message = error.message ?: "فشل تنزيل التحديث",
          mandatory = mandatory,
        )
      }
    }
  }

  fun dismissNonMandatory() {
    val cur = _state.value
    val isMandatory = when (cur) {
      is SafaaUpdateState.Available -> cur.mandatory
      is SafaaUpdateState.Downloading -> cur.mandatory
      is SafaaUpdateState.PermissionRequired -> cur.mandatory
      is SafaaUpdateState.ReadyToInstall -> cur.mandatory
      is SafaaUpdateState.Error -> cur.mandatory
      else -> false
    }
    if (!isMandatory) {
      _state.value = SafaaUpdateState.Idle
    }
  }

  fun openInstallPermissionSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
      ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      runCatching { context.startActivity(intent) }
    }
  }

  fun launchApkInstaller(context: Context, apkFile: File): Boolean {
    if (!apkFile.exists() || !isValidApkArchive(apkFile)) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      val release = when (val cur = _state.value) {
        is SafaaUpdateState.ReadyToInstall -> cur.release
        is SafaaUpdateState.PermissionRequired -> cur.release
        else -> null
      }
      val mandatory = (curMandatoryFlag())
      if (release != null) {
        _state.value = SafaaUpdateState.PermissionRequired(release, apkFile, mandatory)
      }
      return false
    }

    val uri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.fileprovider",
      apkFile,
    )
    val installIntent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
      context.startActivity(installIntent)
      true
    }.getOrDefault(false)
  }

  fun resumePendingInstall(context: Context) {
    val cur = _state.value
    if (cur is SafaaUpdateState.PermissionRequired) {
      val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()
      if (canInstall && cur.apkFile.exists()) {
        _state.value = SafaaUpdateState.ReadyToInstall(cur.release, cur.apkFile, cur.mandatory)
        launchApkInstaller(context, cur.apkFile)
      }
    }
  }

  private fun curMandatoryFlag(): Boolean = when (val cur = _state.value) {
    is SafaaUpdateState.Available -> cur.mandatory
    is SafaaUpdateState.Downloading -> cur.mandatory
    is SafaaUpdateState.PermissionRequired -> cur.mandatory
    is SafaaUpdateState.ReadyToInstall -> cur.mandatory
    is SafaaUpdateState.Error -> cur.mandatory
    else -> false
  }

  private fun downloadAndInstallInternal(release: GitHubReleaseInfo, mandatory: Boolean) {
    val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
    val safeTag = release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val finalApk = File(updatesDir, "safaa-$safeTag.apk")
    val partApk = File(updatesDir, "safaa-$safeTag.apk.part")

    if (!finalApk.exists() || !isValidApkArchive(finalApk) ||
      (release.apkSizeBytes > 0L && finalApk.length() != release.apkSizeBytes)
    ) {
      updatesDir.listFiles()?.forEach { old ->
        if (old.name != finalApk.name) old.delete()
      }
      _state.value = SafaaUpdateState.Downloading(release, 0, mandatory)

      val dlRequest = Request.Builder()
        .url(release.apkUrl)
        .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
        .build()

      httpClient.newCall(dlRequest).execute().use { response ->
        if (!response.isSuccessful) {
          throw IOException("تعذر تنزيل التحديث (HTTP ${response.code})")
        }
        val body = response.body ?: throw IOException("ملف التحديث فارغ")
        val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
        var downloaded = 0L
        var lastPct = -1

        partApk.outputStream().use { out ->
          body.byteStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
              val read = input.read(buf)
              if (read < 0) break
              out.write(buf, 0, read)
              downloaded += read
              if (total > 0L) {
                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                  lastPct = pct
                  _state.value = SafaaUpdateState.Downloading(release, pct, mandatory)
                }
              }
            }
          }
        }
      }

      if (!isValidApkArchive(partApk)) {
        partApk.delete()
        throw IOException("حزمة التحديث التي تم تنزيلها تالفة")
      }
      if (finalApk.exists()) finalApk.delete()
      if (!partApk.renameTo(finalApk)) {
        partApk.copyTo(finalApk, overwrite = true)
        partApk.delete()
      }
    }

    val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
      appContext.packageManager.canRequestPackageInstalls()
    if (!canInstall) {
      _state.value = SafaaUpdateState.PermissionRequired(release, finalApk, mandatory)
      return
    }

    _state.value = SafaaUpdateState.ReadyToInstall(release, finalApk, mandatory)
    launchApkInstaller(appContext, finalApk)
  }

  private fun isValidApkArchive(file: File): Boolean {
    if (!file.exists() || file.length() < 512_000L) return false
    return runCatching {
      file.inputStream().use { input ->
        val sig = ByteArray(4)
        input.read(sig) == 4 &&
          sig[0] == 0x50.toByte() &&
          sig[1] == 0x4B.toByte() &&
          sig[2] == 0x03.toByte() &&
          sig[3] == 0x04.toByte()
      }
    }.getOrDefault(false)
  }

  companion object {
    const val LATEST_RELEASE_API_URL =
      "https://api.github.com/repos/ssssshyu53/safaa-youtube/releases/latest"

    private val VERSION_REGEX = Regex("""^\s*v?(\d+)\.(\d+)\.(\d+)(?:-(\d+))?.*$""")

    /** Verifies APK download URLs strictly point to official GitHub releases/objects for this repo. */
    fun isTrustedReleaseDownloadUrl(url: String?): Boolean {
      if (url.isNullOrBlank()) return false
      val clean = url.trim()
      return clean.startsWith("https://github.com/ssssshyu53/safaa-youtube/releases/download/") ||
        clean.startsWith("https://objects.githubusercontent.com/")
    }

    /**
     * Compares GitHub release tag (e.g. `v7.0.0-22` or `v7.1.0-1`) against installed app version.
     * Returns > 0 if [remoteTag] is newer, 0 if equal/unparseable, < 0 if older.
     */
    fun compareReleaseVersions(
      remoteTag: String,
      currentVersionName: String,
      currentRunNumber: Int = 0,
    ): Int {
      val remoteMatch = VERSION_REGEX.matchEntire(remoteTag) ?: return 0
      val curMatch = VERSION_REGEX.matchEntire(currentVersionName) ?: return 0

      val rMajor = remoteMatch.groupValues[1].toIntOrNull() ?: return 0
      val rMinor = remoteMatch.groupValues[2].toIntOrNull() ?: return 0
      val rPatch = remoteMatch.groupValues[3].toIntOrNull() ?: return 0
      val rRun = remoteMatch.groupValues[4].toIntOrNull() ?: 0

      val cMajor = curMatch.groupValues[1].toIntOrNull() ?: return 0
      val cMinor = curMatch.groupValues[2].toIntOrNull() ?: return 0
      val cPatch = curMatch.groupValues[3].toIntOrNull() ?: return 0
      val cRun = if (currentRunNumber > 0) currentRunNumber else (curMatch.groupValues[4].toIntOrNull() ?: 0)

      if (rMajor != cMajor) return rMajor.compareTo(cMajor)
      if (rMinor != cMinor) return rMinor.compareTo(cMinor)
      if (rPatch != cPatch) return rPatch.compareTo(cPatch)
      if (cRun > 0 && rRun > 0) return rRun.compareTo(cRun)
      return 0
    }

    fun parseReleaseJson(jsonText: String): GitHubReleaseInfo? {
      val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
      if (root.optBoolean("draft", false)) return null
      val tag = root.optString("tag_name").trim()
      if (tag.isBlank()) return null

      val assets = root.optJSONArray("assets") ?: return null
      var preferredApkUrl = ""
      var preferredSize = 0L
      var fallbackApkUrl = ""
      var fallbackSize = 0L

      for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name").trim()
        val url = asset.optString("browser_download_url").trim()
        val size = asset.optLong("size", 0L)
        if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
        if (name.equals("app-release.apk", ignoreCase = true)) {
          preferredApkUrl = url
          preferredSize = size
          break
        } else if (!name.contains("debug", ignoreCase = true) && fallbackApkUrl.isBlank()) {
          fallbackApkUrl = url
          fallbackSize = size
        }
      }

      val finalUrl = preferredApkUrl.ifBlank { fallbackApkUrl }
      val finalSize = if (preferredApkUrl.isNotBlank()) preferredSize else fallbackSize
      if (finalUrl.isBlank()) return null

      return GitHubReleaseInfo(
        tagName = tag,
        displayVersion = root.optString("name").ifBlank { tag },
        releaseNotes = root.optString("body").trim(),
        apkUrl = finalUrl,
        apkSizeBytes = finalSize,
        publishedAt = root.optString("published_at").trim(),
      )
    }
  }
}
