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
import kotlinx.coroutines.Job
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
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source

/**
 * UI-ready states representing the Safaa V4 Cloud Vocal Isolation lifecycle:
 * Disband 10-Key Pool + ZeroGPU + Kaggle Async Queue (`202` + `progress_stage`) + HTTP `422` Fallback.
 */
sealed interface CloudVocalState {
  data object Idle : CloudVocalState

  data class CheckingCache(
    val videoId: String,
    val message: String = "جاري التحقق من الكاش السحابي...",
  ) : CloudVocalState

  /** Primary path: zero upload from device, Server-to-Server fetch + separation. */
  data class ServerProcessing(
    val videoId: String,
    val progressStage: String? = null,
    val message: String = "جاري سحب وعزل الصوت على السيرفر...",
  ) : CloudVocalState

  /** Async Kaggle / ZeroGPU queue (HTTP 202 or `status: queued|processing`), smart 4s -> 8s polling up to 12m. */
  data class QueuedLongVideo(
    val videoId: String,
    val progressStage: String? = null,
    val message: String = "جاري العزل على السيرفر السريع...",
  ) : CloudVocalState

  /**
   * Emitted on HTTP 422 when the raw audio track is large (> 12 MB) so the user can choose to
   * upload from device or switch to Original Audio to preserve mobile data.
   */
  data class FallbackUploadRequired(
    val videoId: String,
    val estimatedSizeMb: Float,
    val message: String,
  ) : CloudVocalState

