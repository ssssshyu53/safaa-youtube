import { SPLEETER_HOP, SPLEETER_FIRST_FRAMES } from "../audio/spleeter-dsp";
import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../shared/pcm-codec";
import { fetchSponsorSegments, type SponsorSegment } from "../shared/sponsorblock";
import { getSettings, isChannelTrusted } from "../shared/storage";
import {
  DEFAULT_SETTINGS,
  type AudioMode,
  type NormalizedBox,
  type SafaaSettings,
  type SuppressionStrength,
  type VisualAnalysisResult,
} from "../shared/types";

declare global {
  interface Window {
    __safaaExtLoaded?: boolean;
  }
}

class YouTubeAudioEngine {
  private readonly attachedVideos = new WeakSet<HTMLVideoElement>();
  private ctx: AudioContext | null = null;
  private source: MediaElementAudioSourceNode | null = null;
  private activeVideo: HTMLVideoElement | null = null;

  private bypassGain: GainNode | null = null;
  private fastGain: GainNode | null = null;
  private aiGain: GainNode | null = null;

  private hpFilter: BiquadFilterNode | null = null;
  private voicePeak: BiquadFilterNode | null = null;
  private lpFilter: BiquadFilterNode | null = null;
  private analyser: AnalyserNode | null = null;
  private aiProcessor: ScriptProcessorNode | null = null;

  private enabled = true;
  private mode: AudioMode = "fast_dsp";
  private strength: SuppressionStrength = "strong";
  private aiReady = false;

  // Spleeter AI chunk queue
  private readonly windowFrames = SPLEETER_FIRST_FRAMES * SPLEETER_HOP; // 65536
  private readonly overlapFrames = 3072;
  private readonly strideFrames = SPLEETER_FIRST_FRAMES * SPLEETER_HOP - 3072; // 62464
  private readonly inBufL = new Float32Array(this.windowFrames);
  private readonly inBufR = new Float32Array(this.windowFrames);
  private inFilled = 0;
  private outQueueL: Float32Array[] = [];
  private outQueueR: Float32Array[] = [];
  private outOffset = 0;
  private aiInFlight = 0;
  private aiLastOutputMs = 0;
  private telemetryBins = new Uint8Array(64);
  private lastTelemetryMs = 0;

  isAudioEnabled(): boolean {
    return this.enabled;
  }

  setConfig(
    enabled: boolean,
    mode: AudioMode,
    strength: SuppressionStrength,
    aiReady?: boolean,
  ): void {
    const modeChanged = this.mode !== mode;
    this.enabled = enabled;
    this.mode = mode;
    this.strength = strength;
    if (typeof aiReady === "boolean") {
      this.aiReady = aiReady;
    }
    if (modeChanged) {
      this.inFilled = 0;
      this.outQueueL = [];
      this.outQueueR = [];
      this.outOffset = 0;
    }
    this.applyGraphState();
  }

