// Ambient declarations for AudioWorkletGlobalScope
interface AudioWorkletProcessorBase {
  readonly port: MessagePort;
  process(
    inputs: Float32Array[][],
    outputs: Float32Array[][],
    parameters: Record<string, Float32Array>,
  ): boolean;
}

declare const AudioWorkletProcessor: {
  prototype: AudioWorkletProcessorBase;
  new (): AudioWorkletProcessorBase;
};
declare function registerProcessor(
  name: string,
  processorCtor: new () => AudioWorkletProcessorBase,
): void;
declare const sampleRate: number;

type WorkletAudioMode = "fast_dsp" | "ai_spleeter";
type WorkletStrength = "balanced" | "strong" | "max";

const AI_HOP = 1024;
const AI_FRAMES = 64;
const AI_OVERLAP = 3072;
const AI_WINDOW = AI_FRAMES * AI_HOP; // 65,536 frames
const AI_STRIDE = AI_WINDOW - AI_OVERLAP; // 62,464 frames
const MAX_AI_QUEUE_SAMPLES = 44100 * 6;

class SafaaVocalProcessor extends AudioWorkletProcessor {
  private enabled = true;
  private mode: WorkletAudioMode = "fast_dsp";
  private strength: WorkletStrength = "strong";
  private aiReady = false;

  // Biquad states for 115 Hz high-pass (cuts bass/kicks while keeping vocal fundamental)
  private hpX1L = 0;
  private hpX2L = 0;
  private hpY1L = 0;
  private hpY2L = 0;
  private hpX1R = 0;
  private hpX2R = 0;
  private hpY1R = 0;
  private hpY2R = 0;

  // Soft 5.4 kHz low-pass state (tames cymbals/hi-hats)
  private lpL = 0;
  private lpR = 0;

  // 35 Hz DC blocker state
  private dcPrevInL = 0;
  private dcPrevInR = 0;
  private dcPrevOutL = 0;
  private dcPrevOutR = 0;

  // Mid/side adaptive envelope & smooth voice gate
  private sideRms = 0;
  private midRms = 0;
  private meterSamples = 0;
  private meterEnergy = 0;

  // AI Spleeter chunk collector & output ring buffer
  private inBufL = new Float32Array(AI_WINDOW);
  private inBufR = new Float32Array(AI_WINDOW);
  private inFilled = 0;
  private nextChunkId = 1;
  private outQueueL: Float32Array[] = [];
  private outQueueR: Float32Array[] = [];
  private outOffset = 0;
  private outQueuedSamples = 0;
  private aiActiveHold = 0;

  constructor() {
    super();
    this.port.onmessage = (event: MessageEvent) => {
      const msg = event.data;
      if (!msg || typeof msg !== "object") return;
      if (msg.type === "CONFIG") {
        this.enabled = Boolean(msg.enabled);
        if (msg.mode === "fast_dsp" || msg.mode === "ai_spleeter") {
          if (this.mode !== msg.mode) {
            this.resetAiBuffers();
          }
          this.mode = msg.mode;
        }
        if (msg.strength === "balanced" || msg.strength === "strong" || msg.strength === "max") {
          this.strength = msg.strength;
        }
        if (typeof msg.aiReady === "boolean") {
          this.aiReady = msg.aiReady;
        }
      } else if (msg.type === "AI_RESULT") {
        const resL = new Float32Array(msg.left as ArrayBuffer);
        const resR = new Float32Array(msg.right as ArrayBuffer);
        this.enqueueAiOutput(resL, resR);
      }
    };
  }

  private resetAiBuffers(): void {
    this.inFilled = 0;
    this.outQueueL = [];
    this.outQueueR = [];
    this.outOffset = 0;
    this.outQueuedSamples = 0;
    this.aiActiveHold = 0;
  }

  private enqueueAiOutput(left: Float32Array, right: Float32Array): void {
    if (this.outQueuedSamples + left.length > MAX_AI_QUEUE_SAMPLES) {
      while (this.outQueueL.length > 0 && this.outQueuedSamples > MAX_AI_QUEUE_SAMPLES / 2) {
        const dropped = this.outQueueL.shift();
        this.outQueueR.shift();
        if (dropped) {
          this.outQueuedSamples -= Math.max(0, dropped.length - this.outOffset);
          this.outOffset = 0;
        }
      }
    }
    this.outQueueL.push(left);
    this.outQueueR.push(right);
    this.outQueuedSamples += left.length;
    this.aiActiveHold = 44100 * 2;
  }

  private dequeueAiSample(): [number, number] | null {
    while (this.outQueueL.length > 0) {
      const headL = this.outQueueL[0];
      const headR = this.outQueueR[0];
      if (this.outOffset < headL.length) {
        const l = headL[this.outOffset];
        const r = headR[this.outOffset];
        this.outOffset++;
        this.outQueuedSamples = Math.max(0, this.outQueuedSamples - 1);
        return [l, r];
      }
      this.outQueueL.shift();
      this.outQueueR.shift();
      this.outOffset = 0;
    }
    return null;
  }

