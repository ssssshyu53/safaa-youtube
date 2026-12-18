import * as ort from "onnxruntime-web";
import {
  buildPeriodicHannWindow,
  computeSeparationMask,
  fftInPlace,
  SPLEETER_BINS,
  SPLEETER_FFT,
  SPLEETER_FIRST_FRAMES,
  SPLEETER_HOP,
  strengthToExponent,
} from "../audio/spleeter-dsp";
import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../shared/pcm-codec";
import type { NormalizedBox, SafaaSettings, VisualAnalysisResult } from "../shared/types";
import {
  decodeYoloV8Output,
  extractExplicitNsfwBoxes,
  GENDERAGE_INPUT_SIZE,
  NUDENET_INPUT_SIZE,
  softmaxFemaleProbability,
} from "../vision/nudenet-decoder";
import {
  decodeYuNetOutputs,
  evaluateSmartVisualShield,
  filterValidFaces,
  type VerifiedFaceGender,
  YUNET_DEFAULT_SCORE,
  YUNET_SIDE,
  YUNET_STRIDES,
} from "../vision/yunet-decoder";
import {
  areSpleeterModelsReady,
  downloadAndCacheSpleeterModels,
  loadCachedSpleeterModels,
} from "./model-cache";

// Offscreen document ONLY uses chrome.runtime.* + Web APIs (Manifest V3 Rule #14).
ort.env.wasm.wasmPaths = chrome.runtime.getURL("ort/");
ort.env.wasm.numThreads = 1;
ort.env.wasm.simd = true;

let yuNetSession: ort.InferenceSession | null = null;
let nudeNetSession: ort.InferenceSession | null = null;
let genderAgeSession: ort.InferenceSession | null = null;
let visionInitPromise: Promise<void> | null = null;

let vocalsSession: ort.InferenceSession | null = null;
let accompanimentSession: ort.InferenceSession | null = null;
let spleeterInitPromise: Promise<boolean> | null = null;

const THUMB_CACHE_LIMIT = 500;
const thumbResultCache = new Map<string, VisualAnalysisResult>();

let audioContext: AudioContext | null = null;
let mediaStream: MediaStream | null = null;
let sourceNode: MediaStreamAudioSourceNode | null = null;
let workletNode: AudioWorkletNode | null = null;
let activeAudioSettings: Pick<SafaaSettings, "audioEnabled" | "audioMode" | "suppressionStrength"> = {
  audioEnabled: true,
  audioMode: "fast_dsp",
  suppressionStrength: "strong",
};
let downloadingModels = false;

const hannWindow = buildPeriodicHannWindow(SPLEETER_FFT);

async function ensureVisionSessions(): Promise<void> {
  if (yuNetSession && nudeNetSession && genderAgeSession) return;
  if (visionInitPromise) return visionInitPromise;
  visionInitPromise = (async () => {
    try {
      const opts: ort.InferenceSession.SessionOptions = {
        executionProviders: ["wasm"],
        graphOptimizationLevel: "all",
      };
      const [ynBytes, nnBytes, gaBytes] = await Promise.all([
        fetch(chrome.runtime.getURL("models/yunet.onnx")).then((r) => r.arrayBuffer()),
        fetch(chrome.runtime.getURL("models/nudenet_320n.onnx")).then((r) => r.arrayBuffer()),
        fetch(chrome.runtime.getURL("models/genderage.onnx")).then((r) => r.arrayBuffer()),
      ]);
      [yuNetSession, nudeNetSession, genderAgeSession] = await Promise.all([
        ort.InferenceSession.create(ynBytes, opts),
        ort.InferenceSession.create(nnBytes, opts),
        ort.InferenceSession.create(gaBytes, opts),
      ]);
    } catch (err) {
      visionInitPromise = null;
      throw err;
    }
  })();
  return visionInitPromise;
}

async function ensureSpleeterSessions(): Promise<boolean> {
  if (vocalsSession && accompanimentSession) return true;
  if (spleeterInitPromise) return spleeterInitPromise;
  spleeterInitPromise = (async () => {
    try {
      const models = await loadCachedSpleeterModels();
      if (!models) return false;
      const opts: ort.InferenceSession.SessionOptions = {
        executionProviders: ["wasm"],
        graphOptimizationLevel: "all",
      };
      vocalsSession = await ort.InferenceSession.create(models.vocals, opts);
      accompanimentSession = await ort.InferenceSession.create(models.accompaniment, opts);
      return true;
    } catch {
      return false;
    } finally {
      spleeterInitPromise = null;
    }
  })();
  return spleeterInitPromise;
}

