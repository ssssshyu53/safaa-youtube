package com.example.data

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.brotli.BrotliInterceptor
import org.schabi.newpipe.extractor.downloader.CancellableCall
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.downloader.StreamingResponse
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.plugin.PluginDownloaderAdapters

/**
 * Sawn-compatible OkHttp Downloader (with Brotli decompression, parallel `executeAsync`,
 * streaming responses, URL parse cache, and optional signed-in YouTube cookie forwarding).
 */
class OkHttpDownloader private constructor(
  val client: OkHttpClient,
) : Downloader() {

  @Volatile
  var enableAccountCookies: Boolean = false

  @Volatile
  var cookieProvider: ((String) -> String?)? = null

  private val threadAuthOverride = ThreadLocal<Boolean>()

  private val parsedUrls = object : LinkedHashMap<String, HttpUrl>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HttpUrl>?): Boolean =
      size > 64
  }

  init {
    for (url in COMMON_YOUTUBE_API_URLS) {
      parseUrl(url)
    }
  }

  fun <T> withTemporaryAccountAuth(block: () -> T): T {
    val previous = threadAuthOverride.get()
    threadAuthOverride.set(true)
    return try {
      block()
    } finally {
      if (previous == null) {
        threadAuthOverride.remove()
      } else {
        threadAuthOverride.set(previous)
      }
    }
  }

  private fun parseUrl(url: String): HttpUrl {
    synchronized(parsedUrls) {
      parsedUrls[url]?.let { return it }
      val parsed = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid URL: $url")
      parsedUrls[url] = parsed
      return parsed
    }
  }

  private fun clientFor(request: Request, baseClient: OkHttpClient = client): OkHttpClient {
    return if (request.followRedirects()) {
      baseClient
    } else {
      baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    }
  }

  private fun buildRequestBody(httpMethod: String, dataToSend: ByteArray?): RequestBody? {
    if (dataToSend != null) {
      return dataToSend.toRequestBody(null)
    }
    return if (httpMethod == "POST" || httpMethod == "PUT") {
      ByteArray(0).toRequestBody(null)
    } else {
      null
    }
  }

  private fun buildOkHttpRequest(request: Request): okhttp3.Request {
    val httpMethod = request.httpMethod()
    val url = request.url()
    val headers = request.headers()
    val dataToSend = request.dataToSend()

    val okRequestBuilder = okhttp3.Request.Builder()
      .method(httpMethod, buildRequestBody(httpMethod, dataToSend))
      .url(parseUrl(url))
      .header("User-Agent", USER_AGENT)

    for ((headerName, headerValues) in headers) {
      okRequestBuilder.removeHeader(headerName)
      for (value in headerValues) {
        okRequestBuilder.addHeader(headerName, value)
      }
    }

    val allowCookiesForCall = enableAccountCookies || threadAuthOverride.get() == true
    if (allowCookiesForCall && isEligibleForYouTubeCookie(url)) {
      val cookieHeader = runCatching { cookieProvider?.invoke(url) }.getOrNull()
      if (!cookieHeader.isNullOrBlank() && !headers.containsKey("Cookie")) {
        okRequestBuilder.header("Cookie", cookieHeader)
        if (url.contains("/youtubei/", ignoreCase = true) && !headers.containsKey("Authorization")) {
          val origin = if (url.contains("://m.youtube.com", ignoreCase = true)) {
            "https://m.youtube.com"
          } else {
            "https://www.youtube.com"
          }
          InnerTubeFallbackExtractor.computeSapisidHashHeader(cookieHeader, origin)?.let { auth ->
            okRequestBuilder.header("Authorization", auth)
            okRequestBuilder.header("X-Origin", origin)
            okRequestBuilder.header("X-Goog-AuthUser", "0")
          }
        }
      }
    }

    return okRequestBuilder.build()
  }

  @Throws(ReCaptchaException::class)
  private fun checkResponseCode(response: okhttp3.Response, originalUrl: String) {
    if (response.code != 429) return
    val destination = response.request.url
    val redirectedChallenge = destination.isHttps &&
      destination.host.trimEnd('.') in setOf("google.com", "www.google.com") &&
      destination.encodedPath.startsWith("/sorry/") &&
      originalUrl.toHttpUrlOrNull()?.host?.let(::isYoutubeHost) == true
    if (isYoutubeHost(destination.host) || redirectedChallenge) {
      throw ReCaptchaException("reCaptcha Challenge requested", originalUrl)
    }
  }

  private fun responseCharset(body: ResponseBody): Charset {
    val contentType = body.contentType()
    return contentType?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
  }

  @Throws(IOException::class, ReCaptchaException::class)
  private fun buildExtractorResponse(
    response: okhttp3.Response,
    originalUrl: String,
  ): Response {
    checkResponseCode(response, originalUrl)
    var responseBodyBytes = ByteArray(0)
    var responseBodyString: String? = null
    response.body?.use { body ->
      responseBodyBytes = body.bytes()
      responseBodyString = String(responseBodyBytes, responseCharset(body))
    }
    return Response(
      response.code,
      response.message,
      response.headers.toMultimap(),
      responseBodyString,
      responseBodyBytes,
      response.request.url.toString(),
    )
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun execute(request: Request): Response {
    val okRequest = buildOkHttpRequest(request)
    clientFor(request).newCall(okRequest).execute().use { response ->
      return buildExtractorResponse(response, request.url())
    }
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun executeAsync(request: Request, input: AsyncCallback): CancellableCall {
    val callback = PluginDownloaderAdapters.asyncCallback(input)
    val call = clientFor(request).newCall(buildOkHttpRequest(request))
    val cancellableCall = CancellableCall(call)
    call.enqueue(object : Callback {
      override fun onFailure(call: Call, e: IOException) {
        try {
          callback.onError(e)
        } finally {
          cancellableCall.setFinished()
        }
      }

      override fun onResponse(call: Call, response: okhttp3.Response) {
        try {
          response.use {
            val extractorResponse = buildExtractorResponse(it, request.url())
            callback.onSuccess(extractorResponse)
          }
        } catch (e: IOException) {
          callback.onError(e)
        } catch (e: ExtractionException) {
          callback.onError(e)
        } finally {
          cancellableCall.setFinished()
        }
      }
    })
    return cancellableCall
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun getStreaming(
    url: String,
    headers: Map<String, List<String>>?,
    localization: Localization?,
  ): StreamingResponse {
    val req = Request.newBuilder().get(url).headers(headers).localization(localization).build()
    return executeStreaming(req, client)
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun getStreaming(
    url: String,
    headers: Map<String, List<String>>?,
    localization: Localization?,
    timeoutMs: Long,
  ): StreamingResponse {
    val req = Request.newBuilder().get(url).headers(headers).localization(localization).build()
    return getStreaming(req, timeoutMs)
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun getStreaming(request: Request, timeoutMs: Long): StreamingResponse {
    val bounded = timeoutMs.coerceAtLeast(1L)
    val timedClient = client.newBuilder()
      .callTimeout(bounded, TimeUnit.MILLISECONDS)
      .connectTimeout(bounded, TimeUnit.MILLISECONDS)
      .readTimeout(bounded, TimeUnit.MILLISECONDS)
      .build()
    return executeStreaming(request, timedClient)
  }

  @Throws(IOException::class, ReCaptchaException::class)
  override fun postStreaming(
    url: String,
    headers: Map<String, List<String>>?,
    dataToSend: ByteArray?,
    localization: Localization?,
  ): StreamingResponse {
    val req = Request.newBuilder()
      .post(url, dataToSend)
      .headers(headers)
      .localization(localization)
      .build()
    return executeStreaming(req, client)
  }

  @Throws(IOException::class, ReCaptchaException::class)
  private fun executeStreaming(request: Request, requestClient: OkHttpClient): StreamingResponse {
    val response = clientFor(request, requestClient).newCall(buildOkHttpRequest(request)).execute()
    try {
      checkResponseCode(response, request.url())
    } catch (error: ReCaptchaException) {
      response.close()
      throw error
    }
    val body = response.body
    return StreamingResponse(
      response.code,
      response.headers.toMultimap(),
      body?.byteStream() ?: ByteArrayInputStream(ByteArray(0)),
      response.request.url.toString(),
    )
  }

  companion object {
    const val USER_AGENT =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    private const val YOUTUBE_INNERTUBE_URL = "https://www.youtube.com/youtubei/v1/"
    private val COMMON_YOUTUBE_API_URLS = arrayOf(
      "${YOUTUBE_INNERTUBE_URL}browse?prettyPrint=false",
      "${YOUTUBE_INNERTUBE_URL}next?prettyPrint=false",
      "${YOUTUBE_INNERTUBE_URL}player?prettyPrint=false",
      "${YOUTUBE_INNERTUBE_URL}search?prettyPrint=false",
    )

    private val YOUTUBE_HOSTS = setOf(
      "youtube.com",
      "youtu.be",
      "youtube-nocookie.com",
      "youtubei.googleapis.com",
      "youtube.googleapis.com",
    )

    @Volatile
    private var instance: OkHttpDownloader? = null

    private fun isYoutubeHost(host: String): Boolean {
      val normalized = host.trimEnd('.')
      return YOUTUBE_HOSTS.any { normalized == it || normalized.endsWith(".$it") }
    }

    fun isEligibleForYouTubeCookie(url: String): Boolean {
      val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
      if (!uri.scheme.equals("https", ignoreCase = true)) return false
      val host = uri.host?.lowercase() ?: return false
      return host == "youtube.com" ||
        host.endsWith(".youtube.com") ||
        host.endsWith(".googlevideo.com")
    }

    fun getInstance(): OkHttpDownloader {
      return instance ?: synchronized(this) {
        instance ?: OkHttpDownloader(
          OkHttpClient.Builder()
            .addInterceptor(BrotliInterceptor)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        ).also { instance = it }
      }
    }
  }
}