  private processFastDspSample(inL: number, inR: number): [number, number] {
    const mid = 0.5 * (inL + inR);
    const side = 0.5 * (inL - inR);

    this.midRms = 0.996 * this.midRms + 0.004 * (mid * mid);
    this.sideRms = 0.996 * this.sideRms + 0.004 * (side * side);

    // Center dominance ratio suppresses stereo music & panning while preserving center speech
    const ratio = (this.midRms + 1e-8) / (this.midRms + this.sideRms * 2.5 + 1e-8);
    const sideWeight = this.strength === "max" ? 1.8 : this.strength === "strong" ? 1.25 : 0.75;
    const gate = Math.max(0.08, Math.min(1.0, Math.pow(ratio, sideWeight)));

    let vocal = (mid - side * (this.strength === "max" ? 0.55 : 0.35)) * gate;

    // 2nd-order Butterworth HPF @ ~115 Hz
    const fs = typeof sampleRate === "number" && sampleRate > 8000 ? sampleRate : 44100;
    const wc = (2 * Math.PI * 115) / fs;
    const k = Math.tan(wc / 2);
    const k2 = k * k;
    const norm = 1 / (1 + Math.SQRT2 * k + k2);
    const b0 = norm;
    const b1 = -2 * b0;
    const b2 = b0;
    const a1 = 2 * (k2 - 1) * norm;
    const a2 = (1 - Math.SQRT2 * k + k2) * norm;

    const hpL = b0 * vocal + b1 * this.hpX1L + b2 * this.hpX2L - a1 * this.hpY1L - a2 * this.hpY2L;
    this.hpX2L = this.hpX1L;
    this.hpX1L = vocal;
    this.hpY2L = this.hpY1L;
    this.hpY1L = hpL;

    // Soft 5.4 kHz one-pole lowpass to tame musical treble percussion
    const lpAlpha = this.strength === "max" ? 0.48 : this.strength === "strong" ? 0.58 : 0.72;
    this.lpL = this.lpL + lpAlpha * (hpL - this.lpL);
    const out = this.lpL * 1.15;
    return [out, out];
  }

  private applyDcBlock(inL: number, inR: number): [number, number] {
    const a = 0.995;
    const outL = a * (this.dcPrevOutL + inL - this.dcPrevInL);
    const outR = a * (this.dcPrevOutR + inR - this.dcPrevInR);
    this.dcPrevInL = inL;
    this.dcPrevInR = inR;
    this.dcPrevOutL = outL;
    this.dcPrevOutR = outR;
    return [Math.max(-1, Math.min(1, outL)), Math.max(-1, Math.min(1, outR))];
  }

  process(inputs: Float32Array[][], outputs: Float32Array[][]): boolean {
    const input = inputs[0];
    const output = outputs[0];
    if (!input || input.length === 0 || !output || output.length === 0) {
      return true;
    }

    const inL = input[0];
    const inR = input[1] ?? input[0];
    const outL = output[0];
    const outR = output[1] ?? output[0];
    const len = inL.length;

    if (!this.enabled) {
      for (let i = 0; i < len; i++) {
        outL[i] = inL[i];
        outR[i] = inR[i];
        this.meterEnergy += 0.5 * (inL[i] * inL[i] + inR[i] * inR[i]);
      }
      this.reportMeter(len);
      return true;
    }

    const useAi = this.mode === "ai_spleeter" && this.aiReady;
    if (useAi) {
      for (let i = 0; i < len; i++) {
        this.inBufL[this.inFilled] = inL[i];
        this.inBufR[this.inFilled] = inR[i];
        this.inFilled++;
        if (this.inFilled === AI_WINDOW) {
          const sendL = this.inBufL.slice(0);
          const sendR = this.inBufR.slice(0);
          this.port.postMessage(
            {
              type: "AI_CHUNK",
              chunkId: this.nextChunkId++,
              left: sendL.buffer,
              right: sendR.buffer,
            },
            [sendL.buffer, sendR.buffer],
          );
          this.inBufL.copyWithin(0, AI_STRIDE, AI_WINDOW);
          this.inBufR.copyWithin(0, AI_STRIDE, AI_WINDOW);
          this.inFilled = AI_OVERLAP;
        }
      }
    }

    for (let i = 0; i < len; i++) {
      let procL: number;
      let procR: number;

      if (useAi && this.outQueuedSamples > 0) {
        const pair = this.dequeueAiSample();
        if (pair) {
          [procL, procR] = pair;
        } else {
          [procL, procR] = this.processFastDspSample(inL[i], inR[i]);
        }
      } else {
        [procL, procR] = this.processFastDspSample(inL[i], inR[i]);
        if (this.aiActiveHold > 0) this.aiActiveHold--;
      }

      const [cleanL, cleanR] = this.applyDcBlock(procL, procR);
      outL[i] = cleanL;
      outR[i] = cleanR;
      this.meterEnergy += 0.5 * (cleanL * cleanL + cleanR * cleanR);
    }

    this.reportMeter(len);
    return true;
  }

  private reportMeter(len: number): void {
    this.meterSamples += len;
    if (this.meterSamples >= 4410) {
      const rms = Math.sqrt(this.meterEnergy / this.meterSamples);
      const level = Math.min(1, Math.max(0, rms * 3.4));
      this.port.postMessage({
        type: "TELEMETRY",
        level,
        aiStreaming: this.mode === "ai_spleeter" && this.aiReady && this.aiActiveHold > 0,
      });
      this.meterSamples = 0;
      this.meterEnergy = 0;
    }
  }
}

registerProcessor("safaa-vocal-processor", SafaaVocalProcessor);
