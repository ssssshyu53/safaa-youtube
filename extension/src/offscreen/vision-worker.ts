import * as ort from "onnxruntime-web";
import type { SafaaSettings, VisualAnalysisResult } from "../shared/types";
import {
  decodeYoloV8Output,
  evaluateEnsembleFrameCues,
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

type VisionWorkerMessage =
  | {
      type: "INIT";
      ortUrl: string;
      modelUrls: { yunet: string; genderage: string; nudenet: string };
    }
  | {
      type: "ANALYZE_BITMAP";
      id: number;
      bitmap: ImageBitmap;
      settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">;
      runNsfw: boolean;
    };

let modelUrls: { yunet: string; genderage: string; nudenet: string } | null = null;
let yunetBytes: Uint8Array | null = null;
let genderAgeBytes: Uint8Array | null = null;
let nudeNetBytes: Uint8Array | null = null;

let yuNetSession: ort.InferenceSession | null = null;
let genderAgeSession: ort.InferenceSession | null = null;
let nudeNetSession: ort.InferenceSession | null = null;
let initPromise: Promise<void> | null = null;
let useWasmOnly = true;

// Reusable offscreen canvases & preallocated tensor input buffers (zero per-frame GC allocation)
const ynCanvas = new OffscreenCanvas(YUNET_SIDE, YUNET_SIDE);
const ynCtx = ynCanvas.getContext("2d", { willReadFrequently: true });
const ynPlane = YUNET_SIDE * YUNET_SIDE;
const ynInput = new Float32Array(3 * ynPlane);

const gaCanvas = new OffscreenCanvas(GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE);
const gaCtx = gaCanvas.getContext("2d", { willReadFrequently: true });
const gaPlane = GENDERAGE_INPUT_SIZE * GENDERAGE_INPUT_SIZE;
const gaInput = new Float32Array(3 * gaPlane);

const nnCanvas = new OffscreenCanvas(NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE);
const nnCtx = nnCanvas.getContext("2d", { willReadFrequently: true });
const nnPlane = NUDENET_INPUT_SIZE * NUDENET_INPUT_SIZE;
const nnInput = new Float32Array(3 * nnPlane);

async function createSession(bytes: Uint8Array, forceWasm: boolean): Promise<ort.InferenceSession> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  if (!forceWasm) {
    try {
      return await ort.InferenceSession.create(copy, {
        executionProviders: ["webgpu", "wasm"],
        graphOptimizationLevel: "all",
      });
    } catch {
      useWasmOnly = true;
    }
  }
  const wasmCopy = new Uint8Array(bytes.byteLength);
  wasmCopy.set(bytes);
  return ort.InferenceSession.create(wasmCopy, {
    executionProviders: ["wasm"],
    graphOptimizationLevel: "all",
  });
}

async function ensureSessions(): Promise<void> {
  if (yuNetSession && genderAgeSession && nudeNetSession) return;
  if (initPromise) return initPromise;
  initPromise = (async () => {
    if (!modelUrls) throw new Error("Vision model URLs not initialized");
    const [ynBuf, gaBuf, nnBuf] = await Promise.all([
      yunetBytes ? Promise.resolve(yunetBytes) : fetch(modelUrls.yunet).then(async (r) => new Uint8Array(await r.arrayBuffer())),
      genderAgeBytes ? Promise.resolve(genderAgeBytes) : fetch(modelUrls.genderage).then(async (r) => new Uint8Array(await r.arrayBuffer())),
      nudeNetBytes ? Promise.resolve(nudeNetBytes) : fetch(modelUrls.nudenet).then(async (r) => new Uint8Array(await r.arrayBuffer())),
    ]);
    yunetBytes = ynBuf;
    genderAgeBytes = gaBuf;
    nudeNetBytes = nnBuf;
    yuNetSession = await createSession(ynBuf, useWasmOnly);
    genderAgeSession = await createSession(gaBuf, useWasmOnly);
    nudeNetSession = await createSession(nnBuf, useWasmOnly);
  })().catch((err) => {
    initPromise = null;
    throw err;
  });
  return initPromise;
}

async function fallbackAllSessionsToWasm(): Promise<void> {
  useWasmOnly = true;
  if (!yunetBytes || !genderAgeBytes || !nudeNetBytes) return;
  yuNetSession = await createSession(yunetBytes, true);
  genderAgeSession = await createSession(genderAgeBytes, true);
  nudeNetSession = await createSession(nudeNetBytes, true);
}

