export const SPLEETER_SAMPLE_RATE = 44100;
export const SPLEETER_FFT = 4096;
export const SPLEETER_HOP = 1024;
export const SPLEETER_BINS = 1024;
export const SPLEETER_FIRST_FRAMES = 64;
export const SPLEETER_WINDOW = SPLEETER_FIRST_FRAMES * SPLEETER_HOP; // 65,536 (~1.486s)
export const SPLEETER_STEP_FRAMES = 32;
export const SPLEETER_STEP_SAMPLES = SPLEETER_STEP_FRAMES * SPLEETER_HOP; // 32,768 (~0.743s)
export const SPLEETER_RIGHT_LOOKAHEAD = 2 * SPLEETER_HOP; // 2,048 (~46ms)
export const SPLEETER_SLICE_START = 30 * SPLEETER_HOP; // 30,720
export const SPLEETER_CROSSFADE = 1024; // ~23ms smooth crossfade between consecutive windows

/**
 * Smooth continuous Wiener separation mask matching Safaa Android `MusiclessAudioProcessor.java` v8.2
 * (`Balanced` = 2.0, `Strong` = 2.6, `Maximum` = 3.2), eliminating discontinuous frame buzz.
 */
export function computeSeparationMask(
  vocalMag: number,
  musicMag: number,
  exponent: number,
): number {
  const v = Math.max(0, vocalMag);
  const a = Math.max(0, musicMag);
  if (exponent <= 2.05) {
    return (v + 5e-11) / (v + 2 * a + 1e-10);
  }
  const sum = v + a;
  if (sum <= 1e-10) {
    return 1.0;
  }
  const vn = v / sum;
  const an = a / sum;
  if (exponent >= 3.0) {
    const vp = vn * vn * vn;
    const ap = an * an * an;
    return vp / (vp + 4.5 * ap + 1e-12);
  }
  const vp = vn * vn * Math.sqrt(vn);
  const ap = an * an * Math.sqrt(an);
  return vp / (vp + 2.8 * ap + 1e-12);
}

/**
 * Converts suppression setting label to Wiener exponent.
 */
export function strengthToExponent(strength: "balanced" | "strong" | "max"): number {
  switch (strength) {
    case "balanced":
      return 2.0;
    case "max":
      return 3.2;
    case "strong":
    default:
      return 2.6;
  }
}

/**
 * 35 Hz first-order high-pass DC-blocking filter (matches `MusiclessAudioProcessor.java` `a = 0.995f`)
 * to remove sub-audible bias and neural hum without touching voice fundamentals (> 80 Hz).
 */
export class StereoDcBlocker {
  private prevInL = 0;
  private prevInR = 0;
  private prevOutL = 0;
  private prevOutR = 0;
  private readonly a = 0.995;

  reset(): void {
    this.prevInL = 0;
    this.prevInR = 0;
    this.prevOutL = 0;
    this.prevOutR = 0;
  }

  processSample(inL: number, inR: number): [number, number] {
    const outL = this.a * (this.prevOutL + inL - this.prevInL);
    const outR = this.a * (this.prevOutR + inR - this.prevInR);
    this.prevInL = inL;
    this.prevInR = inR;
    this.prevOutL = outL;
    this.prevOutR = outR;
    return [outL, outR];
  }
}

/**
 * Creates a periodic Hann window of length `n` (matches Torch/Spleeter STFT).
 */
export function buildPeriodicHannWindow(n = SPLEETER_FFT): Float32Array {
  const win = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    win[i] = 0.5 * (1 - Math.cos((2 * Math.PI * i) / n));
  }
  return win;
}

/**
 * In-place radix-2 Cooley-Tukey complex FFT (`re` & `im` length must be power of two).
 */
export function fftInPlace(re: Float32Array, im: Float32Array, inverse = false): void {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) {
      j ^= bit;
    }
    j ^= bit;
    if (i < j) {
      [re[i], re[j]] = [re[j], re[i]];
      [im[i], im[j]] = [im[j], im[i]];
    }
  }

  const dir = inverse ? 1 : -1;
  for (let len = 2; len <= n; len <<= 1) {
    const half = len >> 1;
    const angle = (dir * 2 * Math.PI) / len;
    const wStepRe = Math.cos(angle);
    const wStepIm = Math.sin(angle);
    for (let i = 0; i < n; i += len) {
      let wRe = 1;
      let wIm = 0;
      for (let k = 0; k < half; k++) {
        const even = i + k;
        const odd = even + half;
        const tRe = wRe * re[odd] - wIm * im[odd];
        const tIm = wRe * im[odd] + wIm * re[odd];
        re[odd] = re[even] - tRe;
        im[odd] = im[even] - tIm;
        re[even] += tRe;
        im[even] += tIm;
        const nextWRe = wRe * wStepRe - wIm * wStepIm;
        wIm = wRe * wStepIm + wIm * wStepRe;
        wRe = nextWRe;
      }
    }
  }

  if (inverse) {
    const invN = 1 / n;
    for (let i = 0; i < n; i++) {
      re[i] *= invN;
      im[i] *= invN;
    }
  }
}

