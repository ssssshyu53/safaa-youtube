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

const AI_HOP = 1024;
const AI_STEP_FRAMES = 32;
const AI_STEP_SAMPLES = AI_STEP_FRAMES * AI_HOP; // 32,768 frames (~0.743s)
const MAX_AI_QUEUE_SAMPLES = 44100 * 6;

class SafaaVocalProcessor extends AudioWorkletProcessor {
  private enabled = true;
  private aiReady = false;

  // 35 Hz DC blocker state
  private dcPrevInL = 0;
  private dcPrevInR = 0;
  private dcPrevOutL = 0;
  private dcPrevOutR = 0;

  // Meter telemetry
  private meterSamples = 0;
  private meterEnergy = 0;

  // AI Spleeter step collector & output queue
  private inBufL = new Float32Array(AI_STEP_SAMPLES);
  private inBufR = new Float32Array(AI_STEP_SAMPLES);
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
        const nextEnabled = Boolean(msg.enabled);
        if (!nextEnabled && this.enabled) {
          this.resetAiBuffers();
        }
        this.enabled = nextEnabled;
        if (typeof msg.aiReady === "boolean") {
          if (!msg.aiReady && this.aiReady) {
            this.resetAiBuffers();
          }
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

    if (!this.enabled || !this.aiReady) {
      for (let i = 0; i < len; i++) {
        outL[i] = inL[i];
        outR[i] = inR[i];
        this.meterEnergy += 0.5 * (inL[i] * inL[i] + inR[i] * inR[i]);
      }
      this.reportMeter(len);
      return true;
    }

    for (let i = 0; i < len; i++) {
      this.inBufL[this.inFilled] = inL[i];
      this.inBufR[this.inFilled] = inR[i];
      this.inFilled++;
      if (this.inFilled === AI_STEP_SAMPLES) {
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
        this.inFilled = 0;
      }
    }

    for (let i = 0; i < len; i++) {
      if (this.outQueuedSamples > 0) {
        const pair = this.dequeueAiSample();
        if (pair) {
          const [cleanL, cleanR] = this.applyDcBlock(pair[0], pair[1]);
          outL[i] = cleanL;
          outR[i] = cleanR;
          this.meterEnergy += 0.5 * (cleanL * cleanL + cleanR * cleanR);
          continue;
        }
      }
      // Gentle clean bypass (attenuated during 0.74s initial fill, zero telephone EQ distortion)
      outL[i] = inL[i] * 0.25;
      outR[i] = inR[i] * 0.25;
      this.meterEnergy += 0.5 * (outL[i] * outL[i] + outR[i] * outR[i]);
      if (this.aiActiveHold > 0) this.aiActiveHold--;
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
        aiStreaming: this.enabled && this.aiReady && this.aiActiveHold > 0,
      });
      this.meterSamples = 0;
      this.meterEnergy = 0;
    }
  }
}

registerProcessor("safaa-vocal-processor", SafaaVocalProcessor);
