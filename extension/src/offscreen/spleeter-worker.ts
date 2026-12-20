import * as ort from "onnxruntime-web";
import {
  computeSeparationMask,
  resampleStereoLinear,
  RollingSpleeterStream,
  SPLEETER_SAMPLE_RATE,
  strengthToMusicWeight,
} from "../audio/spleeter-dsp";
import type { SuppressionStrength } from "../shared/types";
import { loadCachedSpleeterModels } from "./model-cache";

type WorkerInMessage =
  | { type: "INIT"; ortUrl: string }
  | { type: "ENSURE_MODELS"; id?: number }
  | { type: "RESET" }
  | {
      type: "PROCESS_STEP";
      id: number;
      left: ArrayBuffer;
      right: ArrayBuffer;
      strength: SuppressionStrength;
      token: number;
      sampleRate: number;
    };

let vocalsSession: ort.InferenceSession | null = null;
let accompanimentSession: ort.InferenceSession | null = null;
let modelLoadPromise: Promise<boolean> | null = null;
let cachedBytes: { vocals: Uint8Array; accompaniment: Uint8Array } | null = null;
let useWasmOnly = true; // Fast SIMD WASM avoids WebGPU->CPU readback stalls in Chromium offscreen workers

const stream = new RollingSpleeterStream();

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
  const copyWasm = new Uint8Array(bytes.byteLength);
  copyWasm.set(bytes);
  return ort.InferenceSession.create(copyWasm, {
    executionProviders: ["wasm"],
    graphOptimizationLevel: "all",
  });
}

async function ensureSessions(): Promise<boolean> {
  if (vocalsSession && accompanimentSession) return true;
  if (modelLoadPromise) return modelLoadPromise;
  modelLoadPromise = (async () => {
    try {
      const models = await loadCachedSpleeterModels();
      if (!models) return false;
      cachedBytes = models;
      vocalsSession = await createSession(models.vocals, useWasmOnly);
      accompanimentSession = await createSession(models.accompaniment, useWasmOnly);
      return true;
    } catch {
      vocalsSession = null;
      accompanimentSession = null;
      return false;
    } finally {
      modelLoadPromise = null;
    }
  })();
  return modelLoadPromise;
}

async function predictMask(
  magnitude: Float32Array,
  shape: [2, 1, number, number],
  strength: SuppressionStrength,
): Promise<Float32Array> {
  if (!vocalsSession || !accompanimentSession) {
    throw new Error("Spleeter sessions not loaded");
  }
  const vName = vocalsSession.inputNames[0] ?? "x";
  const aName = accompanimentSession.inputNames[0] ?? "x";
  const vOutName = vocalsSession.outputNames[0] ?? "y";
  const aOutName = accompanimentSession.outputNames[0] ?? "y";

  const runBoth = async (): Promise<[Float32Array, Float32Array]> => {
    const t1 = new ort.Tensor("float32", magnitude, shape);
    const t2 = new ort.Tensor("float32", magnitude.slice(0), shape);
    try {
      const vRes = await vocalsSession!.run({ [vName]: t1 });
      const vTensor = vRes[vOutName];
      const vData = new Float32Array(await vTensor.getData(true) as Float32Array);
      vTensor.dispose();

      const aRes = await accompanimentSession!.run({ [aName]: t2 });
      const aTensor = aRes[aOutName];
      const aData = new Float32Array(await aTensor.getData(true) as Float32Array);
      aTensor.dispose();

      return [vData, aData];
    } finally {
      t1.dispose();
      t2.dispose();
    }
  };

  let vMag: Float32Array;
  let aMag: Float32Array;
  try {
    [vMag, aMag] = await runBoth();
  } catch (err) {
    if (!useWasmOnly && cachedBytes) {
      useWasmOnly = true;
      vocalsSession = await createSession(cachedBytes.vocals, true);
      accompanimentSession = await createSession(cachedBytes.accompaniment, true);
      [vMag, aMag] = await runBoth();
    } else {
      throw err;
    }
  }

  const weight = strengthToMusicWeight(strength);
  const mask = new Float32Array(vMag.length);
  for (let i = 0; i < mask.length; i++) {
    mask[i] = computeSeparationMask(vMag[i], aMag[i], weight);
  }
  return mask;
}

self.onmessage = (event: MessageEvent<WorkerInMessage>) => {
  const msg = event.data;
  if (!msg || typeof msg.type !== "string") return;

  void (async () => {
    try {
      if (msg.type === "INIT") {
        ort.env.wasm.wasmPaths = msg.ortUrl;
        ort.env.wasm.numThreads = 1;
        ort.env.wasm.simd = true;
        ort.env.wasm.proxy = false;
        const ready = await ensureSessions();
        self.postMessage({ type: "INIT_DONE", ready });
        return;
      }

      if (msg.type === "ENSURE_MODELS") {
        vocalsSession = null;
        accompanimentSession = null;
        const ready = await ensureSessions();
        self.postMessage({ type: "ENSURE_MODELS_DONE", id: msg.id, ready });
        return;
      }

      if (msg.type === "RESET") {
        stream.reset();
        return;
      }

      if (msg.type === "PROCESS_STEP") {
        const ready = await ensureSessions();
        if (!ready) {
          self.postMessage({
            type: "STEP_RESULT",
            id: msg.id,
            ok: false,
            error: "Spleeter models not ready",
          });
          return;
        }
        const rawL = new Float32Array(msg.left);
        const rawR = new Float32Array(msg.right);
        const srcRate = msg.sampleRate || SPLEETER_SAMPLE_RATE;
        const in44 =
          srcRate === SPLEETER_SAMPLE_RATE
            ? { left: rawL, right: rawR }
            : resampleStereoLinear(rawL, rawR, srcRate, SPLEETER_SAMPLE_RATE);

        const separated = await stream.processStep(
          in44.left,
          in44.right,
          msg.token,
          (magnitude, shape) => predictMask(magnitude, shape, msg.strength),
        );

        const outFinal =
          srcRate === SPLEETER_SAMPLE_RATE
            ? { left: separated.outL, right: separated.outR }
            : resampleStereoLinear(
                separated.outL,
                separated.outR,
                SPLEETER_SAMPLE_RATE,
                srcRate,
              );

        self.postMessage(
          {
            type: "STEP_RESULT",
            id: msg.id,
            ok: true,
            left: outFinal.left.buffer,
            right: outFinal.right.buffer,
            token: msg.token,
          },
          { transfer: [outFinal.left.buffer, outFinal.right.buffer] },
        );
      }
    } catch (err) {
      if ("id" in msg && msg.id !== undefined) {
        self.postMessage({
          type: "STEP_RESULT",
          id: msg.id,
          ok: false,
          error: err instanceof Error ? err.message : "Spleeter worker error",
        });
      }
    }
  })();
};
