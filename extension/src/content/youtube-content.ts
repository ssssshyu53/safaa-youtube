import { fetchSponsorSegments, type SponsorSegment } from "../shared/sponsorblock";
import { getSettings, isChannelTrusted } from "../shared/storage";
import { DEFAULT_SETTINGS, type NormalizedBox, type SafaaSettings, type VisualAnalysisResult } from "../shared/types";

let settings: SafaaSettings = { ...DEFAULT_SETTINGS };
let manualRevealSet = new WeakSet<HTMLImageElement>();
const scannedUrls = new WeakMap<HTMLImageElement, string>();
const inFlightThumbUrls = new Set<string>();
let pendingDomQueue: HTMLImageElement[] = [];
let rafScheduled = false;

let activeVideoId = "";
let sponsorSegments: SponsorSegment[] = [];
const skippedUuids = new Set<string>();

let overlayCanvas: HTMLCanvasElement | null = null;
let frameCanvas: HTMLCanvasElement | null = null;
let frameInFlight = false;
let lastFrameCheckMs = 0;
let lastHoldUntilMs = 0;
let lastBoxes: NormalizedBox[] = [];
let lastFullFrame = false;

const THUMB_SELECTOR =
  "ytd-thumbnail img, yt-thumbnail-view-model img, ytm-shorts-lockup-view-model img, a#thumbnail img";

function extractVideoIdFromUrl(urlStr: string): string {
  try {
    const u = new URL(urlStr);
    if (u.pathname.startsWith("/shorts/")) {
      return u.pathname.split("/")[2] ?? "";
    }
    if (u.pathname.startsWith("/watch")) {
      return u.searchParams.get("v") ?? "";
    }
  } catch {
    // Ignore
  }
  return "";
}

function getCurrentChannelName(): string {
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
}

function getCardChannelName(img: HTMLImageElement): string {
  const card = img.closest(
    "ytd-rich-item-renderer, ytd-video-renderer, ytd-compact-video-renderer, ytd-grid-video-renderer, yt-lockup-view-model",
  );
  if (!card) return getCurrentChannelName();
  const chEl = card.querySelector<HTMLElement>(
    "ytd-channel-name a, ytd-channel-name yt-formatted-string, .yt-content-metadata-view-model-wiz__metadata-text",
  );
  return chEl?.innerText?.trim() ?? "";
}

function veilClassForStyle(style: SafaaSettings["coverStyle"]): string {
  if (style === "pixelate") return "safaa-ext-veiled-pixelate";
  if (style === "solid") return "safaa-ext-veiled-solid";
  return "safaa-ext-veiled-blur";
}

function clearVeilClasses(img: HTMLImageElement): void {
  img.classList.remove(
    "safaa-ext-pending",
    "safaa-ext-veiled-blur",
    "safaa-ext-veiled-pixelate",
    "safaa-ext-veiled-solid",
  );
}

function ensureRevealButton(img: HTMLImageElement, reason: string): void {
  const host = img.closest("ytd-thumbnail, yt-thumbnail-view-model, a#thumbnail") as HTMLElement | null;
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
        btn!.textContent = "حجب";
      }
    });
    host.appendChild(btn);
  }
}

function removeRevealButton(img: HTMLImageElement): void {
  const host = img.closest("ytd-thumbnail, yt-thumbnail-view-model, a#thumbnail") as HTMLElement | null;
  host?.querySelector(".safaa-ext-reveal-btn")?.remove();
}

function showToast(text: string, undoAction?: () => void): void {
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
  window.setTimeout(() => {
    toast.remove();
  }, 4200);
}

async function analyzeThumbnailElement(img: HTMLImageElement): Promise<void> {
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

  const prevUrl = scannedUrls.get(img);
  if (prevUrl === src) return;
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
        removeRevealButton(img);
        return;
      }
      if (resp?.ok && resp.result?.shouldBlur) {
        clearVeilClasses(img);
        img.classList.add(veilClassForStyle(settings.coverStyle));
        ensureRevealButton(img, resp.result.reason);
      } else {
        clearVeilClasses(img);
        removeRevealButton(img);
      }
    });
  } catch {
    requestAnimationFrame(() => img.classList.remove("safaa-ext-pending"));
  } finally {
    inFlightThumbUrls.delete(src);
  }
}

function flushThumbnailBatch(): void {
  rafScheduled = false;
  const batch = pendingDomQueue.splice(0, 12);
  for (const img of batch) {
    void analyzeThumbnailElement(img);
  }
  if (pendingDomQueue.length > 0) {
    rafScheduled = true;
    requestAnimationFrame(flushThumbnailBatch);
  }
}

function enqueueThumbnail(img: HTMLImageElement): void {
  if (!settings.visualShieldEnabled) return;
  const src = img.currentSrc || img.src;
  if (!src || scannedUrls.get(img) === src) return;
  pendingDomQueue.push(img);
  if (!rafScheduled) {
    rafScheduled = true;
    requestAnimationFrame(flushThumbnailBatch);
  }
}

const thumbIntersectionObserver = new IntersectionObserver(
  (entries) => {
    for (const entry of entries) {
      if (entry.isIntersecting && entry.target instanceof HTMLImageElement) {
        enqueueThumbnail(entry.target);
      }
    }
  },
  { rootMargin: "240px 0px" },
);

function observeAllThumbnails(): void {
  const imgs = document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR);
  for (const img of imgs) {
    thumbIntersectionObserver.observe(img);
  }
}