function cacheThumbResult(key: string, value: VisualAnalysisResult): void {
  if (thumbResultCache.size >= THUMB_CACHE_LIMIT) {
    const firstKey = thumbResultCache.keys().next().value;
    if (firstKey !== undefined) {
      thumbResultCache.delete(firstKey);
    }
  }
  thumbResultCache.set(key, value);
}

async function analyzeImageBitmap(
  bitmap: ImageBitmap,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
): Promise<VisualAnalysisResult> {
  await ensureVisionSessions();
  if (!yuNetSession || !nudeNetSession || !genderAgeSession) {
    return { shouldBlur: false, fullFrame: false, reason: "غير جاهز", boxes: [] };
  }

  const srcW = Math.max(1, bitmap.width);
  const srcH = Math.max(1, bitmap.height);
  const maxSide = Math.max(srcW, srcH);

  // 1. YuNet dedicated face detection (640x640 top-left BGR 0..255)
  const ynScale = YUNET_SIDE / maxSide;
  const ynW = Math.max(1, Math.min(YUNET_SIDE, Math.round(srcW * ynScale)));
  const ynH = Math.max(1, Math.min(YUNET_SIDE, Math.round(srcH * ynScale)));
  const ynCanvas = new OffscreenCanvas(YUNET_SIDE, YUNET_SIDE);
  const ynCtx = ynCanvas.getContext("2d", { willReadFrequently: true });
  if (!ynCtx) {
    return { shouldBlur: false, fullFrame: false, reason: "خطأ سياق", boxes: [] };
  }
  ynCtx.fillStyle = "#000000";
  ynCtx.fillRect(0, 0, YUNET_SIDE, YUNET_SIDE);
  ynCtx.drawImage(bitmap, 0, 0, srcW, srcH, 0, 0, ynW, ynH);
  const ynRgba = ynCtx.getImageData(0, 0, YUNET_SIDE, YUNET_SIDE).data;

  const ynPlane = YUNET_SIDE * YUNET_SIDE;
  const ynInput = new Float32Array(3 * ynPlane);
  for (let i = 0; i < ynPlane; i++) {
    const o = i * 4;
    ynInput[i] = ynRgba[o + 2]; // B
    ynInput[ynPlane + i] = ynRgba[o + 1]; // G
    ynInput[2 * ynPlane + i] = ynRgba[o]; // R
  }

  const ynTensor = new ort.Tensor("float32", ynInput, [1, 3, YUNET_SIDE, YUNET_SIDE]);
  const ynInName = yuNetSession.inputNames[0] ?? "input";
  const ynOut = await yuNetSession.run({ [ynInName]: ynTensor });
  ynTensor.dispose();

  const clsByStride = YUNET_STRIDES.map((s) => ynOut[`cls_${s}`].data as Float32Array);
  const objByStride = YUNET_STRIDES.map((s) => ynOut[`obj_${s}`].data as Float32Array);
  const boxByStride = YUNET_STRIDES.map((s) => ynOut[`bbox_${s}`].data as Float32Array);

  const scoreThresh = settings.visualStrictness === "strict" ? 0.52 : YUNET_DEFAULT_SCORE;
  const rawFaces = decodeYuNetOutputs(clsByStride, objByStride, boxByStride, ynW, ynH, scoreThresh);
  const validFaces = filterValidFaces(rawFaces, srcW, srcH, scoreThresh).slice(0, 8);

  // 2. Run InsightFace GenderAge on EVERY valid detected face (96x96 RGB 0..255, 1.5x context crop)
  const facesWithGender: VerifiedFaceGender[] = [];
  if (validFaces.length > 0) {
    const cropCanvas = new OffscreenCanvas(GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE);
    const cropCtx = cropCanvas.getContext("2d", { willReadFrequently: true });
    const gaInputName = genderAgeSession.inputNames[0] ?? "data";
    const gaPlane = GENDERAGE_INPUT_SIZE * GENDERAGE_INPUT_SIZE;

    for (const face of validFaces) {
      if (!cropCtx) continue;
      const bw = Math.max(1, (face.right - face.left) * srcW);
      const bh = Math.max(1, (face.bottom - face.top) * srcH);
      const cropSide = Math.max(bw, bh) * 1.5;
      const cx = (face.left + face.right) * 0.5 * srcW;
      const cy = (face.top + face.bottom) * 0.5 * srcH;

      const rawLeft = cx - cropSide * 0.5;
      const rawTop = cy - cropSide * 0.5;
      const rawRight = cx + cropSide * 0.5;
      const rawBottom = cy + cropSide * 0.5;

      const cLeft = Math.max(0, Math.min(srcW, rawLeft));
      const cTop = Math.max(0, Math.min(srcH, rawTop));
      const cRight = Math.max(cLeft + 1, Math.min(srcW, rawRight));
      const cBottom = Math.max(cTop + 1, Math.min(srcH, rawBottom));

      const scale = GENDERAGE_INPUT_SIZE / cropSide;
      cropCtx.fillStyle = "#000000";
      cropCtx.fillRect(0, 0, GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE);
      cropCtx.drawImage(
        bitmap,
        cLeft,
        cTop,
        cRight - cLeft,
        cBottom - cTop,
        (cLeft - rawLeft) * scale,
        (cTop - rawTop) * scale,
        (cRight - cLeft) * scale,
        (cBottom - cTop) * scale,
      );

      const cropData = cropCtx.getImageData(0, 0, GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE).data;
      const gaInput = new Float32Array(3 * gaPlane);
      for (let i = 0; i < gaPlane; i++) {
        const o = i * 4;
        gaInput[i] = cropData[o];
        gaInput[gaPlane + i] = cropData[o + 1];
        gaInput[2 * gaPlane + i] = cropData[o + 2];
      }
      const gaTensor = new ort.Tensor("float32", gaInput, [1, 3, GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE]);
      const gaOutMap = await genderAgeSession.run({ [gaInputName]: gaTensor });
      const gaData = gaOutMap[genderAgeSession.outputNames[0]].data as Float32Array;
      gaTensor.dispose();

      if (gaData.length >= 3) {
        facesWithGender.push({
          face,
          femaleProb: softmaxFemaleProbability(gaData[0], gaData[1]),
          age: Math.round(gaData[2] * 100),
        });
      }
    }
  }

  // 3. Optional explicit exposed-NSFW scan using NudeNet v3 (ignores covered bodies so men/sheikhs stay safe)
  let explicitBoxes: NormalizedBox[] = [];
  if (settings.nsfwEnabled) {
    const destW = Math.max(1, Math.min(NUDENET_INPUT_SIZE, Math.round((srcW / maxSide) * NUDENET_INPUT_SIZE)));
    const destH = Math.max(1, Math.min(NUDENET_INPUT_SIZE, Math.round((srcH / maxSide) * NUDENET_INPUT_SIZE)));
    const nnCanvas = new OffscreenCanvas(NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE);
    const nnCtx = nnCanvas.getContext("2d", { willReadFrequently: true });
    if (nnCtx) {
      nnCtx.fillStyle = "#000000";
      nnCtx.fillRect(0, 0, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE);
      nnCtx.drawImage(bitmap, 0, 0, srcW, srcH, 0, 0, destW, destH);
      const rgba = nnCtx.getImageData(0, 0, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE).data;
      const planeSize = NUDENET_INPUT_SIZE * NUDENET_INPUT_SIZE;
      const nnInput = new Float32Array(3 * planeSize);
      const inv255 = 1 / 255;
      for (let i = 0; i < planeSize; i++) {
        const o = i * 4;
        nnInput[i] = rgba[o] * inv255;
        nnInput[planeSize + i] = rgba[o + 1] * inv255;
        nnInput[2 * planeSize + i] = rgba[o + 2] * inv255;
      }
      const nnTensor = new ort.Tensor("float32", nnInput, [1, 3, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE]);
      const nnInName = nudeNetSession.inputNames[0] ?? "images";
      const results = await nudeNetSession.run({ [nnInName]: nnTensor });
      const outTensor = results[nudeNetSession.outputNames[0]];
      const dims = outTensor.dims;
      const dets = decodeYoloV8Output(
        outTensor.data as Float32Array,
        Number(dims[1] ?? 22),
        Number(dims[2] ?? 2100),
        srcW,
        srcH,
        0.3,
        0.45,
      );
      nnTensor.dispose();
      explicitBoxes = extractExplicitNsfwBoxes(dets, settings.visualStrictness);
    }
  }

  return evaluateSmartVisualShield(facesWithGender, explicitBoxes, settings.visualStrictness, settings.nsfwEnabled);
}

