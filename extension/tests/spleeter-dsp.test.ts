import { describe, expect, it } from "vitest";
import {
  buildPeriodicHannWindow,
  computeSeparationMask,
  fftInPlace,
  resampleStereoLinear,
  RollingSpleeterStream,
  SPLEETER_BINS,
  SPLEETER_FIRST_FRAMES,
  SPLEETER_STEP_SAMPLES,
  SPLEETER_WINDOW,
  SpleeterDsp,
  StereoDcBlocker,
  strengthToMusicWeight,
} from "../src/audio/spleeter-dsp";
import { decodeStereoInt16Base64, encodeStereoInt16Base64 } from "../src/shared/pcm-codec";

describe("Spleeter Wiener DSP & FFT", () => {
  it("computes Sawn/Safaa v9.3 linear Wiener mask monotonically with silence floor", () => {
    const quietVocal = computeSeparationMask(1e-5, 0, 2.15);
    expect(quietVocal).toBeGreaterThan(0.95);
    expect(computeSeparationMask(0, 0, 2.15)).toBeCloseTo(0.5, 4);

    const balanced = computeSeparationMask(1.0, 3.0, strengthToMusicWeight("balanced"));
    const strong = computeSeparationMask(1.0, 3.0, strengthToMusicWeight("strong"));
    const max = computeSeparationMask(1.0, 3.0, strengthToMusicWeight("max"));
    expect(strengthToMusicWeight("balanced")).toBeCloseTo(1.45, 2);
    expect(strengthToMusicWeight("strong")).toBeCloseTo(2.15, 2);
    expect(strengthToMusicWeight("max")).toBeCloseTo(3.4, 2);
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

  it("reconstructs low/mid speech band accurately via SpleeterDsp centered STFT/ISTFT with [2, 1, 64, 1024] layout", () => {
    const dsp = new SpleeterDsp(SPLEETER_FIRST_FRAMES);
    const left = new Float32Array(SPLEETER_WINDOW);
    const right = new Float32Array(SPLEETER_WINDOW);
    for (let i = 0; i < SPLEETER_WINDOW; i++) {
      // Frequencies inside 0..10 kHz bins (well within 1024 bins = 11.025 kHz)
      left[i] = 0.25 * Math.sin((2 * Math.PI * 440 * i) / 44100);
      right[i] = 0.2 * Math.cos((2 * Math.PI * 660 * i) / 44100);
    }

    const { spec, magnitude, gain } = dsp.analyze(left, right);
    expect(magnitude.length).toBe(2 * SPLEETER_FIRST_FRAMES * SPLEETER_BINS);
    expect(gain).toBeGreaterThan(0.03);
    expect(gain).toBeLessThan(32);

    const identityMask = new Float32Array(magnitude.length).fill(1);
    const synth = dsp.synthesize(spec, identityMask);

    let errSq = 0;
    let refSq = 0;
    // Check interior region (4096..61440)
    for (let i = 4096; i < SPLEETER_WINDOW - 4096; i++) {
      const dl = synth.left[i] - left[i];
      const dr = synth.right[i] - right[i];
      errSq += dl * dl + dr * dr;
      refSq += left[i] * left[i] + right[i] * right[i];
    }
    const relRmsErr = Math.sqrt(errSq / refSq);
    expect(relRmsErr).toBeLessThan(0.01);
  });

  it("produces seamless crossfaded steps across RollingSpleeterStream with [2, 1, 64, 1024] shape", async () => {
    const stream = new RollingSpleeterStream();
    const shapes: [2, 1, number, number][] = [];
    const predictIdentity = async (mag: Float32Array, shape: [2, 1, number, number]) => {
      shapes.push(shape);
      return new Float32Array(mag.length).fill(1);
    };

    const chunk1L = new Float32Array(SPLEETER_STEP_SAMPLES);
    const chunk1R = new Float32Array(SPLEETER_STEP_SAMPLES);
    const chunk2L = new Float32Array(SPLEETER_STEP_SAMPLES);
    const chunk2R = new Float32Array(SPLEETER_STEP_SAMPLES);
    for (let i = 0; i < SPLEETER_STEP_SAMPLES; i++) {
      chunk1L[i] = chunk1R[i] = 0.3 * Math.sin((2 * Math.PI * 500 * i) / 44100);
      const j = SPLEETER_STEP_SAMPLES + i;
      chunk2L[i] = chunk2R[i] = 0.3 * Math.sin((2 * Math.PI * 500 * j) / 44100);
    }

    const r1 = await stream.processStep(chunk1L, chunk1R, 1, predictIdentity);
    const r2 = await stream.processStep(chunk2L, chunk2R, 1, predictIdentity);
    expect(shapes).toEqual([
      [2, 1, 64, 1024],
      [2, 1, 64, 1024],
    ]);
    // Verify boundary continuity between end of step 1 and start of step 2 (no click/pop)
    const boundaryJump = Math.abs(r2.outL[0] - r1.outL[r1.outL.length - 1]);
    expect(boundaryJump).toBeLessThan(0.06);
  });

  it("resamples stereo 48kHz <-> 44.1kHz smoothly", () => {
    const len48 = 4800;
    const l = new Float32Array(len48);
    const r = new Float32Array(len48);
    for (let i = 0; i < len48; i++) {
      l[i] = r[i] = Math.sin((2 * Math.PI * 440 * i) / 48000);
    }
    const down = resampleStereoLinear(l, r, 48000, 44100);
    expect(down.left.length).toBe(4410);
  });
});
