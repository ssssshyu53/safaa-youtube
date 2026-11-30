package com.example.data

import android.util.Log
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source

/**
 * UI-ready states representing the Triple-Cloud BS-RoFormer HLS Vocal Isolation lifecycle:
 * Server-to-Server (Zero Upload) -> Async Kaggle Queue (202) -> Light Client Upload Fallback (422).
 */
sealed interface CloudVocalState {
  data object Idle : CloudVocalState

  data class CheckingCache(
    val videoId: String,
    val message: String = "جاري التحقق من الكاش السحابي...",
  ) : CloudVocalState

  /** Primary path: zero upload from device, Server-to-Server fetch + separation with indeterminate bar. */
  data class ServerProcessing(
    val videoId: String,
    val message: String = "جاري سحب وعزل الصوت على السيرفر...",
  ) : CloudVocalState

  /** Async Kaggle GPU queue / long video path (HTTP 202 or `status: queued|processing`), polling every 6s. */
  data class QueuedLongVideo(
    val videoId: String,
    val message: String = "الفيديو طويل — جاري عزله على السيرفر السريع...",
  ) : CloudVocalState

  /** Fallback path activated ONLY on HTTP 422 or `needClientUpload: true`. */
  data class FallbackUploading(
    val videoId: String,
    val progressPercent: Int,
    val message: String = "جاري استخدام الوضع البديل الخفيف...",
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
 * - `POST /process?videoId={videoId}[&long=1]`
 */
data class CloudWorkerResponse(
  val status: String,
  val cached: Boolean,
  val streamUrl: String?,
  val errorMessage: String?,
  val progressPercent: Int? = null,
  val needClientUpload: Boolean = false,
) {
  val isReady: Boolean
    get() = status.equals("ready", ignoreCase = true) && !streamUrl.isNullOrBlank()

  val isQueued: Boolean
    get() = status.equals("queued", ignoreCase = true) ||
      status.equals("pending", ignoreCase = true)

  val isProcessing: Boolean
    get() = status.equals("processing", ignoreCase = true) || isQueued

  val isFailed: Boolean
    get() = status.equals("failed", ignoreCase = true) ||
      status.equals("error", ignoreCase = true)
}

/**
 * Triple-Cloud Vocal Separation client communicating with Safaa's Cloudflare Worker
 * (Server-to-Server + ZeroGPU + CPU Basic Prefetch + Kaggle GPU Async Queue):
 *
 * 1. Check cache first (`GET /status/{videoId}` with `X-Safaa-Key`).
 *    - `cached == true && status == "ready"` -> instant HLS playback.
 *    - `status == "processing" | "queued"` -> jump straight to 6s polling (max 6 min).
 * 2. Primary Server-to-Server path (ZERO client upload):
 *    - `POST /process?videoId={videoId}` (with `&long=1` when duration > 15 min) and empty body.
 *    - Dedicated timeouts: `connect=30s`, `read=240s`, `call=260s`, `retryOnConnectionFailure=false`.
 * 3. Async Kaggle Queue / Timeout resilience:
 *    - HTTP `202` or `"status": "queued"|"processing"` or timeout after dispatch -> NEVER re-POST!
 *      Polls `GET /status/{videoId}` every 6s for up to 6 minutes until ready.
 * 4. Light Client Upload Fallback ONLY on HTTP `422` or `"needClientUpload": true`:
 *    - Downloads lightest 48–64kbps audio-only track (<= 44 MB), stream-uploads via
 *      `StreamingFileRequestBody`, and unconditionally deletes the temp file in `finally`.
 * 5. Fire-and-forget Shorts Prefetch (`POST /prefetch` with `{"videoIds": [...]}`) deduplicated per session.
 */
class CloudVocalRepository(
  private val cacheDir: File,
  private val youtubeHttpClient: OkHttpClient = OkHttpDownloader.getInstance().client,
) {

  private val serverToServerClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(180, TimeUnit.SECONDS)
    .readTimeout(240, TimeUnit.SECONDS)
    .callTimeout(260, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

  private val statusAndPrefetchClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .callTimeout(25, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

  private val prefetchedVideoIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

  private val uploadTempDir: File
    get() = File(cacheDir, "cloud_uploads").apply { mkdirs() }

  /**
   * Resolves a playable HLS vocal stream URL for [bundle], reporting granular progress via [onState].
   * Cancels cleanly when the caller cancels the coroutine (e.g. leaving video or swiping Shorts).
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
      val err = "عنوان خادم العزل السحابي غير صالح (يجب أن يبدأ بـ https://)."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(IllegalArgumentException(err))
    }

    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank() || cleanKey.equals("YOUR_SAFAA_API_KEY_HERE", ignoreCase = true)) {
      val err = "مفتاح الوصول السحابي (SAFAA_API_KEY) غير مضبوط في هذه النسخة. أضفه من لوحة Secrets أو خيارات المطور."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(IllegalStateException(err))
    }

    // ------------------------------------------------------------------
    // Step 1: Check Cloud Cache First (GET /status/{videoId})
    // ------------------------------------------------------------------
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
      if (initialStatus.isReady) {
        val ready = CloudVocalState.Ready(
          videoId = videoId,
          streamUrl = initialStatus.streamUrl!!,
          fromCache = false,
        )
        onState(ready)
        return@withContext Result.success(ready)
      }
      if (initialStatus.isProcessing) {
        val queued = initialStatus.isQueued || isLongVideoDuration(bundle.durationMs)
        onState(
          if (queued) CloudVocalState.QueuedLongVideo(videoId)
          else CloudVocalState.ServerProcessing(videoId)
        )
        return@withContext pollUntilReady(
          baseUrl = normalizedBaseUrl,
          videoId = videoId,
          apiKey = cleanKey,
          isLongQueueMode = queued,
          onState = onState,
        )
      }
    } else if (initialStatusResult.exceptionOrNull() is UnauthorizedApiException) {
      val err = "مفتاح العزل السحابي غير مصرح به (401/403)."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(initialStatusResult.exceptionOrNull()!!)
    }

    // ------------------------------------------------------------------
    // Step 2: Primary Server-to-Server Separation (ZERO client upload!)
    // POST {baseUrl}/process?videoId={videoId}[&long=1] with empty body
    // ------------------------------------------------------------------
    val isLongVideo = isLongVideoDuration(bundle.durationMs)
    val processUrl = buildProcessEndpointUrl(normalizedBaseUrl, videoId, isLongVideo)

    onState(
      if (isLongVideo) CloudVocalState.QueuedLongVideo(videoId)
      else CloudVocalState.ServerProcessing(videoId)
    )

    val emptyPostRequest = Request.Builder()
      .url(processUrl)
      .post(ByteArray(0).toRequestBody(null))
      .header(HEADER_API_KEY, cleanKey)
      .build()

    val s2sResult = runCatching {
      currentCoroutineContext().ensureActive()
      serverToServerClient.newCall(emptyPostRequest).execute().use { resp ->
        val code = resp.code
        val bodyText = resp.body?.string().orEmpty()
        Triple(code, resp.isSuccessful, bodyText)
      }
    }

    val s2sError = s2sResult.exceptionOrNull()
    if (s2sError != null) {
      if (s2sError is CancellationException) throw s2sError
      // If request timed out while Worker/ZeroGPU/Kaggle is still working -> switch to /status polling (NEVER re-POST!)
      if (s2sError is SocketTimeoutException || s2sError is IOException) {
        Log.i(TAG, "Server-to-Server POST /process timed out or closed early; switching to 6s /status polling")
        onState(CloudVocalState.QueuedLongVideo(videoId))
        return@withContext pollUntilReady(
          baseUrl = normalizedBaseUrl,
          videoId = videoId,
          apiKey = cleanKey,
          isLongQueueMode = true,
          onState = onState,
        )
      }
      val msg = s2sError.localizedMessage?.takeIf { it.isNotBlank() }
        ?: "تعذّر الاتصال بخادم العزل السحابي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg))
      return@withContext Result.failure(s2sError)
    }

    val (httpCode, _, rawBody) = s2sResult.getOrThrow()
    if (httpCode == 401 || httpCode == 403) {
      val err = "رفض الخادم مفتاح العزل السحابي (HTTP $httpCode)."
      onState(CloudVocalState.Error(videoId = videoId, message = err))
      return@withContext Result.failure(UnauthorizedApiException(err))
    }

    val parsed = parseWorkerResponse(rawBody, normalizedBaseUrl)

    // ------------------------------------------------------------------
    // Step 4 Trigger: ONLY on HTTP 422 or explicit needClientUpload == true
    // ------------------------------------------------------------------
    if (httpCode == 422 || parsed?.needClientUpload == true) {
      return@withContext executeFallbackClientUpload(
        bundle = bundle,
        normalizedBaseUrl = normalizedBaseUrl,
        videoId = videoId,
        cleanKey = cleanKey,
        isLongVideo = isLongVideo,
        onState = onState,
      )
    }

    // ------------------------------------------------------------------
    // Step 3: Ready immediately OR Async Kaggle Queue (HTTP 202 / queued / processing / 502..504)
    // ------------------------------------------------------------------
    return@withContext when {
      parsed != null && parsed.isReady -> {
        val ready = CloudVocalState.Ready(
          videoId = videoId,
          streamUrl = parsed.streamUrl!!,
          fromCache = parsed.cached,
        )
        onState(ready)
        Result.success(ready)
      }

      httpCode == 202 || (parsed != null && parsed.isProcessing) || httpCode in 502..504 -> {
        val queuedMode = httpCode == 202 || parsed?.isQueued == true || isLongVideo
        onState(
          if (queuedMode) CloudVocalState.QueuedLongVideo(videoId)
          else CloudVocalState.ServerProcessing(videoId)
        )
        pollUntilReady(
          baseUrl = normalizedBaseUrl,
          videoId = videoId,
          apiKey = cleanKey,
          isLongQueueMode = queuedMode,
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
  }

  /**
   * Fallback light client upload — strictly invoked ONLY when the server responds with
   * HTTP 422 or `{"needClientUpload": true}`. Downloads lightest 48–64kbps audio (<= 44 MB),
   * streams it to `/process`, and unconditionally deletes the temporary file in `finally`.
   */
  private suspend fun executeFallbackClientUpload(
    bundle: ExtractedStreamBundle,
    normalizedBaseUrl: String,
    videoId: String,
    cleanKey: String,
    isLongVideo: Boolean,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> {
    if (InnerTubeFallbackExtractor.isHlsUrl(bundle.uploadAudioUrl, bundle.uploadAudioMimeType)) {
      val msg = "تعذّر استخدام الوضع البديل لأن المسار الصوتي بنظام HLS فقط. يمكنك التشغيل بالصوت الأصلي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg))
      return Result.failure(IOException(msg))
    }

    if (bundle.uploadAudioSizeBytes > MAX_UPLOAD_BYTES) {
      val msg = "الفيديو طويل جداً على الوضع البديل (يتجاوز 44 ميجابايت). يمكنك التشغيل بالصوت الأصلي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg, isTooLong = true))
      return Result.failure(AudioTooLargeException(msg))
    }

    val tempFile = File(uploadTempDir, "fallback_${videoId}_${System.nanoTime()}.tmp")
    var uploadFinished = false

    return try {
      onState(CloudVocalState.FallbackUploading(videoId, progressPercent = 3))

      val downloadedMime = downloadAudioTrackToTempFile(
        bundle = bundle,
        targetFile = tempFile,
        onDownloadProgress = { dlPercent ->
          val mapped = (3 + (dlPercent * 0.45f).toInt()).coerceIn(3, 48)
          onState(CloudVocalState.FallbackUploading(videoId, progressPercent = mapped))
        },
      )

      val fileSize = tempFile.length()
      if (fileSize <= 0L) {
        throw IOException("تعذّر تحميل المسار الصوتي الخفيف للوضع البديل.")
      }
      if (fileSize > MAX_UPLOAD_BYTES) {
        throw AudioTooLargeException("تجاوز حجم الملف الصوتي 44 ميجابايت. يمكنك التشغيل بالصوت الأصلي.")
      }

      val uploadContentType = resolveUploadContentType(downloadedMime ?: bundle.uploadAudioMimeType)
      val processUrl = buildProcessEndpointUrl(normalizedBaseUrl, videoId, isLongVideo)

      val streamingBody = StreamingFileRequestBody(
        file = tempFile,
        mediaType = uploadContentType.toMediaType(),
        onProgress = { uploadedBytes, totalBytes ->
          val uploadPct = if (totalBytes > 0L) {
            ((uploadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
          } else {
            50
          }
          val mapped = (50 + (uploadPct * 0.49f).toInt()).coerceIn(50, 99)
          onState(CloudVocalState.FallbackUploading(videoId, progressPercent = mapped))
          if (uploadedBytes >= totalBytes && totalBytes > 0L) {
            uploadFinished = true
            onState(
              if (isLongVideo) CloudVocalState.QueuedLongVideo(videoId)
              else CloudVocalState.ServerProcessing(videoId)
            )
          }
        },
      )

      val uploadRequest = Request.Builder()
        .url(processUrl)
        .post(streamingBody)
        .header(HEADER_API_KEY, cleanKey)
        .header("Content-Type", uploadContentType)
        .build()

      val uploadResult = runCatching {
        currentCoroutineContext().ensureActive()
        serverToServerClient.newCall(uploadRequest).execute().use { resp ->
          val code = resp.code
          val bodyText = resp.body?.string().orEmpty()
          Triple(code, resp.isSuccessful, bodyText)
        }
      }

      val err = uploadResult.exceptionOrNull()
      if (err != null) {
        if (err is CancellationException) throw err
        if (uploadFinished && (err is SocketTimeoutException || err is IOException)) {
          onState(CloudVocalState.QueuedLongVideo(videoId))
          return pollUntilReady(
            baseUrl = normalizedBaseUrl,
            videoId = videoId,
            apiKey = cleanKey,
            isLongQueueMode = true,
            onState = onState,
          )
        }
        throw err
      }

      val (code, _, bodyText) = uploadResult.getOrThrow()
      if (code == 401 || code == 403) {
        throw UnauthorizedApiException("رفض الخادم مفتاح العزل السحابي (HTTP $code).")
      }
      if (code == 413) {
        throw AudioTooLargeException("حجم ملف الصوت تجاوز حد الخادم (45 MB). يمكنك التشغيل بالصوت الأصلي.")
      }

      val parsed = parseWorkerResponse(bodyText, normalizedBaseUrl)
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

        code == 202 || (parsed != null && parsed.isProcessing) || (code in 500..599 && uploadFinished) -> {
          val queuedMode = code == 202 || parsed?.isQueued == true || isLongVideo
          onState(
            if (queuedMode) CloudVocalState.QueuedLongVideo(videoId)
            else CloudVocalState.ServerProcessing(videoId)
          )
          pollUntilReady(
            baseUrl = normalizedBaseUrl,
            videoId = videoId,
            apiKey = cleanKey,
            isLongQueueMode = queuedMode,
            onState = onState,
          )
        }

        else -> {
          val errMsg = parsed?.errorMessage?.takeIf { it.isNotBlank() }
            ?: "فشلت المعالجة البديلة (HTTP $code). يرجى إعادة المحاولة."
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
        ?: "تعذّر إكمال الوضع البديل للعزل السحابي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg))
      Result.failure(t)
    } finally {
      runCatching {
        if (tempFile.exists()) {
          tempFile.delete()
        }
      }
    }
  }

  /**
   * Fire-and-forget Shorts prefetch (`POST {baseUrl}/prefetch`) sending up to 2 upcoming video IDs.
   * Deduplicates against an in-memory set so the same video ID is never prefetched twice.
   */
  suspend fun prefetchVideos(
    videoIds: List<String>,
    baseUrl: String,
    apiKey: String,
  ): Boolean = withContext(Dispatchers.IO) {
    val normalizedBaseUrl = normalizeValidHttpsBaseUrl(baseUrl) ?: return@withContext false
    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank() || cleanKey.equals("YOUR_SAFAA_API_KEY_HERE", ignoreCase = true)) {
      return@withContext false
    }

    val freshIds = filterFreshPrefetchIds(videoIds, prefetchedVideoIds)
    if (freshIds.isEmpty()) return@withContext false

    val payload = buildPrefetchJsonBody(freshIds)
    val req = Request.Builder()
      .url("$normalizedBaseUrl/prefetch")
      .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
      .header(HEADER_API_KEY, cleanKey)
      .build()

    runCatching {
      statusAndPrefetchClient.newCall(req).execute().use { resp ->
        resp.isSuccessful || resp.code == 202
      }
    }.getOrDefault(false)
  }

  private suspend fun pollUntilReady(
    baseUrl: String,
    videoId: String,
    apiKey: String,
    isLongQueueMode: Boolean,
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
            onState(
              if (isLongQueueMode || status.isQueued) {
                CloudVocalState.QueuedLongVideo(videoId)
              } else {
                CloudVocalState.ServerProcessing(videoId)
              }
            )
          }
        }
      } else {
        val err = statusResult.exceptionOrNull()
        if (err is UnauthorizedApiException) {
          onState(CloudVocalState.Error(videoId = videoId, message = err.message.orEmpty()))
          return Result.failure(err)
        }
        consecutiveNetworkErrors++
        if (consecutiveNetworkErrors >= 8) {
          val msg = "انقطع الاتصال بخادم العزل السحابي أثناء الانتظار. يرجى إعادة المحاولة."
          onState(CloudVocalState.Error(videoId = videoId, message = msg))
          return Result.failure(IOException(msg))
        }
      }

      delay(POLL_INTERVAL_MS)
    }

    val timeoutMsg = "انتهت مهلة انتظار العزل السحابي (6 دقائق). يمكنك إعادة المحاولة أو التشغيل بالصوت الأصلي."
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
      statusAndPrefetchClient.newCall(req).execute().use { resp ->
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
        throw AudioTooLargeException("تجاوز حجم الصوت 44 ميجابايت. يمكنك التشغيل بالصوت الأصلي.")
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
              throw AudioTooLargeException("تجاوز حجم الصوت 44 ميجابايت. يمكنك التشغيل بالصوت الأصلي.")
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

  /** Clears any leftover temporary fallback audio upload files in `cacheDir/cloud_uploads`. */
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
    const val MAX_UPLOAD_BYTES = 44L * 1024L * 1024L // 44 MB safety guard for 422 fallback upload
    const val LONG_VIDEO_THRESHOLD_MS = 15L * 60L * 1000L // > 15 minutes appends &long=1
    const val POLL_INTERVAL_MS = 6_000L // 6 seconds polling interval
    const val MAX_POLL_DURATION_MS = 6L * 60L * 1000L // 6 minutes max polling

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    private val json = Json {
      ignoreUnknownKeys = true
      isLenient = true
    }

    fun isLongVideoDuration(durationMs: Long): Boolean = durationMs > LONG_VIDEO_THRESHOLD_MS

    fun buildProcessEndpointUrl(baseUrl: String, videoId: String, isLongVideo: Boolean): String {
      val cleanBase = baseUrl.trimEnd('/')
      val encodedId = URLEncoder.encode(videoId, StandardCharsets.UTF_8.name())
      val suffix = if (isLongVideo) "&long=1" else ""
      return "$cleanBase/process?videoId=$encodedId$suffix"
    }

    /** Deduplicates and validates candidate video IDs for `POST /prefetch`, mutating [seenIds]. */
    fun filterFreshPrefetchIds(
      candidateIds: List<String>,
      seenIds: MutableSet<String>,
      limit: Int = 2,
    ): List<String> {
      val result = ArrayList<String>(limit)
      for (raw in candidateIds) {
        val id = raw.trim()
        if (VIDEO_ID_REGEX.matches(id) && seenIds.add(id)) {
          result.add(id)
          if (result.size >= limit) break
        }
      }
      return result
    }

    fun buildPrefetchJsonBody(videoIds: List<String>): String {
      val array = JsonArray(videoIds.map { JsonPrimitive(it) })
      return JsonObject(mapOf("videoIds" to array)).toString()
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
     * Supports standard fields (`status`, `cached`, `streamUrl`, `needClientUpload`, `error`, `message`, `progress`)
     * as well as common aliases (`stream_url`, `hlsUrl`, `url`, `need_client_upload`).
     */
    fun parseWorkerResponse(rawJson: String, baseUrl: String): CloudWorkerResponse? {
      if (rawJson.isBlank()) return null
      val obj: JsonObject = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        ?: return null

      val rawStatus = obj["status"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
      val cached = obj["cached"]?.jsonPrimitive?.booleanOrNull ?: false
      val needClientUpload = obj["needClientUpload"]?.jsonPrimitive?.booleanOrNull
        ?: obj["need_client_upload"]?.jsonPrimitive?.booleanOrNull
        ?: false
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
        needClientUpload = needClientUpload,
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