async function analyzeThumbnailUrl(
  url: string,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
): Promise<VisualAnalysisResult> {
  const cacheKey = `v2|${url}|${settings.visualStrictness}|${settings.nsfwEnabled ? 1 : 0}`;
  const cached = thumbResultCache.get(cacheKey);
  if (cached) return cached;

  const resp = await fetch(url);
  if (!resp.ok) {
    return { shouldBlur: false, fullFrame: false, reason: "فشل الجلب", boxes: [] };
  }
  const blob = await resp.blob();
  const bitmap = await createImageBitmap(blob);
  try {
    const res = await analyzeImageBitmap(bitmap, settings);
    cacheThumbResult(cacheKey, res);
    return res;
  } finally {
    bitmap.close();
  }
}

async function analyzeVideoFrame(
  dataUrl: string,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
): Promise<VisualAnalysisResult> {
  const resp = await fetch(dataUrl);
  const blob = await resp.blob();
  const bitmap = await createImageBitmap(blob);
  try {
    return await analyzeImageBitmap(bitmap, settings);
  } finally {
    bitmap.close();
  }
}

/**
 * Runs 2-stem Spleeter ONNX separation (`vocals.onnx` + `accompaniment.onnx`) on a 65,536-frame
 * stereo chunk and returns clean overlap-trimmed `[62464]` left & right arrays.
 */