  /** Active light client upload fallback (triggered on HTTP 422 / `needClientUpload: true`). */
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
 * Normalized representation of responses returned by Cloudflare Worker V4 endpoints:
 * - `GET /status/{videoId}`
 * - `POST /process?videoId={videoId}&durationSec={sec}[&long=1]`
 */
data class CloudWorkerResponse(
  val status: String,
  val cached: Boolean,
  val streamUrl: String?,
  val errorMessage: String?,
  val progressPercent: Int? = null,
  val progressStage: String? = null,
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
 * Safaa V4 Cloud Vocal Separation client synchronized with the Disband 10-Key Pool + ZeroGPU +
 * Prefetch + Kaggle Async Queue backend:
 *
 * 1. Always checks `GET /status/{videoId}` first so prefetched Shorts/videos (`cached: true`)
 *    play HLS in under 1 second.
 * 2. Sends `POST /process?videoId={videoId}&durationSec={sec}` (with `&long=1` for videos > 15m)
 *    with empty body (zero upload).
 * 3. On `202 Accepted` / `queued` / `processing`: shows live server `progress_stage` and runs
 *    smart adaptive polling: every **4s** for the first minute, then every **8s** up to **12 min**.
 * 4. On `failed` or timeout: stops immediately and surfaces clear cause with Retry / Original options.
 * 5. On `422` / `needClientUpload: true`: automatically uploads lightweight audio if <= 12 MB, or
 *    prompts confirmation for larger files to save mobile data.
 * 6. Fire-and-forget silent `POST /prefetch` for upcoming Shorts (deduplicated, never errors to UI).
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
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(18, TimeUnit.SECONDS)
    .callTimeout(22, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

  private val prefetchUploadClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(35, TimeUnit.SECONDS)
    .readTimeout(35, TimeUnit.SECONDS)
    .callTimeout(50, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

  private val prefetchedVideoIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

  private val uploadTempDir: File
    get() = File(cacheDir, "cloud_uploads").apply { mkdirs() }

  /**
   * Resolves a playable HLS vocal stream URL for [bundle], reporting live `progress_stage` via [onState].
   * Set [allowLargeFallbackUpload] = true when the user explicitly approved uploading a large 422 file.
   */
  suspend fun resolveCloudVocalStream(
    bundle: ExtractedStreamBundle,
    baseUrl: String,
    apiKey: String,
    allowLargeFallbackUpload: Boolean = false,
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

    val durationSec = (bundle.durationMs / 1000L).coerceAtLeast(0L)
    val isLongVideo = isLongVideoDuration(bundle.durationMs)

    // If user explicitly approved large 422 fallback upload, jump straight into upload fallback
    if (allowLargeFallbackUpload) {
      return@withContext executeFallbackClientUpload(
        bundle = bundle,
        normalizedBaseUrl = normalizedBaseUrl,
        videoId = videoId,
        cleanKey = cleanKey,
        durationSec = durationSec,
        isLongVideo = isLongVideo,
        onState = onState,
      )
    }

    // ------------------------------------------------------------------
    // Step 1: Check Cloud Cache First (GET /status/{videoId})
    // ------------------------------------------------------------------
    onState(CloudVocalState.CheckingCache(videoId))
    val initialStatusResult = fetchStatus(normalizedBaseUrl, videoId, cleanKey)
    val initialStatus = initialStatusResult.getOrNull()
    if (initialStatus != null) {
      if (initialStatus.isReady) {
        val ready = CloudVocalState.Ready(
          videoId = videoId,
          streamUrl = initialStatus.streamUrl!!,
          fromCache = initialStatus.cached,
        )
        onState(ready)
        return@withContext Result.success(ready)
      }
      if (initialStatus.isProcessing) {
        val queued = initialStatus.isQueued || isLongVideo
        val stageText = formatProgressStageArabic(initialStatus.progressStage, queued)
        onState(
          if (queued) CloudVocalState.QueuedLongVideo(videoId, initialStatus.progressStage, stageText)
          else CloudVocalState.ServerProcessing(videoId, initialStatus.progressStage, stageText)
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
    // Step 2A: Direct Lightweight Multipart Upload (< 8 MB pure Opus audio)
    // Bypasses YouTube server IP blocks immediately without waiting for HTTP 422!
    // ------------------------------------------------------------------
    val estimatedUploadBytes = estimateAudioSizeBytes(bundle)
    val isHlsUpload = InnerTubeFallbackExtractor.isHlsUrl(bundle.uploadAudioUrl, bundle.uploadAudioMimeType)
    val isVideoMimeUpload = bundle.uploadAudioMimeType.startsWith("video/", ignoreCase = true)
    if (shouldUseDirectMultipartUpload(estimatedUploadBytes, isHlsUpload, isVideoMimeUpload)) {
      val directResult = executeDirectOrFallbackMultipartUpload(
        bundle = bundle,
        normalizedBaseUrl = normalizedBaseUrl,
        videoId = videoId,
        cleanKey = cleanKey,
        durationSec = durationSec,
        isLongVideo = isLongVideo,
        maxAllowedBytes = DIRECT_MULTIPART_MAX_BYTES,
        isDirectMode = true,
        onState = onState,
      )
      // If direct download exceeded 8 MB on wire, fall through gracefully to Server-to-Server Kaggle path
      if (directResult.isSuccess || directResult.exceptionOrNull() !is DirectThresholdExceededException) {
        return@withContext directResult
      }
      Log.i(TAG, "Actual audio exceeded 8MB direct threshold for $videoId; falling back to S2S POST /process")
    }

    // ------------------------------------------------------------------
    // Step 2B: Server-to-Server (Large audio >= 8 MB / Kaggle Async Queue)
    // POST {baseUrl}/process?videoId={videoId}&durationSec={sec}[&long=1]
    // ------------------------------------------------------------------
    val processUrl = buildProcessEndpointUrl(
      baseUrl = normalizedBaseUrl,
      videoId = videoId,
      durationSec = durationSec,
      isLongVideo = isLongVideo,
    )

    onState(
      if (isLongVideo) {
        CloudVocalState.QueuedLongVideo(videoId, "queued", formatProgressStageArabic("queued", true))
      } else {
        CloudVocalState.ServerProcessing(videoId, "downloading", formatProgressStageArabic("downloading", false))
      }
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
      if (s2sError is SocketTimeoutException || s2sError is IOException) {
        Log.i(TAG, "Server-to-Server POST /process timed out; entering smart /status polling")
        onState(
          CloudVocalState.QueuedLongVideo(
            videoId = videoId,
            progressStage = "processing",
            message = formatProgressStageArabic("processing", true),
          )
        )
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
    // Step 4 Trigger: HTTP 422 or explicit needClientUpload == true
    // ------------------------------------------------------------------
    if (httpCode == 422 || parsed?.needClientUpload == true) {
      val estimatedBytes = bundle.uploadAudioSizeBytes
      if (estimatedBytes > LARGE_FALLBACK_CONFIRM_BYTES && estimatedBytes <= MAX_UPLOAD_BYTES) {
        val mb = estimatedBytes / (1024f * 1024f)
        val prompt = CloudVocalState.FallbackUploadRequired(
          videoId = videoId,
          estimatedSizeMb = mb,
          message = "حظر يوتيوب السحب المباشر على السيرفر لهذا الفيديو. يمكنك رفع الصوت من جهازك (~%.1f ميجابايت) أو تشغيل الصوت الأصلي لتوفير الباقة.".format(mb),
        )
        onState(prompt)
        return@withContext Result.failure(FallbackConfirmationRequiredException(prompt.message))
      }
      return@withContext executeFallbackClientUpload(
        bundle = bundle,
        normalizedBaseUrl = normalizedBaseUrl,
        videoId = videoId,
        cleanKey = cleanKey,
        durationSec = durationSec,
        isLongVideo = isLongVideo,
        onState = onState,
      )
    }

    // ------------------------------------------------------------------
    // Step 3: Ready immediately OR Smart Polling (HTTP 202 / queued / processing / 502..504)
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
        val stageText = formatProgressStageArabic(parsed?.progressStage, queuedMode)
        onState(
          if (queuedMode) CloudVocalState.QueuedLongVideo(videoId, parsed?.progressStage, stageText)
          else CloudVocalState.ServerProcessing(videoId, parsed?.progressStage, stageText)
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
          ?: "فشلت معالجة العزل السحابي (HTTP $httpCode). يرجى إعادة المحاولة أو تشغيل الصوت الأصلي."
        onState(CloudVocalState.Error(videoId = videoId, message = errMsg))
        Result.failure(IOException(errMsg))
      }
    }
  }

  private suspend fun executeFallbackClientUpload(
    bundle: ExtractedStreamBundle,
    normalizedBaseUrl: String,
    videoId: String,
    cleanKey: String,
    durationSec: Long,
    isLongVideo: Boolean,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> = executeDirectOrFallbackMultipartUpload(
    bundle = bundle,
    normalizedBaseUrl = normalizedBaseUrl,
    videoId = videoId,
    cleanKey = cleanKey,
    durationSec = durationSec,
    isLongVideo = isLongVideo,
    maxAllowedBytes = MAX_UPLOAD_BYTES,
    isDirectMode = false,
    onState = onState,
  )

  /**
   * Downloads the lightest pure audio track locally on `Dispatchers.IO` and uploads it directly to
   * `POST /process` as `multipart/form-data` with fields `videoId`, `durationSec`, and `file`.
   *
   * Used both for:
   * - Direct light uploads (`< 8 MB`, e.g. all Shorts & videos up to ~15–20 min at 50kbps Opus)
   *   without an extra 422 round-trip.
   * - Explicit HTTP 422 fallback uploads (up to 44 MB).
   */
  private suspend fun executeDirectOrFallbackMultipartUpload(
    bundle: ExtractedStreamBundle,
    normalizedBaseUrl: String,
    videoId: String,
    cleanKey: String,
    durationSec: Long,
    isLongVideo: Boolean,
    maxAllowedBytes: Long,
    isDirectMode: Boolean,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> {
    if (InnerTubeFallbackExtractor.isHlsUrl(bundle.uploadAudioUrl, bundle.uploadAudioMimeType)) {
      val msg = "تعذّر رفع المسار الصوتي لأنه بنظام HLS فقط. يمكنك التشغيل بالصوت الأصلي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg))
      return Result.failure(IOException(msg))
    }

    if (bundle.uploadAudioSizeBytes > MAX_UPLOAD_BYTES) {
      val msg = "الفيديو طويل جداً على الرفع المباشر (يتجاوز 44 ميجابايت). يمكنك التشغيل بالصوت الأصلي."
      onState(CloudVocalState.Error(videoId = videoId, message = msg, isTooLong = true))
      return Result.failure(AudioTooLargeException(msg))
    }

    val statusLabel = if (isDirectMode) {
      "جاري تجهيز وإرسال الصوت الخفيف..."
    } else {
      "جاري استخدام الوضع البديل الخفيف..."
    }

    val tempFile = File(uploadTempDir, "upload_${videoId}_${System.nanoTime()}.tmp")
    var uploadFinished = false

    return try {
      onState(CloudVocalState.FallbackUploading(videoId, progressPercent = 3, message = statusLabel))

      val downloadedMime = downloadAudioTrackToTempFile(
        bundle = bundle,
        targetFile = tempFile,
        maxBytes = maxAllowedBytes,
        throwDirectThresholdIfExceeded = isDirectMode,
        onDownloadProgress = { dlPercent ->
          val mapped = (3 + (dlPercent * 0.45f).toInt()).coerceIn(3, 48)
          onState(CloudVocalState.FallbackUploading(videoId, progressPercent = mapped, message = statusLabel))
        },
      )

      val fileSize = tempFile.length()
      if (fileSize <= 0L) {
        throw IOException("تعذّر تحميل المسار الصوتي الخفيف للرفع.")
      }
      if (fileSize > maxAllowedBytes) {
        if (isDirectMode) {
          throw DirectThresholdExceededException()
        }
        throw AudioTooLargeException("تجاوز حجم الملف الصوتي 44 ميجابايت. يمكنك التشغيل بالصوت الأصلي.")
      }

      val uploadContentType = resolveUploadContentType(downloadedMime ?: bundle.uploadAudioMimeType)
      val fileName = resolveUploadFileName(videoId, uploadContentType)
      val processUrl = buildProcessEndpointUrl(
        baseUrl = normalizedBaseUrl,
        videoId = videoId,
        durationSec = durationSec,
        isLongVideo = isLongVideo,
      )

      val streamingPartBody = StreamingFileRequestBody(
        file = tempFile,
        mediaType = uploadContentType.toMediaType(),
        onProgress = { uploadedBytes, totalBytes ->
          val uploadPct = if (totalBytes > 0L) {
            ((uploadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
          } else {
            50
          }
          val mapped = (50 + (uploadPct * 0.49f).toInt()).coerceIn(50, 99)
          onState(CloudVocalState.FallbackUploading(videoId, progressPercent = mapped, message = statusLabel))
          if (uploadedBytes >= totalBytes && totalBytes > 0L) {
            uploadFinished = true
            onState(
              if (isLongVideo) {
                CloudVocalState.QueuedLongVideo(videoId, "separating", formatProgressStageArabic("separating", true))
              } else {
                CloudVocalState.ServerProcessing(videoId, "separating", formatProgressStageArabic("separating", false))
              }
            )
          }
        },
      )

      val multipartBody = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("videoId", videoId)
        .addFormDataPart("durationSec", durationSec.toString())
        .addFormDataPart("file", fileName, streamingPartBody)
        .build()

      val uploadRequest = Request.Builder()
        .url(processUrl)
        .post(multipartBody)
        .header(HEADER_API_KEY, cleanKey)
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
          onState(
            CloudVocalState.QueuedLongVideo(
              videoId = videoId,
              progressStage = "separating",
              message = formatProgressStageArabic("separating", true),
            )
          )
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
          val stageText = formatProgressStageArabic(parsed?.progressStage, queuedMode)
          onState(
            if (queuedMode) CloudVocalState.QueuedLongVideo(videoId, parsed?.progressStage, stageText)
            else CloudVocalState.ServerProcessing(videoId, parsed?.progressStage, stageText)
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
            ?: "فشلت معالجة الصوت السحابي (HTTP $code). يرجى إعادة المحاولة."
          onState(CloudVocalState.Error(videoId = videoId, message = errMsg))
          Result.failure(IOException(errMsg))
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (exceeded: DirectThresholdExceededException) {
      Result.failure(exceeded)
    } catch (tooLarge: AudioTooLargeException) {
      onState(CloudVocalState.Error(videoId = videoId, message = tooLarge.message.orEmpty(), isTooLong = true))
      Result.failure(tooLarge)
    } catch (unauth: UnauthorizedApiException) {
      onState(CloudVocalState.Error(videoId = videoId, message = unauth.message.orEmpty()))
      Result.failure(unauth)
    } catch (t: Throwable) {
      val msg = t.localizedMessage?.takeIf { it.isNotBlank() }
        ?: "تعذّر إرسال الصوت الخفيف للعزل السحابي."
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
   * Client-Assisted Multipart Prefetch for upcoming Shorts (`POST {baseUrl}/prefetch`):
   * 1. Checks `GET /status/{videoId}` first — skips download if already cached or processing.
   * 2. Downloads the tiny pure Opus audio (`< 8 MB`, typically ~200–450 KB) on `Dispatchers.IO`.
   * 3. Uploads it silently as `multipart/form-data` (`videoId`, `durationSec`, `file`) to `/prefetch`.
   * 4. Immediately aborts download/upload on coroutine cancellation (fast swipe) and cleans temp files.
   */
  suspend fun prefetchVideoWithClientAudio(
    bundle: ExtractedStreamBundle,
    baseUrl: String,
    apiKey: String,
  ): Boolean = withContext(Dispatchers.IO) {
    val videoId = bundle.videoId.trim()
    if (!VIDEO_ID_REGEX.matches(videoId)) return@withContext false
    val normalizedBaseUrl = normalizeValidHttpsBaseUrl(baseUrl) ?: return@withContext false
    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank() || cleanKey.equals("YOUR_SAFAA_API_KEY_HERE", ignoreCase = true)) {
      return@withContext false
    }

    if (!prefetchedVideoIds.add(videoId)) return@withContext true

    val tempFile = File(uploadTempDir, "prefetch_${videoId}_${System.nanoTime()}.tmp")
    try {
      currentCoroutineContext().ensureActive()

      // 1. Check cloud cache first — skip downloading if already cached or processing
      val status = fetchStatus(normalizedBaseUrl, videoId, cleanKey).getOrNull()
      if (status != null && (status.isReady || status.isProcessing)) {
        return@withContext true
      }

      val estimatedBytes = estimateAudioSizeBytes(bundle)
      val isHls = InnerTubeFallbackExtractor.isHlsUrl(bundle.uploadAudioUrl, bundle.uploadAudioMimeType)
      val isVideo = bundle.uploadAudioMimeType.startsWith("video/", ignoreCase = true)
      if (!shouldUseDirectMultipartUpload(estimatedBytes, isHls, isVideo)) {
        return@withContext false
      }

      currentCoroutineContext().ensureActive()

      // 2. Download tiny Opus audio track (typically 200-450 KB for Shorts)
      val downloadedMime = downloadAudioTrackToTempFile(
        bundle = bundle,
        targetFile = tempFile,
        maxBytes = DIRECT_MULTIPART_MAX_BYTES,
        throwDirectThresholdIfExceeded = true,
        onDownloadProgress = {},
      )

      val fileSize = tempFile.length()
      if (fileSize <= 0L || fileSize > DIRECT_MULTIPART_MAX_BYTES) {
        return@withContext false
      }

      currentCoroutineContext().ensureActive()

      // 3. Upload silently as multipart/form-data to POST /prefetch
      val uploadContentType = resolveUploadContentType(downloadedMime ?: bundle.uploadAudioMimeType)
      val fileName = resolveUploadFileName(videoId, uploadContentType)
      val durationSec = (bundle.durationMs / 1000L).coerceAtLeast(0L)

      val streamingPart = StreamingFileRequestBody(
        file = tempFile,
        mediaType = uploadContentType.toMediaType(),
        onProgress = { _, _ -> },
      )
      val multipartBody = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("videoId", videoId)
        .addFormDataPart("durationSec", durationSec.toString())
        .addFormDataPart("file", fileName, streamingPart)
        .build()

      val req = Request.Builder()
        .url("$normalizedBaseUrl/prefetch")
        .post(multipartBody)
        .header(HEADER_API_KEY, cleanKey)
        .build()

      val uploadCall = prefetchUploadClient.newCall(req)
      val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) uploadCall.cancel()
      }
      try {
        uploadCall.execute().use { resp ->
          resp.isSuccessful || resp.code == 202
        }
      } finally {
        cancelHandle?.dispose()
      }
    } catch (ce: CancellationException) {
      // Allow re-attempt later if user returns to this Short after fast-swiping away
      prefetchedVideoIds.remove(videoId)
      throw ce
    } catch (_: Throwable) {
      prefetchedVideoIds.remove(videoId)
      false
    } finally {
      runCatching {
        if (tempFile.exists()) {
          tempFile.delete()
        }
      }
    }
  }

  /**
   * Silent fire-and-forget Shorts prefetch (`POST {baseUrl}/prefetch`) sending up to 2 upcoming IDs.
   * Retained as fallback when audio bundle is unavailable. Never throws or surfaces errors to UI.
   */
  suspend fun prefetchVideos(
    videoIds: List<String>,
    baseUrl: String,
    apiKey: String,
  ): Boolean = withContext(Dispatchers.IO) {
    runCatching {
      val normalizedBaseUrl = normalizeValidHttpsBaseUrl(baseUrl) ?: return@runCatching false
      val cleanKey = apiKey.trim()
      if (cleanKey.isBlank() || cleanKey.equals("YOUR_SAFAA_API_KEY_HERE", ignoreCase = true)) {
        return@runCatching false
      }

      val freshIds = filterFreshPrefetchIds(videoIds, prefetchedVideoIds)
      if (freshIds.isEmpty()) return@runCatching false

      val payload = buildPrefetchJsonBody(freshIds)
      val req = Request.Builder()
        .url("$normalizedBaseUrl/prefetch")
        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header(HEADER_API_KEY, cleanKey)
        .build()

      statusAndPrefetchClient.newCall(req).execute().use { resp ->
        resp.isSuccessful || resp.code == 202
      }
    }.getOrDefault(false)
  }

  /**
   * Smart adaptive polling:
   * - First 60s: every 4 seconds (fast pickup for Shorts & short videos).
   * - After 60s up to 12 minutes: every 8 seconds (low battery/network for Kaggle long videos).
   * - Stops immediately on `failed` or 12-minute timeout so UI never hangs!
   */
  private suspend fun pollUntilReady(
    baseUrl: String,
    videoId: String,
    apiKey: String,
    isLongQueueMode: Boolean,
    onState: (CloudVocalState) -> Unit,
  ): Result<CloudVocalState.Ready> {
    val startMs = System.currentTimeMillis()
    val deadlineMs = startMs + MAX_POLL_DURATION_MS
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
              ?: "تعذّر إكمال عزل الصوت على الخادم السحابي. يمكنك إعادة المحاولة أو تشغيل الصوت الأصلي."
            onState(CloudVocalState.Error(videoId = videoId, message = err))
            return Result.failure(IOException(err))
          }

          else -> {
            val queued = isLongQueueMode || status.isQueued
            val stageLabel = formatProgressStageArabic(status.progressStage, queued)
            onState(
              if (queued) CloudVocalState.QueuedLongVideo(videoId, status.progressStage, stageLabel)
              else CloudVocalState.ServerProcessing(videoId, status.progressStage, stageLabel)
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
          val msg = "انقطع الاتصال بخادم العزل السحابي أثناء الانتظار. يرجى إعادة المحاولة أو تشغيل الصوت الأصلي."
          onState(CloudVocalState.Error(videoId = videoId, message = msg))
          return Result.failure(IOException(msg))
        }
      }

      val elapsedMs = System.currentTimeMillis() - startMs
      delay(computeSmartPollIntervalMs(elapsedMs))
    }

    val timeoutMsg = "انتهت مهلة انتظار العزل السحابي (12 دقيقة). يمكنك إعادة المحاولة أو التشغيل بالصوت الأصلي."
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
    maxBytes: Long = MAX_UPLOAD_BYTES,
    throwDirectThresholdIfExceeded: Boolean = false,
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

    val downloadCall = youtubeHttpClient.newCall(reqBuilder.build())
    val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
      if (cause is CancellationException) downloadCall.cancel()
    }
    try {
      downloadCall.execute().use { resp ->
        if (!resp.isSuccessful) {
          throw IOException("تعذّر تنزيل الصوت الخام من يوتيوب (HTTP ${resp.code}).")
        }
        val body = resp.body ?: throw IOException("استجابة الصوت الخام فارغة.")
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
          if (throwDirectThresholdIfExceeded) throw DirectThresholdExceededException()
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
              if (downloadedBytes > maxBytes) {
                if (throwDirectThresholdIfExceeded) throw DirectThresholdExceededException()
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
    } finally {
      cancelHandle?.dispose()
    }
  }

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
  class FallbackConfirmationRequiredException(message: String) : IOException(message)
  private class DirectThresholdExceededException : IOException("Audio exceeds 8MB direct multipart threshold")

  companion object {
    private const val TAG = "CloudVocalRepository"
    const val HEADER_API_KEY = "X-Safaa-Key"
    const val DIRECT_MULTIPART_MAX_BYTES = 8L * 1024L * 1024L // 8 MB -> direct multipart POST /process & /prefetch
    const val MAX_UPLOAD_BYTES = 44L * 1024L * 1024L
    const val LARGE_FALLBACK_CONFIRM_BYTES = 12L * 1024L * 1024L
    const val LONG_VIDEO_THRESHOLD_MS = 15L * 60L * 1000L
    const val FAST_POLL_INTERVAL_MS = 4_000L // First 60s -> every 4s
    const val SLOW_POLL_INTERVAL_MS = 8_000L // After 60s -> every 8s
    const val FAST_POLL_WINDOW_MS = 60_000L
    const val MAX_POLL_DURATION_MS = 12L * 60L * 1000L // Up to 12 minutes max

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    private val json = Json {
      ignoreUnknownKeys = true
      isLenient = true
    }

    fun isLongVideoDuration(durationMs: Long): Boolean = durationMs > LONG_VIDEO_THRESHOLD_MS

    fun estimateAudioSizeBytes(bundle: ExtractedStreamBundle): Long {
      if (bundle.uploadAudioSizeBytes > 0L) return bundle.uploadAudioSizeBytes
      if (bundle.durationMs <= 0L) return -1L
      val kbps = bundle.uploadAudioBitrateKbps.coerceAtLeast(32)
      return (bundle.durationMs * kbps) / 8L
    }

    /**
     * Returns true when audio is non-HLS, audio-only, and strictly `< 8 MB` (all Shorts and videos
     * up to ~15–20 min at 50kbps Opus) so the client uploads it directly in the first `POST /process`
     * without waiting for a 422 round-trip.
     */
    fun shouldUseDirectMultipartUpload(
      estimatedSizeBytes: Long,
      isHlsAudio: Boolean,
      isVideoMime: Boolean = false,
    ): Boolean = !isHlsAudio && !isVideoMime && estimatedSizeBytes in 1L until DIRECT_MULTIPART_MAX_BYTES

    /** Returns true when Data Saver is enabled and the active network is metered cellular data. */
    fun shouldSkipPrefetchForDataSaver(
      dataSaverEnabled: Boolean,
      isMeteredNetwork: Boolean,
    ): Boolean = dataSaverEnabled && isMeteredNetwork

    fun resolveUploadFileName(videoId: String, contentType: String): String {
      val ext = when {
        contentType.contains("webm", ignoreCase = true) -> "webm"
        contentType.contains("ogg", ignoreCase = true) -> "ogg"
        contentType.contains("mpeg", ignoreCase = true) -> "mp3"
        else -> "m4a"
      }
      return "${videoId}.$ext"
    }

    fun computeSmartPollIntervalMs(elapsedMs: Long): Long =
      if (elapsedMs < FAST_POLL_WINDOW_MS) FAST_POLL_INTERVAL_MS else SLOW_POLL_INTERVAL_MS

    fun formatProgressStageArabic(stage: String?, isQueuedMode: Boolean): String {
      val s = stage.orEmpty().trim().lowercase()
      return when {
        s.contains("download") || s.contains("fetch") || s.contains("pull") ->
          "جاري التحميل على السيرفر..."
        s.contains("separat") || s.contains("isolat") || s.contains("disband") || s.contains("infer") || s.contains("ai") ->
          "جاري العزل بالذكاء الاصطناعي..."
        s.contains("upload") || s.contains("hls") || s.contains("packag") || s.contains("segment") ->
          "جاري تجهيز ورفع البث الصوتي..."
        s.contains("queue") || s.contains("kaggle") || s.contains("pending") ->
          "في طابور السيرفر السريع — جاري المعالجة..."
        isQueuedMode ->
          "الفيديو طويل — جاري العزل على السيرفر السريع..."
        else ->
          "جاري سحب وعزل الصوت على السيرفر..."
      }
    }

    fun buildProcessEndpointUrl(
      baseUrl: String,
      videoId: String,
      durationSec: Long = 0L,
      isLongVideo: Boolean = false,
    ): String {
      val cleanBase = baseUrl.trimEnd('/')
      val encodedId = URLEncoder.encode(videoId, StandardCharsets.UTF_8.name())
      val durationPart = if (durationSec > 0L) "&durationSec=$durationSec" else ""
      val longPart = if (isLongVideo) "&long=1" else ""
      return "$cleanBase/process?videoId=$encodedId$durationPart$longPart"
    }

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

    fun normalizeValidHttpsBaseUrl(raw: String?): String? {
      val trimmed = raw?.trim()?.trimEnd('/') ?: return null
      if (trimmed.isBlank()) return null
      val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
      if (!uri.scheme.equals("https", ignoreCase = true)) return null
      val host = uri.host?.lowercase() ?: return null
      if (host.isBlank() || host == "localhost" || host == "127.0.0.1") return null
      return trimmed
    }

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
      val progressStage = obj["progress_stage"]?.jsonPrimitive?.contentOrNull
        ?: obj["progressStage"]?.jsonPrimitive?.contentOrNull
        ?: obj["stage"]?.jsonPrimitive?.contentOrNull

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
        progressStage = progressStage,
        needClientUpload = needClientUpload,
      )
    }

    fun isSameOriginHost(streamUrl: String, workerBaseUrl: String): Boolean {
      val streamHost = runCatching { URI(streamUrl).host?.lowercase() }.getOrNull() ?: return false
      val workerHost = runCatching { URI(workerBaseUrl).host?.lowercase() }.getOrNull() ?: return false
      return streamHost == workerHost
    }
  }
}
