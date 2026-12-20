import { SPLEETER_STEP_SAMPLES } from "../audio/spleeter-dsp";
import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../shared/pcm-codec";
import { fetchSponsorSegments, type SponsorSegment } from "../shared/sponsorblock";
import { getSettings, isChannelTrusted } from "../shared/storage";
import {
  DEFAULT_SETTINGS,
  type CoverStyle,
  type NormalizedBox,
  type SafaaSettings,
  type SuppressionStrength,
  type VisualAnalysisResult,
} from "../shared/types";
import { computeFrameLumaDiff } from "../vision/yunet-decoder";

declare global {
  interface Window {
    __safaaExtLoaded?: boolean;
  }
}

class YouTubeAudioEngine {
  private readonly attachedVideos = new WeakSet<HTMLVideoElement>();
  private readonly sourceMap = new WeakMap<HTMLVideoElement, MediaElementAudioSourceNode>();
  private ctx: AudioContext | null = null;
  private activeSource: MediaElementAudioSourceNode | null = null;
  private activeVideo: HTMLVideoElement | null = null;
  private gestureBound = false;

  private bypassGain: GainNode | null = null;
  private aiGain: GainNode | null = null;
  private analyser: AnalyserNode | null = null;
  private aiProcessor: ScriptProcessorNode | null = null;

  private enabled = true;
  private strength: SuppressionStrength = "strong";
  private aiReady = false;
  private streamToken = 1;
  private autoDownloadTriggered = false;

  // Spleeter 32-frame rolling step buffers (32,768 samples = ~0.743s)
  private readonly stepSamples = SPLEETER_STEP_SAMPLES;
  private readonly inBufL = new Float32Array(this.stepSamples);
  private readonly inBufR = new Float32Array(this.stepSamples);
  private inFilled = 0;
  private outQueueL: Float32Array[] = [];
  private outQueueR: Float32Array[] = [];
  private outOffset = 0;
  private aiInFlight = 0;
  private aiLastOutputMs = 0;
  private lastSampleL = 0;
  private lastSampleR = 0;
  private telemetryBins = new Uint8Array(64);
  private lastTelemetryMs = 0;

  isAudioEnabled(): boolean {
    return this.enabled;
  }

  isAiReady(): boolean {
    return this.aiReady;
  }

  private bindGestureUnlock(): void {
    if (this.gestureBound) return;
    this.gestureBound = true;
    const unlock = () => {
      if (this.ctx && this.ctx.state === "suspended") {
        void this.ctx.resume().then(() => {
          this.applyGraphState();
        });
      } else if (this.enabled && this.activeVideo && !this.activeVideo.paused && !this.ctx) {
        this.ensureGraph(this.activeVideo);
        this.applyGraphState();
      }
    };
    document.addEventListener("pointerdown", unlock, { capture: true, passive: true });
    document.addEventListener("keydown", unlock, { capture: true, passive: true });
    document.addEventListener("click", unlock, { capture: true, passive: true });
  }

  flushStream(): void {
    this.streamToken++;
    this.inFilled = 0;
    this.outQueueL = [];
    this.outQueueR = [];
    this.outOffset = 0;
    this.aiLastOutputMs = 0;
    this.lastSampleL = 0;
    this.lastSampleR = 0;
    this.applyGraphState();
  }

  onModelsReady(): void {
    this.aiReady = true;
    this.autoDownloadTriggered = false;
    this.flushStream();
  }

  setConfig(
    enabled: boolean,
    strength: SuppressionStrength,
    aiReady?: boolean,
  ): void {
    const enabledChanged = this.enabled !== enabled;
    const readyChanged = typeof aiReady === "boolean" && this.aiReady !== aiReady;
    this.enabled = enabled;
    this.strength = strength;
    if (typeof aiReady === "boolean") {
      this.aiReady = aiReady;
    }
    if (enabledChanged || readyChanged) {
      this.flushStream();
    } else {
      this.applyGraphState();
    }
  }

  requestAutoDownloadIfNeeded(notifyToast: (text: string) => void): void {
    if (!this.enabled || this.aiReady || this.autoDownloadTriggered) return;
    this.autoDownloadTriggered = true;
    notifyToast("جاري تجهيز ملفات عزل الموسيقى الذكي...");
    void chrome.runtime.sendMessage({ type: "ENSURE_SPLEETER_DOWNLOAD" }).catch(() => {
      this.autoDownloadTriggered = false;
    });
  }

  attachToVideo(video: HTMLVideoElement): void {
    this.bindGestureUnlock();
    if (!this.attachedVideos.has(video)) {
      this.attachedVideos.add(video);
      video.addEventListener("play", () => {
        if (this.enabled) {
          this.ensureGraph(video);
          if (this.ctx?.state === "suspended") {
            void this.ctx.resume();
          }
          this.applyGraphState();
        }
      });
      video.addEventListener("seeked", () => {
        this.flushStream();
      });
    }
    if (this.activeVideo !== video) {
      this.switchActiveSource(video);
      this.activeVideo = video;
      this.flushStream();
    }
    if (this.enabled && !video.paused) {
      this.ensureGraph(video);
      this.applyGraphState();
    }
  }

  private switchActiveSource(video: HTMLVideoElement): void {
    if (!this.ctx || !this.bypassGain || !this.aiProcessor) return;
    if (this.activeSource) {
      try {
        this.activeSource.disconnect();
      } catch {
        // Ignore disconnect error
      }
      this.activeSource = null;
    }
    const existing = this.sourceMap.get(video);
    if (existing) {
      existing.connect(this.bypassGain);
      existing.connect(this.aiProcessor);
      this.activeSource = existing;
    }
  }