  attachToVideo(video: HTMLVideoElement): void {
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
    }
    this.activeVideo = video;
    if (this.enabled && !video.paused) {
      this.ensureGraph(video);
      this.applyGraphState();
    }
  }

  private ensureGraph(video: HTMLVideoElement): void {
    if (this.ctx && this.activeVideo === video && this.source) {
      if (this.ctx.state === "suspended") {
        void this.ctx.resume();
      }
      return;
    }
    try {
      const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
      const ctx = new AudioCtx({ sampleRate: 44100 });
      const source = ctx.createMediaElementSource(video);

      const bypassGain = ctx.createGain();
      const fastGain = ctx.createGain();
      const aiGain = ctx.createGain();
      const analyser = ctx.createAnalyser();
      analyser.fftSize = 128;

      // Fast Mid-Side vocal extractor: averages L+R with 0.5 weights to cancel stereo instrumentation
      const splitter = ctx.createChannelSplitter(2);
      const midMerger = ctx.createGain();
      midMerger.gain.value = 0.55;
      splitter.connect(midMerger, 0);
      splitter.connect(midMerger, 1);

      const hpFilter = ctx.createBiquadFilter();
      hpFilter.type = "highpass";
      hpFilter.frequency.value = 130;
      hpFilter.Q.value = 0.85;

      const voicePeak = ctx.createBiquadFilter();
      voicePeak.type = "peaking";
      voicePeak.frequency.value = 1950;
      voicePeak.Q.value = 0.85;
      voicePeak.gain.value = 4.5;

      const lpFilter = ctx.createBiquadFilter();
      lpFilter.type = "lowpass";
      lpFilter.frequency.value = 4500;
      lpFilter.Q.value = 0.7;

      const compressor = ctx.createDynamicsCompressor();
      compressor.threshold.value = -24;
      compressor.knee.value = 18;
      compressor.ratio.value = 3.5;

      source.connect(bypassGain);
      bypassGain.connect(ctx.destination);

      source.connect(splitter);
      midMerger.connect(hpFilter);
      hpFilter.connect(voicePeak);
      voicePeak.connect(lpFilter);
      lpFilter.connect(compressor);
      compressor.connect(fastGain);
      fastGain.connect(analyser);
      fastGain.connect(ctx.destination);

      // ScriptProcessor hook for optional AI Spleeter chunks
      const aiProcessor = ctx.createScriptProcessor(4096, 2, 2);
      aiProcessor.onaudioprocess = (ev) => {
        const inL = ev.inputBuffer.getChannelData(0);
        const inR = ev.inputBuffer.numberOfChannels > 1 ? ev.inputBuffer.getChannelData(1) : inL;
        const outL = ev.outputBuffer.getChannelData(0);
        const outR = ev.outputBuffer.getChannelData(1);

        if (!this.enabled || this.mode !== "ai_spleeter" || !this.aiReady) {
          outL.fill(0);
          outR.fill(0);
          return;
        }

        const n = inL.length;
        for (let i = 0; i < n; i++) {
          this.inBufL[this.inFilled] = inL[i];
          this.inBufR[this.inFilled] = inR[i];
          this.inFilled++;
          if (this.inFilled === this.windowFrames) {
            if (this.aiInFlight < 2) {
              this.submitSpleeterChunk(this.inBufL.slice(0), this.inBufR.slice(0));
            }
            this.inBufL.copyWithin(0, this.strideFrames, this.windowFrames);
            this.inBufR.copyWithin(0, this.strideFrames, this.windowFrames);
            this.inFilled = this.overlapFrames;
          }
        }

        let gotAny = false;
        for (let i = 0; i < n; i++) {
          const sample = this.pullAiSample();
          if (sample) {
            outL[i] = sample[0];
            outR[i] = sample[1];
            gotAny = true;
          } else {
            outL[i] = 0;
            outR[i] = 0;
          }
        }
        if (gotAny) {
          this.aiLastOutputMs = performance.now();
          this.applyGraphState();
        }
      };

      source.connect(aiProcessor);
      aiProcessor.connect(aiGain);
      aiGain.connect(analyser);
      aiGain.connect(ctx.destination);

      this.ctx = ctx;
      this.source = source;
      this.activeVideo = video;
      this.bypassGain = bypassGain;
      this.fastGain = fastGain;
      this.aiGain = aiGain;
      this.hpFilter = hpFilter;
      this.voicePeak = voicePeak;
      this.lpFilter = lpFilter;
      this.analyser = analyser;
      this.aiProcessor = aiProcessor;
      this.telemetryBins = new Uint8Array(analyser.frequencyBinCount);
    } catch {
      // Fallback safely if browser blocks attaching twice
    }
  }

  private submitSpleeterChunk(left: Float32Array, right: Float32Array): void {
    this.aiInFlight++;
    const pcmBase64 = encodeStereoInt16Base64(left, right);
    void chrome.runtime
      .sendMessage({
        type: "PROCESS_SPLEETER_CHUNK",
        pcmBase64,
        strength: this.strength,
      })
      .then((res: { ok?: boolean; pcmBase64?: string } | undefined) => {
        if (res?.ok && res.pcmBase64) {
          const decoded = decodeStereoInt16Base64(res.pcmBase64);
          this.outQueueL.push(decoded.left);
          this.outQueueR.push(decoded.right);
        }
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
    const video = this.activeVideo ?? document.querySelector<HTMLVideoElement>("video.html5-main-video");
    if (this.enabled && video && !this.source) {
      this.ensureGraph(video);
    }
    if (!this.ctx || !this.bypassGain || !this.fastGain || !this.aiGain) return;

    if (this.enabled && this.ctx.state === "suspended") {
      void this.ctx.resume();
    }

    if (this.hpFilter && this.voicePeak && this.lpFilter) {
      if (this.strength === "max") {
        this.hpFilter.frequency.value = 155;
        this.voicePeak.gain.value = 5.5;
        this.lpFilter.frequency.value = 3700;
      } else if (this.strength === "strong") {
        this.hpFilter.frequency.value = 130;
        this.voicePeak.gain.value = 4.5;
        this.lpFilter.frequency.value = 4400;
      } else {
        this.hpFilter.frequency.value = 95;
        this.voicePeak.gain.value = 3.0;
        this.lpFilter.frequency.value = 6000;
      }
    }

    const aiStreaming =
      this.enabled &&
      this.mode === "ai_spleeter" &&
      this.aiReady &&
      performance.now() - this.aiLastOutputMs < 1800;

    const t = this.ctx.currentTime;
    this.bypassGain.gain.setTargetAtTime(this.enabled ? 0 : 1, t, 0.03);
    this.fastGain.gain.setTargetAtTime(this.enabled && !aiStreaming ? 1.15 : 0, t, 0.04);
    this.aiGain.gain.setTargetAtTime(aiStreaming ? 1.15 : 0, t, 0.04);
  }

  tickTelemetry(): void {
    const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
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
    const level = Math.min(1, (sum / (this.telemetryBins.length * 140)) * 1.4);
    const aiStreaming = this.mode === "ai_spleeter" && this.aiReady && now - this.aiLastOutputMs < 1800;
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

if (!window.__safaaExtLoaded) {
  window.__safaaExtLoaded = true;

  let settings: SafaaSettings = { ...DEFAULT_SETTINGS };
  const audioEngine = new YouTubeAudioEngine();
  const manualRevealSet = new WeakSet<HTMLImageElement>();
  const scannedUrls = new WeakMap<HTMLImageElement, string>();
  const inFlightThumbUrls = new Set<string>();
  const pendingDomQueue: HTMLImageElement[] = [];
  let rafScheduled = false;

  let activeVideoId = "";
  let sponsorSegments: SponsorSegment[] = [];
  const skippedUuids = new Set<string>();

  const lastThumbResult = new WeakMap<HTMLImageElement, VisualAnalysisResult>();
  let overlayCanvas: HTMLCanvasElement | null = null;
  let frameCanvas: HTMLCanvasElement | null = null;
  let frameInFlight = false;
  let lastFrameCheckMs = 0;
  let consecutiveSafeFrames = 0;
  let lastBoxes: NormalizedBox[] = [];
  let lastFullFrame = false;

  const THUMB_SELECTOR = [
    "ytd-thumbnail img",
    "yt-thumbnail-view-model img",
    "yt-lockup-view-model img.yt-core-image",
    "ytm-shorts-lockup-view-model img",
    "ytd-reel-item-renderer img",
    "a#thumbnail img",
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

  const veilClassForStyle = (style: SafaaSettings["coverStyle"]): string => {
    if (style === "pixelate") return "safaa-ext-veiled-pixelate";
    if (style === "solid") return "safaa-ext-veiled-solid";
    return "safaa-ext-veiled-blur";
  };

  const clearVeilClasses = (img: HTMLImageElement): void => {
    img.classList.remove(
      "safaa-ext-pending",
      "safaa-ext-veiled-blur",
      "safaa-ext-veiled-pixelate",
      "safaa-ext-veiled-solid",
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

  const applyRegionalMasks = (img: HTMLImageElement, boxes: NormalizedBox[]): void => {
    const host = getThumbHost(img);
    if (!host) return;
    if (getComputedStyle(host).position === "static") {
      host.style.position = "relative";
    }
    removeRegionMasks(img);
    const hostRect = host.getBoundingClientRect();
    const imgRect = img.getBoundingClientRect();
    const baseLeft = imgRect.width > 0 ? imgRect.left - hostRect.left : 0;
    const baseTop = imgRect.height > 0 ? imgRect.top - hostRect.top : 0;
    const baseW = imgRect.width > 0 ? imgRect.width : hostRect.width;
    const baseH = imgRect.height > 0 ? imgRect.height : hostRect.height;

    const styleModifier =
      settings.coverStyle === "pixelate"
        ? "safaa-ext-region-mask--pixelate"
        : settings.coverStyle === "solid"
        ? "safaa-ext-region-mask--solid"
        : "safaa-ext-region-mask--blur";

    for (const box of boxes) {
      const mask = document.createElement("div");
      mask.className = `safaa-ext-region-mask ${styleModifier}`;
      mask.setAttribute("aria-hidden", "true");
      mask.style.left = `${baseLeft + box.left * baseW}px`;
      mask.style.top = `${baseTop + box.top * baseH}px`;
      mask.style.width = `${Math.max(16, (box.right - box.left) * baseW)}px`;
      mask.style.height = `${Math.max(16, (box.bottom - box.top) * baseH)}px`;
      host.appendChild(mask);
    }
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
          const res = lastThumbResult.get(img);
          if (res?.fullFrame || !res?.boxes.length) {
            img.classList.add(veilClassForStyle(settings.coverStyle));
          } else {
            applyRegionalMasks(img, res.boxes);
          }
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
      removeRevealButton(img);
      return;
    }
    const channel = getCardChannelName(img);
    if (channel && isChannelTrusted(settings, channel)) {
      clearVeilClasses(img);
      removeRevealButton(img);
      return;
    }
    if (scannedUrls.get(img) === src) return;
    scannedUrls.set(img, src);

    if (inFlightThumbUrls.has(src)) return;
    inFlightThumbUrls.add(src);
    img.classList.add("safaa-ext-pending");

    try {
      const resp = (await chrome.runtime.sendMessage({
        type: "ANALYZE_THUMBNAIL",
        url: src,
      })) as { ok?: boolean; result?: VisualAnalysisResult };

      requestAnimationFrame(() => {
        img.classList.remove("safaa-ext-pending");
        if (!settings.visualShieldEnabled || manualRevealSet.has(img)) {
          clearVeilClasses(img);
          removeRegionMasks(img);
          removeRevealButton(img);
          return;
        }
        if (resp?.ok && resp.result?.shouldBlur) {
          lastThumbResult.set(img, resp.result);
          clearVeilClasses(img);
          if (resp.result.fullFrame || resp.result.boxes.length === 0) {
            removeRegionMasks(img);
            img.classList.add(veilClassForStyle(settings.coverStyle));
          } else {
            applyRegionalMasks(img, resp.result.boxes);
          }
          ensureRevealButton(img, resp.result.reason);
        } else {
          clearVeilClasses(img);
          removeRegionMasks(img);
          removeRevealButton(img);
        }
      });
    } catch {
      requestAnimationFrame(() => img.classList.remove("safaa-ext-pending"));
    } finally {
      inFlightThumbUrls.delete(src);
    }
  };

  const flushThumbnailBatch = (): void => {
    rafScheduled = false;
    const batch = pendingDomQueue.splice(0, 12);
    for (const img of batch) {
      void analyzeThumbnailElement(img);
    }
    if (pendingDomQueue.length > 0) {
      rafScheduled = true;
      requestAnimationFrame(flushThumbnailBatch);
    }
  };

  const enqueueThumbnail = (img: HTMLImageElement): void => {
    if (!settings.visualShieldEnabled) return;
    const src = img.currentSrc || img.src;
    if (!src || !src.startsWith("http") || scannedUrls.get(img) === src) return;
    pendingDomQueue.push(img);
    if (!rafScheduled) {
      rafScheduled = true;
      requestAnimationFrame(flushThumbnailBatch);
    }
  };

  const thumbIntersectionObserver = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting && entry.target instanceof HTMLImageElement) {
          enqueueThumbnail(entry.target);
        }
      }
    },
    { rootMargin: "280px 0px" },
  );

  const observeAllThumbnails = (): void => {
    const imgs = document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR);
    for (const img of imgs) {
      thumbIntersectionObserver.observe(img);
      const r = img.getBoundingClientRect();
      if (r.width > 0 && r.top < window.innerHeight + 280 && r.bottom > -100) {
        enqueueThumbnail(img);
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

  const drawVideoVeilOverlay = (
    canvas: HTMLCanvasElement,
    boxes: NormalizedBox[],
    fullFrame: boolean,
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

    if (!settings.visualShieldEnabled || (boxes.length === 0 && !fullFrame)) return;

    const paintRegion = (x: number, y: number, rw: number, rh: number) => {
      if (settings.coverStyle === "solid") {
        ctx.fillStyle = "rgba(10, 14, 12, 0.96)";
        ctx.fillRect(x, y, rw, rh);
        return;
      }
      if (settings.coverStyle === "pixelate") {
        ctx.fillStyle = "rgba(18, 28, 24, 0.88)";
        ctx.fillRect(x, y, rw, rh);
        const cell = Math.max(12, Math.round(Math.min(rw, rh) / 6));
        for (let py = y; py < y + rh; py += cell) {
          for (let px = x; px < x + rw; px += cell) {
            ctx.fillStyle = ((Math.floor(px / cell) + Math.floor(py / cell)) % 2 === 0)
              ? "rgba(255,255,255,0.08)"
              : "rgba(0,229,163,0.14)";
            ctx.fillRect(px, py, Math.min(cell, x + rw - px), Math.min(cell, y + rh - py));
          }
        }
        return;
      }
      const grad = ctx.createRadialGradient(
        x + rw * 0.5,
        y + rh * 0.5,
        4,
        x + rw * 0.5,
        y + rh * 0.5,
        Math.max(rw, rh) * 0.75,
      );
      grad.addColorStop(0, "rgba(15, 22, 19, 0.96)");
      grad.addColorStop(1, "rgba(15, 22, 19, 0.84)");
      ctx.fillStyle = grad;
      ctx.fillRect(x, y, rw, rh);
    };

    if (fullFrame) {
      paintRegion(0, 0, w, h);
      return;
    }

    for (const box of boxes) {
      const left = Math.max(0, box.left) * w;
      const top = Math.max(0, box.top) * h;
      const right = Math.min(1, box.right) * w;
      const bottom = Math.min(1, box.bottom) * h;
      paintRegion(left, top, Math.max(12, right - left), Math.max(12, bottom - top));
    }
  };

  const sampleActiveVideoFrame = async (force = false): Promise<void> => {
    const player = document.querySelector(".html5-video-player");
    const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
    if (!player || !video) return;

    const canvas = ensureVideoOverlayCanvas(player, video);
    const channel = getCurrentChannelName();
    if (!settings.visualShieldEnabled || (channel && isChannelTrusted(settings, channel))) {
      consecutiveSafeFrames = 0;
      lastBoxes = [];
      lastFullFrame = false;
      drawVideoVeilOverlay(canvas, [], false);
      return;
    }

    if (video.readyState < 2 || video.videoWidth <= 0 || video.videoHeight <= 0) return;

    const now = performance.now();
    if (lastBoxes.length > 0 || lastFullFrame) {
      drawVideoVeilOverlay(canvas, lastBoxes, lastFullFrame);
    }
    if (!force && (frameInFlight || now - lastFrameCheckMs < 220)) return;
    if (video.paused && !force) return;

    frameInFlight = true;
    lastFrameCheckMs = now;
    try {
      if (!frameCanvas) frameCanvas = document.createElement("canvas");
      const targetW = 320;
      const targetH = Math.max(120, Math.round((video.videoHeight / video.videoWidth) * targetW));
      frameCanvas.width = targetW;
      frameCanvas.height = targetH;
      const fCtx = frameCanvas.getContext("2d");
      if (!fCtx) return;
      fCtx.drawImage(video, 0, 0, targetW, targetH);
      const dataUrl = frameCanvas.toDataURL("image/jpeg", 0.65);

      const resp = (await chrome.runtime.sendMessage({
        type: "ANALYZE_VIDEO_FRAME",
        dataUrl,
      })) as { ok?: boolean; result?: VisualAnalysisResult };

      if (resp?.ok && resp.result) {
        if (resp.result.shouldBlur) {
          consecutiveSafeFrames = 0;
          lastBoxes = resp.result.boxes;
          lastFullFrame = resp.result.fullFrame;
          drawVideoVeilOverlay(canvas, lastBoxes, lastFullFrame);
        } else {
          // HaramBlur-style 3-frame hysteresis prevents flicker across cuts and rapid motion
          consecutiveSafeFrames++;
          if (consecutiveSafeFrames >= 3) {
            lastBoxes = [];
            lastFullFrame = false;
            drawVideoVeilOverlay(canvas, [], false);
          }
        }
      }
    } catch {
      // Ignore transient canvas taint or navigation error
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
      audioBtn.setAttribute("aria-label", "تبديل عزل الموسيقى الفوري");
      audioBtn.setAttribute("aria-pressed", String(settings.audioEnabled));
      audioBtn.title = "عزل الموسيقى (صفاء)";
      audioBtn.textContent = settings.audioEnabled ? "بدون موسيقى" : "الصوت الأصلي";
      audioBtn.addEventListener("click", async () => {
        const res = (await chrome.runtime.sendMessage({
          type: "SETTINGS_CHANGED",
          patch: { audioEnabled: !settings.audioEnabled },
        })) as { settings?: SafaaSettings };
        if (res?.settings) {
          settings = res.settings;
          audioEngine.setConfig(settings.audioEnabled, settings.audioMode, settings.suppressionStrength);
          audioBtn.setAttribute("aria-pressed", String(settings.audioEnabled));
          audioBtn.textContent = settings.audioEnabled ? "بدون موسيقى" : "الصوت الأصلي";
          showToast(settings.audioEnabled ? "عزل الموسيقى: مفعّل" : "تم التبديل إلى الصوت الأصلي");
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
    sponsorSegments = [];
    skippedUuids.clear();
    if (!settings.sponsorBlockEnabled) return;
    sponsorSegments = await fetchSponsorSegments(videoId, settings.sponsorCategories);
  };

  const handlePlaybackTick = (): void => {
    const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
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
      if (overlayCanvas) {
        drawVideoVeilOverlay(overlayCanvas, [], false);
      }
    }
  };

  const bindNavigationAndObservers = (): void => {
    const mutationObserver = new MutationObserver(() => {
      observeAllThumbnails();
      injectPlayerButtons();
      const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
      if (video) audioEngine.attachToVideo(video);
    });
    mutationObserver.observe(document.body, { childList: true, subtree: true });

    // Capture image loads so lazy-loaded YouTube thumbnails are always screened once src populates
    document.addEventListener(
      "load",
      (ev) => {
        const target = ev.target;
        if (target instanceof HTMLImageElement && target.matches(THUMB_SELECTOR)) {
          enqueueThumbnail(target);
        }
      },
      true,
    );

    document.addEventListener("yt-navigate-finish", () => {
      const vid = extractVideoIdFromUrl(location.href);
      void refreshSponsorBlockForVideo(vid);
      observeAllThumbnails();
      injectPlayerButtons();
      void sampleActiveVideoFrame(true);
    });

    document.addEventListener(
      "seeked",
      (ev) => {
        if (ev.target instanceof HTMLVideoElement && ev.target.classList.contains("html5-main-video")) {
          void sampleActiveVideoFrame(true);
        }
      },
      true,
    );

    window.setInterval(() => {
      handlePlaybackTick();
      audioEngine.tickTelemetry();
      void sampleActiveVideoFrame(false);
    }, 220);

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
        (msg.mode as AudioMode) ?? settings.audioMode,
        (msg.strength as SuppressionStrength) ?? settings.suppressionStrength,
        typeof msg.aiReady === "boolean" ? msg.aiReady : undefined,
      );
      settings = { ...settings, audioEnabled: Boolean(msg.enabled) };
      applyGlobalAttributes();
      sendResponse({ ok: true });
      return true;
    }

    if (msg.type === "SETTINGS_UPDATED") {
      settings = msg.settings as SafaaSettings;
      audioEngine.setConfig(settings.audioEnabled, settings.audioMode, settings.suppressionStrength);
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
    audioEngine.setConfig(
      settings.audioEnabled,
      settings.audioMode,
      settings.suppressionStrength,
      modelRes?.status === "ready",
    );
    applyGlobalAttributes();
    observeAllThumbnails();
    injectPlayerButtons();
    const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
    if (video) audioEngine.attachToVideo(video);
    const vid = extractVideoIdFromUrl(location.href);
    if (vid) {
      void refreshSponsorBlockForVideo(vid);
    }
    bindNavigationAndObservers();
  };

  void initContentScript();
}
