import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../shared/pcm-codec";
import type {
  SafaaSettings,
  SuppressionStrength,
  VisualAnalysisResult,
} from "../shared/types";
import {
  areSpleeterModelsReady,
  downloadAndCacheSpleeterModels,
} from "./model-cache";

// Offscreen document ONLY uses chrome.runtime.* + Web APIs + Dedicated Workers (Manifest V3).
const ORT_URL = chrome.runtime.getURL("ort/");

const visionWorker = new Worker(chrome.runtime.getURL("offscreen/vision-worker.js"), {
  type: "module",
});
const spleeterWorker = new Worker(chrome.runtime.getURL("offscreen/spleeter-worker.js"), {
  type: "module",
});

let nextReqId = 1;
const visionPending = new Map<
  number,
  { resolve: (res: VisualAnalysisResult) => void; reject: (err: Error) => void }
>();
const spleeterPending = new Map<
  number,
  {
    resolve: (res: { outL: Float32Array; outR: Float32Array; token: number }) => void;
    reject: (err: Error) => void;
  }
>();
const ensureModelsPending = new Map<number, (ready: boolean) => void>();

let spleeterAiReady = false;
let downloadingModels = false;

visionWorker.onmessage = (event: MessageEvent) => {
  const msg = event.data;
  if (!msg || typeof msg.type !== "string") return;
  if (msg.type === "ANALYZE_DONE" && typeof msg.id === "number") {
    const p = visionPending.get(msg.id);
    if (!p) return;
    visionPending.delete(msg.id);
    if (msg.ok) {
      p.resolve(msg.result as VisualAnalysisResult);
    } else {
      p.reject(new Error(String(msg.error ?? "Vision inference failed")));
    }
  }
};

spleeterWorker.onmessage = (event: MessageEvent) => {
  const msg = event.data;
  if (!msg || typeof msg.type !== "string") return;
  if (msg.type === "INIT_DONE") {
    spleeterAiReady = Boolean(msg.ready);
    pushConfigToWorklet();
    return;
  }
  if (msg.type === "ENSURE_MODELS_DONE" && typeof msg.id === "number") {
    spleeterAiReady = Boolean(msg.ready);
    pushConfigToWorklet();
    const cb = ensureModelsPending.get(msg.id);
    if (cb) {
      ensureModelsPending.delete(msg.id);
      cb(spleeterAiReady);
    }
    return;
  }
  if (msg.type === "STEP_RESULT" && typeof msg.id === "number") {
    const p = spleeterPending.get(msg.id);
    if (!p) return;
    spleeterPending.delete(msg.id);
    if (msg.ok) {
      p.resolve({
        outL: new Float32Array(msg.left as ArrayBuffer),
        outR: new Float32Array(msg.right as ArrayBuffer),
        token: Number(msg.token ?? 0),
      });
    } else {
      p.reject(new Error(String(msg.error ?? "Spleeter inference failed")));
    }
  }
};

visionWorker.postMessage({
  type: "INIT",
  ortUrl: ORT_URL,
  modelUrls: {
    yunet: chrome.runtime.getURL("models/yunet.onnx"),
    genderage: chrome.runtime.getURL("models/genderage.onnx"),
    nudenet: chrome.runtime.getURL("models/nudenet_320n.onnx"),
  },
});

spleeterWorker.postMessage({
  type: "INIT",
  ortUrl: ORT_URL,
});

function ensureWorkerModelsLoaded(): Promise<boolean> {
  return new Promise((resolve) => {
    const id = nextReqId++;
    ensureModelsPending.set(id, resolve);
    spleeterWorker.postMessage({ type: "ENSURE_MODELS", id });
  });
}

// Strict 1-at-a-time priority vision scheduler: video frames ALWAYS preempt thumbnails
type VisionTask = {
  priority: "video" | "thumb";
  run: () => Promise<VisualAnalysisResult>;
  resolve: (res: VisualAnalysisResult) => void;
  reject: (err: Error) => void;
};

const visionQueue: VisionTask[] = [];
let visionWorkerBusy = false;
let videoFrameInFlight = false;

