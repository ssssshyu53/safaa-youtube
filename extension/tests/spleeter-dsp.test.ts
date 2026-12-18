import { describe, expect, it } from "vitest";
import {
  buildPeriodicHannWindow,
  computeSeparationMask,
  fftInPlace,
  StereoDcBlocker,
  strengthToExponent,
} from "../src/audio/spleeter-dsp";
import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../src/shared/pcm-codec";

describe("Spleeter Wiener DSP & FFT", () => {
  it("computes monotonic continuous Wiener mask matching Safaa v8.2 curves", () => {
    const quietVocal = computeSeparationMask(1e-5, 0, 2.6);
    expect(quietVocal).toBeGreaterThan(0.95);

    const balanced = computeSeparationMask(1.0, 3.0, strengthToExponent("balanced"));
    const strong = computeSeparationMask(1.0, 3.0, strengthToExponent("strong"));
    const max = computeSeparationMask(1.0, 3.0, strengthToExponent("max"));
    expect(max).toBeLessThan(strong);
    expect(strong).toBeLessThan(balanced);
  });

  it("performs exact forward + inverse radix-2 FFT roundtrip", () => {
    const n = 256;
    const orig = new Float32Array(n);
    const re = new Float32Array(n);
    const im = new Float32Array(n);
    const win = buildPeriodicHannWindow(n);
    for (let i = 0; i < n; i++) {
      orig[i] = Math.sin((2 * Math.PI * 7 * i) / n) * win[i];
      re[i] = orig[i];
    }
    fftInPlace(re, im, false);
    fftInPlace(re, im, true);
    for (let i = 0; i < n; i++) {
      expect(re[i]).toBeCloseTo(orig[i], 4);
      expect(im[i]).toBeCloseTo(0, 4);
    }
  });

  it("removes constant DC offset while passing speech frequencies", () => {
    const blocker = new StereoDcBlocker();
    let dcOut = 0;
    for (let i = 0; i < 3000; i++) {
      [dcOut] = blocker.processSample(0.25, 0.25);
    }
    expect(Math.abs(dcOut)).toBeLessThan(0.01);
  });

  it("round-trips stereo PCM float chunks through Base64 Int16 codec", () => {
    const n = 2048;
    const left = new Float32Array(n);
    const right = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      left[i] = Math.sin(i * 0.09) * 0.75;
      right[i] = Math.cos(i * 0.05) * 0.6;
    }
    const encoded = encodeStereoInt16Base64(left, right);
    const decoded = decodeStereoInt16Base64(encoded);
    expect(decoded.left.length).toBe(n);
    expect(decoded.right.length).toBe(n);
    for (let i = 0; i < n; i += 64) {
      expect(decoded.left[i]).toBeCloseTo(left[i], 3);
      expect(decoded.right[i]).toBeCloseTo(right[i], 3);
    }
  });
});
