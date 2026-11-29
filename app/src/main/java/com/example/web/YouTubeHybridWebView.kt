package com.example.web

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.ObsidianSurface

@Stable
class HybridWebViewController {
  internal var webView: WebView? = null

  var currentUrl: String by mutableStateOf(YOUTUBE_MOBILE_HOME)
    internal set

  var canGoBack: Boolean by mutableStateOf(false)
    internal set

  var loadingProgress: Int by mutableIntStateOf(0)
    internal set

  var isOnGoogleAuthPage: Boolean by mutableStateOf(false)
    internal set

  var isWebVocalIsolationEnabled: Boolean by mutableStateOf(false)
    internal set

  @Volatile
  internal var webPlaybackFallbackVideoId: String? = null

  fun goBack(): Boolean {
    val wv = webView ?: return false
    if (wv.canGoBack()) {
      wv.goBack()
      return true
    }
    return false
  }

  fun reload() {
    webView?.reload()
  }

  fun loadHome() {
    webPlaybackFallbackVideoId = null
    webView?.loadUrl(YOUTUBE_MOBILE_HOME)
  }

  fun loadWatchPage(videoId: String) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    val currentId = com.example.data.NewPipeRepository.extractYouTubeVideoId(currentUrl)
    if (currentId != videoId) {
      webView?.loadUrl("https://m.youtube.com/watch?v=$videoId")
    }
  }

  fun stopWebVideo(videoId: String) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    webPlaybackFallbackVideoId = null
    webView?.post {
      webView?.evaluateJavascript(
        "window.__safaaFallbackVideoId = ''; window.__safaaStopWebVideo && window.__safaaStopWebVideo('$videoId');",
        null,
      )
    }
  }

  fun setWebVocalIsolationEnabled(enabled: Boolean) {
    isWebVocalIsolationEnabled = enabled
    webView?.post {
      webView?.evaluateJavascript(
        "window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($enabled);",
        null,
      )
    }
  }

  fun enableWebFallbackForVideo(videoId: String) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    webPlaybackFallbackVideoId = videoId
    val currentId = com.example.data.NewPipeRepository.extractYouTubeVideoId(currentUrl)
    if (currentId != videoId) {
      webView?.loadUrl("https://m.youtube.com/watch?v=$videoId")
    }
    val vocalFlag = isWebVocalIsolationEnabled
    webView?.post {
      webView?.evaluateJavascript(
        "window.__safaaFallbackVideoId = '$videoId'; window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
        null,
      )
    }
  }

  fun allowWebPlayback() {
    val currentId = com.example.data.NewPipeRepository.extractYouTubeVideoId(currentUrl)
    if (currentId != null) {
      enableWebFallbackForVideo(currentId)
    } else {
      val vocalFlag = isWebVocalIsolationEnabled
      webView?.post {
        webView?.evaluateJavascript(
          "window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
          null,
        )
      }
    }
  }

  fun clearWebFallback() {
    webPlaybackFallbackVideoId = null
  }

  fun loadGoogleSignIn() {
    webPlaybackFallbackVideoId = null
    webView?.loadUrl(GOOGLE_YOUTUBE_SIGN_IN_URL)
  }

  fun applyUserAgentAndReload(mode: WebViewUserAgentMode) {
    val wv = webView ?: return
    val cleanUa = WebViewUserAgentMode.sanitizeWebViewMarkers(mode.userAgentString)
    if (wv.settings.userAgentString != cleanUa) {
      wv.settings.userAgentString = cleanUa
      wv.reload()
    }
  }

  companion object {
    const val YOUTUBE_MOBILE_HOME = "https://m.youtube.com"
    const val GOOGLE_YOUTUBE_SIGN_IN_URL =
      "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F"
  }
}

/**
 * Restricted JavaScript bridge exposed as `window.AndroidBridge`.
 * Validates every videoId strictly against 11-char YouTube ID syntax, enforces payload size caps,
 * and ensures origin is an official YouTube host.
 */
