package com.example.web

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI

/**
 * Network-level Ad Blocker, Domain Security Allowlist, YouTube URL Classifier,
 * Blur-First Visual Shield JS injector, and SPA Bridge for YouTubeHybridWebView (V4).
 */
object WebViewAdBlocker {

  private val NEVER_BLOCK_HOSTS = listOf(
    "accounts.google.com",
    "accounts.youtube.com",
    "signin.google.com",
    "id.google.com",
    "challenges.google.com",
    "myaccount.google.com",
    "gstatic.com",
    "www.gstatic.com",
    "ssl.gstatic.com",
    "fonts.gstatic.com",
    "i.ytimg.com",
    "yt3.ggpht.com",
    "fonts.googleapis.com",
  )

  private val NEVER_BLOCK_PATH_SUBSTRINGS = listOf(
    "/youtubei/v1/browse",
    "/youtubei/v1/next",
    "/youtubei/v1/search",
    "/youtubei/v1/guide",
    "/youtubei/v1/account/",
  )

  private val BLOCKED_HOST_SUBSTRINGS = listOf(
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.",
    "pagead2.googlesyndication.com",
    "tpc.googlesyndication.com",
    "s0.2mdn.net",
    "google-analytics.com",
    "ads.youtube.com",
  )

  private val BLOCKED_PATH_SUBSTRINGS = listOf(
    "/pagead/",
    "/api/stats/ads",
    "/ptracking",
    "/get_midroll_info",
    "/youtubei/v1/player/ad_break",
    "/pcs/activeview",
  )

  private val IN_WEBVIEW_ALLOWED_HOSTS = listOf(
    "m.youtube.com",
    "youtube.com",
    "www.youtube.com",
    "youtu.be",
    "accounts.google.com",
    "accounts.youtube.com",
    "signin.google.com",
    "id.google.com",
    "challenges.google.com",
    "myaccount.google.com",
    "gds.google.com",
    "consent.youtube.com",
    "consent.google.com",
    "apis.google.com",
    "ogs.google.com",
  )

  private val GOOGLE_ACCOUNT_HOSTS = listOf(
    "accounts.google.com",
    "signin.google.com",
    "id.google.com",
    "challenges.google.com",
    "myaccount.google.com",
    "accounts.youtube.com",
    "gds.google.com",
    "consent.google.com",
  )

  private val VALID_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
  private val WATCH_V_PARAM_REGEX = Regex("[?&]v=([A-Za-z0-9_-]{11})")
  private val SHORTS_PATH_REGEX = Regex("^/shorts/([A-Za-z0-9_-]{11})(?:[/?#]|$)")
  private val LIVE_PATH_REGEX = Regex("^/live/([A-Za-z0-9_-]{11})(?:[/?#]|$)")
  private val SHORT_HOST_PATH_REGEX = Regex("^/([A-Za-z0-9_-]{11})(?:[/?#]|$)")
  private val CHANNEL_PATH_REGEX = Regex("^/(@[^/?#]+|channel/[^/?#]+|c/[^/?#]+|user/[^/?#]+)", RegexOption.IGNORE_CASE)

  data class PlaybackRoute(
    val videoId: String,
    val isShorts: Boolean,
  )

  /** Returns true if the requested URL matches a known ad or ad-tracking endpoint (respecting safe allowlist). */
  fun shouldBlockRequest(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    val host = extractHostLower(lower)

    if (host != null && NEVER_BLOCK_HOSTS.any { host == it || host.endsWith(".$it") }) {
      return false
    }
    if (host != null && (host == "youtube.com" || host.endsWith(".youtube.com")) &&
      NEVER_BLOCK_PATH_SUBSTRINGS.any { lower.contains(it) }
    ) {
      return false
    }

    if (host != null && BLOCKED_HOST_SUBSTRINGS.any { host == it || host.endsWith(".$it") || host.contains(it) }) {
      return true
    }
    return BLOCKED_PATH_SUBSTRINGS.any { lower.contains(it) }
  }

