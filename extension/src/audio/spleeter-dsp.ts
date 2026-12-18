export const SPLEETER_SAMPLE_RATE = 44100;
export const SPLEETER_FFT = 4096;
export const SPLEETER_HOP = 1024;
export const SPLEETER_BINS = 1024;
export const SPLEETER_FIRST_FRAMES = 64;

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