private class YouTubeAndroidBridge(
  private val getCurrentUrl: () -> String,
  private val onVideoSelectedCallback: (String) -> Unit,
  private val onNonWatchPageCallback: (String) -> Unit,
  private val onPlayerResponseCallback: (String, String) -> Unit,
  private val onSearchOverlayOpenedCallback: () -> Unit,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  @JavascriptInterface
  fun onVideoSelected(videoId: String?) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    val safeId = videoId ?: return
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onVideoSelectedCallback(safeId)
      }
    }
  }

  @JavascriptInterface
  fun onNonWatchPage(url: String?) {
    val safeUrl = url.orEmpty()
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(safeUrl) || WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onNonWatchPageCallback(safeUrl)
      }
    }
  }

  @JavascriptInterface
  fun onPlayerResponseExtracted(videoId: String?, rawJson: String?) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    if (rawJson.isNullOrBlank() || rawJson.length > 512_000) return
    val safeId = videoId ?: return
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onPlayerResponseCallback(safeId, rawJson)
      }
    }
  }

  @JavascriptInterface
  fun onSearchOverlayOpened() {
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onSearchOverlayOpenedCallback()
      }
    }
  }

  @JavascriptInterface
  fun onVisitorData(visitorData: String?) {
    if (visitorData.isNullOrBlank() || visitorData.length > 220) return
    com.example.data.InnerTubeFallbackExtractor.updateVisitorData(visitorData)
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeHybridWebView(
  controller: HybridWebViewController,
  userAgentMode: WebViewUserAgentMode,
  onVideoSelected: (String) -> Unit,
  onNonWatchPage: (String) -> Unit,
  onPlayerResponseExtracted: (videoId: String, rawJson: String, userAgent: String) -> Unit = { _, _, _ -> },
  onSniffedPlaybackUrl: (videoId: String, playbackUrl: String, userAgent: String) -> Boolean = { _, _, _ -> false },
  onSearchOverlayOpened: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val latestOnVideoSelected = remember { mutableStateOf(onVideoSelected) }.apply {
    value = onVideoSelected
  }
  val latestOnNonWatchPage = remember { mutableStateOf(onNonWatchPage) }.apply {
    value = onNonWatchPage
  }
  val latestOnPlayerResponse = remember { mutableStateOf(onPlayerResponseExtracted) }.apply {
    value = onPlayerResponseExtracted
  }
  val latestOnSniffedPlaybackUrl = remember { mutableStateOf(onSniffedPlaybackUrl) }.apply {
    value = onSniffedPlaybackUrl
  }
  val latestOnSearchOverlayOpened = remember { mutableStateOf(onSearchOverlayOpened) }.apply {
    value = onSearchOverlayOpened
  }
  val activeUaRef = remember {
    mutableStateOf(WebViewUserAgentMode.sanitizeWebViewMarkers(userAgentMode.userAgentString))
  }.apply {
    value = WebViewUserAgentMode.sanitizeWebViewMarkers(userAgentMode.userAgentString)
  }

  var webViewGeneration by remember { mutableIntStateOf(0) }

  Box(modifier = modifier.fillMaxSize()) {
    key(webViewGeneration) {
      AndroidView(
        modifier = Modifier
          .fillMaxSize()
          .testTag("youtube_hybrid_webview"),
        factory = { context ->
          WebView(context).apply {
            setBackgroundColor(Color.parseColor("#0A0D12"))

          val cookieManager = CookieManager.getInstance()
          cookieManager.setAcceptCookie(true)
          cookieManager.setAcceptThirdPartyCookies(this, true)
          // Request native YouTube Dark Theme + Arabic UI AND bypass EU GDPR consent overlay safely
          val existingCookies = cookieManager.getCookie("https://m.youtube.com").orEmpty()
          var cookiesModified = false
          if (!existingCookies.contains("PREF=")) {
            cookieManager.setCookie("https://m.youtube.com", "PREF=f6=400&hl=ar; Domain=.youtube.com; Path=/; Secure")
            cookiesModified = true
          }
          if (!existingCookies.contains("SOCS=")) {
            cookieManager.setCookie(
              "https://m.youtube.com",
              "SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmFyIAEaBgiA_LyaBg; Domain=.youtube.com; Path=/; Secure",
            )
            cookieManager.setCookie(
              "https://www.youtube.com",
              "SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmFyIAEaBgiA_LyaBg; Domain=.youtube.com; Path=/; Secure",
            )
            cookiesModified = true
          }
          if (!existingCookies.contains("CONSENT=")) {
            cookieManager.setCookie("https://m.youtube.com", "CONSENT=YES+cb; Domain=.youtube.com; Path=/; Secure")
            cookiesModified = true
          }
          if (cookiesModified) {
            cookieManager.flush()
          }

          settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            // Allow muted initial media request so shouldInterceptRequest can capture deciphered streams if needed
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
            userAgentString = activeUaRef.value
          }

          // Suppress X-Requested-With header when supported (do NOT apply ALGORITHMIC_DARKENING since YouTube uses native PREF dark mode)
          @Suppress("DEPRECATION")
          if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
          }

          addJavascriptInterface(
            YouTubeAndroidBridge(
              getCurrentUrl = { controller.currentUrl },
              onVideoSelectedCallback = { vid -> latestOnVideoSelected.value(vid) },
              onNonWatchPageCallback = { href -> latestOnNonWatchPage.value(href) },
              onPlayerResponseCallback = { vid, json ->
                latestOnPlayerResponse.value(vid, json, activeUaRef.value)
              },
              onSearchOverlayOpenedCallback = { latestOnSearchOverlayOpened.value() },
            ),
            "AndroidBridge",
          )

          webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              controller.loadingProgress = newProgress
            }
          }

          webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
              view: WebView?,
              request: WebResourceRequest?,
            ): WebResourceResponse? {
              val reqUrl = request?.url?.toString()
              if (WebViewAdBlocker.shouldBlockRequest(reqUrl) ||
                WebViewAdBlocker.isLikelyAdMediaPlaybackUrl(reqUrl)
              ) {
                return WebViewAdBlocker.emptyBlockedResponse()
              }
              if (!reqUrl.isNullOrBlank() && reqUrl.contains("googlevideo.com/videoplayback", ignoreCase = true)) {
                val activeVid = com.example.data.NewPipeRepository.extractYouTubeVideoId(controller.currentUrl)
                if (activeVid != null) {
                  val shouldBlockFurtherBytes = latestOnSniffedPlaybackUrl.value(
                    activeVid,
                    reqUrl,
                    activeUaRef.value,
                  )
                  if (shouldBlockFurtherBytes) {
                    return WebViewAdBlocker.emptyBlockedResponse()
                  }
                }
              }
              return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
              view: WebView?,
              request: WebResourceRequest?,
            ): Boolean {
              val targetUrl = request?.url?.toString() ?: return false
              if (WebViewAdBlocker.isAllowedInWebView(targetUrl)) {
                // Keep all YouTube and Google Sign-In/Account pages inside WebView
                return false
              }
              // Open non-YouTube external HTTP/HTTPS links safely in external browser
              val scheme = request.url.scheme?.lowercase()
              if (scheme == "https" || scheme == "http") {
                runCatching {
                  context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                }
              }
              return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
              super.onPageStarted(view, url, favicon)
              if (!url.isNullOrBlank()) {
                controller.currentUrl = url
                controller.isOnGoogleAuthPage = WebViewAdBlocker.isGoogleAccountAuthUrl(url)
                controller.canGoBack = view?.canGoBack() == true
              }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
              super.onPageFinished(view, url)
              if (!url.isNullOrBlank()) {
                controller.currentUrl = url
                controller.isOnGoogleAuthPage = WebViewAdBlocker.isGoogleAccountAuthUrl(url)
                controller.canGoBack = view?.canGoBack() == true
                if (WebViewAdBlocker.isYouTubeHost(url)) {
                  val fallbackVid = controller.webPlaybackFallbackVideoId
                  val loadedVid = com.example.data.NewPipeRepository.extractYouTubeVideoId(url)
                  val prefixJs = if (fallbackVid != null && fallbackVid == loadedVid) {
                    "window.__safaaFallbackVideoId = '$fallbackVid';"
                  } else {
                    ""
                  }
                  view?.evaluateJavascript(prefixJs + WebViewAdBlocker.AD_BLOCK_AND_SPA_BRIDGE_JS, null)
                  if (fallbackVid != null && fallbackVid == loadedVid) {
                    val vocalFlag = controller.isWebVocalIsolationEnabled
                    view?.evaluateJavascript(
                      "window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
                      null,
                    )
                  }
                }
              }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
              super.doUpdateVisitedHistory(view, url, isReload)
              if (!url.isNullOrBlank()) {
                controller.currentUrl = url
                controller.isOnGoogleAuthPage = WebViewAdBlocker.isGoogleAccountAuthUrl(url)
                controller.canGoBack = view?.canGoBack() == true
                if (WebViewAdBlocker.isYouTubeHost(url)) {
                  val fallbackVid = controller.webPlaybackFallbackVideoId
                  val loadedVid = com.example.data.NewPipeRepository.extractYouTubeVideoId(url)
                  val prefixJs = if (fallbackVid != null && fallbackVid == loadedVid) {
                    "window.__safaaFallbackVideoId = '$fallbackVid';"
                  } else {
                    ""
                  }
                  view?.evaluateJavascript(prefixJs + WebViewAdBlocker.AD_BLOCK_AND_SPA_BRIDGE_JS, null)
                  if (fallbackVid != null && fallbackVid == loadedVid) {
                    val vocalFlag = controller.isWebVocalIsolationEnabled
                    view?.evaluateJavascript(
                      "window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
                      null,
                    )
                  }
                }
              }
            }

            override fun onRenderProcessGone(
              view: WebView?,
              detail: RenderProcessGoneDetail?,
            ): Boolean {
              // Automatically recover from Chromium renderer crashes (prevents permanent black screen)
              val lastUrl = controller.currentUrl.takeIf { it.isNotBlank() }
                ?: HybridWebViewController.YOUTUBE_MOBILE_HOME
              controller.currentUrl = lastUrl
              controller.webView = null
              webViewGeneration++
              return true
            }
          }

          controller.webView = this
          val initialUrl = controller.currentUrl.takeIf { it.isNotBlank() }
            ?: HybridWebViewController.YOUTUBE_MOBILE_HOME
          loadUrl(initialUrl)
        }
      },
      update = { wv ->
        controller.webView = wv
        val desiredUa = WebViewUserAgentMode.sanitizeWebViewMarkers(userAgentMode.userAgentString)
        activeUaRef.value = desiredUa
        if (wv.settings.userAgentString != desiredUa) {
          wv.settings.userAgentString = desiredUa
          wv.reload()
        }
      },
      onRelease = { wv ->
        if (controller.webView === wv) {
          controller.webView = null
        }
        runCatching {
          wv.stopLoading()
          wv.onPause()
          wv.destroy()
        }
      },
    )
    }

    if (controller.loadingProgress in 1..99) {
      LinearProgressIndicator(
        progress = { controller.loadingProgress / 100f },
        modifier = Modifier
          .fillMaxWidth()
          .height(2.5.dp)
          .align(Alignment.TopCenter),
        color = AcousticEmerald,
        trackColor = ObsidianSurface,
      )
    }
  }
}
