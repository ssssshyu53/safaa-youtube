package com.example.web

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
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
import android.webkit.WebView.WebViewTransport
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.example.WebSessionPersistence
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import com.example.vision.SafaaVisualShieldEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Stable
class HybridWebViewController(
  private val sessionPersistence: WebSessionPersistence = WebSessionPersistence(),
) {
  internal var webView: WebView? = null

  var currentUrl: String by mutableStateOf(sessionPersistence.lastUrl)
    internal set

  var canGoBack: Boolean by mutableStateOf(false)
    internal set

  var loadingProgress: Int by mutableIntStateOf(0)
    internal set

  var isOnGoogleAuthPage: Boolean by mutableStateOf(false)
    internal set

  var activeChannelName: String by mutableStateOf("")
    internal set

  var activeChannelHandle: String by mutableStateOf("")
    internal set

  internal var hadYouTubeAuthBeforeLogin: Boolean = false

  var onAuthCookiesUpdated: (() -> Unit)? = null

  fun hasAuthenticatedYouTubeCookies(): Boolean {
    val cm = CookieManager.getInstance()
    val combined = "${cm.getCookie("https://m.youtube.com").orEmpty()};${cm.getCookie("https://www.youtube.com").orEmpty()}"
    return combined.contains("SAPISID=") || combined.contains("__Secure-3PAPISID=")
  }

  fun saveSessionSnapshot() {
    val wv = webView ?: return
    runCatching {
      val bundle = Bundle()
      wv.saveState(bundle)
      sessionPersistence.savedWebViewState = bundle
      sessionPersistence.lastUrl = wv.url?.takeIf { it.isNotBlank() } ?: currentUrl
      sessionPersistence.lastScrollY = wv.scrollY
    }
  }

  fun goBack(): Boolean {
    val wv = webView ?: return false
    if (wv.canGoBack()) {
      wv.goBack()
      canGoBack = wv.canGoBack()
      return true
    }
    return false
  }

  fun reload() {
    webView?.reload()
  }

  fun loadHome() {
    webView?.loadUrl(YOUTUBE_MOBILE_HOME)
  }

  /**
   * Silences WebView HTML5 `<video>/<audio>` elements AND calls `webView.onPause()` whenever native
   * ExoPlayer takes focus. Crucially preserves Google 2FA polling when [isOnGoogleAuthPage] is
   * active so users returning from external 2FA prompts (Gmail / Google app) stay authenticated!
   */
  fun pauseAllMediaAndWebView() {
    saveSessionSnapshot()
    val wv = webView ?: return
    if (isOnGoogleAuthPage) {
      return
    }
    wv.post {
      if (webView === wv && !isOnGoogleAuthPage) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaStopWebVideo && window.__safaaStopWebVideo();",
            null,
          )
          wv.onPause()
        }
      }
    }
  }

  /** Resumes WebView smoothly and auto-returns to YouTube when Google 2FA login completes. */
  fun resumeWebView() {
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          CookieManager.getInstance().flush()
          wv.onResume()
          canGoBack = wv.canGoBack()
          if (isOnGoogleAuthPage && !hadYouTubeAuthBeforeLogin && hasAuthenticatedYouTubeCookies()) {
            isOnGoogleAuthPage = false
            hadYouTubeAuthBeforeLogin = true
            onAuthCookiesUpdated?.invoke()
            wv.loadUrl(YOUTUBE_MOBILE_HOME)
          }
        }
      }
    }
  }

  /** Updates Visual Shield state in the live DOM (with optional cache reset when strictness changes). */
  fun setVisualShieldState(enabled: Boolean, resetCache: Boolean = false) {
    val wv = webView ?: return
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaInitialVisualShield = $enabled; window.__safaaSetVisualShield && window.__safaaSetVisualShield($enabled, $resetCache);",
            null,
          )
        }
      }
    }
  }

  /** Pushes a batch of analyzed thumbnail decisions (`url -> "safe"|"blocked"`) back to DOM in 1 JS call. */
  fun applyVisualResults(decisions: Map<String, String>) {
    if (decisions.isEmpty()) return
    val wv = webView ?: return
    val jsonObj = JSONObject()
    decisions.forEach { (url, status) -> jsonObj.put(url, status) }
    val payload = jsonObj.toString()
    wv.post {
      if (webView === wv) {
        runCatching {
          wv.evaluateJavascript(
            "window.__safaaApplyVisualResults && window.__safaaApplyVisualResults($payload);",
            null,
          )
        }
      }
    }
  }

  fun applyUserAgentAndReload(mode: WebViewUserAgentMode) {
    val wv = webView ?: return
    val cleanUa = WebViewUserAgentMode.sanitizeWebViewMarkers(mode.userAgentString)
    if (wv.settings.userAgentString != cleanUa) {
      wv.settings.userAgentString = cleanUa
      wv.reload()
    }
  }

  internal fun getSavedBundle(): Bundle? = sessionPersistence.savedWebViewState
  internal fun getSavedScrollY(): Int = sessionPersistence.lastScrollY

  companion object {
    const val YOUTUBE_MOBILE_HOME = "https://m.youtube.com"
  }
}

