package com.example.data

import android.util.Log
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source

/**
 * UI-ready states representing the Cloud BS-RoFormer HLS Vocal Isolation lifecycle.
 */
sealed interface CloudVocalState {
  data object Idle : CloudVocalState

  data class CheckingCache(
    val videoId: String,
    val message: String = "جاري التحقق من الكاش السحابي...",
  ) : CloudVocalState

  data class PreparingAndUploading(
    val videoId: String,
    val progressPercent: Int,
    val message: String = "جاري تجهيز ورفع الصوت ($progressPercent%)...",
  ) : CloudVocalState

  data class ProcessingAi(
    val videoId: String,
    val message: String = "جاري عزل الموسيقى بالذكاء الاصطناعي (BS-RoFormer)...",
  ) : CloudVocalState

  data class Ready(
    val videoId: String,
    val streamUrl: String,
    val fromCache: Boolean,
    val message: String = "تم العزل السحابي ✨",
  ) : CloudVocalState

  data class Error(
    val videoId: String,
    val message: String,
    val isTooLong: Boolean = false,
  ) : CloudVocalState
}

/**
 * Normalized representation of responses returned by Cloudflare Worker endpoints:
 * - `GET /status/{videoId}`
 * - `POST /process?videoId={videoId}`
 */
data class CloudWorkerResponse(
  val status: String,
  val cached: Boolean,
  val streamUrl: String?,
  val errorMessage: String?,
  val progressPercent: Int? = null,
) {
  val isReady: Boolean
    get() = status.equals("ready", ignoreCase = true) && !streamUrl.isNullOrBlank()

  val isProcessing: Boolean
    get() = status.equals("processing", ignoreCase = true) ||
      status.equals("queued", ignoreCase = true) ||
      status.equals("pending", ignoreCase = true)

  val isFailed: Boolean
    get() = status.equals("failed", ignoreCase = true) ||
      status.equals("error", ignoreCase = true)
}

/**
 * Cloud Vocal Separation client communicating with Safaa's Cloudflare Worker
 * (BS-RoFormer + ZeroGPU + HLS Telegram Cache):
 *
 * 1. Checks cloud cache first (`GET {baseUrl}/status/{videoId}` with `X-Safaa-Key`).
 *    - If `cached == true && status == "ready"`: returns `streamUrl` immediately (< 1s).
 *    - If `status == "processing"`: polls every 4s (up to 5 minutes).
 * 2. If uncached:
 *    - Downloads the lightest raw audio track (48–70 kbps preferred, strictly <= 44 MB) into
 *      `cacheDir/cloud_uploads` while emitting progress.
 *    - Streams the temporary file directly to `POST {baseUrl}/process?videoId={videoId}` without
 *      loading it into RAM (`connect=30s`, `write=180s`, `read=300s`).
 *    - Resilient fallback: on HTTP 202 Accepted or post-upload `SocketTimeoutException`, automatically
 *      switches to polling `GET /status/{videoId}` every 5s so server-side webhook completion succeeds.
 *    - Guaranteed temporary file cleanup in `finally` (including coroutine cancellation).
 */