async function processSpleeterChunk(
  inL: Float32Array,
  inR: Float32Array,
): Promise<{ outL: Float32Array; outR: Float32Array } | null> {
  const ready = await ensureSpleeterSessions();
  if (!ready || !vocalsSession || !accompanimentSession) return null;

  const frames = SPLEETER_FIRST_FRAMES;
  const specStride = frames * SPLEETER_BINS;
  const specRe = new Float32Array(2 * specStride);
  const specIm = new Float32Array(2 * specStride);
  const mag = new Float32Array(2 * specStride);

  const re = new Float32Array(SPLEETER_FFT);
  const im = new Float32Array(SPLEETER_FFT);

  for (let ch = 0; ch < 2; ch++) {
    const src = ch === 0 ? inL : inR;
    const chBase = ch * specStride;
    for (let f = 0; f < frames; f++) {
      const start = f * SPLEETER_HOP;
      re.fill(0);
      im.fill(0);
      for (let i = 0; i < SPLEETER_FFT && start + i < src.length; i++) {
        re[i] = src[start + i] * hannWindow[i];
      }
      fftInPlace(re, im, false);
      const rowBase = chBase + f * SPLEETER_BINS;
      for (let b = 0; b < SPLEETER_BINS; b++) {
        const vr = re[b];
        const vi = im[b];
        specRe[rowBase + b] = vr;
        specIm[rowBase + b] = vi;
        mag[rowBase + b] = Math.hypot(vr, vi);
      }
    }
  }

  const tensorShape = [1, 2, frames, SPLEETER_BINS];
  const vInName = vocalsSession.inputNames[0] ?? "magnitude";
  const aInName = accompanimentSession.inputNames[0] ?? "magnitude";
  const t1 = new ort.Tensor("float32", mag, tensorShape);
  const t2 = new ort.Tensor("float32", mag.slice(0), tensorShape);

  const [vRes, aRes] = await Promise.all([
    vocalsSession.run({ [vInName]: t1 }),
    accompanimentSession.run({ [aInName]: t2 }),
  ]);
  const vMag = vRes[vocalsSession.outputNames[0]].data as Float32Array;
  const aMag = aRes[accompanimentSession.outputNames[0]].data as Float32Array;
  t1.dispose();
  t2.dispose();

  const exp = strengthToExponent(activeAudioSettings.suppressionStrength);
  const totalSamples = inL.length;
  const synthL = new Float32Array(totalSamples);
  const synthR = new Float32Array(totalSamples);
  const winNormL = new Float32Array(totalSamples);
  const winNormR = new Float32Array(totalSamples);

  for (let ch = 0; ch < 2; ch++) {
    const outArr = ch === 0 ? synthL : synthR;
    const normArr = ch === 0 ? winNormL : winNormR;
    const chBase = ch * specStride;

    for (let f = 0; f < frames; f++) {
      re.fill(0);
      im.fill(0);
      const rowBase = chBase + f * SPLEETER_BINS;
      for (let b = 0; b < SPLEETER_BINS; b++) {
        const mask = computeSeparationMask(vMag[rowBase + b], aMag[rowBase + b], exp);
        const mr = specRe[rowBase + b] * mask;
        const mi = specIm[rowBase + b] * mask;
        re[b] = mr;
        im[b] = mi;
        if (b > 0) {
          re[SPLEETER_FFT - b] = mr;
          im[SPLEETER_FFT - b] = -mi;
        }
      }
      fftInPlace(re, im, true);
      const start = f * SPLEETER_HOP;
      for (let i = 0; i < SPLEETER_FFT && start + i < totalSamples; i++) {
        const w = hannWindow[i];
        outArr[start + i] += re[i] * w;
        normArr[start + i] += w * w;
      }
    }

    for (let i = 0; i < totalSamples; i++) {
      if (normArr[i] > 1e-6) {
        outArr[i] /= normArr[i];
      }
    }
  }

  // Strip overlap tail matching `AI_STRIDE` (62,464 frames)
  const strideLen = totalSamples - 3072;
  return {
    outL: synthL.slice(0, strideLen),
    outR: synthR.slice(0, strideLen),
  };
}

