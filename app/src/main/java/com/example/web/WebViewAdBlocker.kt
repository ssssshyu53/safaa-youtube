package com.example.web

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI

/**
 * Network-level Ad Blocker, Domain Security Allowlist, and SPA Bridge Injector for
 * YouTubeHybridWebView.
 */
object WebViewAdBlocker {

  private val BLOCKED_HOST_SUBSTRINGS = listOf(
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.",
    "pagead2.googlesyndication.com",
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
    "myaccount.google.com",
    "gds.google.com",
    "consent.youtube.com",
    "consent.google.com",
    "apis.google.com",
    "ogs.google.com",
  )

  private val GOOGLE_ACCOUNT_HOSTS = listOf(
    "accounts.google.com",
    "myaccount.google.com",
    "accounts.youtube.com",
  )

  private val VALID_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

  /** Returns true if the requested URL matches a known ad or ad-tracking endpoint. */
  fun shouldBlockRequest(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    val host = extractHostLower(lower)
    if (host != null && BLOCKED_HOST_SUBSTRINGS.any { host == it || host.endsWith(".$it") || host.contains(it) }) {
      return true
    }
    return BLOCKED_PATH_SUBSTRINGS.any { lower.contains(it) }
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

  /** Returns true when the user is on a Google Sign-In or Account page to display the safety banner. */
  fun isGoogleAccountAuthUrl(url: String?): Boolean {
    val host = extractHostLower(url) ?: return false
    return GOOGLE_ACCOUNT_HOSTS.any { authHost ->
      host == authHost || host.endsWith(".$authHost")
    }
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
   * Combined cosmetic ad-blocker (CSS + MutationObserver), zero-gap watch spacer collapse,
   * live player-response stream capture, and YouTube SPA navigation bridge.
   */
  val AD_BLOCK_AND_SPA_BRIDGE_JS: String = """
    (function() {
      if (window.__safaaHybridInjected) {
        if (typeof window.__safaaEvaluateRoute === 'function') {
          window.__safaaEvaluateRoute();
        }
        return;
      }
      window.__safaaHybridInjected = true;

      // 1. Inject Cosmetic Ad Hiding & Zero-Gap Watch Spacer Collapse CSS
      var styleId = 'safaa-adblock-style';
      if (!document.getElementById(styleId)) {
        var style = document.createElement('style');
        style.id = styleId;
        style.textContent = [
          'ytm-promoted-sparkles-web-renderer,',
          'ad-slot-renderer,',
          'ytm-ad-slot-renderer,',
          'ytm-companion-ad-renderer,',
          'ytm-in-feed-ad-layout-renderer,',
          'ytm-promoted-video-renderer,',
          'ytm-mealbar-promo-renderer,',
          'ytm-upsell-dialog-renderer,',
          'ytm-statement-banner-renderer,',
          '.ad-container,',
          '.video-ads { display: none !important; height: 0 !important; visibility: hidden !important; }',
          'body.safaa-watch-active #player-container-id,',
          'body.safaa-watch-active .player-container,',
          'body.safaa-watch-active .player-size,',
          'body.safaa-watch-active .sticky-player,',
          'body.safaa-watch-active #player,',
          'body.safaa-watch-active ytm-player,',
          'body.safaa-watch-active #player-control-container,',
          'body.safaa-watch-active #player-cinematics-container,',
          'body.safaa-watch-active .player-cinematics-container,',
          'body.safaa-watch-active .player-controls-background-container,',
          'body.safaa-watch-active .reel-video-in-sequence-new video,',
          'body.safaa-watch-active .html5-video-player { display: none !important; height: 0 !important; min-height: 0 !important; max-height: 0 !important; padding: 0 !important; margin: 0 !important; overflow: hidden !important; visibility: hidden !important; }',
          'body.safaa-watch-active ytm-mobile-topbar-renderer { position: sticky !important; top: 0 !important; z-index: 40 !important; }',
          'body.safaa-watch-active ytm-watch,',
          'body.safaa-watch-active .watch-below-the-player,',
          'body.safaa-watch-active .page-container,',
          'body.safaa-watch-active ytm-single-column-watch-next-results-renderer,',
          'body.safaa-watch-active .single-column-watch-next-results-renderer,',
          'body.safaa-watch-active .related-chips-slot-wrapper { padding-top: 0 !important; margin-top: 0 !important; top: 0 !important; }'
        ].join('\n');
        (document.head || document.documentElement).appendChild(style);
      }

      var lastNotifiedHref = '';
      var lastVideoId = '';
      var stoppedVideoId = '';
      var watchEnteredAtMs = 0;
      var sentResponseForVideoId = '';
      var lastSearchActive = false;

      function extractVideoIdFromUrl(href) {
        try {
          var u = new URL(href, window.location.origin);
          if (u.pathname === '/watch') {
            var v = u.searchParams.get('v');
            if (v && /^[A-Za-z0-9_-]{11}$/.test(v)) return v;
          }
          var shortsMatch = u.pathname.match(/^\/shorts\/([A-Za-z0-9_-]{11})/);
          if (shortsMatch && shortsMatch[1]) return shortsMatch[1];
          var liveMatch = u.pathname.match(/^\/live\/([A-Za-z0-9_-]{11})/);
          if (liveMatch && liveMatch[1]) return liveMatch[1];
        } catch (e) {}
        return null;
      }

      function compactPlayerResponse(respObj) {
        try {
          if (!respObj || !respObj.videoDetails) return null;
          var vd = respObj.videoDetails;
          var vid = vd.videoId;
          if (!vid || !/^[A-Za-z0-9_-]{11}$/.test(vid)) return null;
          var sd = respObj.streamingData || {};
          function mapFmt(f) {
            if (!f || !f.url) return null;
            return {
              url: f.url,
              mimeType: f.mimeType || '',
              height: f.height || 0,
              fps: f.fps || 30,
              bitrate: f.bitrate || 0,
              averageBitrate: f.averageBitrate || 0,
              approxDurationMs: f.approxDurationMs || '0'
            };
          }
          var adaptive = Array.isArray(sd.adaptiveFormats) ? sd.adaptiveFormats.map(mapFmt).filter(Boolean) : [];
          var formats = Array.isArray(sd.formats) ? sd.formats.map(mapFmt).filter(Boolean) : [];
          return {
            videoId: vid,
            payload: JSON.stringify({
              playabilityStatus: respObj.playabilityStatus ? { status: respObj.playabilityStatus.status } : { status: 'OK' },
              videoDetails: {
                videoId: vid,
                title: vd.title || '',
                author: vd.author || '',
                lengthSeconds: vd.lengthSeconds || '0',
                thumbnail: vd.thumbnail || null
              },
              streamingData: {
                adaptiveFormats: adaptive,
                formats: formats
              }
            })
          };
        } catch (e) {
          return null;
        }
      }

      function forwardPlayerResponseIfValid(respObj) {
        try {
          var compact = compactPlayerResponse(respObj);
          if (!compact) return;
          if (window.AndroidBridge && typeof window.AndroidBridge.onPlayerResponseExtracted === 'function') {
            if (sentResponseForVideoId !== compact.videoId || compact.payload.indexOf('googlevideo.com') !== -1) {
              sentResponseForVideoId = compact.videoId;
              window.AndroidBridge.onPlayerResponseExtracted(compact.videoId, compact.payload);
            }
          }
        } catch (e) {}
      }

      // Hook fetch() to capture authenticated /youtubei/v1/player responses passively
      if (!window.__safaaFetchHooked && typeof window.fetch === 'function') {
        window.__safaaFetchHooked = true;
        var origFetch = window.fetch;
        window.fetch = function(input, init) {
          var urlStr = '';
          try {
            urlStr = typeof input === 'string' ? input : (input && input.url ? input.url : '');
          } catch (e) {}
          var promise = origFetch.apply(this, arguments);
          if (urlStr && urlStr.indexOf('/youtubei/v1/player') !== -1) {
            promise.then(function(resp) {
              try {
                resp.clone().json().then(function(data) {
                  forwardPlayerResponseIfValid(data);
                }).catch(function() {});
              } catch (e) {}
            }).catch(function() {});
          }
          return promise;
        };
      }

      // Hook XHR to capture /youtubei/v1/player responses passively
      if (!window.__safaaXhrHooked && window.XMLHttpRequest) {
        window.__safaaXhrHooked = true;
        var origOpen = XMLHttpRequest.prototype.open;
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open = function(method, url) {
          this.__safaaUrl = typeof url === 'string' ? url : '';
          return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function() {
          if (this.__safaaUrl && this.__safaaUrl.indexOf('/youtubei/v1/player') !== -1) {
            this.addEventListener('load', function() {
              try {
                if (this.responseText) {
                  forwardPlayerResponseIfValid(JSON.parse(this.responseText));
                }
              } catch (e) {}
            });
          }
          return origSend.apply(this, arguments);
        };
      }

      function collapseWatchPlayerSpacer() {
        try {
          if (!document.body || !document.body.classList.contains('safaa-watch-active')) return;
          var playerNodes = document.querySelectorAll(
            '#player-container-id, .player-container, .player-size, .sticky-player, #player-cinematics-container, .player-cinematics-container'
          );
          for (var i = 0; i < playerNodes.length; i++) {
            playerNodes[i].style.setProperty('display', 'none', 'important');
            playerNodes[i].style.setProperty('height', '0px', 'important');
            playerNodes[i].style.setProperty('min-height', '0px', 'important');
            playerNodes[i].style.setProperty('padding', '0px', 'important');
            playerNodes[i].style.setProperty('margin', '0px', 'important');
          }
          var wrappers = document.querySelectorAll(
            'ytm-watch, .watch-below-the-player, .page-container, ytm-single-column-watch-next-results-renderer, .single-column-watch-next-results-renderer'
          );
          for (var w = 0; w < wrappers.length; w++) {
            wrappers[w].style.setProperty('padding-top', '0px', 'important');
            wrappers[w].style.setProperty('margin-top', '0px', 'important');
            wrappers[w].style.setProperty('top', '0px', 'important');
          }
          // Collapse any dynamically-inserted blank 16:9 spacer element inside ytm-watch / .page-container
          var watchEl = document.querySelector('ytm-watch, .page-container');
          if (watchEl && watchEl.children) {
            for (var c = 0; c < watchEl.children.length; c++) {
              var child = watchEl.children[c];
              var tag = (child.tagName || '').toLowerCase();
              if (tag === 'ytm-mobile-topbar-renderer' || tag === 'header') continue;
              var cs = window.getComputedStyle(child);
              var pt = parseFloat(cs.paddingTop || '0');
              if (pt > 64) {
                child.style.setProperty('padding-top', '0px', 'important');
              }
              var mt = parseFloat(cs.marginTop || '0');
              if (mt > 64) {
                child.style.setProperty('margin-top', '0px', 'important');
              }
            }
          }
        } catch (e) {}
      }

      function silenceOrKillWebVideos(forceKill) {
        try {
          var elapsed = Date.now() - watchEnteredAtMs;
          var shouldStrip = forceKill ||
            (stoppedVideoId && stoppedVideoId === lastVideoId) ||
            elapsed > 2200;

          var videos = document.querySelectorAll('video, audio');
          for (var i = 0; i < videos.length; i++) {
            var el = videos[i];
            try {
              el.muted = true;
              el.volume = 0;
              if (shouldStrip) {
                if (!el.paused) el.pause();
                if (el.hasAttribute('src')) {
                  el.removeAttribute('src');
                  el.load();
                }
              }
            } catch (inner) {}
          }
          collapseWatchPlayerSpacer();
        } catch (e) {}
      }

      window.__safaaStopWebVideo = function(vid) {
        if (!vid || vid === lastVideoId) {
          stoppedVideoId = lastVideoId || vid || '';
          silenceOrKillWebVideos(true);
        }
      };

      function hidePromotionalDialogs() {
        try {
          var selectors = [
            'ytm-promoted-sparkles-web-renderer',
            'ad-slot-renderer',
            'ytm-ad-slot-renderer',
            'ytm-companion-ad-renderer',
            'ytm-in-feed-ad-layout-renderer',
            'ytm-mealbar-promo-renderer',
            'ytm-upsell-dialog-renderer'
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
            if (txt.indexOf('premium') !== -1 || txt.indexOf('youtube music') !== -1 || txt.indexOf('بريميوم') !== -1) {
              dialogs[d].style.display = 'none';
              dialogs[d].removeAttribute('opened');
            }
          }
        } catch (e) {}
      }

      function checkSearchOverlayState() {
        try {
          var searchingHeader = document.querySelector('header[data-mode="searching"], .mobile-topbar-header[data-mode="searching"], ytm-searchbox input:focus');
          var isSearching = !!searchingHeader;
          if (isSearching && !lastSearchActive) {
            lastSearchActive = true;
            if (window.AndroidBridge && typeof window.AndroidBridge.onSearchOverlayOpened === 'function') {
              window.AndroidBridge.onSearchOverlayOpened();
            }
          } else if (!isSearching) {
            lastSearchActive = false;
          }
        } catch (e) {}
      }

      function evaluateRoute() {
        var href = window.location.href;
        var videoId = extractVideoIdFromUrl(href);

        if (videoId) {
          document.body && document.body.classList.add('safaa-watch-active');
          if (videoId !== lastVideoId || href !== lastNotifiedHref) {
            lastVideoId = videoId;
            lastNotifiedHref = href;
            stoppedVideoId = '';
            watchEnteredAtMs = Date.now();
            if (window.ytInitialPlayerResponse) {
              forwardPlayerResponseIfValid(window.ytInitialPlayerResponse);
            }
            if (window.AndroidBridge && typeof window.AndroidBridge.onVideoSelected === 'function') {
              window.AndroidBridge.onVideoSelected(videoId);
            }
          }
          silenceOrKillWebVideos(false);
        } else {
          document.body && document.body.classList.remove('safaa-watch-active');
          if (href !== lastNotifiedHref) {
            lastVideoId = '';
            stoppedVideoId = '';
            lastNotifiedHref = href;
            if (window.AndroidBridge && typeof window.AndroidBridge.onNonWatchPage === 'function') {
              window.AndroidBridge.onNonWatchPage(href);
            }
          }
        }
      }

      window.__safaaEvaluateRoute = evaluateRoute;

      // 2. Hook SPA History Navigation APIs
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

      // Enforce strict mute at all times so web <video> can never leak audio
      document.addEventListener('play', function() {
        if (document.body && document.body.classList.contains('safaa-watch-active')) {
          silenceOrKillWebVideos(false);
        }
      }, true);
      document.addEventListener('volumechange', function(e) {
        if (document.body && document.body.classList.contains('safaa-watch-active') && e.target) {
          try { e.target.muted = true; e.target.volume = 0; } catch (err) {}
        }
      }, true);

      // 3. MutationObserver for cosmetic ads, spacer collapse, and search overlay detection
      var observer = new MutationObserver(function() {
        hidePromotionalDialogs();
        checkSearchOverlayState();
        if (document.body && document.body.classList.contains('safaa-watch-active')) {
          silenceOrKillWebVideos(false);
        }
      });
      if (document.documentElement) {
        observer.observe(document.documentElement, { childList: true, subtree: true });
      }

      // 4. Lightweight fallback watcher
      setInterval(function() {
        if (window.location.href !== lastNotifiedHref) {
          evaluateRoute();
        }
        checkSearchOverlayState();
        if (document.body && document.body.classList.contains('safaa-watch-active')) {
          if (window.ytInitialPlayerResponse && sentResponseForVideoId !== lastVideoId) {
            forwardPlayerResponseIfValid(window.ytInitialPlayerResponse);
          }
          silenceOrKillWebVideos(false);
        }
      }, 350);

      hidePromotionalDialogs();
      evaluateRoute();
    })();
  """.trimIndent()
}