async function runInference(
  bitmap: ImageBitmap,
  settings: Pick<SafaaSettings, "visualStrictness" | "nsfwEnabled">,
  runNsfw: boolean,
): Promise<VisualAnalysisResult> {
  await ensureSessions();
  if (!yuNetSession || !genderAgeSession || !nudeNetSession || !ynCtx) {
    return { shouldBlur: false, fullFrame: false, reason: "غير جاهز", boxes: [] };
  }

  const srcW = Math.max(1, bitmap.width);
  const srcH = Math.max(1, bitmap.height);
  const maxSide = Math.max(srcW, srcH);

  // 1. YuNet face detection (640x640 top-left BGR 0..255)
  const ynScale = YUNET_SIDE / maxSide;
  const ynW = Math.max(1, Math.min(YUNET_SIDE, Math.round(srcW * ynScale)));
  const ynH = Math.max(1, Math.min(YUNET_SIDE, Math.round(srcH * ynScale)));
  ynCtx.fillStyle = "#000000";
  ynCtx.fillRect(0, 0, YUNET_SIDE, YUNET_SIDE);
  ynCtx.drawImage(bitmap, 0, 0, srcW, srcH, 0, 0, ynW, ynH);
  const ynRgba = ynCtx.getImageData(0, 0, YUNET_SIDE, YUNET_SIDE).data;

  for (let i = 0; i < ynPlane; i++) {
    const o = i * 4;
    ynInput[i] = ynRgba[o + 2];
    ynInput[ynPlane + i] = ynRgba[o + 1];
    ynInput[2 * ynPlane + i] = ynRgba[o];
  }

  const ynTensor = new ort.Tensor("float32", ynInput, [1, 3, YUNET_SIDE, YUNET_SIDE]);
  const ynInName = yuNetSession.inputNames[0] ?? "input";
  const ynOut = await yuNetSession.run({ [ynInName]: ynTensor });
  ynTensor.dispose();

  const clsByStride: Float32Array[] = [];
  const objByStride: Float32Array[] = [];
  const boxByStride: Float32Array[] = [];
  for (const s of YUNET_STRIDES) {
    const clsT = ynOut[`cls_${s}`];
    const objT = ynOut[`obj_${s}`];
    const boxT = ynOut[`bbox_${s}`];
    clsByStride.push(new Float32Array((await clsT.getData(true)) as Float32Array));
    objByStride.push(new Float32Array((await objT.getData(true)) as Float32Array));
    boxByStride.push(new Float32Array((await boxT.getData(true)) as Float32Array));
    clsT.dispose();
    objT.dispose();
    boxT.dispose();
  }

  const scoreThresh =
    settings.visualStrictness === "strict"
      ? 0.38
      : settings.visualStrictness === "low"
      ? 0.54
      : YUNET_DEFAULT_SCORE;
  const rawFaces = decodeYuNetOutputs(clsByStride, objByStride, boxByStride, ynW, ynH, scoreThresh);
  const validFaces = filterValidFaces(rawFaces, srcW, srcH, scoreThresh).slice(0, 6);

  // 2. InsightFace GenderAge on detected faces (96x96 RGB 0..255, 1.5x context crop)
  const facesWithGender: VerifiedFaceGender[] = [];
  if (validFaces.length > 0 && gaCtx) {
    const gaInputName = genderAgeSession.inputNames[0] ?? "data";
    const gaOutName = genderAgeSession.outputNames[0] ?? "fc1";

    for (const face of validFaces) {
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
      gaCtx.fillStyle = "#000000";
      gaCtx.fillRect(0, 0, GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE);
      gaCtx.drawImage(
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

      const cropData = gaCtx.getImageData(0, 0, GENDERAGE_INPUT_SIZE, GENDERAGE_INPUT_SIZE).data;
      for (let i = 0; i < gaPlane; i++) {
        const o = i * 4;
        gaInput[i] = cropData[o];
        gaInput[gaPlane + i] = cropData[o + 1];
        gaInput[2 * gaPlane + i] = cropData[o + 2];
      }

      const gaTensor = new ort.Tensor("float32", gaInput, [
        1,
        3,
        GENDERAGE_INPUT_SIZE,
        GENDERAGE_INPUT_SIZE,
      ]);
      const gaOutMap = await genderAgeSession.run({ [gaInputName]: gaTensor });
      const gaOutTensor = gaOutMap[gaOutName];
      const gaData = new Float32Array((await gaOutTensor.getData(true)) as Float32Array);
      gaOutTensor.dispose();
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

  // 3. Always run NudeNet v3 ensemble corroboration when requested (or when any face is detected / no clear male yet)
  //    so bearded men & sheikhs are spared via FACE_MALE while profile, hijab & body-only women are caught.
  let nnDets: ReturnType<typeof decodeYoloV8Output> = [];
  if ((runNsfw || facesWithGender.length > 0 || validFaces.length === 0) && nnCtx) {
    const destW = Math.max(1, Math.min(NUDENET_INPUT_SIZE, Math.round((srcW / maxSide) * NUDENET_INPUT_SIZE)));
    const destH = Math.max(1, Math.min(NUDENET_INPUT_SIZE, Math.round((srcH / maxSide) * NUDENET_INPUT_SIZE)));
    nnCtx.fillStyle = "#000000";
    nnCtx.fillRect(0, 0, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE);
    nnCtx.drawImage(bitmap, 0, 0, srcW, srcH, 0, 0, destW, destH);
    const rgba = nnCtx.getImageData(0, 0, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE).data;
    const inv255 = 1 / 255;
    for (let i = 0; i < nnPlane; i++) {
      const o = i * 4;
      nnInput[i] = rgba[o] * inv255;
      nnInput[nnPlane + i] = rgba[o + 1] * inv255;
      nnInput[2 * nnPlane + i] = rgba[o + 2] * inv255;
    }
    const nnTensor = new ort.Tensor("float32", nnInput, [1, 3, NUDENET_INPUT_SIZE, NUDENET_INPUT_SIZE]);
    const nnInName = nudeNetSession.inputNames[0] ?? "images";
    const results = await nudeNetSession.run({ [nnInName]: nnTensor });
    const outTensor = results[nudeNetSession.outputNames[0]];
    const dims = outTensor.dims;
    const outData = new Float32Array((await outTensor.getData(true)) as Float32Array);
    outTensor.dispose();
    nnTensor.dispose();
    nnDets = decodeYoloV8Output(
      outData,
      Number(dims[1] ?? 22),
      Number(dims[2] ?? 2100),
      srcW,
      srcH,
      0.24,
      0.45,
    );
  }

  const cues = evaluateEnsembleFrameCues(
    facesWithGender.map((f) => f.face),
    nnDets,
    settings.visualStrictness,
  );

  const enrichedFaces = facesWithGender.map((f, idx) => ({
    ...f,
    nudeNetFemaleFaceScore: cues.perFaceFemaleScore[idx] ?? 0,
    nudeNetMaleFaceScore: cues.perFaceMaleScore[idx] ?? 0,
    hasOverlappingFemaleBody: cues.perFaceHasFemaleBody[idx] ?? false,
  }));

  return evaluateSmartVisualShield(
    enrichedFaces,
    cues.explicitBoxes,
    settings.visualStrictness,
    settings.nsfwEnabled,
    cues.extraForcedBoxes,
  );
}

self.onmessage = (event: MessageEvent<VisionWorkerMessage>) => {
  const msg = event.data;
  if (!msg || typeof msg.type !== "string") return;

  void (async () => {
    if (msg.type === "INIT") {
      try {
        ort.env.wasm.wasmPaths = msg.ortUrl;
        ort.env.wasm.numThreads = 1;
        ort.env.wasm.simd = true;
        ort.env.wasm.proxy = false;
        modelUrls = msg.modelUrls;
        await ensureSessions();
        self.postMessage({ type: "INIT_DONE", ok: true });
      } catch (err) {
        self.postMessage({
          type: "INIT_DONE",
          ok: false,
          error: err instanceof Error ? err.message : "Vision init failed",
        });
      }
      return;
    }

    if (msg.type === "ANALYZE_BITMAP") {
      try {
        let result: VisualAnalysisResult;
        try {
          result = await runInference(msg.bitmap, msg.settings, msg.runNsfw);
        } catch (err) {
          if (!useWasmOnly) {
            await fallbackAllSessionsToWasm();
            result = await runInference(msg.bitmap, msg.settings, msg.runNsfw);
          } else {
            throw err;
          }
        }
        self.postMessage({ type: "ANALYZE_DONE", id: msg.id, ok: true, result });
      } catch (err) {
        self.postMessage({
          type: "ANALYZE_DONE",
          id: msg.id,
          ok: false,
          error: err instanceof Error ? err.message : "Vision worker error",
        });
      } finally {
        msg.bitmap.close();
      }
    }
  })();
};