  /** Detects pre-roll/mid-roll ad videoplayback streams so they are blocked and never sniffed into ExoPlayer. */
  fun isLikelyAdMediaPlaybackUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    if (!lower.contains("googlevideo.com/videoplayback")) return false
    return lower.contains("&ctier=l") ||
      lower.contains("?ctier=l") ||
      lower.contains("&oad=") ||
      lower.contains("?oad=") ||
      lower.contains("&adformat=") ||
      lower.contains("?adformat=") ||
      lower.contains("&ad_type=")
  }

  /** Creates an immediate empty response to drop blocked ad requests cleanly with zero latency. */
  fun emptyBlockedResponse(): WebResourceResponse =
    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

  /** Returns true if navigation should stay inside YouTubeHybridWebView (YouTube + Google Sign-In). */
  fun isAllowedInWebView(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "https" && scheme != "http") return false
    val host = uri.host?.lowercase() ?: return false
    return IN_WEBVIEW_ALLOWED_HOSTS.any { allowed ->
      host == allowed || host.endsWith(".$allowed")
    }
  }

  /**
   * Parses ONLY playback URLs (`/watch?v=ID`, `/shorts/ID`, `/live/ID`, `youtu.be/ID`).
   * All non-playback YouTube routes (channels, playlists, search, feeds, home) return `null`
   * so they navigate natively inside WebView without interruption.
   */
  fun parseYouTubePlaybackRoute(url: String?): PlaybackRoute? {
    if (url.isNullOrBlank()) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val path = uri.rawPath.orEmpty()

    if (host == "youtu.be") {
      val id = SHORT_HOST_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)
      return if (isValidVideoId(id)) PlaybackRoute(id!!, isShorts = false) else null
    }

    if (host != "youtube.com" && !host.endsWith(".youtube.com")) return null

    if (path == "/watch") {
      val rawQuery = "?" + uri.rawQuery.orEmpty()
      val id = WATCH_V_PARAM_REGEX.find(rawQuery)?.groupValues?.getOrNull(1)
      return if (isValidVideoId(id)) PlaybackRoute(id!!, isShorts = false) else null
    }

    SHORTS_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
      if (isValidVideoId(id)) return PlaybackRoute(id, isShorts = true)
    }

    LIVE_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
      if (isValidVideoId(id)) return PlaybackRoute(id, isShorts = false)
    }

    return null
  }

  /** Returns true ONLY for video/Shorts playback URLs that should launch the native ExoPlayer. */
  fun isYouTubePlaybackUrl(url: String?): Boolean = parseYouTubePlaybackRoute(url) != null

  /**
   * Returns true for YouTube browsing URLs (channels, playlists, search, feeds, home)
   * that MUST be allowed to navigate naturally inside the WebView.
   */
  fun isYouTubeBrowseUrl(url: String?): Boolean {
    if (!isYouTubeHost(url)) return false
    return parseYouTubePlaybackRoute(url) == null
  }

  /** Extracts `@handle` or channel path if the URL is a YouTube channel page, else null. */
  fun extractChannelHandleOrPath(url: String?): String? {
    if (!isYouTubeHost(url)) return null
    val path = runCatching { URI(url).rawPath }.getOrNull() ?: return null
    return CHANNEL_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)
  }

  /** Returns true when the user is on a Google Sign-In, 2FA Challenge, or Account page. */
  fun isGoogleAccountAuthUrl(url: String?): Boolean {
    val host = extractHostLower(url) ?: return false
    return GOOGLE_ACCOUNT_HOSTS.any { authHost ->
      host == authHost || host.endsWith(".$authHost")
    }
  }

  /**
   * Safely extracts an HTTP/HTTPS fallback URL (or reconstructed HTTPS destination) from Android
   * `intent://...` URIs emitted during Google 2FA / WebAuthn / YouTube redirects so sign-in stays
   * strictly inside the app's WebView rather than leaking to external browsers.
   */
  fun extractIntentFallbackUrl(intentUrl: String?): String? {
    if (intentUrl.isNullOrBlank()) return null
    val trimmed = intentUrl.trim()
    if (!trimmed.startsWith("intent://", ignoreCase = true)) return null

    val fallbackRegex = Regex("""(?:;|#)S\.browser_fallback_url=([^;]+)(?:;|$)""", RegexOption.IGNORE_CASE)
    fallbackRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { encoded ->
      val decoded = runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
      val scheme = runCatching { URI(decoded).scheme?.lowercase() }.getOrNull()
      if (!decoded.isNullOrBlank() && (scheme == "https" || scheme == "http")) {
        return decoded
      }
    }

    val fragmentIdx = trimmed.indexOf("#Intent", ignoreCase = true)
    val body = if (fragmentIdx > "intent://".length) {
      trimmed.substring("intent://".length, fragmentIdx)
    } else {
      trimmed.substring("intent://".length)
    }
    val schemeMatch = Regex("""(?:;|#)scheme=([a-z0-9+.-]+)(?:;|$)""", RegexOption.IGNORE_CASE)
      .find(trimmed)?.groupValues?.getOrNull(1)?.lowercase()
    if ((schemeMatch == "https" || schemeMatch == "http") && body.isNotBlank()) {
      val candidate = "$schemeMatch://$body"
      if (isAllowedInWebView(candidate)) return candidate
    }
    return null
  }

  /** Returns true when the host is an official YouTube domain eligible to invoke AndroidBridge. */
  fun isYouTubeHost(url: String?): Boolean {
    val host = extractHostLower(url) ?: return false
    return host == "youtube.com" ||
      host.endsWith(".youtube.com") ||
      host == "youtu.be"
  }

  /** Strict validation for 11-character YouTube video IDs crossing the JS -> Kotlin boundary. */
  fun isValidVideoId(videoId: String?): Boolean =
    !videoId.isNullOrBlank() && VALID_VIDEO_ID_REGEX.matches(videoId)

  private fun extractHostLower(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return runCatching { URI(url).host?.lowercase() }.getOrNull()
  }

  /**
   * V4 Combined Script:
   * 1. Cosmetic Ad Blocker + Zero-Gap Watch Spacer Collapse.
   * 2. Precise Playback-Only Click & SPA Route Interceptor (lets channels, playlists, search,
   *    and feeds navigate 100% natively).
   * 3. Blur-First Visual Shield (`safaa-visual-shield-on`) + 150ms `IntersectionObserver` batching
   *    to `AndroidBridge.onVisibleImagesBatch(json)` + `window.__safaaApplyVisualResults(map)`.
   * 4. Throttled 250ms MutationObserver & crash-safe media killer.
   */
  val AD_BLOCK_AND_SPA_BRIDGE_JS: String = """
    (function() {
      function applySafaaTheme(isDark) {
        try {
          if (typeof isDark !== 'boolean') return;
          var root = document.documentElement;
          if (!root) return;
          root.style.colorScheme = isDark ? 'dark' : 'light';
          if (isDark) {
            root.setAttribute('dark', '');
          } else {
            root.removeAttribute('dark');
          }
          var meta = document.querySelector('meta[name="color-scheme"]');
          if (!meta) {
            meta = document.createElement('meta');
            meta.name = 'color-scheme';
            document.head && document.head.appendChild(meta);
          }
          if (meta) {
            meta.content = isDark ? 'dark' : 'light';
          }
        } catch (e) {}
      }
      window.__safaaSetTheme = applySafaaTheme;
      if (typeof window.__safaaIsDarkTheme === 'boolean') {
        applySafaaTheme(window.__safaaIsDarkTheme);
      }

      if (window.__safaaHybridInjected) {
        if (typeof window.__safaaEvaluateRoute === 'function') {
          window.__safaaEvaluateRoute();
        }
        if (typeof window.__safaaObserveImages === 'function') {
          window.__safaaObserveImages();
        }
        return;
      }
      window.__safaaHybridInjected = true;

      // 1. Cosmetic Ad Hiding + Blur-First Visual Shield CSS
      var styleId = 'safaa-adblock-style';
      if (!document.getElementById(styleId)) {
        var style = document.createElement('style');
        style.id = styleId;
        style.textContent = [
          'ytm-promoted-sparkles-web-renderer,',
          'ytm-promoted-sparkles-text-search-renderer,',
          'ad-slot-renderer,',
          'ytm-ad-slot-renderer,',
          'ytm-companion-ad-renderer,',
          'ytm-in-feed-ad-layout-renderer,',
          'ytm-promoted-video-renderer,',
          'ytm-mealbar-promo-renderer,',
          'ytm-upsell-dialog-renderer,',
          'reel-player-header-renderer[is-ad],',
          'ytm-reel-player-overlay-renderer[is-ad],',
          '.ad-showing,',
          '.ad-interrupting,',
          '.ad-container,',
          '.video-ads { display: none !important; height: 0 !important; visibility: hidden !important; }',
          'body.safaa-visual-shield-on img[src*="ytimg.com"]:not([data-safaa-visual="safe"]),',
          'body.safaa-visual-shield-on img[src*="yt3.ggpht.com"]:not([data-safaa-visual="safe"]),',
          'body.safaa-visual-shield-on img[src*="yt3.googleusercontent.com"]:not([data-safaa-visual="safe"]),',
          'body.safaa-visual-shield-on img[src*="lh3.googleusercontent.com"]:not([data-safaa-visual="safe"]),',
          'body.safaa-visual-shield-on video {',
          '  filter: blur(22px) brightness(0.75) !important;',
          '  transition: filter 0.2s ease !important;',
          '}',
          'body.safaa-visual-shield-on img[data-safaa-visual="safe"] {',
          '  filter: none !important;',
          '  transition: filter 0.2s ease !important;',
          '}',
          'body.safaa-visual-shield-on img[data-safaa-visual="blocked"] {',
          '  filter: blur(26px) brightness(0.55) !important;',
          '}',
          '.safaa-eye-badge {',
          '  position: absolute !important; top: 6px !important; right: 6px !important;',
          '  width: 24px !important; height: 24px !important; border-radius: 50% !important;',
          '  background: rgba(24,24,24,0.90) !important; color: #00E5A3 !important;',
          '  border: 1px solid rgba(0,229,163,0.45) !important;',
          '  box-shadow: 0 2px 6px rgba(0,0,0,0.55) !important;',
          '  display: flex !important; align-items: center !important; justify-content: center !important;',
          '  font-size: 12px !important; z-index: 9 !important; pointer-events: none !important;',
          '}'
        ].join('\n');
        (document.head || document.documentElement).appendChild(style);
      }

      var lastNotifiedHref = '';
      var lastVideoId = '';
      var lastChannelKey = '';
      var sentVisitorData = '';
      var visualShieldEnabled = !!window.__safaaInitialVisualShield;
      var visualDecisionMap = Object.create(null);
      var pendingImageBatch = Object.create(null);
      var pendingBatchTimer = null;
      var intersectionObserver = null;

      if (document.body) {
        document.body.classList.toggle('safaa-visual-shield-on', visualShieldEnabled);
      }

      function extractPlaybackRoute(href) {
        try {
          var u = new URL(href, window.location.origin);
          if (u.hostname === 'youtu.be') {
            var shortMatch = u.pathname.match(/^\/([A-Za-z0-9_-]{11})(?:[\/?#]|$)/);
            if (shortMatch && shortMatch[1]) return { videoId: shortMatch[1], isShorts: false };
            return null;
          }
          if (u.hostname !== 'youtube.com' && !u.hostname.endsWith('.youtube.com')) return null;
          if (u.pathname === '/watch') {
            var v = u.searchParams.get('v');
            if (v && /^[A-Za-z0-9_-]{11}$/.test(v)) return { videoId: v, isShorts: false };
            return null;
          }
          var shortsMatch = u.pathname.match(/^\/shorts\/([A-Za-z0-9_-]{11})(?:[\/?#]|$)/);
          if (shortsMatch && shortsMatch[1]) return { videoId: shortsMatch[1], isShorts: true };
          var liveMatch = u.pathname.match(/^\/live\/([A-Za-z0-9_-]{11})(?:[\/?#]|$)/);
          if (liveMatch && liveMatch[1]) return { videoId: liveMatch[1], isShorts: false };
        } catch (e) {}
        return null;
      }

      function killAllWebMedia() {
        try {
          var els = document.querySelectorAll('video, audio');
          for (var i = 0; i < els.length; i++) {
            var el = els[i];
            try {
              el.pause();
              el.muted = true;
              el.volume = 0;
              if (el.hasAttribute('src') || el.src) {
                el.removeAttribute('src');
                el.src = '';
                el.load();
              }
            } catch (inner) {}
          }
        } catch (e) {}
      }

      window.__safaaStopWebVideo = function() {
        killAllWebMedia();
      };

      // 2. Precise Playback-Only Click Interceptor (NEVER blocks channels, playlists, search, or feeds!)
      document.addEventListener('click', function(ev) {
        try {
          var target = ev.target;
          var anchor = target && target.closest ? target.closest('a[href]') : null;
          if (!anchor) return;
          var href = anchor.getAttribute('href') || '';
          if (!href) return;
          var route = extractPlaybackRoute(href);
          if (!route || !route.videoId) {
            // Allow channel (/@*, /channel/*, /c/*, /user/*), playlist, search, and feed links naturally!
            return;
          }
          ev.preventDefault();
          ev.stopPropagation();
          killAllWebMedia();
          if (window.AndroidBridge) {
            if (route.isShorts && typeof window.AndroidBridge.onShortsSelected === 'function') {
              window.AndroidBridge.onShortsSelected(route.videoId);
            } else if (typeof window.AndroidBridge.onVideoSelected === 'function') {
              window.AndroidBridge.onVideoSelected(route.videoId);
            }
          }
        } catch (e) {}
      }, true);

      function reportVisitorDataIfAvailable() {
        try {
          var vd = '';
          if (window.ytcfg && typeof window.ytcfg.get === 'function') {
            vd = window.ytcfg.get('VISITOR_DATA') || '';
          } else if (window.ytcfg && window.ytcfg.data_ && window.ytcfg.data_.VISITOR_DATA) {
            vd = window.ytcfg.data_.VISITOR_DATA;
          }
          if (vd && vd !== sentVisitorData && window.AndroidBridge && typeof window.AndroidBridge.onVisitorData === 'function') {
            sentVisitorData = vd;
            window.AndroidBridge.onVisitorData(vd);
          }
        } catch (e) {}
      }

      function detectAndReportChannelPage() {
        try {
          var path = window.location.pathname || '';
          var m = path.match(/^\/(@[^\/?#]+|channel\/[^\/?#]+|c\/[^\/?#]+|user\/[^\/?#]+)/i);
          if (!m) {
            if (lastChannelKey !== '') {
              lastChannelKey = '';
              if (window.AndroidBridge && typeof window.AndroidBridge.onChannelPageVisited === 'function') {
                window.AndroidBridge.onChannelPageVisited('', '');
              }
            }
            return;
          }
          var handle = m[1] || '';
          var titleEl = document.querySelector(
            'ytm-channel-name .yt-core-attributed-string, .page-header-view-model-wiz__page-header-title span, h1.dynamic-text-view-model-wiz__h1, .c4-tabbed-header-title'
          );
          var channelName = (titleEl && titleEl.innerText ? titleEl.innerText.trim() : '') || handle.replace(/^@/, '');
          var key = handle + '|' + channelName;
          if (key !== lastChannelKey) {
            lastChannelKey = key;
            if (window.AndroidBridge && typeof window.AndroidBridge.onChannelPageVisited === 'function') {
              window.AndroidBridge.onChannelPageVisited(channelName, handle);
            }
          }
        } catch (e) {}
      }

      // 3. Blur-First Visual Shield Image Batching (150ms debounce via IntersectionObserver)
      function isScanEligibleImage(img) {
        if (!img || !img.src) return false;
        var s = img.src;
        return s.indexOf('ytimg.com') !== -1 ||
          s.indexOf('yt3.ggpht.com') !== -1 ||
          s.indexOf('yt3.googleusercontent.com') !== -1 ||
          s.indexOf('lh3.googleusercontent.com') !== -1;
      }

      function markBlockedOverlay(img, blocked) {
        try {
          var parent = img.parentElement;
          if (!parent) return;
          var existing = parent.querySelector(':scope > .safaa-eye-badge');
          if (blocked) {
            if (!existing) {
              var cs = window.getComputedStyle(parent);
              if (cs.position === 'static') {
                parent.style.position = 'relative';
              }
              var badge = document.createElement('span');
              badge.className = 'safaa-eye-badge';
              badge.innerHTML = '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2"><path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94"/><path d="M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19"/><line x1="1" y1="1" x2="23" y2="23"/></svg>';
              parent.appendChild(badge);
            }
          } else if (existing) {
            existing.remove();
          }
        } catch (e) {}
      }

      function applyDecisionToImage(img, decision) {
        if (!img) return;
        img.setAttribute('data-safaa-visual', decision);
        markBlockedOverlay(img, decision === 'blocked');
      }

      function flushVisibleImagesBatch() {
        pendingBatchTimer = null;
        if (!visualShieldEnabled) return;
        var urls = Object.keys(pendingImageBatch);
        pendingImageBatch = Object.create(null);
        if (urls.length === 0) return;
        if (window.AndroidBridge && typeof window.AndroidBridge.onVisibleImagesBatch === 'function') {
          try {
            window.AndroidBridge.onVisibleImagesBatch(JSON.stringify(urls.slice(0, 24)));
          } catch (e) {}
        }
      }

      function queueImageForScan(img) {
        if (!visualShieldEnabled || !isScanEligibleImage(img)) return;
        var src = img.src;
        var cached = visualDecisionMap[src];
        if (cached) {
          applyDecisionToImage(img, cached);
          return;
        }
        img.setAttribute('data-safaa-visual', 'pending');
        pendingImageBatch[src] = true;
        if (!pendingBatchTimer) {
          pendingBatchTimer = setTimeout(flushVisibleImagesBatch, 150);
        }
      }

      function ensureIntersectionObserver() {
        if (intersectionObserver || typeof IntersectionObserver !== 'function') return;
        intersectionObserver = new IntersectionObserver(function(entries) {
          if (!visualShieldEnabled) return;
          for (var i = 0; i < entries.length; i++) {
            if (entries[i].isIntersecting) {
              queueImageForScan(entries[i].target);
            }
          }
        }, { rootMargin: '180px 0px' });
      }

      function observeAllImages() {
        try {
          if (!visualShieldEnabled) return;
          ensureIntersectionObserver();
          var imgs = document.querySelectorAll('img[src*="ytimg.com"], img[src*="yt3.ggpht.com"], img[src*="yt3.googleusercontent.com"], img[src*="lh3.googleusercontent.com"]');
          for (var i = 0; i < imgs.length; i++) {
            var img = imgs[i];
            var src = img.src;
            if (visualDecisionMap[src]) {
              applyDecisionToImage(img, visualDecisionMap[src]);
              continue;
            }
            if (img.getAttribute('data-safaa-observed') === src) continue;
            img.setAttribute('data-safaa-observed', src);
            if (intersectionObserver) {
              intersectionObserver.observe(img);
            } else {
              queueImageForScan(img);
            }
          }
        } catch (e) {}
      }

      window.__safaaObserveImages = observeAllImages;

      window.__safaaSetVisualShield = function(enabled, resetCache) {
        visualShieldEnabled = !!enabled;
        if (resetCache) {
          visualDecisionMap = Object.create(null);
          var allImgs = document.querySelectorAll('img[data-safaa-visual], img[data-safaa-observed]');
          for (var i = 0; i < allImgs.length; i++) {
            allImgs[i].removeAttribute('data-safaa-visual');
            allImgs[i].removeAttribute('data-safaa-observed');
            markBlockedOverlay(allImgs[i], false);
          }
        }
        if (document.body) {
          document.body.classList.toggle('safaa-visual-shield-on', visualShieldEnabled);
        }
        if (visualShieldEnabled) {
          observeAllImages();
        } else {
          var badges = document.querySelectorAll('.safaa-eye-badge');
          for (var b = 0; b < badges.length; b++) {
            badges[b].remove();
          }
        }
      };

      window.__safaaApplyVisualResults = function(resultsObj) {
        try {
          if (!resultsObj || typeof resultsObj !== 'object') return;
          var keys = Object.keys(resultsObj);
          for (var k = 0; k < keys.length; k++) {
            visualDecisionMap[keys[k]] = resultsObj[keys[k]];
          }
          var imgs = document.querySelectorAll('img[src*="ytimg.com"], img[src*="yt3.ggpht.com"], img[src*="yt3.googleusercontent.com"], img[src*="lh3.googleusercontent.com"]');
          for (var i = 0; i < imgs.length; i++) {
            var d = visualDecisionMap[imgs[i].src];
            if (d) {
              applyDecisionToImage(imgs[i], d);
            }
          }
        } catch (e) {}
      };

      function hidePromotionalDialogs() {
        try {
          var selectors = [
            'ytm-promoted-sparkles-web-renderer',
            'ytm-promoted-sparkles-text-search-renderer',
            'ad-slot-renderer',
            'ytm-ad-slot-renderer',
            'ytm-companion-ad-renderer',
            'ytm-in-feed-ad-layout-renderer',
            'ytm-promoted-video-renderer',
            'ytm-mealbar-promo-renderer',
            'ytm-upsell-dialog-renderer',
            'reel-player-header-renderer[is-ad]',
            'ytm-reel-player-overlay-renderer[is-ad]'
          ];
          selectors.forEach(function(sel) {
            var nodes = document.querySelectorAll(sel);
            for (var i = 0; i < nodes.length; i++) {
              nodes[i].style.display = 'none';
            }
          });
          var dialogs = document.querySelectorAll('tp-yt-paper-dialog');
          for (var d = 0; d < dialogs.length; d++) {
            var txt = (dialogs[d].innerText || '').toLowerCase();
            var isConsent = txt.indexOf('cookie') !== -1 || txt.indexOf('consent') !== -1 || txt.indexOf('ملفات تعريف') !== -1;
            if (!isConsent && (txt.indexOf('premium') !== -1 || txt.indexOf('youtube music') !== -1 || txt.indexOf('بريميوم') !== -1)) {
              dialogs[d].style.display = 'none';
              dialogs[d].removeAttribute('opened');
            }
          }
        } catch (e) {}
      }

      function evaluateRoute() {
        reportVisitorDataIfAvailable();
        var href = window.location.href;
        var route = extractPlaybackRoute(href);

        if (route && route.videoId) {
          killAllWebMedia();
          if (route.videoId !== lastVideoId || href !== lastNotifiedHref) {
            lastVideoId = route.videoId;
            lastNotifiedHref = href;
            if (window.AndroidBridge) {
              if (route.isShorts && typeof window.AndroidBridge.onShortsSelected === 'function') {
                window.AndroidBridge.onShortsSelected(route.videoId);
              } else if (typeof window.AndroidBridge.onVideoSelected === 'function') {
                window.AndroidBridge.onVideoSelected(route.videoId);
              }
            }
            // Step back inside YouTube SPA so closing the native Player returns to exact channel/search page & scroll
            if (history.length > 1) {
              setTimeout(function() {
                try { history.back(); } catch (e) {}
              }, 80);
            }
          }
        } else {
          if (href !== lastNotifiedHref) {
            lastVideoId = '';
            lastNotifiedHref = href;
            if (window.AndroidBridge && typeof window.AndroidBridge.onNonWatchPage === 'function') {
              window.AndroidBridge.onNonWatchPage(href);
            }
          }
          detectAndReportChannelPage();
          observeAllImages();
        }
      }

      window.__safaaEvaluateRoute = evaluateRoute;

      // 4. Hook SPA History Navigation APIs (allows channels, playlists, search, feeds cleanly!)
      var origPushState = history.pushState;
      history.pushState = function() {
        var ret = origPushState.apply(this, arguments);
        setTimeout(evaluateRoute, 30);
        return ret;
      };

      var origReplaceState = history.replaceState;
      history.replaceState = function() {
        var ret = origReplaceState.apply(this, arguments);
        setTimeout(evaluateRoute, 30);
        return ret;
      };

      window.addEventListener('popstate', function() { setTimeout(evaluateRoute, 30); });
      window.addEventListener('yt-navigate-finish', function() { setTimeout(evaluateRoute, 30); });
      window.addEventListener('yt-page-data-updated', function() { setTimeout(evaluateRoute, 30); });

      document.addEventListener('play', function() {
        killAllWebMedia();
      }, true);

      // 5. Throttled MutationObserver (250ms debounce) for ads, channel header & Blur-First images
      var mutationTimer = null;
      var observer = new MutationObserver(function() {
        if (mutationTimer) return;
        mutationTimer = setTimeout(function() {
          mutationTimer = null;
          hidePromotionalDialogs();
          detectAndReportChannelPage();
          observeAllImages();
        }, 250);
      });
      if (document.documentElement) {
        observer.observe(document.documentElement, { childList: true, subtree: true });
      }

      // 6. Lightweight fallback watcher (1000ms)
      setInterval(function() {
        reportVisitorDataIfAvailable();
        if (window.location.href !== lastNotifiedHref) {
          evaluateRoute();
        }
        detectAndReportChannelPage();
        observeAllImages();
      }, 1000);

      hidePromotionalDialogs();
      evaluateRoute();
      observeAllImages();
    })();
  """.trimIndent()
}