const BIT_REVERSED = (() => {
  const bits = Math.round(Math.log2(SPLEETER_FFT));
  const tbl = new Int32Array(SPLEETER_FFT);
  for (let i = 0; i < SPLEETER_FFT; i++) {
    let rev = 0;
    let x = i;
    for (let b = 0; b < bits; b++) {
      rev = (rev << 1) | (x & 1);
      x >>= 1;
    }
    tbl[i] = rev;
  }
  return tbl;
})();

function buildTwiddles(inverse: boolean): Float64Array {
  const table = new Float64Array(2 * SPLEETER_FFT);
  for (let size = 2; size <= SPLEETER_FFT; size <<= 1) {
    const angle = ((inverse ? 2 : -2) * Math.PI) / size;
    const wr = Math.cos(angle);
    const wi = Math.sin(angle);
    let cr = 1;
    let ci = 0;
    for (let i = size; i < 2 * size; i += 2) {
      table[i] = cr;
      table[i + 1] = ci;
      const next = cr * wr - ci * wi;
      ci = cr * wi + ci * wr;
      cr = next;
    }
  }
  return table;
}

const TWIDDLES_FORWARD = buildTwiddles(false);
const TWIDDLES_INVERSE = buildTwiddles(true);

/**
 * Exact TypeScript port of Safaa Android `MusiclessDsp.java`:
 * - Packed dual-channel real FFT (`Z = L + iR`, conjugate unpacking)
 * - Mirror-reflection centered STFT across `frames + 1` frames (`f * HOP - FFT / 2`)
 * - RMS gain normalization (`clamp(10^-1.2 / (rms + 1e-9), 10^-1.5, 10^1.5)`)
 * - Magnitude tensor layout **`[2, 1, frames, 1024]`** required by `vocals.onnx`/`accompaniment.onnx`
 */
export class SpleeterDsp {
  readonly frames: number;
  readonly window: number;
  private readonly hann = new Float64Array(SPLEETER_FFT);
  private readonly re = new Float64Array(SPLEETER_FFT);
  private readonly im = new Float64Array(SPLEETER_FFT);
  private readonly spec: Float32Array;
  private readonly magnitude: Float32Array;
  private readonly weights: Float64Array;
  private readonly outputL: Float64Array;
  private readonly outputR: Float64Array;
  private readonly resultL: Float32Array;
  private readonly resultR: Float32Array;

  constructor(frames = SPLEETER_FIRST_FRAMES) {
    this.frames = frames;
    this.window = frames * SPLEETER_HOP;
    for (let i = 0; i < SPLEETER_FFT; i++) {
      this.hann[i] = 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / SPLEETER_FFT);
    }
    this.spec = new Float32Array(4 * (frames + 1) * SPLEETER_BINS);
    this.magnitude = new Float32Array(2 * frames * SPLEETER_BINS);
    this.weights = new Float64Array(this.window);
    this.outputL = new Float64Array(this.window);
    this.outputR = new Float64Array(this.window);
    this.resultL = new Float32Array(this.window);
    this.resultR = new Float32Array(this.window);

