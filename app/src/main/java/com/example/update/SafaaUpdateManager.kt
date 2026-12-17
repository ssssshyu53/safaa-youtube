package com.example.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class GitHubReleaseInfo(
  val tagName: String,
  val displayVersion: String,
  val releaseNotes: String,
  val apkUrl: String,
  val apkSizeBytes: Long,
  val publishedAt: String = "",
  val expectedSha256: String? = null,
  val releasePageUrl: String = "https://github.com/ssssshyu53/safaa-youtube/releases/latest",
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
  data class Error(
    val message: String,
    val mandatory: Boolean,
    val isBlocking: Boolean = false,
  ) : SafaaUpdateState
}

/**
 * Resilient in-app auto-updater inspired by Sawn's `UpdateApkVerifier` & `UpdateInstallHelper`:
 * - Checks 3 independent sources (`version.json` on GitHub Pages CDN -> raw GitHub -> `releases/latest`
 *   HTTP redirect -> GitHub Releases API) so shared mobile carrier CGNAT rate-limits never break updates.
 * - Uses its own isolated `OkHttpClient` with resumable `Range:` `.part` downloads and retry.
 * - Verifies ZIP magic header, package name match, SHA-256 (when provided), and signing certificate
 *   fingerprint match before invoking PackageInstaller with `ClipData` + `FileProvider`.
 * - Never blocks the user out of the app when merely checking for updates fails offline.
 */
