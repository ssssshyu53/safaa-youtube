package com.example.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * Custom OkHttp-backed Downloader for NewPipeExtractor (ad-free direct YouTube extraction).
 */
class OkHttpDownloader private constructor(
  val client: OkHttpClient,
) : Downloader() {

  /**
   * Account-safety safeguard: OFF by default so NewPipeExtractor fetches public stream URLs
   * without sending the user's signed-in Google cookies. Only enabled if user explicitly opts in
   * via Settings (e.g. for age-restricted videos).
   */
  @Volatile
  var enableAccountCookies: Boolean = false

  @Volatile
  var cookieProvider: ((String) -> String?)? = null

  private val threadAuthOverride = ThreadLocal<Boolean>()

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

  @Throws(IOException::class, ReCaptchaException::class)
  override fun execute(request: Request): Response {
    val httpMethod = request.httpMethod()
    val url = request.url()
    val headers = request.headers()
    val dataToSend = request.dataToSend()

    val requestBody = dataToSend?.toRequestBody(null)

    val okRequestBuilder = okhttp3.Request.Builder()
      .method(httpMethod, if (httpMethod == "POST" || httpMethod == "PUT") requestBody ?: ByteArray(0).toRequestBody(null) else requestBody)
      .url(url)
      .header("User-Agent", USER_AGENT)

    for ((headerName, headerValues) in headers) {
      if (headerValues.size > 1) {
        okRequestBuilder.removeHeader(headerName)
        for (value in headerValues) {
          okRequestBuilder.addHeader(headerName, value)
        }
      } else if (headerValues.size == 1) {
        okRequestBuilder.header(headerName, headerValues[0])
      }
    }

    // Strict cookie boundary: only attach WebView cookies if user opted in OR bot-block auth fallback is active,
    // AND target is strictly HTTPS YouTube / GoogleVideo.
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

    client.newCall(okRequestBuilder.build()).execute().use { response ->
      if (response.code == 429) {
        throw ReCaptchaException("reCaptcha Challenge requested", url)
      }
      val bodyString = response.body?.string() ?: ""
      val latestUrl = response.request.url.toString()
      return Response(
        response.code,
        response.message,
        response.headers.toMultimap(),
        bodyString,
        latestUrl,
      )
    }
  }

  companion object {
    const val USER_AGENT =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile
    private var instance: OkHttpDownloader? = null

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