    for (let f = 0; f <= frames; f++) {
      for (let i = 0; i < SPLEETER_FFT; i++) {
        const at = f * SPLEETER_HOP - SPLEETER_FFT / 2 + i;
        if (at >= 0 && at < this.window) {
          this.weights[at] += this.hann[i] * this.hann[i];
        }
      }
    }
  }

  private fftRaw(inverse: boolean): void {
    const re = this.re;
    const im = this.im;
    for (let i = 1; i < SPLEETER_FFT; i++) {
      const j = BIT_REVERSED[i];
      if (i < j) {
        const tr = re[i];
        re[i] = re[j];
        re[j] = tr;
        const ti = im[i];
        im[i] = im[j];
        im[j] = ti;
      }
    }
    const table = inverse ? TWIDDLES_INVERSE : TWIDDLES_FORWARD;
    for (let size = 2; size <= SPLEETER_FFT; size <<= 1) {
      const half = size >> 1;
      for (let start = 0; start < SPLEETER_FFT; start += size) {
        for (let j = 0; j < half; j++) {
          const cr = table[size + 2 * j];
          const ci = table[size + 2 * j + 1];
          const a = start + j;
          const b = a + half;
          const tr = re[b] * cr - im[b] * ci;
          const ti = re[b] * ci + im[b] * cr;
          re[b] = re[a] - tr;
          im[b] = im[a] - ti;
          re[a] += tr;
          im[a] += ti;
        }
      }
    }
  }

  analyze(
    left: Float32Array,
    right: Float32Array,
  ): { spec: Float32Array; magnitude: Float32Array; gain: number } {
    const { frames, window, hann, re, im, spec, magnitude } = this;
    let sum = 0;
    for (let i = 0; i < window; i++) {
      const l = left[i] ?? 0;
      const r = right[i] ?? 0;
      sum += l * l + r * r;
    }
    const rms = Math.sqrt(sum / (window * 2));
    const minGain = Math.pow(10, -1.5);
    const maxGain = Math.pow(10, 1.5);
    const gain = Math.max(minGain, Math.min(maxGain, Math.pow(10, -1.2) / (rms + 1e-9)));

    const rightSpec = (frames + 1) * SPLEETER_BINS * 2;
    const rightMag = frames * SPLEETER_BINS;

    for (let f = 0; f <= frames; f++) {
      const baseAt = f * SPLEETER_HOP - SPLEETER_FFT / 2;
      for (let i = 0; i < SPLEETER_FFT; i++) {
        let at = baseAt + i;
        if (at < 0) at = -at;
        else if (at >= window) at = 2 * (window - 1) - at;
        re[i] = (left[at] ?? 0) * hann[i];
        im[i] = (right[at] ?? 0) * hann[i];
      }
      this.fftRaw(false);
      for (let k = 0; k < SPLEETER_BINS; k++) {
        const mirror = (SPLEETER_FFT - k) & (SPLEETER_FFT - 1);
        const lr = (re[k] + re[mirror]) * 0.5;
        const li = (im[k] - im[mirror]) * 0.5;
        const rr = (im[k] + im[mirror]) * 0.5;
        const ri = (re[mirror] - re[k]) * 0.5;
        const bin = f * SPLEETER_BINS + k;
        const at = bin * 2;
        spec[at] = lr;
        spec[at + 1] = li;
        spec[at + rightSpec] = rr;
        spec[at + rightSpec + 1] = ri;
        if (f < frames) {
          magnitude[bin] = Math.hypot(lr, li) * gain;
          magnitude[bin + rightMag] = Math.hypot(rr, ri) * gain;
        }
      }
    }

    return { spec, magnitude, gain };
  }

  synthesize(spec: Float32Array, mask: Float32Array): { left: Float32Array; right: Float32Array } {
    const { frames, window, hann, re, im, outputL, outputR, weights, resultL, resultR } = this;
    outputL.fill(0);
    outputR.fill(0);
    const rightSpec = (frames + 1) * SPLEETER_BINS * 2;
    const rightMask = frames * SPLEETER_BINS;

    for (let f = 0; f <= frames; f++) {
      re.fill(0, SPLEETER_BINS, SPLEETER_FFT - SPLEETER_BINS + 1);
      im.fill(0, SPLEETER_BINS, SPLEETER_FFT - SPLEETER_BINS + 1);
      const specStart = f * SPLEETER_BINS * 2;
      const maskStart = Math.min(f, frames - 1) * SPLEETER_BINS;

      re[0] = spec[specStart] * mask[maskStart];
      im[0] = spec[specStart + rightSpec] * mask[maskStart + rightMask];

      for (let k = 1; k < SPLEETER_BINS; k++) {
        const at = specStart + k * 2;
        const ml = mask[maskStart + k];
        const mr = mask[maskStart + k + rightMask];
        const lr = spec[at] * ml;
        const li = spec[at + 1] * ml;
        const rr = spec[at + rightSpec] * mr;
        const ri = spec[at + rightSpec + 1] * mr;
        re[k] = lr - ri;
        im[k] = li + rr;
        re[SPLEETER_FFT - k] = lr + ri;
        im[SPLEETER_FFT - k] = rr - li;
      }

      this.fftRaw(true);

      const baseAt = f * SPLEETER_HOP - SPLEETER_FFT / 2;
      const invFft = 1 / SPLEETER_FFT;
      for (let i = 0; i < SPLEETER_FFT; i++) {
        const at = baseAt + i;
        if (at < 0 || at >= window) continue;
        const winInv = hann[i] * invFft;
        outputL[at] += re[i] * winInv;
        outputR[at] += im[i] * winInv;
      }
    }

    for (let i = 0; i < window; i++) {
      const w = weights[i] > 1e-11 ? weights[i] : 1;
      resultL[i] = outputL[i] / w;
      resultR[i] = outputR[i] / w;
    }

    return { left: resultL, right: resultR };
  }
}

export type MaskPredictorFn = (
  magnitude: Float32Array,
  shape: [2, 1, number, number],
) => Promise<Float32Array>;

/**
 * Rolling 64-frame (65,536-sample) Spleeter stream operating in 32-frame (32,768-sample) steps.
 * Each step slides the incoming step into the right half of the 64-frame window, computes the
 * `[2, 1, 64, 1024]` Spleeter mask with left+right context, slices the clean interior band
 * `[30*1024 .. 62*1024)`, linearly crossfades the 1024-sample seam, and removes sub-35Hz DC hum.
 */
