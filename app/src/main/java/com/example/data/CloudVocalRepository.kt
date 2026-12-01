package com.example.data

import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

  private suspend fun okhttp3.Call.executeCancellable(): okhttp3.Response =
    suspendCancellableCoroutine { cont ->
      cont.invokeOnCancellation {
        runCatching { cancel() }
      }
      enqueue(object : okhttp3.Callback {
        override fun onFailure(call: okhttp3.Call, e: IOException) {
          if (cont.isActive) {
            cont.resumeWithException(e)
          }
        }

        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
          if (cont.isActive) {
            cont.resume(response)
          } else {
            runCatching { response.close() }
          }
        }
      })
    }

  private fun markPrefetchedId(videoId: String): Boolean {
    if (prefetchedVideoIds.size >= 200) {
      prefetchedVideoIds.clear()
    }
    return prefetchedVideoIds.add(videoId)
  }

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
      serverToServerClient.newCall(emptyPostRequest).executeCancellable().use { resp ->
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
      val estimatedBytes = estimateAudioSizeBytes(bundle)
      if (estimatedBytes > LARGE_FALLBACK_CONFIRM_BYTES && estimatedBytes <= MAX_UPLOAD_BYTES) {
        val mb = estimatedBytes / (1024f * 1024f)
        val prompt = CloudVocalState.FallbackUploadRequired(
          videoId = videoId,
          estimatedSizeMb = mb,
          message = String.format(
            Locale.US,
            "حظر يوتيوب السحب المباشر على السيرفر لهذا الفيديو. يمكنك رفع الصوت من جهازك (~%.1f ميجابايت) أو تشغيل الصوت الأصلي لتوفير الباقة.",
            mb,
          ),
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

    val tempFile = File(uploadTempDir, "upload_${videoId}_${System.nanoTime()}.tmp")
    var uploadFinished = false

    return try {
      onState(
        CloudVocalState.FallbackUploading(
          videoId = videoId,
          progressPercent = 1,
          message = "جاري البحث عن أسرع مسار صوتي خفيف (Opus)...",
        )
      )

      val downloadedResult = downloadAudioFromBestUnthrottledCandidate(
        bundle = bundle,
        targetFile = tempFile,
        maxBytes = maxAllowedBytes,
        throwDirectThresholdIfExceeded = isDirectMode,
        onProgress = { dlPercent, downloadedBytes, totalBytes, speedBps ->
          val msg = formatDownloadProgressArabic(
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            speedBytesPerSec = speedBps,
          )
          onState(
            CloudVocalState.FallbackUploading(
              videoId = videoId,
              progressPercent = dlPercent.coerceIn(1, 100),
              message = msg,
            )
          )
        },
        onSwitchCandidate = { reasonMsg ->
          onState(
            CloudVocalState.FallbackUploading(
              videoId = videoId,
              progressPercent = 2,
              message = reasonMsg,
            )
          )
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

      val uploadContentType = resolveUploadContentType(downloadedResult.mimeType ?: bundle.uploadAudioMimeType)
      val fileName = resolveUploadFileName(videoId, uploadContentType)
      val processUrl = buildProcessEndpointUrl(
        baseUrl = normalizedBaseUrl,
        videoId = videoId,
        durationSec = durationSec,
        isLongVideo = isLongVideo,
      )

      // Stage 2: Uploading to Cloud Server with real MB counter
      onState(
        CloudVocalState.FallbackUploading(
          videoId = videoId,
          progressPercent = 1,
          message = formatUploadProgressArabic(uploadedBytes = 0L, totalBytes = fileSize),
        )
      )

      val streamingPartBody = StreamingFileRequestBody(
        file = tempFile,
        mediaType = uploadContentType.toMediaType(),
        onProgress = { uploadedBytes, totalBytes ->
          val uploadPct = if (totalBytes > 0L) {
            ((uploadedBytes * 100L) / totalBytes).toInt().coerceIn(1, 100)
          } else {
            50
          }
          if (uploadedBytes >= totalBytes && totalBytes > 0L) {
            uploadFinished = true
            // Stage 3: Separating with AI on Server
            onState(
              if (isLongVideo) {
                CloudVocalState.QueuedLongVideo(videoId, "separating", STAGE_SEPARATING_ARABIC)
              } else {
                CloudVocalState.ServerProcessing(videoId, "separating", STAGE_SEPARATING_ARABIC)
              }
            )
          } else {
            onState(
              CloudVocalState.FallbackUploading(
                videoId = videoId,
                progressPercent = uploadPct,
                message = formatUploadProgressArabic(uploadedBytes = uploadedBytes, totalBytes = totalBytes),
              )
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
        serverToServerClient.newCall(uploadRequest).executeCancellable().use { resp ->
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

    if (!markPrefetchedId(videoId)) return@withContext true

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

      // 2. Download tiny Opus audio track via unthrottled parallel 1MB Range chunks
      val downloaded = downloadAudioFromBestUnthrottledCandidate(
        bundle = bundle,
        targetFile = tempFile,
        maxBytes = DIRECT_MULTIPART_MAX_BYTES,
        throwDirectThresholdIfExceeded = true,
        onProgress = { _, _, _, _ -> },
        onSwitchCandidate = {},
      )

      val fileSize = tempFile.length()
      if (fileSize <= 0L || fileSize > DIRECT_MULTIPART_MAX_BYTES) {
        return@withContext false
      }

      currentCoroutineContext().ensureActive()

      // 3. Upload silently as multipart/form-data to POST /prefetch
      val uploadContentType = resolveUploadContentType(downloaded.mimeType ?: bundle.uploadAudioMimeType)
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
      uploadCall.executeCancellable().use { resp ->
        resp.isSuccessful || resp.code == 202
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

  private suspend fun fetchStatus(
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
      statusAndPrefetchClient.newCall(req).executeCancellable().use { resp ->
        if (resp.code == 401 || resp.code == 403) {
          throw UnauthorizedApiException("مفتاح العزل السحابي غير صالح (HTTP ${resp.code}).")
        }
        val body = resp.body?.string().orEmpty()
        parseWorkerResponse(body, baseUrl)
          ?: throw IOException("استجابة غير صالحة من خادم العزل (HTTP ${resp.code}).")
      }
    }
  }

  private data class ChunkedDownloadResult(
    val mimeType: String?,
    val totalBytes: Long,
    val clientName: String,
    val itag: Int,
  )

  private data class RangeProbeResult(
    val totalBytes: Long,
    val contentType: String?,
    val supportsRanges: Boolean,
  )

  /**
   * Builds a prioritized list of unthrottled audio download candidates (`ANDROID_VR` -> `IOS` ->
   * `TV_EMBEDDED` pure Opus `itag 249` / `250`, plus `bundle.uploadAudioUrl` as final fallback)
   * and downloads using parallel 1 MB Range chunks with automatic stall failover (`< 40 KB/s` for
   * `> 10s`).
   */
  private suspend fun downloadAudioFromBestUnthrottledCandidate(
    bundle: ExtractedStreamBundle,
    targetFile: File,
    maxBytes: Long,
    throwDirectThresholdIfExceeded: Boolean,
    onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit,
    onSwitchCandidate: (String) -> Unit,
  ): ChunkedDownloadResult {
    val downloader = OkHttpDownloader.getInstance()
    val webCookie = if (downloader.enableAccountCookies) {
      runCatching {
        downloader.cookieProvider?.invoke("https://www.youtube.com/youtubei/v1/player")
          ?.takeIf { it.isNotBlank() }
          ?: downloader.cookieProvider?.invoke("https://m.youtube.com/watch")
      }.getOrNull()
    } else {
      null
    }

    val candidates = mutableListOf<InnerTubeFallbackExtractor.UnthrottledAudioSource>()
    val seenUrls = HashSet<String>()

    // 1. Primary: fresh unthrottled ANDROID_VR / IOS / TV_EMBEDDED Opus (itag 249 -> 250 -> <96k)
    val freshUnthrottled = runCatching {
      InnerTubeFallbackExtractor.extractUnthrottledAudioSources(
        videoId = bundle.videoId,
        cookieHeader = webCookie,
        client = youtubeHttpClient,
      )
    }.getOrDefault(emptyList())

    for (src in freshUnthrottled) {
      if (seenUrls.add(src.url)) {
        candidates.add(src)
      }
    }

    // 2. Fallback: existing bundle uploadAudioUrl (only if non-HLS & audio-only)
    if (InnerTubeFallbackExtractor.isAllowedStreamUrl(bundle.uploadAudioUrl) &&
      !InnerTubeFallbackExtractor.isHlsUrl(bundle.uploadAudioUrl, bundle.uploadAudioMimeType) &&
      !bundle.uploadAudioMimeType.startsWith("video/", ignoreCase = true) &&
      seenUrls.add(bundle.uploadAudioUrl)
    ) {
      val fallbackUa = bundle.customUserAgent?.takeIf { it.isNotBlank() }
        ?: InnerTubeFallbackExtractor.inferUserAgentForStreamUrl(bundle.uploadAudioUrl)
      candidates.add(
        InnerTubeFallbackExtractor.UnthrottledAudioSource(
          url = bundle.uploadAudioUrl,
          itag = NewPipeRepository.extractItagFromUrl(bundle.uploadAudioUrl),
          bitrateKbps = bundle.uploadAudioBitrateKbps,
          mimeType = bundle.uploadAudioMimeType,
          contentLengthBytes = bundle.uploadAudioSizeBytes,
          userAgent = fallbackUa,
          clientName = "BUNDLE",
          attachCookies = bundle.attachCookies,
          sendOriginHeaders = bundle.sendOriginHeaders,
          originUrl = bundle.originUrl,
        )
      )
    }

    if (candidates.isEmpty()) {
      throw IOException("تعذّر العثور على رابط صوتي صالح للتنزيل.")
    }

    var lastError: Throwable? = null
    for ((index, candidate) in candidates.withIndex()) {
      currentCoroutineContext().ensureActive()
      if (index > 0) {
        onSwitchCandidate("التحويل تلقائياً لمسار أسرع (${candidate.clientName} · itag ${candidate.itag})...")
      }
      try {
        return downloadAudioChunkedParallel(
          source = candidate,
          targetFile = targetFile,
          maxBytes = maxBytes,
          throwDirectThresholdIfExceeded = throwDirectThresholdIfExceeded,
          cookieHeader = if (candidate.attachCookies) webCookie else null,
          onProgress = onProgress,
        )
      } catch (ce: CancellationException) {
        throw ce
      } catch (exceeded: DirectThresholdExceededException) {
        throw exceeded
      } catch (tooLarge: AudioTooLargeException) {
        throw tooLarge
      } catch (stalled: AudioDownloadStalledException) {
        Log.w(
          TAG,
          "Audio download stalled (<40 KB/s >10s) on ${candidate.clientName} itag=${candidate.itag}; trying next candidate",
        )
        lastError = stalled
        runCatching { if (targetFile.exists()) targetFile.delete() }
      } catch (t: Throwable) {
        Log.w(
          TAG,
          "Chunked download failed on ${candidate.clientName} itag=${candidate.itag}: ${t.message}",
        )
        lastError = t
        runCatching { if (targetFile.exists()) targetFile.delete() }
      }
    }

    throw lastError ?: IOException("تعذّر تنزيل الصوت الخفيف من يوتيوب.")
  }

  private fun buildChunkRequest(
    source: InnerTubeFallbackExtractor.UnthrottledAudioSource,
    rangeStart: Long,
    rangeEnd: Long,
    cookieHeader: String?,
  ): Request {
    val builder = Request.Builder()
      .url(source.url)
      .get()
      .header("User-Agent", source.userAgent)
      .header("Range", "bytes=$rangeStart-$rangeEnd")
      .header("Accept", "*/*")

    if (source.sendOriginHeaders) {
      val cleanOrigin = source.originUrl.trimEnd('/')
      builder
        .header("Origin", cleanOrigin)
        .header("Referer", "$cleanOrigin/")
    }

    if (!cookieHeader.isNullOrBlank() && OkHttpDownloader.isEligibleForYouTubeCookie(source.url)) {
      builder.header("Cookie", cookieHeader)
    }
    return builder.build()
  }

  /**
   * Probes total audio size via a 1-byte Range request (`Range: bytes=0-0`) so we never start a
   * single continuous download and can reject `> 8 MB` direct files immediately.
   */
  private suspend fun probeAudioRangeMetadata(
    source: InnerTubeFallbackExtractor.UnthrottledAudioSource,
    cookieHeader: String?,
  ): RangeProbeResult {
    val probeReq = buildChunkRequest(source, rangeStart = 0L, rangeEnd = 0L, cookieHeader = cookieHeader)
    youtubeHttpClient.newCall(probeReq).executeCancellable().use { resp ->
      if (resp.code != 206 && resp.code != 200) {
        throw IOException("رفض خادم يوتيوب طلب الصوت (HTTP ${resp.code}).")
      }
      val fromContentRange = parseTotalLengthFromContentRange(resp.header("Content-Range"))
      val contentLengthHeader = resp.header("Content-Length")?.toLongOrNull() ?: -1L
      val total = when {
        fromContentRange > 0L -> fromContentRange
        resp.code == 200 && contentLengthHeader > 0L -> contentLengthHeader
        source.contentLengthBytes > 0L -> source.contentLengthBytes
        else -> -1L
      }
      return RangeProbeResult(
        totalBytes = total,
        contentType = resp.header("Content-Type"),
        supportsRanges = resp.code == 206,
      )
    }
  }

  /**
   * Downloads a `googlevideo.com` audio track strictly via **1 MB Chunked Range Requests**
   * (`Range: bytes=start-end`) across up to 3 parallel coroutines writing directly into a
   * pre-allocated [RandomAccessFile], monitored by a 10-second `< 40 KB/s` stall watchdog.
   *
   * NEVER issues a single continuous HTTP GET for the entire audio stream.
   */
  private suspend fun downloadAudioChunkedParallel(
    source: InnerTubeFallbackExtractor.UnthrottledAudioSource,
    targetFile: File,
    maxBytes: Long,
    throwDirectThresholdIfExceeded: Boolean,
    cookieHeader: String?,
    onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit,
  ): ChunkedDownloadResult {
    val probe = probeAudioRangeMetadata(source, cookieHeader)
    val totalBytes = probe.totalBytes
    if (totalBytes <= 0L) {
      throw IOException("تعذّر تحديد حجم ملف الصوت للتنزيل المجزأ.")
    }
    if (totalBytes > maxBytes) {
      if (throwDirectThresholdIfExceeded) throw DirectThresholdExceededException()
      throw AudioTooLargeException("تجاوز حجم الصوت 44 ميجابايت. يمكنك التشغيل بالصوت الأصلي.")
    }

    // Pre-allocate output file to exact total size so parallel workers write cleanly at their offsets
    if (targetFile.exists()) targetFile.delete()
    RandomAccessFile(targetFile, "rw").use { raf ->
      raf.setLength(totalBytes)
    }

    val ranges = buildByteRanges(totalBytes = totalBytes, chunkSizeBytes = CHUNK_SIZE_BYTES)
    val downloadedBytes = AtomicLong(0L)
    val activeCalls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    val semaphore = Semaphore(MAX_PARALLEL_CHUNKS)
    val startMs = System.currentTimeMillis()

    try {
      coroutineScope {
        // Companion watchdog + live speed/progress reporter (ticks every 500ms)
        val watchdogJob = launch(Dispatchers.IO) {
          var windowStartMs = System.currentTimeMillis()
          var windowStartBytes = 0L
          var lastTickMs = windowStartMs
          var lastTickBytes = 0L

          while (isActive) {
            delay(500L)
            val now = System.currentTimeMillis()
            val done = downloadedBytes.get()

            // Rolling speed over recent interval (blended with overall speed for smooth display)
            val tickElapsed = (now - lastTickMs).coerceAtLeast(1L)
            val instantBps = ((done - lastTickBytes) * 1000L) / tickElapsed
            val totalElapsed = (now - startMs).coerceAtLeast(1L)
            val avgBps = (done * 1000L) / totalElapsed
            val displaySpeedBps = if (instantBps > 0L) instantBps else avgBps

            val pct = ((done * 100L) / totalBytes).toInt().coerceIn(1, 99)
            onProgress(pct, done, totalBytes, displaySpeedBps)

            lastTickMs = now
            lastTickBytes = done

            // Stall watchdog: reset 10s window whenever throughput is healthy (>= 40 KB/s)
            val windowElapsed = now - windowStartMs
            val windowBytes = done - windowStartBytes
            if (windowElapsed >= 1_500L) {
              val windowBps = (windowBytes * 1000L) / windowElapsed
              if (windowBps >= MIN_ACCEPTABLE_SPEED_BPS) {
                windowStartMs = now
                windowStartBytes = done
              } else if (isDownloadStalled(elapsedWindowMs = windowElapsed, bytesInWindow = windowBytes)) {
                activeCalls.forEach { it.cancel() }
                throw AudioDownloadStalledException(
                  "تباطأ تنزيل الصوت لأقل من 40 KB/s لمدة 10 ثوانٍ (${source.clientName})",
                )
              }
            }
          }
        }

        try {
          val workerJobs = ranges.map { range ->
            async(Dispatchers.IO) {
              semaphore.withPermit {
                currentCoroutineContext().ensureActive()
                downloadSingleChunkToOffset(
                  source = source,
                  range = range,
                  targetFile = targetFile,
                  cookieHeader = cookieHeader,
                  downloadedBytes = downloadedBytes,
                  activeCalls = activeCalls,
                )
              }
            }
          }
          workerJobs.awaitAll()
        } finally {
          watchdogJob.cancel()
          activeCalls.forEach { it.cancel() }
        }
      }
    } catch (t: Throwable) {
      activeCalls.forEach { it.cancel() }
      throw t
    }

    val elapsedTotal = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
    val finalSpeedBps = (totalBytes * 1000L) / elapsedTotal
    onProgress(100, totalBytes, totalBytes, finalSpeedBps)

    return ChunkedDownloadResult(
      mimeType = probe.contentType ?: source.mimeType,
      totalBytes = totalBytes,
      clientName = source.clientName,
      itag = source.itag,
    )
  }

  private suspend fun downloadSingleChunkToOffset(
    source: InnerTubeFallbackExtractor.UnthrottledAudioSource,
    range: LongRange,
    targetFile: File,
    cookieHeader: String?,
    downloadedBytes: AtomicLong,
    activeCalls: MutableSet<okhttp3.Call>,
  ) {
    val expectedChunkLen = (range.last - range.first) + 1L
    var lastErr: Throwable? = null

    // Retry each individual 1 MB chunk up to 2 times on transient socket drops
    for (attempt in 0..1) {
      currentCoroutineContext().ensureActive()
      var chunkWritten = 0L
      val req = buildChunkRequest(source, range.first, range.last, cookieHeader)
      val call = youtubeHttpClient.newCall(req)
      activeCalls.add(call)
      try {
        call.executeCancellable().use { resp ->
          val validCode = resp.code == 206 || (resp.code == 200 && range.first == 0L)
          if (!validCode) {
            throw IOException("فشل تنزيل جزء الصوت المجزأ (HTTP ${resp.code}).")
          }
          val body = resp.body ?: throw IOException("استجابة جزء الصوت فارغة.")
          val buffer = ByteArray(16 * 1024)
          body.byteStream().use { input ->
            RandomAccessFile(targetFile, "rw").use { raf ->
              raf.seek(range.first)
              while (chunkWritten < expectedChunkLen) {
                currentCoroutineContext().ensureActive()
                val toRead = minOf(buffer.size.toLong(), expectedChunkLen - chunkWritten).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read == -1) break
                raf.write(buffer, 0, read)
                chunkWritten += read
                downloadedBytes.addAndGet(read.toLong())
              }
            }
          }
        }
        if (chunkWritten == expectedChunkLen) {
          return
        }
        // Roll back partial progress before retrying chunk
        downloadedBytes.addAndGet(-chunkWritten)
        lastErr = IOException("اكتمل جزء صوتي ناقص ($chunkWritten/$expectedChunkLen)")
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        downloadedBytes.addAndGet(-chunkWritten)
        lastErr = t
        if (attempt == 1) throw t
        delay(250L)
      } finally {
        activeCalls.remove(call)
      }
    }
    throw lastErr ?: IOException("تعذّر تنزيل جزء من الصوت.")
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
  class AudioDownloadStalledException(message: String) : IOException(message)
  private class DirectThresholdExceededException : IOException("Audio exceeds 8MB direct multipart threshold")

  companion object {
    private const val TAG = "CloudVocalRepository"
    const val HEADER_API_KEY = "X-Safaa-Key"
    const val DIRECT_MULTIPART_MAX_BYTES = 8L * 1024L * 1024L // 8 MB -> direct multipart POST /process & /prefetch
    const val MAX_UPLOAD_BYTES = 44L * 1024L * 1024L
    const val LARGE_FALLBACK_CONFIRM_BYTES = 12L * 1024L * 1024L
    const val CHUNK_SIZE_BYTES = 1024L * 1024L // 1 MB Range chunk size to bypass YouTube throttling
    const val MAX_PARALLEL_CHUNKS = 3 // 2–3 concurrent Range connections
    const val MIN_ACCEPTABLE_SPEED_BPS = 40L * 1024L // 40 KB/s stall threshold
    const val STALL_TIMEOUT_MS = 10_000L // 10 seconds continuous low-speed watchdog
    const val STAGE_SEPARATING_ARABIC = "جاري العزل بالذكاء الاصطناعي..."
    const val LONG_VIDEO_THRESHOLD_MS = 15L * 60L * 1000L
    const val FAST_POLL_INTERVAL_MS = 4_000L // First 60s -> every 4s
    const val SLOW_POLL_INTERVAL_MS = 8_000L // After 60s -> every 8s
    const val FAST_POLL_WINDOW_MS = 60_000L
    const val MAX_POLL_DURATION_MS = 12L * 60L * 1000L // Up to 12 minutes max

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

    private val json = Json {
      ignoreUnknownKeys = true
      isLenient = true
    }

    /** Splits [totalBytes] into inclusive 1 MB byte ranges (`0..1048575`, `1048576..2097151`, ...). */
    fun buildByteRanges(
      totalBytes: Long,
      chunkSizeBytes: Long = CHUNK_SIZE_BYTES,
    ): List<LongRange> {
      if (totalBytes <= 0L || chunkSizeBytes <= 0L) return emptyList()
      val result = mutableListOf<LongRange>()
      var start = 0L
      while (start < totalBytes) {
        val end = minOf(start + chunkSizeBytes - 1L, totalBytes - 1L)
        result.add(start..end)
        start = end + 1L
      }
      return result
    }

    /** Parses total byte length from an HTTP `Content-Range: bytes 0-0/6291456` header. */
    fun parseTotalLengthFromContentRange(header: String?): Long {
      if (header.isNullOrBlank()) return -1L
      return CONTENT_RANGE_TOTAL_REGEX.find(header.trim())?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
    }

    /** Returns true when speed stays `< 40 KB/s` continuously for `>= 10 seconds`. */
    fun isDownloadStalled(
      elapsedWindowMs: Long,
      bytesInWindow: Long,
    ): Boolean {
      if (elapsedWindowMs < STALL_TIMEOUT_MS) return false
      val speedBps = (bytesInWindow.coerceAtLeast(0L) * 1000L) / elapsedWindowMs
      return speedBps < MIN_ACCEPTABLE_SPEED_BPS
    }

    fun formatSpeedArabic(bytesPerSec: Long): String {
      val safeBps = bytesPerSec.coerceAtLeast(0L)
      return if (safeBps >= 1024L * 1024L) {
        String.format(Locale.US, "%.1f MB/s", safeBps / (1024.0 * 1024.0))
      } else {
        "${safeBps / 1024L} KB/s"
      }
    }

    /** Stage 1 progress text: `جاري تنزيل الصوت: X.X / Y.Y MB (السرعة Z KB/s)` */
    fun formatDownloadProgressArabic(
      downloadedBytes: Long,
      totalBytes: Long,
      speedBytesPerSec: Long,
    ): String {
      val dlMb = downloadedBytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
      val speedText = formatSpeedArabic(speedBytesPerSec)
      return if (totalBytes > 0L) {
        val totalMb = totalBytes / (1024.0 * 1024.0)
        String.format(Locale.US, "جاري تنزيل الصوت: %.1f / %.1f MB (السرعة %s)", dlMb, totalMb, speedText)
      } else {
        String.format(Locale.US, "جاري تنزيل الصوت: %.1f MB (السرعة %s)", dlMb, speedText)
      }
    }

    /** Stage 2 progress text: `جاري الرفع للسيرفر: X.X / Y.Y MB` */
    fun formatUploadProgressArabic(
      uploadedBytes: Long,
      totalBytes: Long,
    ): String {
      val upMb = uploadedBytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
      return if (totalBytes > 0L) {
        val totalMb = totalBytes / (1024.0 * 1024.0)
        String.format(Locale.US, "جاري الرفع للسيرفر: %.1f / %.1f MB", upMb, totalMb)
      } else {
        String.format(Locale.US, "جاري الرفع للسيرفر: %.1f MB", upMb)
      }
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