private class YouTubeAndroidBridge(
  private val getCurrentUrl: () -> String,
  private val onVideoSelectedCallback: (String) -> Unit,
  private val onShortsSelectedCallback: (String) -> Unit,
  private val onNonWatchPageCallback: (String) -> Unit,
  private val onChannelPageVisitedCallback: (String, String) -> Unit,
  private val onVisibleImagesBatchCallback: (List<String>) -> Unit,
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
  fun onChannelPageVisited(name: String?, handle: String?) {
    val safeName = name.orEmpty().trim().take(80)
    val safeHandle = handle.orEmpty().trim().take(80)
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        onChannelPageVisitedCallback(safeName, safeHandle)
      }
    }
  }

  @JavascriptInterface
  fun onVisibleImagesBatch(rawUrlsJson: String?) {
    if (rawUrlsJson.isNullOrBlank() || rawUrlsJson.length > 32_000) return
    val urls = runCatching {
      val arr = JSONArray(rawUrlsJson)
      buildList(arr.length().coerceAtMost(24)) {
        for (i in 0 until arr.length().coerceAtMost(24)) {
          val u = arr.optString(i).trim()
          if (u.startsWith("https://") || u.startsWith("http://")) {
            add(u)
          }
        }
      }
    }.getOrDefault(emptyList())
    if (urls.isNotEmpty()) {
      mainHandler.post {
        if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
          onVisibleImagesBatchCallback(urls)
        }
      }
    }
  }

  @JavascriptInterface
  fun onVisitorData(visitorData: String?) {
    if (visitorData.isNullOrBlank() || visitorData.length > 220) return
    mainHandler.post {
      if (WebViewAdBlocker.isYouTubeHost(getCurrentUrl())) {
        com.example.data.InnerTubeFallbackExtractor.updateVisitorData(visitorData)
      }
    }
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
  visualShieldMode: VisualShieldMode,
  visualShieldStrictness: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  coverStyle: VisualShieldCoverStyle = VisualShieldCoverStyle.OUTLINE,
  nsfwEnabled: Boolean = true,
  isDarkTheme: Boolean = true,
  visualShieldEngine: SafaaVisualShieldEngine,
  isCurrentChannelWhitelisted: Boolean,
  onVideoSelected: (String) -> Unit,
  onShortsSelected: (String) -> Unit = onVideoSelected,
  onNonWatchPage: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val scope: CoroutineScope = rememberCoroutineScope()
  val effectiveVisualShield = visualShieldMode != VisualShieldMode.MANUAL_ONLY && !isCurrentChannelWhitelisted

  val latestOnVideoSelected = remember { mutableStateOf(onVideoSelected) }.apply { value = onVideoSelected }
  val latestOnShortsSelected = remember { mutableStateOf(onShortsSelected) }.apply { value = onShortsSelected }
  val latestOnNonWatchPage = remember { mutableStateOf(onNonWatchPage) }.apply { value = onNonWatchPage }
  val latestEffectiveShield = remember { mutableStateOf(effectiveVisualShield) }.apply { value = effectiveVisualShield }
  val latestShieldMode = remember { mutableStateOf(visualShieldMode) }.apply { value = visualShieldMode }
  val latestStrictness = remember { mutableStateOf(visualShieldStrictness) }.apply { value = visualShieldStrictness }
  val latestCoverStyle = remember { mutableStateOf(coverStyle) }.apply { value = coverStyle }
  val latestNsfwEnabled = remember { mutableStateOf(nsfwEnabled) }.apply { value = nsfwEnabled }
  val appliedDarkThemeRef = remember { mutableStateOf<Boolean?>(null) }
  val activeBatchJobs = remember { mutableListOf<Job>() }
  val activeUaRef = remember {
    mutableStateOf(WebViewUserAgentMode.sanitizeWebViewMarkers(userAgentMode.userAgentString))
  }.apply {
    value = WebViewUserAgentMode.sanitizeWebViewMarkers(userAgentMode.userAgentString)
  }

  var webViewGeneration by remember { mutableIntStateOf(0) }
  var rendererCrashCount by remember { mutableIntStateOf(0) }
  var useSoftwareLayer by remember { mutableStateOf(false) }

  // Sync live Visual Shield mode / strictness / coverStyle / whitelist changes to WebView DOM
  LaunchedEffect(effectiveVisualShield, visualShieldMode, visualShieldStrictness, coverStyle, nsfwEnabled) {
    activeBatchJobs.forEach { it.cancel() }
    activeBatchJobs.clear()
    controller.setVisualShieldState(enabled = effectiveVisualShield, resetCache = true)
  }

  // Sync YouTube Dark / Light theme cleanly when toggled
  LaunchedEffect(isDarkTheme) {
    val prev = appliedDarkThemeRef.value
    if (prev != null && prev != isDarkTheme) {
      appliedDarkThemeRef.value = isDarkTheme
      val wv = controller.webView
      if (wv != null) {
        wv.setBackgroundColor(if (isDarkTheme) Color.parseColor("#0F0F0F") else Color.parseColor("#FFFFFF"))
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
          WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, isDarkTheme)
        }
        val cm = CookieManager.getInstance()
        val pref = if (isDarkTheme) "f6=400&hl=ar" else "f6=80000&hl=ar"
        cm.setCookie("https://m.youtube.com", "PREF=$pref; Domain=.youtube.com; Path=/; Secure")
        cm.setCookie("https://www.youtube.com", "PREF=$pref; Domain=.youtube.com; Path=/; Secure")
        cm.flush()
        wv.evaluateJavascript(
          "window.__safaaIsDarkTheme = $isDarkTheme; window.__safaaSetTheme && window.__safaaSetTheme($isDarkTheme);",
          null,
        )
        wv.reload()
      }
    } else if (prev == null) {
      appliedDarkThemeRef.value = isDarkTheme
    }
  }

  Box(modifier = modifier.fillMaxSize().background(colors.background)) {
    if (rendererCrashCount > 2) {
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
          tint = colors.error,
          modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
          text = "توقف محرك المتصفح مؤقتاً بسبب قيود الرسوميات على الجهاز.",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = colors.onBackground,
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = "يمكنك استخدام تبويبي «الرئيسية» و«ريلز» مباشرة بدون متصفح، أو إعادة تشغيل المتصفح بالوضع الآمن.",
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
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
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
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
              setBackgroundColor(if (isDarkTheme) Color.parseColor("#0F0F0F") else Color.parseColor("#FFFFFF"))

              if (useSoftwareLayer) {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
              }

              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
              }

              val cookieManager = CookieManager.getInstance()
              cookieManager.setAcceptCookie(true)
              cookieManager.setAcceptThirdPartyCookies(this, true)
              val existingCookies = cookieManager.getCookie("https://m.youtube.com").orEmpty()
              val desiredPref = if (isDarkTheme) "f6=400&hl=ar" else "f6=80000&hl=ar"
              cookieManager.setCookie("https://m.youtube.com", "PREF=$desiredPref; Domain=.youtube.com; Path=/; Secure")
              cookieManager.setCookie("https://www.youtube.com", "PREF=$desiredPref; Domain=.youtube.com; Path=/; Secure")
              var cookiesModified = true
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
                mediaPlaybackRequiresUserGesture = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
                userAgentString = activeUaRef.value
              }
              if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, isDarkTheme)
              }

              @Suppress("DEPRECATION")
              if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
              }

              addJavascriptInterface(
                YouTubeAndroidBridge(
                  getCurrentUrl = { controller.currentUrl },
                  onVideoSelectedCallback = { vid ->
                    controller.saveSessionSnapshot()
                    latestOnVideoSelected.value(vid)
                  },
                  onShortsSelectedCallback = { vid ->
                    controller.saveSessionSnapshot()
                    latestOnShortsSelected.value(vid)
                  },
                  onNonWatchPageCallback = { href -> latestOnNonWatchPage.value(href) },
                  onChannelPageVisitedCallback = { name, handle ->
                    controller.activeChannelName = name
                    controller.activeChannelHandle = handle
                  },
                  onVisibleImagesBatchCallback = { urls ->
                    if (!latestEffectiveShield.value) return@YouTubeAndroidBridge
                    val mode = latestShieldMode.value
                    val strictness = latestStrictness.value
                    val coverStyleVal = latestCoverStyle.value
                    val nsfwVal = latestNsfwEnabled.value
                    val batchJob = scope.launch(Dispatchers.Default) {
                      urls.chunked(3).forEach { miniBatch ->
                        if (!latestEffectiveShield.value) return@launch
                        val pairs = miniBatch.map { url ->
                          async {
                            val shouldBlur = visualShieldEngine.shouldBlurThumbnailUrl(
                              url = url,
                              mode = mode,
                              strictness = strictness,
                              coverStyle = coverStyleVal,
                              nsfwEnabled = nsfwVal,
                            )
                            url to if (shouldBlur) "blocked" else "safe"
                          }
                        }.awaitAll()
                        if (pairs.isNotEmpty() && latestEffectiveShield.value) {
                          controller.applyVisualResults(pairs.toMap())
                        }
                      }
                    }
                    activeBatchJobs.removeAll { !it.isActive }
                    activeBatchJobs.add(batchJob)
                  },
                ),
                "AndroidBridge",
              )

              webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                  controller.loadingProgress = newProgress
                }

                override fun onCreateWindow(
                  view: WebView?,
                  isDialog: Boolean,
                  isUserGesture: Boolean,
                  resultMsg: Message?,
                ): Boolean {
                  val transport = resultMsg?.obj as? WebViewTransport ?: return false
                  val popupDialog = Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar)
                  val popupWebView = WebView(context).apply {
                    val darkPopup = appliedDarkThemeRef.value != false
                    setBackgroundColor(if (darkPopup) Color.parseColor("#0F0F0F") else Color.parseColor("#FFFFFF"))
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.apply {
                      javaScriptEnabled = true
                      domStorageEnabled = true
                      allowFileAccess = false
                      allowContentAccess = false
                      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                      setSupportMultipleWindows(false)
                      userAgentString = activeUaRef.value
                    }
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                      WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, darkPopup)
                    }
                    webChromeClient = object : WebChromeClient() {
                      override fun onCloseWindow(window: WebView?) {
                        runCatching { popupDialog.dismiss() }
                        safelyDestroyWebView(this@apply)
                      }
                    }
                    webViewClient = object : WebViewClient() {
                      override fun shouldOverrideUrlLoading(
                        subView: WebView?,
                        request: WebResourceRequest?,
                      ): Boolean {
                        val urlStr = request?.url?.toString() ?: return false
                        WebViewAdBlocker.extractIntentFallbackUrl(urlStr)?.let { fallback ->
                          subView?.loadUrl(fallback)
                          return true
                        }
                        if (WebViewAdBlocker.isYouTubeHost(urlStr)) {
                          runCatching { popupDialog.dismiss() }
                          view?.loadUrl(urlStr)
                          safelyDestroyWebView(this@apply)
                          return true
                        }
                        return !WebViewAdBlocker.isAllowedInWebView(urlStr)
                      }
                    }
                  }
                  popupDialog.setContentView(popupWebView)
                  popupDialog.setOnDismissListener { safelyDestroyWebView(popupWebView) }
                  popupDialog.show()
                  transport.webView = popupWebView
                  resultMsg.sendToTarget()
                  return true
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
                  return super.shouldInterceptRequest(view, request)
                }

                override fun shouldOverrideUrlLoading(
                  view: WebView?,
                  request: WebResourceRequest?,
                ): Boolean {
                  val targetUrl = request?.url?.toString() ?: return false

                  // 0. Keep Google 2FA / Sign-In intent:// redirects strictly inside our WebView
                  WebViewAdBlocker.extractIntentFallbackUrl(targetUrl)?.let { fallbackUrl ->
                    if (WebViewAdBlocker.isAllowedInWebView(fallbackUrl)) {
                      view?.loadUrl(fallbackUrl)
                      return true
                    }
                  }

                  // 1. Intercept ONLY YouTube video/Shorts playback URLs -> native ExoPlayer
                  val playbackRoute = WebViewAdBlocker.parseYouTubePlaybackRoute(targetUrl)
                  if (playbackRoute != null) {
                    controller.pauseAllMediaAndWebView()
                    if (playbackRoute.isShorts) {
                      latestOnShortsSelected.value(playbackRoute.videoId)
                    } else {
                      latestOnVideoSelected.value(playbackRoute.videoId)
                    }
                    return true
                  }

                  // 2. Allow ALL non-playback YouTube routes (channels /@*, /channel/*, /c/*, /user/*,
                  //    playlists /playlist*, search /results*, feeds /feed/*, home /, Google Sign-In) natively!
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
                    val wasAuth = controller.isOnGoogleAuthPage
                    val isNowAuth = WebViewAdBlocker.isGoogleAccountAuthUrl(url)
                    if (!wasAuth && isNowAuth) {
                      controller.hadYouTubeAuthBeforeLogin = controller.hasAuthenticatedYouTubeCookies()
                    }
                    controller.currentUrl = url
                    controller.isOnGoogleAuthPage = isNowAuth
                    controller.canGoBack = view?.canGoBack() == true
                    if (WebViewAdBlocker.extractChannelHandleOrPath(url) == null) {
                      controller.activeChannelName = ""
                      controller.activeChannelHandle = ""
                    }
                  }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                  super.onPageFinished(view, url)
                  if (!url.isNullOrBlank()) {
                    CookieManager.getInstance().flush()
                    val isNowAuth = WebViewAdBlocker.isGoogleAccountAuthUrl(url)
                    controller.currentUrl = url
                    controller.isOnGoogleAuthPage = isNowAuth
                    controller.canGoBack = view?.canGoBack() == true
                    if (WebViewAdBlocker.isYouTubeHost(url)) {
                      val isSignedInNow = controller.hasAuthenticatedYouTubeCookies()
                      if (!controller.hadYouTubeAuthBeforeLogin && isSignedInNow) {
                        controller.onAuthCookiesUpdated?.invoke()
                      }
                      controller.hadYouTubeAuthBeforeLogin = isSignedInNow
                      val shieldFlag = latestEffectiveShield.value
                      val darkFlag = appliedDarkThemeRef.value != false
                      view?.evaluateJavascript(
                        "window.__safaaInitialVisualShield = $shieldFlag;" +
                          "window.__safaaIsDarkTheme = $darkFlag;" +
                          WebViewAdBlocker.AD_BLOCK_AND_SPA_BRIDGE_JS,
                        null,
                      )
                    } else if (isNowAuth && !controller.hadYouTubeAuthBeforeLogin && controller.hasAuthenticatedYouTubeCookies() && url.contains("CheckCookie", ignoreCase = true)) {
                      controller.isOnGoogleAuthPage = false
                      controller.hadYouTubeAuthBeforeLogin = true
                      controller.onAuthCookiesUpdated?.invoke()
                      view?.loadUrl(HybridWebViewController.YOUTUBE_MOBILE_HOME)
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
                      val shieldFlag = latestEffectiveShield.value
                      val darkFlag = appliedDarkThemeRef.value != false
                      view?.evaluateJavascript(
                        "window.__safaaInitialVisualShield = $shieldFlag;" +
                          "window.__safaaIsDarkTheme = $darkFlag;" +
                          WebViewAdBlocker.AD_BLOCK_AND_SPA_BRIDGE_JS,
                        null,
                      )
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

              // Restore exact browsing session + scrollY across rotation / player transitions without reloading home!
              val savedBundle = controller.getSavedBundle()
              val restored = if (savedBundle != null && !savedBundle.isEmpty) {
                runCatching { restoreState(savedBundle) != null }.getOrDefault(false)
              } else {
                false
              }
              if (restored) {
                val targetScroll = controller.getSavedScrollY()
                if (targetScroll > 0) {
                  postDelayed({ runCatching { scrollTo(0, targetScroll) } }, 250L)
                }
              } else {
                val initialUrl = controller.currentUrl.takeIf { it.isNotBlank() }
                  ?: HybridWebViewController.YOUTUBE_MOBILE_HOME
                loadUrl(initialUrl)
              }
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
            controller.saveSessionSnapshot()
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
          color = colors.primary,
          trackColor = colors.surface,
        )
      }
    }
  }
}