function pumpVisionQueue(): void {
  if (visionWorkerBusy || visionQueue.length === 0) return;
  visionWorkerBusy = true;
  const task = visionQueue.shift()!;
  void task
    .run()
    .then(task.resolve, task.reject)
    .finally(() => {
      visionWorkerBusy = false;
      pumpVisionQueue();
    });
}

function enqueueVisionTask(
  priority: "video" | "thumb",
  run: () => Promise<VisualAnalysisResult>,
): Promise<VisualAnalysisResult> {
  return new Promise((resolve, reject) => {
    const task: VisionTask = { priority, run, resolve, reject };
    if (priority === "video") {
      // Insert ahead of all pending thumbnail tasks
      const firstThumbIdx = visionQueue.findIndex((t) => t.priority === "thumb");
      if (firstThumbIdx >= 0) {
        visionQueue.splice(firstThumbIdx, 0, task);
      } else {
        visionQueue.push(task);
      }
    } else {
      visionQueue.push(task);
    }
    pumpVisionQueue();
  });
}

function sendBitmapToVisionWorker(
  bitmap: ImageBitmap,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
  runNsfw: boolean,
): Promise<VisualAnalysisResult> {
  return new Promise((resolve, reject) => {
    const id = nextReqId++;
    visionPending.set(id, { resolve, reject });
    visionWorker.postMessage(
      {
        type: "ANALYZE_BITMAP",
        id,
        bitmap,
        settings,
        runNsfw,
      },
      [bitmap],
    );
  });
}

const THUMB_CACHE_LIMIT = 500;
const thumbResultCache = new Map<string, VisualAnalysisResult>();

function cacheThumbResult(key: string, value: VisualAnalysisResult): void {
  if (thumbResultCache.size >= THUMB_CACHE_LIMIT) {
    const firstKey = thumbResultCache.keys().next().value;
    if (firstKey !== undefined) {
      thumbResultCache.delete(firstKey);
    }
  }
  thumbResultCache.set(key, value);
}

async function analyzeThumbnailUrl(
  url: string,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
): Promise<VisualAnalysisResult> {
  const cacheKey = `v3|${url}|${settings.visualStrictness}|${settings.nsfwEnabled ? 1 : 0}`;
  const cached = thumbResultCache.get(cacheKey);
  if (cached) return cached;

  const resp = await fetch(url);
  if (!resp.ok) {
    return { shouldBlur: false, fullFrame: false, reason: "فشل الجلب", boxes: [] };
  }
  const blob = await resp.blob();
  const res = await enqueueVisionTask("thumb", async () => {
    const bitmap = await createImageBitmap(blob);
    return sendBitmapToVisionWorker(bitmap, settings, settings.nsfwEnabled);
  });
  cacheThumbResult(cacheKey, res);
  return res;
}

async function analyzeVideoFrame(
  dataUrl: string,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
  runNsfw: boolean,
): Promise<VisualAnalysisResult> {
  const resp = await fetch(dataUrl);
  const blob = await resp.blob();
  return enqueueVisionTask("video", async () => {
    const bitmap = await createImageBitmap(blob);
    return sendBitmapToVisionWorker(bitmap, settings, runNsfw);
  });
}

function processSpleeterStep(
  inL: Float32Array,
  inR: Float32Array,
  strength: SuppressionStrength,
  token: number,
  sampleRate: number,
): Promise<{ outL: Float32Array; outR: Float32Array; token: number }> {
  return new Promise((resolve, reject) => {
    const id = nextReqId++;
    const copyL = new Float32Array(inL);
    const copyR = new Float32Array(inR);
    spleeterPending.set(id, { resolve, reject });
    spleeterWorker.postMessage(
      {
        type: "PROCESS_STEP",
        id,
        left: copyL.buffer,
        right: copyR.buffer,
        strength,
        token,
        sampleRate,
      },
      [copyL.buffer, copyR.buffer],
    );
  });
}

// Optional non-YouTube tabCapture AudioWorklet pipeline
let audioContext: AudioContext | null = null;
let mediaStream: MediaStream | null = null;
let sourceNode: MediaStreamAudioSourceNode | null = null;
let workletNode: AudioWorkletNode | null = null;
let workletStreamToken = 1;
let workletInFlight = 0;
let activeAudioSettings: Pick<SafaaSettings, "audioEnabled" | "audioMode" | "suppressionStrength"> = {
  audioEnabled: true,
  audioMode: "ai_spleeter",
  suppressionStrength: "strong",
};

