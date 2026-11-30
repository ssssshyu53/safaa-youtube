package com.example.web

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.example.ui.theme.AcousticEmerald
import com.example.ui.theme.AcousticEmeraldDark
import com.example.ui.theme.ObsidianBackground
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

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
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaFallbackVideoId = ''; window.__safaaStopWebVideo && window.__safaaStopWebVideo('$videoId');",
            null,
          )
        }
      }
    }
  }

  /** Silences and pauses all HTML5 media inside WebView whenever a native player screen takes focus. */
  fun pauseAllMedia() {
    webPlaybackFallbackVideoId = null
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaFallbackVideoId = ''; window.__safaaStopWebVideo && window.__safaaStopWebVideo('');",
            null,
          )
        }
      }
    }
  }

  fun setWebVocalIsolationEnabled(enabled: Boolean) {
    isWebVocalIsolationEnabled = enabled
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($enabled);",
            null,
          )
        }
      }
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
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaFallbackVideoId = '$videoId'; window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
            null,
          )
        }
      }
    }
  }

  fun allowWebPlayback() {
    val currentId = com.example.data.NewPipeRepository.extractYouTubeVideoId(currentUrl)
    if (currentId != null) {
      enableWebFallbackForVideo(currentId)
    } else {
      val vocalFlag = isWebVocalIsolationEnabled
      val wv = webView ?: return
      wv.post {
        if (webView === wv) {
          runCatching {
            wv.evaluateJavascript(
              "window.__safaaAllowWebPlayback && window.__safaaAllowWebPlayback(); window.__safaaSetWebVocalIsolation && window.__safaaSetWebVocalIsolation($vocalFlag);",
              null,
            )
          }
        }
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

private class YouTubeAndroidBridge(
  private val getCurrentUrl: () -> String,
  private val onVideoSelectedCallback: (String) -> Unit,
  private val onShortsSelectedCallback: (String) -> Unit,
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
  fun onShortsSelected(videoId: String?) {
    if (!WebViewAdBlocker.isValidVideoId(videoId)) return
    val safeId = videoId ?: return
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onShortsSelectedCallback(safeId)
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

private fun safelyDestroyWebView(wv: WebView) {
  runCatching {
    wv.stopLoading()
    wv.webChromeClient = null
    wv.webViewClient = WebViewClient()
    wv.removeJavascriptInterface("AndroidBridge")
    (wv.parent as? ViewGroup)?.removeView(wv)
    wv.onPause()
    wv.removeAllViews()
    wv.destroy()
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeHybridWebView(
  controller: HybridWebViewController,
  userAgentMode: WebViewUserAgentMode,
  onVideoSelected: (String) -> Unit,
  onShortsSelected: (String) -> Unit = onVideoSelected,
  onNonWatchPage: (String) -> Unit,
  onPlayerResponseExtracted: (videoId: String, rawJson: String, userAgent: String) -> Unit = { _, _, _ -> },
  onSniffedPlaybackUrl: (videoId: String, playbackUrl: String, userAgent: String) -> Boolean = { _, _, _ -> false },
  onSearchOverlayOpened: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val latestOnVideoSelected = remember { mutableStateOf(onVideoSelected) }.apply {
    value = onVideoSelected
  }
  val latestOnShortsSelected = remember { mutableStateOf(onShortsSelected) }.apply {
    value = onShortsSelected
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
  var rendererCrashCount by remember { mutableIntStateOf(0) }
  var useSoftwareLayer by remember { mutableStateOf(false) }

  Box(modifier = modifier.fillMaxSize().background(ObsidianBackground)) {
    if (rendererCrashCount > 2) {
      // Circuit-breaker fallback UI if Chromium renderer crashes repeatedly on headless/virtual GPUs
      Column(
        modifier = Modifier
          .fillMaxSize()
          .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Icon(
          imageVector = Icons.Filled.Warning,
          contentDescription = null,
          tint = StudioCoral,
          modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
          text = "توقف محرك المتصفح مؤقتاً بسبب قيود الرسوميات على الجهاز.",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = TextPrimary,
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = "يمكنك استخدام تبويبي «الرئيسية» و«ريلز» مباشرة بدون متصفح، أو إعادة تشغيل المتصفح بالوضع الآمن.",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary,
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(18.dp))
        Button(
          onClick = {
            useSoftwareLayer = true
            rendererCrashCount = 0
            webViewGeneration++
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = AcousticEmerald,
            contentColor = AcousticEmeraldDark,
          ),
          modifier = Modifier.testTag("webview_recover_button"),
        ) {
          Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("إعادة تحميل المتصفح", fontWeight = FontWeight.Bold)
        }
      }
    } else {
      key(webViewGeneration) {
        AndroidView(
          modifier = Modifier
            .fillMaxSize()
            .testTag("youtube_hybrid_webview"),
          factory = { context ->
            WebView(context).apply {
              setBackgroundColor(Color.parseColor("#0F0F0F"))

              // Fall back to software compositing automatically if GPU/rendernode renderer crashed once
              if (useSoftwareLayer) {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
              }

              // Keep WebView renderer prioritized while active to prevent Android LMK code -1 kills
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
              }

              val cookieManager = CookieManager.getInstance()
              cookieManager.setAcceptCookie(true)
              cookieManager.setAcceptThirdPartyCookies(this, true)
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
                // Prevent YouTube inline preview autoplay inside WebView (stops GPU video decoder crashes)
                mediaPlaybackRequiresUserGesture = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportMultipleWindows(false)
                userAgentString = activeUaRef.value
              }

              @Suppress("DEPRECATION")
              if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
              }

              addJavascriptInterface(
                YouTubeAndroidBridge(
                  getCurrentUrl = { controller.currentUrl },
                  onVideoSelectedCallback = { vid -> latestOnVideoSelected.value(vid) },
                  onShortsSelectedCallback = { vid -> latestOnShortsSelected.value(vid) },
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
                    return false
                  }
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
                    }
                  }
                }

                override fun onRenderProcessGone(
                  view: WebView?,
                  detail: RenderProcessGoneDetail?,
                ): Boolean {
                  val lastUrl = controller.currentUrl.takeIf { it.isNotBlank() }
                    ?: HybridWebViewController.YOUTUBE_MOBILE_HOME
                  controller.currentUrl = lastUrl
                  controller.webView = null
                  if (view != null) {
                    safelyDestroyWebView(view)
                  }
                  useSoftwareLayer = true
                  rendererCrashCount++
                  if (rendererCrashCount <= 2) {
                    webViewGeneration++
                  }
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
            safelyDestroyWebView(wv)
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
}