  private ensureGraph(video: HTMLVideoElement): void {
    if (this.ctx && this.activeVideo === video && this.activeSource) {
      if (this.ctx.state === "suspended") {
        void this.ctx.resume();
      }
      return;
    }
    try {
      if (!this.ctx) {
        const AudioCtx =
          window.AudioContext ||
          (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
        const ctx = new AudioCtx({ sampleRate: 44100 });
        const bypassGain = ctx.createGain();
        const aiGain = ctx.createGain();
        const analyser = ctx.createAnalyser();
        analyser.fftSize = 128;

        bypassGain.connect(analyser);
        bypassGain.connect(ctx.destination);

        // ScriptProcessor collecting 32-frame steps for real Spleeter neural separation
        const aiProcessor = ctx.createScriptProcessor(4096, 2, 2);
        aiProcessor.onaudioprocess = (ev) => {
          const inL = ev.inputBuffer.getChannelData(0);
          const inR = ev.inputBuffer.numberOfChannels > 1 ? ev.inputBuffer.getChannelData(1) : inL;
          const outL = ev.outputBuffer.getChannelData(0);
          const outR = ev.outputBuffer.getChannelData(1);

          if (!this.enabled || !this.aiReady) {
            outL.fill(0);
            outR.fill(0);
            return;
          }

          const n = inL.length;
          for (let i = 0; i < n; i++) {
            this.inBufL[this.inFilled] = inL[i];
            this.inBufR[this.inFilled] = inR[i];
            this.inFilled++;
            if (this.inFilled === this.stepSamples) {
              if (this.aiInFlight < 2) {
                this.submitSpleeterStep(
                  this.inBufL.slice(0),
                  this.inBufR.slice(0),
                  this.streamToken,
                  ctx.sampleRate,
                );
              }
              this.inFilled = 0;
            }
          }

          let gotAny = false;
          for (let i = 0; i < n; i++) {
            const sample = this.pullAiSample();
            if (sample) {
              this.lastSampleL = sample[0];
              this.lastSampleR = sample[1];
              outL[i] = sample[0];
              outR[i] = sample[1];
              gotAny = true;
            } else {
              // Smooth decay hold on brief underrun to avoid hard click/pop
              this.lastSampleL *= 0.992;
              this.lastSampleR *= 0.992;
              outL[i] = this.lastSampleL;
              outR[i] = this.lastSampleR;
            }
          }
          if (gotAny) {
            this.aiLastOutputMs = performance.now();
            this.applyGraphState();
          }
        };

        aiProcessor.connect(aiGain);
        aiGain.connect(analyser);
        aiGain.connect(ctx.destination);

        this.ctx = ctx;
        this.bypassGain = bypassGain;
        this.aiGain = aiGain;
        this.analyser = analyser;
        this.aiProcessor = aiProcessor;
        this.telemetryBins = new Uint8Array(analyser.frequencyBinCount);
      }

      if (this.ctx.state === "suspended") {
        void this.ctx.resume();
      }
      // Attach source node safely per <video> element without ever muting paused autoplay
      let source = this.sourceMap.get(video);
      if (!source && this.ctx.state !== "closed") {
        source = this.ctx.createMediaElementSource(video);
        this.sourceMap.set(video, source);
      }
      if (source && source !== this.activeSource && this.bypassGain && this.aiProcessor) {
        if (this.activeSource) {
          try {
            this.activeSource.disconnect();
          } catch {
            // Ignore
          }
        }
        source.connect(this.bypassGain);
        source.connect(this.aiProcessor);
        this.activeSource = source;
        this.activeVideo = video;
      }
    } catch {
      // Safely ignore if Web Audio graph already attached in restricted frame
    }
  }

  private submitSpleeterStep(
    left: Float32Array,
    right: Float32Array,
    token: number,
    sampleRate: number,
  ): void {
    this.aiInFlight++;
    const pcmBase64 = encodeStereoInt16Base64(left, right);
    void chrome.runtime
      .sendMessage({
        type: "PROCESS_SPLEETER_CHUNK",
        pcmBase64,
        strength: this.strength,
        token,
        sampleRate,
      })
      .then((res: { ok?: boolean; pcmBase64?: string; token?: number } | undefined) => {
        if (!res?.ok || !res.pcmBase64) return;
        if (typeof res.token === "number" && res.token !== this.streamToken) return;
        const decoded = decodeStereoInt16Base64(res.pcmBase64);
        this.outQueueL.push(decoded.left);
        this.outQueueR.push(decoded.right);
      })
      .catch(() => {})
      .finally(() => {
        this.aiInFlight = Math.max(0, this.aiInFlight - 1);
      });
  }

  private pullAiSample(): [number, number] | null {
    while (this.outQueueL.length > 0) {
      const headL = this.outQueueL[0];
      const headR = this.outQueueR[0];
      if (this.outOffset < headL.length) {
        const l = headL[this.outOffset];
        const r = headR[this.outOffset];
        this.outOffset++;
        return [l, r];
      }
      this.outQueueL.shift();
      this.outQueueR.shift();
      this.outOffset = 0;
    }
    return null;
  }

  private applyGraphState(): void {
    const video = this.activeVideo ?? getActiveYouTubeVideo();
    if (this.enabled && video && !this.activeSource) {
      this.ensureGraph(video);
    }
    if (!this.ctx || !this.bypassGain || !this.aiGain) return;

    if (this.enabled && this.ctx.state === "suspended") {
      void this.ctx.resume();
    }

    const aiStreaming =
      this.enabled &&
      this.aiReady &&
      performance.now() - this.aiLastOutputMs < 2000;

    const t = this.ctx.currentTime;
    if (!this.enabled || !this.aiReady) {
      // Untouched original audio when off or waiting for model initialization
      this.bypassGain.gain.setTargetAtTime(1.0, t, 0.03);
      this.aiGain.gain.setTargetAtTime(0.0, t, 0.03);
    } else if (aiStreaming) {
      // Pure Spleeter separated vocals
      this.bypassGain.gain.setTargetAtTime(0.0, t, 0.04);
      this.aiGain.gain.setTargetAtTime(1.05, t, 0.04);
    } else {
      // Gentle clean attenuation during initial 0.74s Spleeter buffer warm-up
      this.bypassGain.gain.setTargetAtTime(0.22, t, 0.03);
      this.aiGain.gain.setTargetAtTime(0.0, t, 0.03);
    }
  }

  tickTelemetry(): void {
    const video = getActiveYouTubeVideo();
    if (video) {
      this.attachToVideo(video);
    }
    const now = performance.now();
    if (now - this.lastTelemetryMs < 350) return;
    this.lastTelemetryMs = now;

    if (!this.enabled || !video || video.paused || !this.analyser) {
      if (!this.enabled) {
        void chrome.runtime
          .sendMessage({
            type: "PAGE_AUDIO_TELEMETRY",
            active: false,
            level: 0,
            aiStreaming: false,
          })
          .catch(() => {});
      }
      return;
    }

    this.analyser.getByteFrequencyData(this.telemetryBins);
    let sum = 0;
    for (let i = 0; i < this.telemetryBins.length; i++) {
      sum += this.telemetryBins[i];
    }
    const level = Math.min(1, (sum / (this.telemetryBins.length * 120)) * 1.6);
    const aiStreaming = this.aiReady && now - this.aiLastOutputMs < 2000;
    void chrome.runtime
      .sendMessage({
        type: "PAGE_AUDIO_TELEMETRY",
        active: true,
        level,
        aiStreaming,
      })
      .catch(() => {});
  }
}

function getActiveYouTubeVideo(): HTMLVideoElement | null {
  const isShorts = location.pathname.startsWith("/shorts/");
  if (isShorts) {
    const activeShort = document.querySelector<HTMLVideoElement>(
      "ytd-reel-video-renderer[is-active] video.html5-main-video, #shorts-player video.html5-main-video",
    );
    if (activeShort && activeShort.videoWidth > 0) return activeShort;
  } else {
    const mainWatch = document.querySelector<HTMLVideoElement>("#movie_player video.html5-main-video");
    if (mainWatch && mainWatch.videoWidth > 0) return mainWatch;
  }

  const candidates = Array.from(document.querySelectorAll<HTMLVideoElement>("video"));
  let best: HTMLVideoElement | null = null;
  let bestScore = -1;
  for (const v of candidates) {
    if (v.closest("ytd-video-preview")) continue;
    const rect = v.getBoundingClientRect();
    const area = Math.max(0, rect.width) * Math.max(0, rect.height);
    if (area < 1000) continue;
    let score = area;
    if (!v.paused) score += 10_000_000;
    if (v.videoWidth > 0) score += 1_000_000;
    if (v.classList.contains("html5-main-video")) score += 500_000;
    if (score > bestScore) {
      bestScore = score;
      best = v;
    }
  }
  return best;
}

if (!window.__safaaExtLoaded) {
  window.__safaaExtLoaded = true;

  let settings: SafaaSettings = { ...DEFAULT_SETTINGS };
  const audioEngine = new YouTubeAudioEngine();
  const manualRevealSet = new WeakSet<HTMLImageElement>();
  const scannedUrls = new WeakMap<HTMLImageElement, string>();
  const queuedImgs = new WeakSet<HTMLImageElement>();
  const pendingThumbQueue: HTMLImageElement[] = [];
  let thumbPumpRunning = false;

  let activeVideoId = "";
  let sponsorSegments: SponsorSegment[] = [];
  const skippedUuids = new Set<string>();

  const lastThumbResult = new WeakMap<HTMLImageElement, VisualAnalysisResult>();
  const observedVideos = new WeakSet<HTMLVideoElement>();
  let overlayCanvas: HTMLCanvasElement | null = null;
  let frameCanvas: HTMLCanvasElement | null = null;
  let diffCanvas: HTMLCanvasElement | null = null;
  let prevDiffRgba: Uint8ClampedArray | null = null;
  let frameInFlight = false;
  let lastFrameCheckMs = 0;
  let lastOnnxRunMs = 0;
  let lastNsfwMs = 0;
  let consecutiveSafeFrames = 0;
  let lastBoxes: NormalizedBox[] = [];
  let lastShouldBlur = false;
  let lastFullFrame = false;
  let videoRevealOverride = false;

  const THUMB_SELECTOR = [
    "ytd-thumbnail img",
    "yt-thumbnail-view-model img",
    "yt-lockup-view-model img.yt-core-image",
    "ytm-shorts-lockup-view-model img",
    "ytd-reel-item-renderer img",
    "a#thumbnail img",
    ".ytp-videowall-still-image",
    ".ytp-ce-covering-image",
    "ytd-backstage-image-renderer img",
    "#avatar img",
    "yt-avatar-shape img",
  ].join(", ");

  const extractVideoIdFromUrl = (urlStr: string): string => {
    try {
      const u = new URL(urlStr);
      if (u.pathname.startsWith("/shorts/")) return u.pathname.split("/")[2] ?? "";
      if (u.pathname.startsWith("/watch")) return u.searchParams.get("v") ?? "";
    } catch {
      // Ignore
    }
    return "";
  };

  const getCurrentChannelName = (): string => {
    const selectors = [
      "ytd-watch-metadata #channel-name a",
      "ytd-video-owner-renderer #channel-name a",
      "ytd-channel-name#channel-name yt-formatted-string a",
      "ytd-c4-tabbed-header-renderer #channel-name yt-formatted-string",
      "#owner #channel-name a",
    ];
    for (const sel of selectors) {
      const el = document.querySelector<HTMLElement>(sel);
      const txt = el?.innerText?.trim();
      if (txt) return txt;
    }
    return "";
  };

  const getCardChannelName = (img: HTMLImageElement): string => {
    const card = img.closest(
      "ytd-rich-item-renderer, ytd-video-renderer, ytd-compact-video-renderer, ytd-grid-video-renderer, yt-lockup-view-model",
    );
    if (!card) return getCurrentChannelName();
    const chEl = card.querySelector<HTMLElement>(
      "ytd-channel-name a, ytd-channel-name yt-formatted-string, .yt-content-metadata-view-model-wiz__metadata-text",
    );
    return chEl?.innerText?.trim() ?? "";
  };

  const veilClassForStyle = (style: CoverStyle): string => {
    if (style === "pixelate") return "safaa-ext-veiled-pixelate";
    if (style === "solid") return "safaa-ext-veiled-solid";
    return "safaa-ext-veiled-blur";
  };

  const videoVeilClassForStyle = (style: CoverStyle): string => {
    if (style === "pixelate") return "safaa-ext-video-pixelate";
    if (style === "solid") return "safaa-ext-video-solid";
    return "safaa-ext-video-blur";
  };

  const clearVeilClasses = (img: HTMLImageElement): void => {
    img.classList.remove(
      "safaa-ext-pending",
      "safaa-ext-veiled-blur",
      "safaa-ext-veiled-pixelate",
      "safaa-ext-veiled-solid",
    );
  };

  const clearVideoBlurClasses = (video: HTMLVideoElement | null): void => {
    if (!video) return;
    video.classList.remove(
      "safaa-ext-video-blur",
      "safaa-ext-video-pixelate",
      "safaa-ext-video-solid",
    );
  };

  const getThumbHost = (img: HTMLImageElement): HTMLElement | null => {
    return (
      (img.closest("ytd-thumbnail, yt-thumbnail-view-model, a#thumbnail") as HTMLElement | null) ??
      img.parentElement
    );
  };

  const removeRegionMasks = (img: HTMLImageElement): void => {
    const host = getThumbHost(img);
    host?.querySelectorAll(".safaa-ext-region-mask").forEach((el) => el.remove());
  };

  const ensureRevealButton = (img: HTMLImageElement, reason: string): void => {
    const host = getThumbHost(img);
    if (!host) return;
    let btn = host.querySelector<HTMLButtonElement>(".safaa-ext-reveal-btn");
    if (!btn) {
      btn = document.createElement("button");
      btn.type = "button";
      btn.className = "safaa-ext-reveal-btn";
      btn.setAttribute("aria-label", `محجوب (${reason}) — اضغط لإظهار أو إخفاء الصورة`);
      btn.textContent = "محجوب · عرض";
      btn.addEventListener("click", (ev) => {
        ev.preventDefault();
        ev.stopPropagation();
        const revealed = manualRevealSet.has(img);
        if (revealed) {
          manualRevealSet.delete(img);
          img.classList.add(veilClassForStyle(settings.coverStyle));
          btn!.textContent = "محجوب · عرض";
        } else {
          manualRevealSet.add(img);
          clearVeilClasses(img);
          removeRegionMasks(img);
          btn!.textContent = "حجب";
        }
      });
      host.appendChild(btn);
    }
  };

  const removeRevealButton = (img: HTMLImageElement): void => {
    const host = getThumbHost(img);
    host?.querySelector(".safaa-ext-reveal-btn")?.remove();
  };

  const showToast = (text: string, undoAction?: () => void): void => {
    document.querySelector(".safaa-ext-toast")?.remove();
    const toast = document.createElement("div");
    toast.className = "safaa-ext-toast";
    toast.setAttribute("role", "status");
    toast.setAttribute("aria-live", "polite");

    const label = document.createElement("span");
    label.textContent = text;
    toast.appendChild(label);

    if (undoAction) {
      const undoBtn = document.createElement("button");
      undoBtn.type = "button";
      undoBtn.className = "safaa-ext-toast-undo";
      undoBtn.textContent = "تراجع";
      undoBtn.addEventListener("click", () => {
        undoAction();
        toast.remove();
      });
      toast.appendChild(undoBtn);
    }

    document.body.appendChild(toast);
    window.setTimeout(() => toast.remove(), 4200);
  };

  const analyzeThumbnailElement = async (img: HTMLImageElement): Promise<void> => {
    const src = img.currentSrc || img.src;
    if (!src || !src.startsWith("http")) {
      clearVeilClasses(img);
      return;
    }
    if (!settings.visualShieldEnabled || manualRevealSet.has(img)) {
      clearVeilClasses(img);
      removeRegionMasks(img);
      removeRevealButton(img);
      return;
    }
    const channel = getCardChannelName(img);
    if (channel && isChannelTrusted(settings, channel)) {
      clearVeilClasses(img);
      removeRegionMasks(img);
      removeRevealButton(img);
      return;
    }
    if (scannedUrls.get(img) === src) return;
    const rect = img.getBoundingClientRect();
    const isAvatar = Boolean(img.closest("#avatar, yt-avatar-shape"));
    if (isAvatar && rect.width > 0 && rect.width < 34 && rect.height < 34) return;

    scannedUrls.set(img, src);
    // Soft pending veil prevents women in thumbnails from flashing uncovered before scan completes
    if (!isAvatar && !img.classList.contains("safaa-ext-veiled-blur") && !img.classList.contains("safaa-ext-veiled-pixelate") && !img.classList.contains("safaa-ext-veiled-solid")) {
      img.classList.add("safaa-ext-pending");
    }
    const failOpenTimer = window.setTimeout(() => {
      img.classList.remove("safaa-ext-pending");
    }, 2500);

    try {
      const resp = (await chrome.runtime.sendMessage({
        type: "ANALYZE_THUMBNAIL",
        url: src,
      })) as { ok?: boolean; result?: VisualAnalysisResult };

      window.clearTimeout(failOpenTimer);
      requestAnimationFrame(() => {
        if (!settings.visualShieldEnabled || manualRevealSet.has(img)) {
          clearVeilClasses(img);
          removeRegionMasks(img);
          removeRevealButton(img);
          return;
        }
        if (resp?.ok && resp.result?.shouldBlur) {
          lastThumbResult.set(img, resp.result);
          clearVeilClasses(img);
          removeRegionMasks(img);
          // Always apply direct GPU CSS veil to thumbnail <img> so 4:3 -> 16:9 crop never drifts
          img.classList.add(veilClassForStyle(settings.coverStyle));
          ensureRevealButton(img, resp.result.reason);
        } else {
          lastThumbResult.delete(img);
          clearVeilClasses(img);
          removeRegionMasks(img);
          removeRevealButton(img);
        }
      });
    } catch {
      window.clearTimeout(failOpenTimer);
      img.classList.remove("safaa-ext-pending");
    }
  };

  // Strict 1-at-a-time sequential thumbnail queue so UI and video never lag
  const pumpThumbnailQueue = async (): Promise<void> => {
    if (thumbPumpRunning) return;
    thumbPumpRunning = true;
    try {
      while (pendingThumbQueue.length > 0) {
        const img = pendingThumbQueue.shift()!;
        queuedImgs.delete(img);
        if (!img.isConnected) continue;
        await analyzeThumbnailElement(img);
      }
    } finally {
      thumbPumpRunning = false;
    }
  };

  const enqueueThumbnail = (img: HTMLImageElement, prioritize = false): void => {
    if (!settings.visualShieldEnabled) return;
    const src = img.currentSrc || img.src;
    if (!src || !src.startsWith("http") || scannedUrls.get(img) === src) return;
    if (queuedImgs.has(img)) return;
    queuedImgs.add(img);
    if (prioritize) {
      pendingThumbQueue.unshift(img);
    } else {
      pendingThumbQueue.push(img);
    }
    void pumpThumbnailQueue();
  };

  const thumbIntersectionObserver = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting && entry.target instanceof HTMLImageElement) {
          enqueueThumbnail(entry.target, true);
        }
      }
    },
    { rootMargin: "240px 0px" },
  );

  const observeAllThumbnails = (): void => {
    const imgs = document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR);
    for (const img of imgs) {
      thumbIntersectionObserver.observe(img);
      const r = img.getBoundingClientRect();
      if (r.width > 0 && r.top < window.innerHeight + 240 && r.bottom > -80) {
        enqueueThumbnail(img, true);
      }
    }
  };

  const calculateFittedVideoRect = (
    playerEl: Element,
    video: HTMLVideoElement,
  ): { left: number; top: number; width: number; height: number } => {
    const playerRect = playerEl.getBoundingClientRect();
    const vidRect = video.getBoundingClientRect();
    const boxW = Math.max(2, vidRect.width || playerRect.width);
    const boxH = Math.max(2, vidRect.height || playerRect.height);
    const aspect =
      video.videoWidth > 0 && video.videoHeight > 0 ? video.videoWidth / video.videoHeight : boxW / boxH;

    let fittedW = boxW;
    let fittedH = boxW / aspect;
    if (fittedH > boxH) {
      fittedH = boxH;
      fittedW = boxH * aspect;
    }
    const left = vidRect.left - playerRect.left + (boxW - fittedW) * 0.5;
    const top = vidRect.top - playerRect.top + (boxH - fittedH) * 0.5;
    return {
      left: Math.round(left),
      top: Math.round(top),
      width: Math.max(2, Math.round(fittedW)),
      height: Math.max(2, Math.round(fittedH)),
    };
  };

  const ensureVideoOverlayCanvas = (playerEl: Element, video: HTMLVideoElement): HTMLCanvasElement => {
    let c = overlayCanvas;
    if (!c || !c.isConnected || c.parentElement !== playerEl) {
      c = document.createElement("canvas");
      c.className = "safaa-ext-video-canvas";
      c.setAttribute("aria-hidden", "true");
      playerEl.appendChild(c);
      overlayCanvas = c;
    }
    const rect = calculateFittedVideoRect(playerEl, video);
    c.style.left = `${rect.left}px`;
    c.style.top = `${rect.top}px`;
    c.style.width = `${rect.width}px`;
    c.style.height = `${rect.height}px`;
    if (c.width !== rect.width || c.height !== rect.height) {
      c.width = rect.width;
      c.height = rect.height;
    }
    return c;
  };

  const ensureVideoBadge = (playerEl: Element): HTMLButtonElement => {
    let badge = playerEl.querySelector<HTMLButtonElement>(".safaa-ext-video-badge");
    if (!badge) {
      badge = document.createElement("button");
      badge.type = "button";
      badge.className = "safaa-ext-video-badge";
      badge.setAttribute("aria-label", "صفاء البصري يحجب المشهد — اضغط للإظهار أو الإخفاء مؤقتاً");
      badge.addEventListener("click", (ev) => {
        ev.preventDefault();
        ev.stopPropagation();
        videoRevealOverride = !videoRevealOverride;
        renderVideoShieldState();
      });
      playerEl.appendChild(badge);
    }
    return badge;
  };

  const removeVideoBadge = (playerEl: Element | null): void => {
    playerEl?.querySelector(".safaa-ext-video-badge")?.remove();
  };

  let mosaicCanvas: HTMLCanvasElement | null = null;

  const drawRegionalOverlay = (
    canvas: HTMLCanvasElement,
    boxes: NormalizedBox[],
    fullFrame: boolean,
    video?: HTMLVideoElement | null,
  ): void => {
    const rect = canvas.getBoundingClientRect();
    const w = Math.max(2, Math.round(rect.width));
    const h = Math.max(2, Math.round(rect.height));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
    }
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    ctx.clearRect(0, 0, w, h);

    if (!settings.visualShieldEnabled || videoRevealOverride || (!fullFrame && boxes.length === 0)) {
      return;
    }

    const paintRegion = (x: number, y: number, rw: number, rh: number) => {
      const rx = Math.max(0, Math.round(x));
      const ry = Math.max(0, Math.round(y));
      const rWidth = Math.max(12, Math.min(w - rx, Math.round(rw)));
      const rHeight = Math.max(12, Math.min(h - ry, Math.round(rh)));
      if (rWidth <= 0 || rHeight <= 0) return;

      if (settings.coverStyle === "solid") {
        ctx.fillStyle = "rgba(10, 14, 12, 0.96)";
        ctx.fillRect(rx, ry, rWidth, rHeight);
        return;
      }

      // True video-pixel mosaic pixelation / frosted blur (Safaa HaramBlur look!)
      if (video && video.readyState >= 2 && video.videoWidth > 0 && video.videoHeight > 0) {
        try {
          if (!mosaicCanvas) mosaicCanvas = document.createElement("canvas");
          const block = settings.coverStyle === "pixelate" ? 12 : 10;
          const cols = Math.max(4, Math.min(20, Math.round(rWidth / block)));
          const rows = Math.max(4, Math.min(20, Math.round(rHeight / block)));
          mosaicCanvas.width = cols;
          mosaicCanvas.height = rows;
          const mCtx = mosaicCanvas.getContext("2d");
          if (mCtx) {
            const sx = (rx / w) * video.videoWidth;
            const sy = (ry / h) * video.videoHeight;
            const sw = (rWidth / w) * video.videoWidth;
            const sh = (rHeight / h) * video.videoHeight;
            mCtx.imageSmoothingEnabled = true;
            mCtx.drawImage(video, sx, sy, sw, sh, 0, 0, cols, rows);

            ctx.save();
            ctx.beginPath();
            ctx.roundRect(rx, ry, rWidth, rHeight, 10);
            ctx.clip();
            ctx.imageSmoothingEnabled = settings.coverStyle !== "pixelate";
            ctx.drawImage(mosaicCanvas, 0, 0, cols, rows, rx, ry, rWidth, rHeight);
            if (settings.coverStyle !== "pixelate") {
              ctx.fillStyle = "rgba(15, 22, 19, 0.32)";
              ctx.fillRect(rx, ry, rWidth, rHeight);
            }
            ctx.restore();
            return;
          }
        } catch {
          // Fall through cleanly if frame canvas is tainted
        }
      }

      ctx.fillStyle = "rgba(18, 28, 24, 0.92)";
      ctx.fillRect(rx, ry, rWidth, rHeight);
      const cell = Math.max(12, Math.round(Math.min(rWidth, rHeight) / 6));
      for (let py = ry; py < ry + rHeight; py += cell) {
        for (let px = rx; px < rx + rWidth; px += cell) {
          ctx.fillStyle =
            (Math.floor(px / cell) + Math.floor(py / cell)) % 2 === 0
              ? "rgba(255,255,255,0.08)"
              : "rgba(0,229,163,0.14)";
          ctx.fillRect(px, py, Math.min(cell, rx + rWidth - px), Math.min(cell, ry + rHeight - py));
        }
      }
    };

    if (fullFrame) {
      paintRegion(0, 0, w, h);
      return;
    }

    for (const box of boxes) {
      paintRegion(box.left * w, box.top * h, (box.right - box.left) * w, (box.bottom - box.top) * h);
    }
  };

  const renderVideoShieldState = (): void => {
    const video = getActiveYouTubeVideo();
    const player = video?.closest(".html5-video-player") ?? document.querySelector(".html5-video-player");
    if (!player || !video) return;

    const channel = getCurrentChannelName();
    const trusted = Boolean(channel && isChannelTrusted(settings, channel));
    if (!settings.visualShieldEnabled || trusted) {
      clearVideoBlurClasses(video);
      removeVideoBadge(player);
      if (overlayCanvas) drawRegionalOverlay(overlayCanvas, [], false, video);
      return;
    }

    if (!lastShouldBlur) {
      clearVideoBlurClasses(video);
      removeVideoBadge(player);
      if (overlayCanvas) drawRegionalOverlay(overlayCanvas, [], false, video);
      return;
    }

    const badge = ensureVideoBadge(player);
    badge.textContent = videoRevealOverride ? "إعادة الحجب" : "صفاء البصري · محجوب (عرض)";

    if (videoRevealOverride) {
      clearVideoBlurClasses(video);
      if (overlayCanvas) drawRegionalOverlay(overlayCanvas, [], false, video);
      return;
    }

    if (settings.videoCoverMode === "full" || lastFullFrame) {
      if (overlayCanvas) drawRegionalOverlay(overlayCanvas, [], false, video);
      clearVideoBlurClasses(video);
      video.classList.add(videoVeilClassForStyle(settings.coverStyle));
    } else {
      clearVideoBlurClasses(video);
      const canvas = ensureVideoOverlayCanvas(player, video);
      drawRegionalOverlay(canvas, lastBoxes, false, video);
    }
  };

  const attachVideoEvents = (video: HTMLVideoElement): void => {
    if (observedVideos.has(video)) return;
    observedVideos.add(video);
    video.addEventListener("loadeddata", () => {
      prevDiffRgba = null;
      videoRevealOverride = false;
      void sampleActiveVideoFrame(true);
    });
    video.addEventListener("seeked", () => {
      prevDiffRgba = null;
      void sampleActiveVideoFrame(true);
    });
  };

  const sampleActiveVideoFrame = async (force = false): Promise<void> => {
    const video = getActiveYouTubeVideo();
    const player = video?.closest(".html5-video-player") ?? document.querySelector(".html5-video-player");
    if (!player || !video) return;

    attachVideoEvents(video);

    const channel = getCurrentChannelName();
    if (!settings.visualShieldEnabled || (channel && isChannelTrusted(settings, channel))) {
      consecutiveSafeFrames = 0;
      lastBoxes = [];
      lastShouldBlur = false;
      lastFullFrame = false;
      renderVideoShieldState();
      return;
    }

    if (video.readyState < 2 || video.videoWidth <= 0 || video.videoHeight <= 0) return;

    renderVideoShieldState();
    const now = performance.now();
    if (!force && (frameInFlight || now - lastFrameCheckMs < 180)) return;
    if (video.paused && !force) return;

    lastFrameCheckMs = now;

    // Ultra-fast 32x18 frame-diff gate skips static/talking-head frames with zero ONNX overhead
    if (!diffCanvas) {
      diffCanvas = document.createElement("canvas");
      diffCanvas.width = 32;
      diffCanvas.height = 18;
    }
    const dCtx = diffCanvas.getContext("2d", { willReadFrequently: true });
    let frameDiff = 255;
    let currDiffCopy: Uint8ClampedArray | null = null;
    if (dCtx) {
      dCtx.drawImage(video, 0, 0, 32, 18);
      const currRgba = dCtx.getImageData(0, 0, 32, 18).data;
      frameDiff = computeFrameLumaDiff(prevDiffRgba, currRgba);
      currDiffCopy = new Uint8ClampedArray(currRgba);
    }

    if (!force && !lastShouldBlur && frameDiff < 4.5 && now - lastOnnxRunMs < 1500) {
      return;
    }

    frameInFlight = true;
    lastOnnxRunMs = now;
    const runNsfw = true;
    lastNsfwMs = now;

    const reqTime = video.currentTime;
    const reqVid = activeVideoId;

    try {
      if (!frameCanvas) frameCanvas = document.createElement("canvas");
      const targetW = 480;
      const targetH = Math.max(180, Math.round((video.videoHeight / video.videoWidth) * targetW));
      frameCanvas.width = targetW;
      frameCanvas.height = targetH;
      const fCtx = frameCanvas.getContext("2d");
      if (!fCtx) return;
      fCtx.drawImage(video, 0, 0, targetW, targetH);
      const dataUrl = frameCanvas.toDataURL("image/jpeg", 0.78);

      const resp = (await chrome.runtime.sendMessage({
        type: "ANALYZE_VIDEO_FRAME",
        dataUrl,
        runNsfw,
      })) as { ok?: boolean; skipped?: boolean; result?: VisualAnalysisResult };

      if (!resp?.ok || resp.skipped || !resp.result) return;
      if (activeVideoId !== reqVid || Math.abs(video.currentTime - reqTime) > 0.75) {
        return; // Discard stale frame after seek/navigation
      }
      if (currDiffCopy) {
        prevDiffRgba = currDiffCopy;
      }

      if (resp.result.shouldBlur) {
        consecutiveSafeFrames = 0;
        lastShouldBlur = true;
        lastBoxes = resp.result.boxes;
        lastFullFrame = resp.result.fullFrame;
        renderVideoShieldState();
      } else {
        consecutiveSafeFrames++;
        if (consecutiveSafeFrames >= 2) {
          lastShouldBlur = false;
          lastBoxes = [];
          lastFullFrame = false;
          renderVideoShieldState();
        }
      }
    } catch {
      // Ignore transient navigation or canvas taint
    } finally {
      frameInFlight = false;
    }
  };

  const injectPlayerButtons = (): void => {
    const controls = document.querySelector(".ytp-right-controls");
    if (!controls) return;

    if (!controls.querySelector(".safaa-ext-audio-btn")) {
      const audioBtn = document.createElement("button");
      audioBtn.type = "button";
      audioBtn.className = "ytp-button safaa-ext-audio-btn";
      audioBtn.setAttribute("aria-label", "تبديل عزل الموسيقى الذكي");
      audioBtn.setAttribute("aria-pressed", String(settings.audioEnabled));
      audioBtn.title = "عزل الموسيقى الذكي (صفاء)";
      audioBtn.textContent = settings.audioEnabled ? "بدون موسيقى" : "الصوت الأصلي";
      audioBtn.addEventListener("click", async () => {
        const res = (await chrome.runtime.sendMessage({
          type: "SETTINGS_CHANGED",
          patch: { audioEnabled: !settings.audioEnabled },
        })) as { settings?: SafaaSettings };
        if (res?.settings) {
          settings = res.settings;
          audioEngine.setConfig(settings.audioEnabled, settings.suppressionStrength);
          if (settings.audioEnabled) {
            audioEngine.requestAutoDownloadIfNeeded(showToast);
          }
          audioBtn.setAttribute("aria-pressed", String(settings.audioEnabled));
          audioBtn.textContent = settings.audioEnabled ? "بدون موسيقى" : "الصوت الأصلي";
          showToast(
            settings.audioEnabled
              ? audioEngine.isAiReady()
                ? "عزل الموسيقى الذكي: مفعّل"
                : "جاري تجهيز عزل الموسيقى الذكي..."
              : "تم التبديل إلى الصوت الأصلي",
          );
        }
      });
      controls.prepend(audioBtn);
    }

    if (!controls.querySelector(".safaa-ext-player-btn")) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "ytp-button safaa-ext-player-btn";
      btn.setAttribute("aria-label", "تبديل صفاء البصري لهذا الفيديو");
      btn.setAttribute("aria-pressed", String(settings.visualShieldEnabled));
      btn.title = "صفاء البصري";

      const icon = document.createElement("img");
      icon.src = chrome.runtime.getURL("icons/icon-48.png");
      icon.alt = "صفاء";
      btn.appendChild(icon);

      btn.addEventListener("click", async () => {
        const updated = (await chrome.runtime.sendMessage({
          type: "SETTINGS_CHANGED",
          patch: { visualShieldEnabled: !settings.visualShieldEnabled },
        })) as { settings?: SafaaSettings };
        if (updated?.settings) {
          settings = updated.settings;
          applyGlobalAttributes();
          showToast(settings.visualShieldEnabled ? "صفاء البصري: مفعّل" : "صفاء البصري: متوقف");
        }
      });
      controls.prepend(btn);
    }
  };

  const refreshSponsorBlockForVideo = async (videoId: string): Promise<void> => {
    if (!videoId || videoId === activeVideoId) return;
    activeVideoId = videoId;
    videoRevealOverride = false;
    prevDiffRgba = null;
    lastShouldBlur = false;
    lastBoxes = [];
    lastFullFrame = false;
    renderVideoShieldState();
    sponsorSegments = [];
    skippedUuids.clear();
    if (!settings.sponsorBlockEnabled) return;
    sponsorSegments = await fetchSponsorSegments(videoId, settings.sponsorCategories);
  };

  const handlePlaybackTick = (): void => {
    const video = getActiveYouTubeVideo();
    if (!video) return;

    if (settings.adBlockEnabled) {
      const skipBtn = document.querySelector<HTMLButtonElement>(
        ".ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern",
      );
      if (skipBtn) {
        skipBtn.click();
        void chrome.runtime.sendMessage({ type: "INCREMENT_STAT", delta: { adsSkipped: 1 } });
      }
    }

    if (settings.sponsorBlockEnabled && sponsorSegments.length > 0 && !video.paused) {
      const t = video.currentTime;
      for (const seg of sponsorSegments) {
        if (skippedUuids.has(seg.uuid)) continue;
        if (t >= seg.startSec && t < seg.endSec - 0.5) {
          skippedUuids.add(seg.uuid);
          const undoPos = Math.max(0, t);
          video.currentTime = seg.endSec;
          void chrome.runtime.sendMessage({ type: "INCREMENT_STAT", delta: { sponsorsSkipped: 1 } });
          showToast(`تم تخطي ${seg.categoryLabel}`, () => {
            video.currentTime = undoPos;
          });
          break;
        }
      }
    }
  };

  const applyGlobalAttributes = (): void => {
    document.documentElement.setAttribute("data-safaa-adblock", settings.adBlockEnabled ? "on" : "off");
    const playerBtn = document.querySelector<HTMLButtonElement>(".safaa-ext-player-btn");
    if (playerBtn) {
      playerBtn.setAttribute("aria-pressed", String(settings.visualShieldEnabled));
    }
    const audioBtn = document.querySelector<HTMLButtonElement>(".safaa-ext-audio-btn");
    if (audioBtn) {
      audioBtn.setAttribute("aria-pressed", String(settings.audioEnabled));
      audioBtn.textContent = settings.audioEnabled ? "بدون موسيقى" : "الصوت الأصلي";
    }
    if (!settings.visualShieldEnabled) {
      for (const img of document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR)) {
        clearVeilClasses(img);
        removeRegionMasks(img);
        removeRevealButton(img);
      }
    } else {
      // Immediately update cover style on already-veiled thumbnails when user switches style
      for (const img of document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR)) {
        if (manualRevealSet.has(img)) continue;
        const prev = lastThumbResult.get(img);
        if (prev?.shouldBlur) {
          clearVeilClasses(img);
          img.classList.add(veilClassForStyle(settings.coverStyle));
        }
      }
    }
    renderVideoShieldState();
  };

  const bindNavigationAndObservers = (): void => {
    const mutationObserver = new MutationObserver(() => {
      observeAllThumbnails();
      injectPlayerButtons();
      const video = getActiveYouTubeVideo();
      if (video) audioEngine.attachToVideo(video);
    });
    mutationObserver.observe(document.body, { childList: true, subtree: true });

    document.addEventListener(
      "load",
      (ev) => {
        const target = ev.target;
        if (target instanceof HTMLImageElement && target.matches(THUMB_SELECTOR)) {
          enqueueThumbnail(target, true);
        }
      },
      true,
    );

    document.addEventListener("yt-navigate-finish", () => {
      const vid = extractVideoIdFromUrl(location.href);
      void refreshSponsorBlockForVideo(vid);
      audioEngine.flushStream();
      observeAllThumbnails();
      injectPlayerButtons();
      void sampleActiveVideoFrame(true);
    });

    window.setInterval(() => {
      handlePlaybackTick();
      audioEngine.tickTelemetry();
      void sampleActiveVideoFrame(false);
    }, 180);

    window.setInterval(() => {
      observeAllThumbnails();
      injectPlayerButtons();
    }, 1500);
  };

  chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
    if (!msg || typeof msg.type !== "string") return false;

    if (msg.type === "PING_SAFAA") {
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "SET_PAGE_AUDIO") {
      audioEngine.setConfig(
        Boolean(msg.enabled),
        (msg.strength as SuppressionStrength) ?? settings.suppressionStrength,
        typeof msg.aiReady === "boolean" ? msg.aiReady : undefined,
      );
      settings = { ...settings, audioEnabled: Boolean(msg.enabled) };
      if (settings.audioEnabled) {
        audioEngine.requestAutoDownloadIfNeeded(showToast);
      }
      applyGlobalAttributes();
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "SPLEETER_MODELS_READY") {
      audioEngine.onModelsReady();
      if (settings.audioEnabled) {
        showToast("تم تفعيل عزل الموسيقى الذكي بنجاح");
      }
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "SETTINGS_UPDATED") {
      settings = msg.settings as SafaaSettings;
      audioEngine.setConfig(settings.audioEnabled, settings.suppressionStrength);
      if (settings.audioEnabled) {
        audioEngine.requestAutoDownloadIfNeeded(showToast);
      }
      applyGlobalAttributes();
      observeAllThumbnails();
      void sampleActiveVideoFrame(true);
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "SHOW_TOAST") {
      showToast(String(msg.text ?? ""));
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "GET_PAGE_CHANNEL") {
      sendResponse({
        channelName: getCurrentChannelName(),
        videoId: extractVideoIdFromUrl(location.href),
        audioActive: audioEngine.isAudioEnabled(),
      });
      return true;
    }

    return false;
  });

  const initContentScript = async (): Promise<void> => {
    settings = await getSettings();
    const modelRes = (await chrome.runtime.sendMessage({ type: "GET_MODEL_STATUS" }).catch(() => null)) as {
      status?: string;
    } | null;
    const aiReady = modelRes?.status === "ready";
    audioEngine.setConfig(settings.audioEnabled, settings.suppressionStrength, aiReady);
    if (settings.audioEnabled && !aiReady) {
      audioEngine.requestAutoDownloadIfNeeded(showToast);
    }
    applyGlobalAttributes();
    observeAllThumbnails();
    injectPlayerButtons();
    const video = getActiveYouTubeVideo();
    if (video) audioEngine.attachToVideo(video);
    const vid = extractVideoIdFromUrl(location.href);
    if (vid) {
      void refreshSponsorBlockForVideo(vid);
    }
    bindNavigationAndObservers();
  };

  void initContentScript();
}