function pushConfigToWorklet(): void {
  if (!workletNode) return;
  workletNode.port.postMessage({
    type: "CONFIG",
    enabled: activeAudioSettings.audioEnabled,
    mode: "ai_spleeter",
    strength: activeAudioSettings.suppressionStrength,
    aiReady: spleeterAiReady,
  });
}

async function stopAudioCapture(): Promise<void> {
  workletStreamToken++;
  spleeterWorker.postMessage({ type: "RESET" });
  if (workletNode) {
    try {
      workletNode.disconnect();
    } catch {
      // Ignore
    }
    workletNode = null;
  }
  if (sourceNode) {
    try {
      sourceNode.disconnect();
    } catch {
      // Ignore
    }
    sourceNode = null;
  }
  if (mediaStream) {
    for (const track of mediaStream.getTracks()) {
      track.stop();
    }
    mediaStream = null;
  }
  if (audioContext) {
    try {
      await audioContext.close();
    } catch {
      // Ignore
    }
    audioContext = null;
  }
}

async function startAudioCapture(
  streamId: string,
  settings: Pick<SafaaSettings, "audioEnabled" | "audioMode" | "suppressionStrength">,
): Promise<void> {
  await stopAudioCapture();
  activeAudioSettings = { ...settings, audioMode: "ai_spleeter" };
  workletStreamToken++;

  if (!spleeterAiReady) {
    await ensureWorkerModelsLoaded();
  }

  const stream = await navigator.mediaDevices.getUserMedia({
    audio: {
      mandatory: {
        chromeMediaSource: "tab",
        chromeMediaSourceId: streamId,
      },
    } as unknown as MediaTrackConstraints,
    video: false,
  });
  mediaStream = stream;

  const ctx = new AudioContext({ sampleRate: 44100 });
  audioContext = ctx;
  await ctx.audioWorklet.addModule(chrome.runtime.getURL("audio/vocal-worklet.js"));

  sourceNode = ctx.createMediaStreamSource(stream);
  workletNode = new AudioWorkletNode(ctx, "safaa-vocal-processor", {
    numberOfInputs: 1,
    numberOfOutputs: 1,
    outputChannelCount: [2],
  });

  workletNode.port.onmessage = (ev: MessageEvent) => {
    const msg = ev.data;
    if (!msg || typeof msg !== "object") return;
    if (msg.type === "TELEMETRY") {
      void chrome.runtime.sendMessage({
        type: "AUDIO_TELEMETRY",
        level: Number(msg.level ?? 0),
        aiStreaming: Boolean(msg.aiStreaming),
      });
    } else if (msg.type === "AI_CHUNK") {
      if (!spleeterAiReady || workletInFlight >= 2) return;
      workletInFlight++;
      const chunkL = new Float32Array(msg.left as ArrayBuffer);
      const chunkR = new Float32Array(msg.right as ArrayBuffer);
      const reqToken = workletStreamToken;
      void processSpleeterStep(
        chunkL,
        chunkR,
        activeAudioSettings.suppressionStrength,
        reqToken,
        ctx.sampleRate,
      )
        .then((res) => {
          if (!workletNode || res.token !== workletStreamToken) return;
          workletNode.port.postMessage(
            { type: "AI_RESULT", left: res.outL.buffer, right: res.outR.buffer },
            [res.outL.buffer, res.outR.buffer],
          );
        })
        .catch(() => {})
        .finally(() => {
          workletInFlight = Math.max(0, workletInFlight - 1);
        });
    }
  };

  sourceNode.connect(workletNode);
  workletNode.connect(ctx.destination);
  pushConfigToWorklet();
}

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (!message || message.target !== "offscreen") {
    return false;
  }

  (async () => {
    try {
      switch (message.type) {
        case "ANALYZE_THUMBNAIL_URL": {
          const result = await analyzeThumbnailUrl(message.url, message.settings);
          sendResponse({ ok: true, result });
          break;
        }
        case "ANALYZE_VIDEO_FRAME": {
          if (videoFrameInFlight) {
            sendResponse({ ok: true, skipped: true });
            break;
          }
          videoFrameInFlight = true;
          try {
            const result = await analyzeVideoFrame(
              message.dataUrl,
              message.settings,
              Boolean(message.runNsfw),
            );
            sendResponse({ ok: true, result });
          } finally {
            videoFrameInFlight = false;
          }
          break;
        }
        case "START_AUDIO_CAPTURE": {
          await startAudioCapture(message.streamId, message.settings);
          sendResponse({ ok: true, aiReady: spleeterAiReady });
          break;
        }
        case "PROCESS_SPLEETER_CHUNK": {
          const ready = spleeterAiReady || (await ensureWorkerModelsLoaded());
          if (!ready) {
            sendResponse({ ok: false, error: "نماذج العزل الذكي غير جاهزة بعد" });
            break;
          }
          const strength: SuppressionStrength =
            message.strength === "balanced" || message.strength === "max"
              ? message.strength
              : "strong";
          const token = Number(message.token ?? 1);
          const sampleRate = Number(message.sampleRate ?? 44100);
          const { left, right } = decodeStereoInt16Base64(String(message.pcmBase64 ?? ""));
          const res = await processSpleeterStep(left, right, strength, token, sampleRate);
          sendResponse({
            ok: true,
            pcmBase64: encodeStereoInt16Base64(res.outL, res.outR),
            token: res.token,
          });
          break;
        }
        case "UPDATE_AUDIO_SETTINGS": {
          activeAudioSettings = { ...message.settings, audioMode: "ai_spleeter" };
          if (!spleeterAiReady) {
            await ensureWorkerModelsLoaded();
          }
          pushConfigToWorklet();
          sendResponse({ ok: true, aiReady: spleeterAiReady });
          break;
        }
        case "STOP_AUDIO_CAPTURE": {
          await stopAudioCapture();
          sendResponse({ ok: true });
          break;
        }
        case "GET_MODEL_STATUS": {
          const ready = await areSpleeterModelsReady();
          if (ready && !spleeterAiReady) {
            await ensureWorkerModelsLoaded();
          }
          sendResponse({
            ok: true,
            status: downloadingModels ? "downloading" : ready ? "ready" : "not_downloaded",
          });
          break;
        }
        case "RELOAD_SPLEETER_MODELS": {
          const ready = await ensureWorkerModelsLoaded();
          pushConfigToWorklet();
          sendResponse({ ok: ready, status: ready ? "ready" : "not_downloaded" });
          break;
        }
        case "DOWNLOAD_SPLEETER_MODELS": {
          if (downloadingModels) {
            sendResponse({ ok: true, status: "downloading" });
            break;
          }
          downloadingModels = true;
          try {
            await downloadAndCacheSpleeterModels((percent) => {
              void chrome.runtime.sendMessage({
                type: "MODEL_DOWNLOAD_PROGRESS",
                progress: percent,
                status: percent >= 100 ? "ready" : "downloading",
              });
            });
            await ensureWorkerModelsLoaded();
            pushConfigToWorklet();
            sendResponse({ ok: true, status: "ready" });
          } catch (err) {
            const rawMsg = err instanceof Error ? err.message : "";
            const friendly =
              rawMsg.includes("fetch") || rawMsg.includes("Failed")
                ? "تعذّر الاتصال بخادم النماذج — تأكد من الإنترنت ثم أعد المحاولة"
                : rawMsg || "تعذّر تنزيل ملفات العزل";
            void chrome.runtime.sendMessage({
              type: "MODEL_DOWNLOAD_PROGRESS",
              progress: 0,
              status: "error",
              error: friendly,
            });
            sendResponse({ ok: false, error: friendly });
          } finally {
            downloadingModels = false;
          }
          break;
        }
        default:
          sendResponse({ ok: false, error: "Unknown offscreen message" });
      }
    } catch (err) {
      sendResponse({
        ok: false,
        error: err instanceof Error ? err.message : "Offscreen error",
      });
    }
  })();

  return true;
});