class SafaaUpdateManager(
  private val appContext: Context,
  private val httpClient: OkHttpClient = defaultUpdateHttpClient(),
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
      var confirmedRelease: GitHubReleaseInfo? = null
      try {
        val release = fetchLatestReleaseMultiSource()
          ?: throw IOException("لم يتم العثور على إصدار APK متاح حالياً")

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

        confirmedRelease = release
        _state.value = SafaaUpdateState.Available(release = release, mandatory = mandatory)
        if (autoDownload || mandatory) {
          downloadAndInstallInternal(release = release, mandatory = mandatory)
        }
      } catch (error: Throwable) {
        if (error is CancellationException) throw error
        _state.value = SafaaUpdateState.Error(
          message = error.message ?: "فشل التحقق من التحديثات",
          mandatory = mandatory,
          // Never trap the user on startup just because an update check had transient network issues.
          isBlocking = confirmedRelease != null && mandatory,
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
        if (error is CancellationException) throw error
        _state.value = SafaaUpdateState.Error(
          message = error.message ?: "فشل تنزيل التحديث",
          mandatory = mandatory,
          isBlocking = mandatory,
        )
      }
    }
  }

  fun dismissNonMandatory() {
    val cur = _state.value
    val isBlocking = (cur as? SafaaUpdateState.Error)?.isBlocking
      ?: when (cur) {
        is SafaaUpdateState.Available -> cur.mandatory
        is SafaaUpdateState.Downloading -> cur.mandatory
        is SafaaUpdateState.PermissionRequired -> cur.mandatory
        is SafaaUpdateState.ReadyToInstall -> cur.mandatory
        else -> false
      }
    if (!isBlocking) {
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

  fun openReleaseInBrowser(context: Context, releaseUrl: String = RELEASES_PAGE_URL) {
    val target = if (releaseUrl.startsWith("https://github.com/ssssshyu53/safaa-youtube/")) {
      releaseUrl
    } else {
      RELEASES_PAGE_URL
    }
    runCatching {
      context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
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
      val mandatory = curMandatoryFlag()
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
      clipData = ClipData.newRawUri("Safaa Update", uri)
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

  private fun fetchLatestReleaseMultiSource(): GitHubReleaseInfo? {
    // Tier 1: Zero rate limit static manifest on GitHub Pages CDN + raw.githubusercontent mirror
    for (manifestUrl in listOf(PAGES_VERSION_JSON_URL, RAW_VERSION_JSON_URL)) {
      val req = Request.Builder()
        .url(manifestUrl)
        .header("Accept", "application/json")
        .header("Cache-Control", "no-cache")
        .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
        .build()
      val candidate = runCatching {
        httpClient.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return@use null
          parseVersionJson(resp.body?.string().orEmpty())
        }
      }.getOrNull()
      if (candidate != null) return candidate
    }

    // Tier 2: Zero API rate limit GitHub Releases web redirect (immune to API 403 limits)
    val noRedirectClient = httpClient.newBuilder()
      .followRedirects(false)
      .followSslRedirects(false)
      .build()
    val redirectCandidate = runCatching {
      val req = Request.Builder()
        .url(RELEASES_PAGE_URL)
        .head()
        .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
        .build()
      val tag = noRedirectClient.newCall(req).execute().use { resp ->
        extractTagFromLatestRedirectUrl(resp.header("Location"))
      } ?: return@runCatching null

      var apkUrl = "https://github.com/ssssshyu53/safaa-youtube/releases/download/$tag/Safaa.apk"
      var size = httpClient.newCall(
        Request.Builder().url(apkUrl).head()
          .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
          .build(),
      ).execute().use { headResp ->
        if (headResp.isSuccessful) headResp.header("Content-Length")?.toLongOrNull() ?: 0L else -1L
      }
      if (size < 0L) {
        apkUrl = "https://github.com/ssssshyu53/safaa-youtube/releases/download/$tag/app-release.apk"
        size = httpClient.newCall(
          Request.Builder().url(apkUrl).head()
            .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
            .build(),
        ).execute().use { headResp ->
          if (!headResp.isSuccessful) return@runCatching null
          headResp.header("Content-Length")?.toLongOrNull() ?: 0L
        }
      }
      GitHubReleaseInfo(
        tagName = tag,
        displayVersion = "Safaa $tag",
        releaseNotes = "إصدار صفاء الرسمي ($tag).",
        apkUrl = apkUrl,
        apkSizeBytes = size,
        releasePageUrl = "https://github.com/ssssshyu53/safaa-youtube/releases/tag/$tag",
      )
    }.getOrNull()
    if (redirectCandidate != null) return redirectCandidate

    // Tier 3: Official GitHub REST API fallback
    val apiReq = Request.Builder()
      .url(LATEST_RELEASE_API_URL)
      .header("Accept", "application/vnd.github+json")
      .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
      .build()
    return runCatching {
      httpClient.newCall(apiReq).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        parseReleaseJson(resp.body?.string().orEmpty())
      }
    }.getOrNull()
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
    val finalApk = File(updatesDir, "Safaa-$safeTag.apk")
    val partApk = File(updatesDir, "Safaa-$safeTag.apk.part")

    val alreadyValid = finalApk.exists() &&
      verifyDownloadedApk(finalApk, release).isSuccess &&
      (release.apkSizeBytes <= 0L || finalApk.length() == release.apkSizeBytes)

    if (!alreadyValid) {
      updatesDir.listFiles()?.forEach { old ->
        if (old.name != finalApk.name && old.name != partApk.name) old.delete()
      }
      _state.value = SafaaUpdateState.Downloading(release, 0, mandatory)

      var lastDownloadError: Throwable? = null
      var completed = false
      for (attempt in 0..2) {
        try {
          downloadApkResumable(release, partApk, mandatory)
          completed = true
          break
        } catch (err: IOException) {
          lastDownloadError = err
          if (attempt == 0 && err.message?.contains("416") == true) {
            partApk.delete()
          }
        }
      }
      if (!completed) {
        throw (lastDownloadError ?: IOException("تعذر تنزيل التحديث بعد عدة محاولات"))
      }

      verifyDownloadedApk(partApk, release).getOrElse { err ->
        partApk.delete()
        throw err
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

  private fun downloadApkResumable(
    release: GitHubReleaseInfo,
    partApk: File,
    mandatory: Boolean,
  ) {
    var existingBytes = if (partApk.isFile) partApk.length() else 0L
    val reqBuilder = Request.Builder()
      .url(release.apkUrl)
      .header("User-Agent", "Safaa-Android/${BuildConfig.VERSION_NAME}")
      .header("Accept-Encoding", "identity")
    if (existingBytes > 0L) {
      reqBuilder.header("Range", "bytes=$existingBytes-")
    }

    httpClient.newCall(reqBuilder.build()).execute().use { response ->
      if (response.code == 416 && existingBytes > 0L && release.apkSizeBytes > 0L && existingBytes == release.apkSizeBytes) {
        return
      }
      if (!response.isSuccessful) {
        throw IOException("تعذر تنزيل التحديث (HTTP ${response.code})")
      }
      val append = response.code == 206 && existingBytes > 0L
      if (!append) existingBytes = 0L

      val body = response.body ?: throw IOException("ملف التحديث فارغ")
      val contentLen = body.contentLength().takeIf { it > 0L }
      val total = when {
        contentLen != null -> contentLen + existingBytes
        release.apkSizeBytes > 0L -> release.apkSizeBytes
        else -> 0L
      }
      var downloaded = existingBytes
      var lastPct = -1

      FileOutputStream(partApk, append).use { out ->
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
          out.fd.sync()
        }
      }
    }
  }

  private fun verifyDownloadedApk(apkFile: File, release: GitHubReleaseInfo): Result<Unit> {
    if (!isValidApkArchive(apkFile)) {
      return Result.failure(IOException("حزمة التحديث التي تم تنزيلها تالفة"))
    }
    if (release.apkSizeBytes > 0L && apkFile.length() != release.apkSizeBytes) {
      return Result.failure(IOException("حجم حزمة التحديث غير مكتمل (${apkFile.length()} / ${release.apkSizeBytes})"))
    }
    val expectedSha = release.expectedSha256?.trim()?.lowercase(Locale.ROOT)
    if (!expectedSha.isNullOrBlank()) {
      val actualSha = computeFileSha256(apkFile)
      if (actualSha != expectedSha) {
        return Result.failure(IOException("فشل التحقق الأمني SHA-256 لحزمة التحديث"))
      }
    }

    // Verify package name & signing key match installed Safaa APK (Sawn UpdateApkVerifier pattern)
    return runCatching {
      val pm = appContext.packageManager
      val flags = signingCertificateFlags()
      @Suppress("DEPRECATION")
      val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
      } else {
        pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
      } ?: throw IOException("ملف APK غير صالح للقراءة")

      if (archiveInfo.packageName != appContext.packageName) {
        throw IOException("معرّف الحزمة لا يطابق تطبيق صفاء")
      }
      @Suppress("DEPRECATION")
      val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
      } else {
        pm.getPackageInfo(appContext.packageName, flags)
      }
      val installedSigners = signerFingerprints(installedInfo)
      val archiveSigners = signerFingerprints(archiveInfo)
      if (installedSigners.isNotEmpty() && archiveSigners.isNotEmpty() && installedSigners != archiveSigners) {
        throw IOException("توقيع حزمة التحديث لا يطابق توقيع التطبيق المثبّت")
      }
    }
  }

  private fun signingCertificateFlags(): Int {
    @Suppress("DEPRECATION")
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      PackageManager.GET_SIGNING_CERTIFICATES
    } else {
      PackageManager.GET_SIGNATURES
    }
  }

  @Suppress("DEPRECATION")
  private fun signerFingerprints(packageInfo: PackageInfo): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      packageInfo.signingInfo?.apkContentsSigners.orEmpty()
    } else {
      packageInfo.signatures.orEmpty()
    }
    return signatures.mapTo(mutableSetOf()) { signature ->
      val digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
      digest.joinToString(separator = "") { b -> "%02x".format(Locale.ROOT, b.toInt() and 0xff) }
    }
  }

  private fun computeFileSha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(65536)
      while (true) {
        val n = input.read(buf)
        if (n < 0) break
        digest.update(buf, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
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
    const val PAGES_VERSION_JSON_URL =
      "https://ssssshyu53.github.io/safaa-youtube/version.json"
    const val RAW_VERSION_JSON_URL =
      "https://raw.githubusercontent.com/ssssshyu53/safaa-youtube/main/docs/version.json"
    const val RELEASES_PAGE_URL =
      "https://github.com/ssssshyu53/safaa-youtube/releases/latest"
    const val LATEST_RELEASE_API_URL =
      "https://api.github.com/repos/ssssshyu53/safaa-youtube/releases/latest"

    private val VERSION_REGEX = Regex("""^\s*v?(\d+)\.(\d+)\.(\d+)(?:-(\d+))?.*$""")
    private val updateJson = Json {
      ignoreUnknownKeys = true
      isLenient = true
    }

    private fun defaultUpdateHttpClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(90, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .followRedirects(true)
      .build()

    /** Verifies APK download URLs strictly point to official GitHub releases/objects for this repo. */
    fun isTrustedReleaseDownloadUrl(url: String?): Boolean {
      if (url.isNullOrBlank()) return false
      val clean = url.trim()
      return clean.startsWith("https://github.com/ssssshyu53/safaa-youtube/releases/download/") ||
        clean.startsWith("https://objects.githubusercontent.com/")
    }

    /** Extracts tag name from GitHub's HTTP 302 `releases/latest` `Location` header. */
    fun extractTagFromLatestRedirectUrl(locationHeader: String?): String? {
      if (locationHeader.isNullOrBlank()) return null
      val match = Regex("""/releases/tag/([^/?#\s]+)""").find(locationHeader)
      return match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    /**
     * Compares GitHub release tag (e.g. `v8.0.0-23`) against installed app version.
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

    fun parseVersionJson(jsonText: String): GitHubReleaseInfo? {
      val root = runCatching { updateJson.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
        ?: return null
      val tag = (root["tag_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      val apkUrl = (root["apk_url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      if (tag.isBlank() || apkUrl.isBlank() || !isTrustedReleaseDownloadUrl(apkUrl)) return null
      val displayVersion = (root["version_name"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.isNotBlank() } ?: tag
      val notes = (root["notes"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      val apkSize = ((root["apk_size"] as? JsonPrimitive)?.longOrNull ?: 0L).coerceAtLeast(0L)
      val publishedAt = (root["published_at"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      val sha256 = (root["sha256"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.length == 64 }
      val releasePageUrl = (root["release_url"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: "https://github.com/ssssshyu53/safaa-youtube/releases/tag/$tag"
      return GitHubReleaseInfo(
        tagName = tag,
        displayVersion = displayVersion,
        releaseNotes = notes,
        apkUrl = apkUrl,
        apkSizeBytes = apkSize,
        publishedAt = publishedAt,
        expectedSha256 = sha256,
        releasePageUrl = releasePageUrl,
      )
    }

    fun parseReleaseJson(jsonText: String): GitHubReleaseInfo? {
      val root = runCatching { updateJson.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
        ?: return null
      if ((root["draft"] as? JsonPrimitive)?.booleanOrNull == true) return null
      val tag = (root["tag_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      if (tag.isBlank()) return null

      val assets = root["assets"] as? JsonArray ?: return null
      var preferredApkUrl = ""
      var preferredSize = 0L
      var preferredDigest: String? = null
      var fallbackApkUrl = ""
      var fallbackSize = 0L
      var fallbackDigest: String? = null

      for (assetElem in assets) {
        val asset = assetElem as? JsonObject ?: continue
        val name = (asset["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val url = (asset["browser_download_url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val size = (asset["size"] as? JsonPrimitive)?.longOrNull ?: 0L
        val sha = (asset["digest"] as? JsonPrimitive)?.contentOrNull?.trim()
          ?.removePrefix("sha256:")
          ?.takeIf { it.length == 64 }
        if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
        if (name.equals("Safaa.apk", ignoreCase = true) || name.equals("app-release.apk", ignoreCase = true)) {
          if (name.equals("Safaa.apk", ignoreCase = true) || preferredApkUrl.isBlank()) {
            preferredApkUrl = url
            preferredSize = size
            preferredDigest = sha
          }
          if (name.equals("Safaa.apk", ignoreCase = true)) break
        } else if (!name.contains("debug", ignoreCase = true) && fallbackApkUrl.isBlank()) {
          fallbackApkUrl = url
          fallbackSize = size
          fallbackDigest = sha
        }
      }

      val finalUrl = preferredApkUrl.ifBlank { fallbackApkUrl }
      val finalSize = if (preferredApkUrl.isNotBlank()) preferredSize else fallbackSize
      val finalDigest = if (preferredApkUrl.isNotBlank()) preferredDigest else fallbackDigest
      if (finalUrl.isBlank()) return null

      val displayVersion = (root["name"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.isNotBlank() } ?: tag
      val notes = (root["body"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      val publishedAt = (root["published_at"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
      val releasePageUrl = (root["html_url"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: "https://github.com/ssssshyu53/safaa-youtube/releases/tag/$tag"

      return GitHubReleaseInfo(
        tagName = tag,
        displayVersion = displayVersion,
        releaseNotes = notes,
        apkUrl = finalUrl,
        apkSizeBytes = finalSize,
        publishedAt = publishedAt,
        expectedSha256 = finalDigest,
        releasePageUrl = releasePageUrl,
      )
    }
  }
}