function ensureVideoOverlayCanvas(playerEl: Element): HTMLCanvasElement {
  if (overlayCanvas && overlayCanvas.isConnected && overlayCanvas.parentElement === playerEl) {
    return overlayCanvas;
  }
  const c = document.createElement("canvas");
  c.className = "safaa-ext-video-canvas";
  c.setAttribute("aria-hidden", "true");
  playerEl.appendChild(c);
  overlayCanvas = c;
  return c;
}

function drawVideoVeilOverlay(
  canvas: HTMLCanvasElement,
  boxes: NormalizedBox[],
  fullFrame: boolean,
): void {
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

  if (!settings.visualShieldEnabled || (boxes.length === 0 && !fullFrame)) {
    return;
  }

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
            : "rgba(0,229,163,0.12)";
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
    grad.addColorStop(1, "rgba(15, 22, 19, 0.82)");
    ctx.fillStyle = grad;
    ctx.fillRect(x, y, rw, rh);
  };

  if (fullFrame) {
    paintRegion(0, 0, w, h);
    return;
  }

  for (const box of boxes) {
    const padX = (box.right - box.left) * 0.14;
    const padY = (box.bottom - box.top) * 0.14;
    const left = Math.max(0, box.left - padX) * w;
    const top = Math.max(0, box.top - padY) * h;
    const right = Math.min(1, box.right + padX) * w;
    const bottom = Math.min(1, box.bottom + padY) * h;
    paintRegion(left, top, Math.max(8, right - left), Math.max(8, bottom - top));
  }
}

async function sampleActiveVideoFrame(force = false): Promise<void> {
  const player = document.querySelector(".html5-video-player");
  const video = document.querySelector<HTMLVideoElement>("video.html5-main-video");
  if (!player || !video) return;

  const canvas = ensureVideoOverlayCanvas(player);
  const channel = getCurrentChannelName();
  if (!settings.visualShieldEnabled || (channel && isChannelTrusted(settings, channel))) {
    drawVideoVeilOverlay(canvas, [], false);
    return;
  }

  if (video.readyState < 2 || video.videoWidth <= 0 || video.videoHeight <= 0) return;

  const now = performance.now();
  if (now < lastHoldUntilMs) {
    drawVideoVeilOverlay(canvas, lastBoxes, lastFullFrame);
  }
  if (!force && (frameInFlight || now - lastFrameCheckMs < 330)) return;
  if (video.paused && !force) return;

  frameInFlight = true;
  lastFrameCheckMs = now;
  try {
    if (!frameCanvas) {
      frameCanvas = document.createElement("canvas");
    }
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
        lastBoxes = resp.result.boxes;
        lastFullFrame = resp.result.fullFrame;
        lastHoldUntilMs = performance.now() + 650;
        drawVideoVeilOverlay(canvas, lastBoxes, lastFullFrame);
      } else if (performance.now() >= lastHoldUntilMs) {
        lastBoxes = [];
        lastFullFrame = false;
        drawVideoVeilOverlay(canvas, [], false);
      }
    }
  } catch {
    // Ignore transient navigation interruption
  } finally {
    frameInFlight = false;
  }
}

function injectPlayerButton(): void {
  const controls = document.querySelector(".ytp-right-controls");
  if (!controls || controls.querySelector(".safaa-ext-player-btn")) return;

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
      btn.setAttribute("aria-pressed", String(settings.visualShieldEnabled));
      showToast(settings.visualShieldEnabled ? "صفاء البصري: مفعّل" : "صفاء البصري: متوقف");
    }
  });

  controls.prepend(btn);
}

async function refreshSponsorBlockForVideo(videoId: string): Promise<void> {
  if (!videoId || videoId === activeVideoId) return;
  activeVideoId = videoId;
  sponsorSegments = [];
  skippedUuids.clear();
  if (!settings.sponsorBlockEnabled) return;
  sponsorSegments = await fetchSponsorSegments(videoId, settings.sponsorCategories);
}

function handlePlaybackTick(): void {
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
}

function applyGlobalAttributes(): void {
  document.documentElement.setAttribute("data-safaa-adblock", settings.adBlockEnabled ? "on" : "off");
  const playerBtn = document.querySelector<HTMLButtonElement>(".safaa-ext-player-btn");
  if (playerBtn) {
    playerBtn.setAttribute("aria-pressed", String(settings.visualShieldEnabled));
  }
  if (!settings.visualShieldEnabled) {
    for (const img of document.querySelectorAll<HTMLImageElement>(THUMB_SELECTOR)) {
      clearVeilClasses(img);
      removeRevealButton(img);
    }
    if (overlayCanvas) {
      drawVideoVeilOverlay(overlayCanvas, [], false);
    }
  }
}

function bindNavigationAndObservers(): void {
  const mutationObserver = new MutationObserver(() => {
    observeAllThumbnails();
    injectPlayerButton();
  });
  mutationObserver.observe(document.body, { childList: true, subtree: true });

  document.addEventListener("yt-navigate-finish", () => {
    const vid = extractVideoIdFromUrl(location.href);
    void refreshSponsorBlockForVideo(vid);
    observeAllThumbnails();
    injectPlayerButton();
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
    void sampleActiveVideoFrame(false);
  }, 340);
}

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg || typeof msg.type !== "string") return false;

  if (msg.type === "SETTINGS_UPDATED") {
    settings = msg.settings as SafaaSettings;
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
    });
    return true;
  }

  return false;
});

async function initContentScript(): Promise<void> {
  settings = await getSettings();
  applyGlobalAttributes();
  observeAllThumbnails();
  injectPlayerButton();
  const vid = extractVideoIdFromUrl(location.href);
  if (vid) {
    void refreshSponsorBlockForVideo(vid);
  }
  bindNavigationAndObservers();
}

void initContentScript();
