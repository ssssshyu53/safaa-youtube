package com.example.web

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI

/**
 * Network-level Ad Blocker, Domain Security Allowlist, and SPA Bridge Injector for
 * YouTubeHybridWebView.
 */
object WebViewAdBlocker {

  private val NEVER_BLOCK_HOSTS = listOf(
    "accounts.google.com",
    "accounts.youtube.com",
    "myaccount.google.com",
    "gstatic.com",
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

  /** Returns true if the requested URL matches a known ad or ad-tracking endpoint (respecting safe allowlist). */
  fun shouldBlockRequest(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    val host = extractHostLower(lower)

    // Safe Allowlist: never block Google Sign-In, static assets, thumbnails, or core YouTube browse/search APIs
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
      var sentResponseForVideoId = '';
      var sentVisitorData = '';
      var lastSearchActive = false;
      var webFallbackAllowed = false;
      var webVocalIsolationEnabled = false;

      function extractRouteInfo(href) {
        try {
          var u = new URL(href, window.location.origin);
          if (u.pathname === '/watch') {
            var v = u.searchParams.get('v');
            if (v && /^[A-Za-z0-9_-]{11}$/.test(v)) return { videoId: v, isShorts: false };
          }
          var shortsMatch = u.pathname.match(/^\/shorts\/([A-Za-z0-9_-]{11})/);
          if (shortsMatch && shortsMatch[1]) return { videoId: shortsMatch[1], isShorts: true };
          var liveMatch = u.pathname.match(/^\/live\/([A-Za-z0-9_-]{11})/);
          if (liveMatch && liveMatch[1]) return { videoId: liveMatch[1], isShorts: false };
        } catch (e) {}
        return null;
      }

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
          var hls = typeof sd.hlsManifestUrl === 'string' ? sd.hlsManifestUrl : null;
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
                formats: formats,
                hlsManifestUrl: hls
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

      function tryReadLiveMoviePlayerResponse() {
        try {
          if (window.ytInitialPlayerResponse) {
            forwardPlayerResponseIfValid(window.ytInitialPlayerResponse);
          }
          var mp = document.getElementById('movie_player');
          if (mp && typeof mp.getPlayerResponse === 'function') {
            forwardPlayerResponseIfValid(mp.getPlayerResponse());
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

      function restoreWatchPlayerLayout() {
        try {
          if (document.body) document.body.classList.remove('safaa-watch-active');
          var playerNodes = document.querySelectorAll(
            '#player-container-id, .player-container, .player-size, .sticky-player, #player-cinematics-container, .player-cinematics-container'
          );
          for (var i = 0; i < playerNodes.length; i++) {
            playerNodes[i].style.removeProperty('display');
            playerNodes[i].style.removeProperty('height');
            playerNodes[i].style.removeProperty('min-height');
            playerNodes[i].style.removeProperty('padding');
            playerNodes[i].style.removeProperty('margin');
          }
          var wrappers = document.querySelectorAll(
            'ytm-watch, .watch-below-the-player, .page-container, ytm-single-column-watch-next-results-renderer, .single-column-watch-next-results-renderer'
          );
          for (var w = 0; w < wrappers.length; w++) {
            wrappers[w].style.removeProperty('padding-top');
            wrappers[w].style.removeProperty('margin-top');
            wrappers[w].style.removeProperty('top');
          }
        } catch (e) {}
      }

      function collapseWatchPlayerSpacer() {
        try {
          if (webFallbackAllowed || !document.body || !document.body.classList.contains('safaa-watch-active')) return;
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
          var adShowing = !!document.querySelector('.ad-showing, .ad-interrupting, ytm-ad-slot-renderer video');
          if (webFallbackAllowed && !forceKill) {
            // In ad-free WebView fallback mode, only skip/mute ads — allow real content video to play!
            if (adShowing) {
              var adVids = document.querySelectorAll('video');
              for (var a = 0; a < adVids.length; a++) {
                try {
                  adVids[a].muted = true;
                  if (isFinite(adVids[a].duration) && adVids[a].duration > 0) {
                    adVids[a].currentTime = adVids[a].duration;
                  }
                } catch (ae) {}
              }
              var skipBtn = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button');
              if (skipBtn) skipBtn.click();
            }
            return;
          }

          var shouldStrip = forceKill ||
            adShowing ||
            (stoppedVideoId && stoppedVideoId === lastVideoId);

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

      function attachAndUpdateWebVocalGraph(video) {
        try {
          if (!video) return;
          var src = video.currentSrc || video.src || '';
          var canTapAudio = !src || src.indexOf('blob:') === 0 || src.indexOf(window.location.origin) === 0 || !!video.crossOrigin;
          if (!canTapAudio) return;

          var graph = video.__safaaAudioGraph;
          if (!graph) {
            if (!webVocalIsolationEnabled) return;
            var AudioCtx = window.AudioContext || window.webkitAudioContext;
            if (!AudioCtx) return;
            var ctx = window.__safaaAudioCtx || new AudioCtx();
            window.__safaaAudioCtx = ctx;

            var source = ctx.createMediaElementSource(video);
            var originalGain = ctx.createGain();
            var vocalGain = ctx.createGain();

            // Mid-Side Center Extractor: sum 0.5*L + 0.5*R to suppress stereo instruments/reverb
            var splitter = ctx.createChannelSplitter(2);
            var midGain = ctx.createGain();
            midGain.gain.value = 0.5;
            splitter.connect(midGain, 0);
            splitter.connect(midGain, 1);

            // Cascaded 24dB/oct High-Pass @ 145Hz to strip sub-bass & kick drums
            var hp1 = ctx.createBiquadFilter();
            hp1.type = 'highpass';
            hp1.frequency.value = 145;
            hp1.Q.value = 0.707;

            var hp2 = ctx.createBiquadFilter();
            hp2.type = 'highpass';
            hp2.frequency.value = 145;
            hp2.Q.value = 0.707;

            // Low-mid accompaniment mud cut @ 320Hz
            var mudCut = ctx.createBiquadFilter();
            mudCut.type = 'peaking';
            mudCut.frequency.value = 320;
            mudCut.Q.value = 1.2;
            mudCut.gain.value = -4.0;

            // Human vocal intelligibility formant boost @ 1900Hz
            var presence = ctx.createBiquadFilter();
            presence.type = 'peaking';
            presence.frequency.value = 1900;
            presence.Q.value = 0.9;
            presence.gain.value = 5.0;

            // Cascaded 24dB/oct Low-Pass @ 5200Hz to suppress hi-hats, cymbals, synth shimmer
            var lp1 = ctx.createBiquadFilter();
            lp1.type = 'lowpass';
            lp1.frequency.value = 5200;
            lp1.Q.value = 0.707;

            var lp2 = ctx.createBiquadFilter();
            lp2.type = 'lowpass';
            lp2.frequency.value = 5200;
            lp2.Q.value = 0.707;

            var compressor = ctx.createDynamicsCompressor();
            compressor.threshold.value = -24;
            compressor.knee.value = 18;
            compressor.ratio.value = 4;
            compressor.attack.value = 0.005;
            compressor.release.value = 0.15;

            source.connect(originalGain);
            originalGain.connect(ctx.destination);

            source.connect(splitter);
            midGain.connect(hp1);
            hp1.connect(hp2);
            hp2.connect(mudCut);
            mudCut.connect(presence);
            presence.connect(lp1);
            lp1.connect(lp2);
            lp2.connect(compressor);
            compressor.connect(vocalGain);
            vocalGain.connect(ctx.destination);

            graph = { ctx: ctx, originalGain: originalGain, vocalGain: vocalGain };
            video.__safaaAudioGraph = graph;
          }

          var now = graph.ctx.currentTime || 0;
          if (webVocalIsolationEnabled) {
            graph.originalGain.gain.setTargetAtTime(0.0, now, 0.03);
            graph.vocalGain.gain.setTargetAtTime(1.3, now, 0.03);
          } else {
            graph.originalGain.gain.setTargetAtTime(1.0, now, 0.03);
            graph.vocalGain.gain.setTargetAtTime(0.0, now, 0.03);
          }
          if (graph.ctx.state === 'suspended') {
            graph.ctx.resume().catch(function() {});
          }
        } catch (e) {}
      }

      function applyWebVocalIsolationToVideos() {
        try {
          var videos = document.querySelectorAll('video');
          for (var i = 0; i < videos.length; i++) {
            attachAndUpdateWebVocalGraph(videos[i]);
          }
        } catch (e) {}
      }

      window.__safaaSetWebVocalIsolation = function(enabled) {
        webVocalIsolationEnabled = !!enabled;
        applyWebVocalIsolationToVideos();
      };

      window.__safaaStopWebVideo = function(vid) {
        if (!vid || vid === lastVideoId) {
          webFallbackAllowed = false;
          stoppedVideoId = lastVideoId || vid || '';
          silenceOrKillWebVideos(true);
        }
      };

      window.__safaaAllowWebPlayback = function() {
        webFallbackAllowed = true;
        stoppedVideoId = '';
        restoreWatchPlayerLayout();
        try {
          var videos = document.querySelectorAll('video');
          for (var i = 0; i < videos.length; i++) {
            videos[i].muted = false;
            videos[i].volume = 1;
            attachAndUpdateWebVocalGraph(videos[i]);
            var p = videos[i].play();
            if (p && typeof p.catch === 'function') p.catch(function() {});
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
          var reelHeaders = document.querySelectorAll('reel-player-header-renderer');
          for (var r = 0; r < reelHeaders.length; r++) {
            if (reelHeaders[r].querySelector('ytm-ad-badge-renderer, .ad-badge')) {
              reelHeaders[r].style.display = 'none';
            }
          }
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
        reportVisitorDataIfAvailable();
        var href = window.location.href;
        var route = extractRouteInfo(href);

        if (route && route.videoId) {
          var videoId = route.videoId;
          if (window.__safaaFallbackVideoId && window.__safaaFallbackVideoId === videoId) {
            webFallbackAllowed = true;
            restoreWatchPlayerLayout();
          }
          if (!webFallbackAllowed && !route.isShorts) {
            document.body && document.body.classList.add('safaa-watch-active');
          } else if (route.isShorts) {
            document.body && document.body.classList.remove('safaa-watch-active');
          }
          if (videoId !== lastVideoId || href !== lastNotifiedHref) {
            lastVideoId = videoId;
            lastNotifiedHref = href;
            stoppedVideoId = '';
            webFallbackAllowed = !!(window.__safaaFallbackVideoId && window.__safaaFallbackVideoId === videoId);
            if (!webFallbackAllowed && !route.isShorts) {
              document.body && document.body.classList.add('safaa-watch-active');
            } else {
              restoreWatchPlayerLayout();
            }
            tryReadLiveMoviePlayerResponse();
            if (!webFallbackAllowed && window.AndroidBridge) {
              if (route.isShorts && typeof window.AndroidBridge.onShortsSelected === 'function') {
                window.AndroidBridge.onShortsSelected(videoId);
              } else if (typeof window.AndroidBridge.onVideoSelected === 'function') {
                window.AndroidBridge.onVideoSelected(videoId);
              }
            }
          }
          silenceOrKillWebVideos(false);
        } else {
          webFallbackAllowed = false;
          window.__safaaFallbackVideoId = '';
          restoreWatchPlayerLayout();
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

      // Enforce mute while native ExoPlayer owns playback, or maintain Web Audio vocal isolation in fallback mode
      document.addEventListener('play', function() {
        if (!webFallbackAllowed && lastVideoId) {
          silenceOrKillWebVideos(false);
        } else if (webFallbackAllowed && webVocalIsolationEnabled) {
          applyWebVocalIsolationToVideos();
        }
      }, true);
      document.addEventListener('volumechange', function(e) {
        if (!webFallbackAllowed && lastVideoId && e.target) {
          try { e.target.muted = true; e.target.volume = 0; } catch (err) {}
        }
      }, true);

      // 3. Throttled MutationObserver (250ms debounce) to prevent renderer memory/CPU spikes on YouTube SPA
      var mutationTimer = null;
      var observer = new MutationObserver(function() {
        if (mutationTimer) return;
        mutationTimer = setTimeout(function() {
          mutationTimer = null;
          hidePromotionalDialogs();
          checkSearchOverlayState();
          if (lastVideoId) {
            silenceOrKillWebVideos(false);
          }
        }, 250);
      });
      if (document.documentElement) {
        observer.observe(document.documentElement, { childList: true, subtree: true });
      }

      // 4. Lightweight fallback watcher (1000ms)
      setInterval(function() {
        reportVisitorDataIfAvailable();
        if (window.location.href !== lastNotifiedHref) {
          evaluateRoute();
        }
        checkSearchOverlayState();
        if (lastVideoId) {
          if (sentResponseForVideoId !== lastVideoId) {
            tryReadLiveMoviePlayerResponse();
          }
          if (webFallbackAllowed && webVocalIsolationEnabled) {
            applyWebVocalIsolationToVideos();
          }
          silenceOrKillWebVideos(false);
        }
      }, 1000);

      hidePromotionalDialogs();
      evaluateRoute();
    })();
  """.trimIndent()
}