class CloudVocalRepository(
  private val cacheDir: File,
  private val youtubeHttpClient: OkHttpClient = OkHttpDownloader.getInstance().client,
) {

  private val cloudClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(180, TimeUnit.SECONDS)
    .readTimeout(300, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

  private val uploadTempDir: File
    get() = File(cacheDir, "cloud_uploads").apply { mkdirs() }

  /**
   * Resolves a playable HLS vocal stream URL for [bundle], reporting granular progress via [onState].
   */
  suspend fun resolveCloudVocalStream(
    bundle: ExtractedStreamBundle,
    baseUrl: String,
    apiKey: String,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> = withContext(Dispatchers.IO) {
    val videoId = bundle.videoId.trim()
    if (!VIDEO_ID_REGEX.matches(videoId)) {
      val err = "معرّف الفيديو غير صالح للعزل السحابي."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(IllegalArgumentException(err))
    }

    val normalizedBaseUrl = normalizeValidHttpsBaseUrl(baseUrl)
    if (normalizedBaseUrl == null) {
      val err = "عنوان خادم العزل السحابي غير صالح (يجب أن يبدأ بـ https://). تحقق من الإعدادات."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(IllegalArgumentException(err))
    }

    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank() || cleanKey.equals("YOUR_SAFAA_API_KEY_HERE", ignoreCase = true)) {
      val err = "مفتاح API السحابي (SAFAA_API_KEY) غير مضبوط. أضفه من الإعدادات أو لوحة Secrets."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(IllegalStateException(err))
    }

    // 1. Check Cloud Cache first: GET {baseUrl}/status/{videoId}
    onState(CloudVocalState.CheckingCache(videoId))
    val initialStatusResult = fetchStatus(normalizedBaseUrl, videoId, cleanKey)
    val initialStatus = initialStatusResult.getOrNull()
    if (initialStatus != null) {
      if (initialStatus.cached && initialStatus.isReady) {
        val ready = CloudVocalState.Ready(
          videoId = videoId,
          streamUrl = initialStatus.streamUrl!!,
          fromCache = true,
        )
        onState(ready)
        return@withContext Result.success(ready)
      }
      if (initialStatus.isProcessing) {
        onState(CloudVocalState.ProcessingAi(videoId))
        return@withContext pollUntilReady(
          baseUrl = normalizedBaseUrl,
          videoId = videoId,
          apiKey = cleanKey,
          pollIntervalMs = CACHE_PROCESSING_POLL_INTERVAL_MS,
          onState = onState,
        )
      }
    } else if (initialStatusResult.exceptionOrNull() is UnauthorizedApiException) {
      val err = "مفتاح العزل السحابي غير مصرح به (401/403). تحقق من المفتاح في الإعدادات."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(initialStatusResult.exceptionOrNull()!!)
    }

    // 2. Pre-flight size check against 44 MB upload ceiling
    if (bundle.uploadAudioSizeBytes > MAX_UPLOAD_BYTES) {
      val msg = "الفيديو طويل جداً (يتجاوز 44 ميجابايت)، جاري محاولة اختيار جودة صوت أخف أو يمكنك التشغيل بالصوت الأصلي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg, isTooLong = true))
      return@withContext Result.failure(AudioTooLargeException(msg))
    }

    // 3. Download lightweight audio stream to temporary cache file -> stream upload to POST /process
    val tempFile = File(uploadTempDir, "upload_${videoId}_${System.nanoTime()}.tmp")
    var uploadFinished = false

    try {
      onState(CloudVocalState.PreparingAndUploading(videoId, progressPercent = 2))

      val downloadedMime = downloadAudioTrackToTempFile(
        bundle = bundle,
        targetFile = tempFile,
        onDownloadProgress = { dlPercent ->
          // Map download progress to 2%..48%
          val mapped = (2 + (dlPercent * 0.46f).toInt()).coerceIn(2, 48)
          onState(CloudVocalState.PreparingAndUploading(videoId, progressPercent = mapped))
        },
      )

      val fileSize = tempFile.length()
      if (fileSize <= 0L) {
        throw IOException("تعذّر تحميل المسار الصوتي الخام للفيديو.")
      }
      if (fileSize > MAX_UPLOAD_BYTES) {
        throw AudioTooLargeException(
          "الفيديو طويل جداً (حجم الصوت يتجاوز 44 ميجابايت)، يمكنك التشغيل بالصوت الأصلي."
        )
      }

      val uploadContentType = resolveUploadContentType(downloadedMime ?: bundle.uploadAudioMimeType)
      val processUrl = "$normalizedBaseUrl/process?videoId=${URLEncoder.encode(videoId, StandardCharsets.UTF_8.name())}"

      val streamingBody = StreamingFileRequestBody(
        file = tempFile,
        mediaType = uploadContentType.toMediaType(),
        onProgress = { uploadedBytes, totalBytes ->
          val uploadPct = if (totalBytes > 0L) {
            ((uploadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
          } else {
            50
          }
          // Map upload progress to 50%..99%
          val mapped = (50 + (uploadPct * 0.49f).toInt()).coerceIn(50, 99)
          onState(CloudVocalState.PreparingAndUploading(videoId, progressPercent = mapped))
          if (uploadedBytes >= totalBytes && totalBytes > 0L) {
            uploadFinished = true
            onState(CloudVocalState.ProcessingAi(videoId))
          }
        },
      )

      val request = Request.Builder()
        .url(processUrl)
        .post(streamingBody)
        .header(HEADER_API_KEY, cleanKey)
        .header("Content-Type", uploadContentType)
        .build()

      val processResult = runCatching {
        cloudClient.newCall(request).execute().use { resp ->
          val code = resp.code
          val bodyText = resp.body?.string().orEmpty()
          Triple(code, resp.isSuccessful, bodyText)
        }
      }

      val throwable = processResult.exceptionOrNull()
      if (throwable != null) {
        if (throwable is CancellationException) throw throwable
        // Resilient fallback: if connection timed out AFTER upload completed, server continues processing
        if (uploadFinished && (throwable is SocketTimeoutException || throwable is IOException)) {
          Log.i(TAG, "POST /process timed out after upload completed; falling back to /status polling")
          onState(CloudVocalState.ProcessingAi(videoId))
          return@withContext pollUntilReady(
            baseUrl = normalizedBaseUrl,
            videoId = videoId,
            apiKey = cleanKey,
            pollIntervalMs = POST_TIMEOUT_POLL_INTERVAL_MS,
            onState = onState,
          )
        }
        throw throwable
      }

      val (httpCode, _, rawBody) = processResult.getOrThrow()
      if (httpCode == 401 || httpCode == 403) {
        throw UnauthorizedApiException("رفض الخادم مفتاح العزل السحابي (HTTP $httpCode).")
      }
      if (httpCode == 413) {
        throw AudioTooLargeException("حجم ملف الصوت تجاوز الحد المسموح به على الخادم (45 MB). يمكنك التشغيل بالصوت الأصلي.")
      }

      val parsed = parseWorkerResponse(rawBody, normalizedBaseUrl)
      when {
        parsed != null && parsed.isReady -> {
          val ready = CloudVocalState.Ready(
            videoId = videoId,
            streamUrl = parsed.streamUrl!!,
            fromCache = parsed.cached,
          )
          onState(ready)
          Result.success(ready)
        }

        httpCode == 202 || (parsed != null && parsed.isProcessing) -> {
          onState(CloudVocalState.ProcessingAi(videoId))
          pollUntilReady(
            baseUrl = normalizedBaseUrl,
            videoId = videoId,
            apiKey = cleanKey,
            pollIntervalMs = POST_TIMEOUT_POLL_INTERVAL_MS,
            onState = onState,
          )
        }

        httpCode in 500..599 && uploadFinished -> {
          // Worker gateway timeout (502/504) after upload — poll status to catch webhook completion
          onState(CloudVocalState.ProcessingAi(videoId))
          pollUntilReady(
            baseUrl = normalizedBaseUrl,
            videoId = videoId,
            apiKey = cleanKey,
            pollIntervalMs = POST_TIMEOUT_POLL_INTERVAL_MS,
            onState = onState,
          )
        }

        else -> {
          val errMsg = parsed?.errorMessage?.takeIf { it.isNotBlank() }
            ?: "فشلت معالجة العزل السحابي (HTTP $httpCode). يرجى إعادة المحاولة."
          onState(CloudVocalState.Error(videoId = videoId, message = errMsg))
          Result.failure(IOException(errMsg))
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (tooLarge: AudioTooLargeException) {
      onState(CloudVocalState.Error(videoId = videoId, message = tooLarge.message.orEmpty(), isTooLong = true))
      Result.failure(tooLarge)
    } catch (unauth: UnauthorizedApiException) {
      onState(CloudVocalState.Error(videoId = videoId, message = unauth.message.orEmpty()))
      Result.failure(unauth)
    } catch (t: Throwable) {
      val msg = t.localizedMessage?.takeIf { it.isNotBlank() }
        ?: "تعذّر الاتصال بخادم العزل السحابي. تأكد من الإنترنت وأعد المحاولة."
      onState(CloudVocalState.Error(videoId = videoId, message = msg))
      Result.failure(t)
    } finally {
      // Always clean up temporary upload file regardless of success, error, or cancellation
      runCatching {
        if (tempFile.exists()) {
          tempFile.delete()
        }
      }
    }
  }

  private suspend fun pollUntilReady(
    baseUrl: String,
    videoId: String,
    apiKey: String,
    pollIntervalMs: Long,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> {
    val deadlineMs = System.currentTimeMillis() + MAX_POLL_DURATION_MS
    var consecutiveNetworkErrors = 0

    while (System.currentTimeMillis() < deadlineMs) {
      currentCoroutineContext().ensureActive()
      val statusResult = fetchStatus(baseUrl, videoId, apiKey)
      val status = statusResult.getOrNull()

      if (status != null) {
        consecutiveNetworkErrors = 0
        when {
          status.isReady -> {
            val ready = CloudVocalState.Ready(
              videoId = videoId,
              streamUrl = status.streamUrl!!,
              fromCache = status.cached,
            )
            onState(ready)
            return Result.success(ready)
          }

          status.isFailed -> {
            val err = status.errorMessage?.takeIf { it.isNotBlank() }
              ?: "تعذّر إكمال عزل الصوت على الخادم السحابي. يمكنك إعادة المحاولة."
            onState(CloudVocalState.Error(videoId = videoId, message = err))
            return Result.failure(IOException(err))
          }

          else -> {
            onState(CloudVocalState.ProcessingAi(videoId))
          }
        }
      } else {
        val err = statusResult.exceptionOrNull()
        if (err is UnauthorizedApiException) {
          onState(CloudVocalState.Error(videoId = videoId, message = err.message.orEmpty()))
          return Result.failure(err)
        }
        consecutiveNetworkErrors++
        if (consecutiveNetworkErrors >= 6) {
          val msg = "انقطع الاتصال بخادم العزل السحابي أثناء الانتظار. يرجى إعادة المحاولة."
          onState(CloudVocalState.Error(videoId = videoId, message = msg))
          return Result.failure(IOException(msg))
        }
      }

      delay(pollIntervalMs)
    }

    val timeoutMsg = "انتهت مهلة انتظار العزل السحابي (5 دقائق). يمكنك إعادة المحاولة أو التشغيل بالصوت الأصلي."
    onState(CloudVocalState.Error(videoId = videoId, message = timeoutMsg))
    return Result.failure(SocketTimeoutException(timeoutMsg))
  }

  private fun fetchStatus(
    baseUrl: String,
    videoId: String,
    apiKey: String,
  ): Result<CloudWorkerResponse> {
    val encodedId = URLEncoder.encode(videoId, StandardCharsets.UTF_8.name())
    val req = Request.Builder()
      .url("$baseUrl/status/$encodedId")
      .get()
      .header(HEADER_API_KEY, apiKey)
      .build()

    return runCatching {
      cloudClient.newCall(req).execute().use { resp ->
        if (resp.code == 401 || resp.code == 403) {
          throw UnauthorizedApiException("مفتاح العزل السحابي غير صالح (HTTP ${resp.code}).")
        }
        val body = resp.body?.string().orEmpty()
        parseWorkerResponse(body, baseUrl)
          ?: throw IOException("استجابة غير صالحة من خادم العزل (HTTP ${resp.code}).")
      }
    }
  }

  private suspend fun downloadAudioTrackToTempFile(
    bundle: ExtractedStreamBundle,
    targetFile: File,
    onDownloadProgress: (Int) -> Unit,
  ): String? {
    val audioUrl = bundle.uploadAudioUrl
    if (!InnerTubeFallbackExtractor.isAllowedStreamUrl(audioUrl)) {
      throw IOException("رابط الصوت المستخرج غير صالح للتحميل.")
    }

    val ua = bundle.customUserAgent?.takeIf { it.isNotBlank() } ?: OkHttpDownloader.USER_AGENT
    val downloader = OkHttpDownloader.getInstance()
    val reqBuilder = Request.Builder()
      .url(audioUrl)
      .get()
      .header("User-Agent", ua)

    if (bundle.sendOriginHeaders) {
      val cleanOrigin = bundle.originUrl.trimEnd('/')
      reqBuilder
        .header("Origin", cleanOrigin)
        .header("Referer", "$cleanOrigin/")
    }

    if (bundle.attachCookies && OkHttpDownloader.isEligibleForYouTubeCookie(audioUrl)) {
      val cookie = runCatching {
        downloader.cookieProvider?.invoke(audioUrl)?.takeIf { it.isNotBlank() }
          ?: downloader.cookieProvider?.invoke("https://www.youtube.com/watch")
      }.getOrNull()
      if (!cookie.isNullOrBlank()) {
        reqBuilder.header("Cookie", cookie)
      }
    }

    youtubeHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
      if (!resp.isSuccessful) {
        throw IOException("تعذّر تنزيل الصوت الخام من يوتيوب (HTTP ${resp.code}).")
      }
      val body = resp.body ?: throw IOException("استجابة الصوت الخام فارغة.")
      val declaredLength = body.contentLength()
      if (declaredLength > MAX_UPLOAD_BYTES) {
        throw AudioTooLargeException(
          "الفيديو طويل جداً (يتجاوز 44 ميجابايت)، جاري محاولة اختيار جودة صوت أخف أو يمكنك التشغيل بالصوت الأصلي."
        )
      }

      val expectedTotal = when {
        declaredLength > 0L -> declaredLength
        bundle.uploadAudioSizeBytes > 0L -> bundle.uploadAudioSizeBytes
        else -> -1L
      }

      var downloadedBytes = 0L
      var lastReportedPct = -1
      val buffer = ByteArray(16 * 1024)

      body.byteStream().use { input ->
        targetFile.outputStream().buffered(32 * 1024).use { output ->
          while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            downloadedBytes += read
            if (downloadedBytes > MAX_UPLOAD_BYTES) {
              throw AudioTooLargeException(
                "الفيديو طويل جداً (تجاوز حجم الصوت 44 ميجابايت)، يمكنك التشغيل بالصوت الأصلي."
              )
            }
            output.write(buffer, 0, read)
            if (expectedTotal > 0L) {
              val pct = ((downloadedBytes * 100L) / expectedTotal).toInt().coerceIn(0, 100)
              if (pct != lastReportedPct && (pct - lastReportedPct >= 3 || pct == 100)) {
                lastReportedPct = pct
                onDownloadProgress(pct)
              }
            }
          }
        }
      }
      onDownloadProgress(100)
      return resp.header("Content-Type")
    }
  }

  /** Clears any leftover temporary audio upload files in `cacheDir/cloud_uploads`. */
  fun clearUploadCache(): Long {
    val dir = uploadTempDir
    var freed = 0L
    dir.listFiles()?.forEach { file ->
      val len = file.length()
      if (file.delete()) {
        freed += len
      }
    }
    return freed
  }

  fun uploadCacheSizeBytes(): Long {
    return uploadTempDir.listFiles()?.sumOf { it.length() } ?: 0L
  }

  private class StreamingFileRequestBody(
    private val file: File,
    private val mediaType: MediaType,
    private val onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit,
  ) : RequestBody() {

    override fun contentType(): MediaType = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
      val total = file.length()
      var uploaded = 0L
      var lastPct = -1
      file.source().use { source ->
        val buffer = okio.Buffer()
        while (true) {
          val read = source.read(buffer, 16_384L)
          if (read == -1L) break
          sink.write(buffer, read)
          uploaded += read
          val pct = if (total > 0L) ((uploaded * 100L) / total).toInt().coerceIn(0, 100) else 50
          if (pct != lastPct && (pct - lastPct >= 2 || pct == 100)) {
            lastPct = pct
            onProgress(uploaded, total)
          }
        }
        sink.flush()
      }
    }
  }

  class AudioTooLargeException(message: String) : IOException(message)
  class UnauthorizedApiException(message: String) : IOException(message)

  companion object {
    private const val TAG = "CloudVocalRepository"
    const val HEADER_API_KEY = "X-Safaa-Key"
    const val MAX_UPLOAD_BYTES = 44L * 1024L * 1024L // 44 MB safety guard under 45 MB Worker limit
    const val CACHE_PROCESSING_POLL_INTERVAL_MS = 4_000L
    const val POST_TIMEOUT_POLL_INTERVAL_MS = 5_000L
    const val MAX_POLL_DURATION_MS = 5L * 60L * 1000L // 5 minutes max polling

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    private val json = Json {
      ignoreUnknownKeys = true
      isLenient = true
    }

    /** Validates and normalizes a Cloudflare Worker HTTPS base URL (rejects non-HTTPS / unsafe schemes). */
    fun normalizeValidHttpsBaseUrl(raw: String?): String? {
      val trimmed = raw?.trim()?.trimEnd('/') ?: return null
      if (trimmed.isBlank()) return null
      val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
      if (!uri.scheme.equals("https", ignoreCase = true)) return null
      val host = uri.host?.lowercase() ?: return null
      if (host.isBlank() || host == "localhost" || host == "127.0.0.1") return null
      return trimmed
    }

    /** Validates a returned HLS stream URL (supports absolute HTTPS or root-relative `/hls/...` resolved against baseUrl). */
    fun resolveValidHlsStreamUrl(rawStreamUrl: String?, baseUrl: String): String? {
      val trimmed = rawStreamUrl?.trim() ?: return null
      if (trimmed.isBlank()) return null
      val resolved = if (trimmed.startsWith("/")) {
        "${baseUrl.trimEnd('/')}$trimmed"
      } else {
        trimmed
      }
      val uri = runCatching { URI(resolved) }.getOrNull() ?: return null
      if (!uri.scheme.equals("https", ignoreCase = true)) return null
      if (uri.host.isNullOrBlank()) return null
      return resolved
    }

    fun resolveUploadContentType(rawMime: String?): String {
      val lower = rawMime.orEmpty().lowercase()
      return when {
        lower.contains("webm") || lower.contains("opus") -> "audio/webm"
        lower.contains("mpeg") || lower.contains("mp3") -> "audio/mpeg"
        lower.contains("ogg") -> "audio/ogg"
        else -> "audio/mp4"
      }
    }

    /**
     * Parses Cloudflare Worker JSON responses from `/status/{videoId}` and `/process?videoId={videoId}`.
     * Supports standard fields (`status`, `cached`, `streamUrl`, `error`, `message`, `progress`)
     * as well as common aliases (`stream_url`, `hlsUrl`, `url`).
     */
    fun parseWorkerResponse(rawJson: String, baseUrl: String): CloudWorkerResponse? {
      if (rawJson.isBlank()) return null
      val obj: JsonObject = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        ?: return null

      val rawStatus = obj["status"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
      val cached = obj["cached"]?.jsonPrimitive?.booleanOrNull ?: false
      val rawStreamUrl = obj["streamUrl"]?.jsonPrimitive?.contentOrNull
        ?: obj["stream_url"]?.jsonPrimitive?.contentOrNull
        ?: obj["hlsUrl"]?.jsonPrimitive?.contentOrNull
        ?: obj["hls_url"]?.jsonPrimitive?.contentOrNull
        ?: obj["url"]?.jsonPrimitive?.contentOrNull
      val resolvedStreamUrl = resolveValidHlsStreamUrl(rawStreamUrl, baseUrl)
      val errorMsg = obj["error"]?.jsonPrimitive?.contentOrNull
        ?: obj["message"]?.jsonPrimitive?.contentOrNull
      val progress = obj["progress"]?.jsonPrimitive?.intOrNull

      val normalizedStatus = when {
        rawStatus.isNotBlank() -> rawStatus.lowercase()
        resolvedStreamUrl != null -> "ready"
        !errorMsg.isNullOrBlank() -> "error"
        else -> "unknown"
      }

      return CloudWorkerResponse(
        status = normalizedStatus,
        cached = cached,
        streamUrl = resolvedStreamUrl,
        errorMessage = errorMsg,
        progressPercent = progress,
      )
    }

    /** True when [streamUrl] shares the same HTTPS host as [workerBaseUrl] so `X-Safaa-Key` is only scoped to the Worker host. */
    fun isSameOriginHost(streamUrl: String, workerBaseUrl: String): Boolean {
      val streamHost = runCatching { URI(streamUrl).host?.lowercase() }.getOrNull() ?: return false
      val workerHost = runCatching { URI(workerBaseUrl).host?.lowercase() }.getOrNull() ?: return false
      return streamHost == workerHost
    }
  }
}