export class RollingSpleeterStream {
  private readonly ringL = new Float32Array(SPLEETER_WINDOW);
  private readonly ringR = new Float32Array(SPLEETER_WINDOW);
  private tailL: Float32Array | null = null;
  private tailR: Float32Array | null = null;
  private readonly dcBlocker = new StereoDcBlocker();
  private readonly dsp = new SpleeterDsp(SPLEETER_FIRST_FRAMES);
  private lastToken = -1;

  reset(): void {
    this.ringL.fill(0);
    this.ringR.fill(0);
    this.tailL = null;
    this.tailR = null;
    this.dcBlocker.reset();
  }

  async processStep(
    inL: Float32Array,
    inR: Float32Array,
    token: number,
    predictMask: MaskPredictorFn,
  ): Promise<{ outL: Float32Array; outR: Float32Array }> {
    if (token !== this.lastToken) {
      this.reset();
      this.lastToken = token;
    }

    // Slide left half out and append the new 32-frame step into [32*1024 .. 64*1024)
    this.ringL.copyWithin(0, SPLEETER_STEP_SAMPLES, SPLEETER_WINDOW);
    this.ringR.copyWithin(0, SPLEETER_STEP_SAMPLES, SPLEETER_WINDOW);
    const writeStart = SPLEETER_WINDOW - SPLEETER_STEP_SAMPLES;
    this.ringL.fill(0, writeStart, SPLEETER_WINDOW);
    this.ringR.fill(0, writeStart, SPLEETER_WINDOW);
    const copyLen = Math.min(SPLEETER_STEP_SAMPLES, inL.length);
    this.ringL.set(inL.subarray(0, copyLen), writeStart);
    this.ringR.set(inR.subarray(0, copyLen), writeStart);

    const { spec, magnitude } = this.dsp.analyze(this.ringL, this.ringR);
    const mask = await predictMask(magnitude, [2, 1, SPLEETER_FIRST_FRAMES, SPLEETER_BINS]);
    const synth = this.dsp.synthesize(spec, mask);

    const outL = new Float32Array(SPLEETER_STEP_SAMPLES);
    const outR = new Float32Array(SPLEETER_STEP_SAMPLES);
    outL.set(synth.left.subarray(SPLEETER_SLICE_START, SPLEETER_SLICE_START + SPLEETER_STEP_SAMPLES));
    outR.set(synth.right.subarray(SPLEETER_SLICE_START, SPLEETER_SLICE_START + SPLEETER_STEP_SAMPLES));

    if (this.tailL && this.tailR) {
      for (let i = 0; i < SPLEETER_CROSSFADE; i++) {
        const fade = (i + 0.5) / SPLEETER_CROSSFADE;
        const keep = 1 - fade;
        outL[i] = this.tailL[i] * keep + outL[i] * fade;
        outR[i] = this.tailR[i] * keep + outR[i] * fade;
      }
    }

    const tailStart = SPLEETER_SLICE_START + SPLEETER_STEP_SAMPLES;
    this.tailL = synth.left.slice(tailStart, tailStart + SPLEETER_CROSSFADE);
    this.tailR = synth.right.slice(tailStart, tailStart + SPLEETER_CROSSFADE);

    for (let i = 0; i < SPLEETER_STEP_SAMPLES; i++) {
      const [cl, cr] = this.dcBlocker.processSample(outL[i], outR[i]);
      outL[i] = Math.max(-1, Math.min(1, cl));
      outR[i] = Math.max(-1, Math.min(1, cr));
    }

    return { outL, outR };
  }
}

/**
 * Linearly resamples stereo audio buffers when AudioContext sample rate differs from 44,100 Hz.
 */
export function resampleStereoLinear(
  left: Float32Array,
  right: Float32Array,
  srcRate: number,
  dstRate: number,
): { left: Float32Array; right: Float32Array } {
  if (!srcRate || !dstRate || srcRate === dstRate || left.length === 0) {
    return { left, right };
  }
  const outLen = Math.max(1, Math.round((left.length * dstRate) / srcRate));
  const outL = new Float32Array(outLen);
  const outR = new Float32Array(outLen);
  const ratio = (left.length - 1) / Math.max(1, outLen - 1);
  for (let i = 0; i < outLen; i++) {
    const pos = i * ratio;
    const idx = Math.floor(pos);
    const frac = pos - idx;
    const nextIdx = Math.min(left.length - 1, idx + 1);
    outL[i] = left[idx] + (left[nextIdx] - left[idx]) * frac;
    outR[i] = right[idx] + (right[nextIdx] - right[idx]) * frac;
  }
  return { left: outL, right: outR };
}