function pushConfigToWorklet(): void {
  if (!workletNode) return;
  const aiReady = Boolean(vocalsSession && accompanimentSession);
  workletNode.port.postMessage({
    type: "CONFIG",
    enabled: activeAudioSettings.audioEnabled,
    mode: activeAudioSettings.audioMode,
    strength: activeAudioSettings.suppressionStrength,
    aiReady,
  });
}

async function stopAudioCapture(): Promise<void> {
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
  activeAudioSettings = { ...settings };

  if (settings.audioMode === "ai_spleeter") {
    await ensureSpleeterSessions();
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
      const chunkL = new Float32Array(msg.left as ArrayBuffer);
      const chunkR = new Float32Array(msg.right as ArrayBuffer);
      void processSpleeterChunk(chunkL, chunkR).then((res) => {
        if (!res || !workletNode) return;
        workletNode.port.postMessage(
          { type: "AI_RESULT", left: res.outL.buffer, right: res.outR.buffer },
          [res.outL.buffer, res.outR.buffer],
        );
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
          const result = await analyzeVideoFrame(message.dataUrl, message.settings);
          sendResponse({ ok: true, result });
          break;
        }
        case "START_AUDIO_CAPTURE": {
          await startAudioCapture(message.streamId, message.settings);
          sendResponse({ ok: true, aiReady: Boolean(vocalsSession && accompanimentSession) });
          break;
        }
        case "PROCESS_SPLEETER_CHUNK": {
          if (message.strength === "balanced" || message.strength === "strong" || message.strength === "max") {
            activeAudioSettings.suppressionStrength = message.strength;
          }
          const { left, right } = decodeStereoInt16Base64(String(message.pcmBase64 ?? ""));
          const res = await processSpleeterChunk(left, right);
          if (!res) {
            sendResponse({ ok: false, error: "نماذج العزل العميق غير جاهزة بعد" });
          } else {
            sendResponse({
              ok: true,
              pcmBase64: encodeStereoInt16Base64(res.outL, res.outR),
            });
          }
          break;
        }
        case "UPDATE_AUDIO_SETTINGS": {
          activeAudioSettings = { ...message.settings };
          if (activeAudioSettings.audioMode === "ai_spleeter") {
            await ensureSpleeterSessions();
          }
          pushConfigToWorklet();
          sendResponse({ ok: true, aiReady: Boolean(vocalsSession && accompanimentSession) });
          break;
        }
        case "STOP_AUDIO_CAPTURE": {
          await stopAudioCapture();
          sendResponse({ ok: true });
          break;
        }
        case "GET_MODEL_STATUS": {
          const ready = await areSpleeterModelsReady();
          sendResponse({
            ok: true,
            status: downloadingModels ? "downloading" : ready ? "ready" : "not_downloaded",
          });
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
            await ensureSpleeterSessions();
            pushConfigToWorklet();
            sendResponse({ ok: true, status: "ready" });
          } catch (err) {
            const rawMsg = err instanceof Error ? err.message : "";
            const friendly = rawMsg.includes("fetch") || rawMsg.includes("Failed")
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
