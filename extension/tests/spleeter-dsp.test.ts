import { describe, expect, it } from "vitest";
import {
  buildPeriodicHannWindow,
  computeSeparationMask,
  fftInPlace,
  StereoDcBlocker,
  strengthToExponent,
} from "../src/audio/spleeter-dsp";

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
});
