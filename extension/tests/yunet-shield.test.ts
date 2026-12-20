import { describe, expect, it } from "vitest";
import {
  evaluateEnsembleFrameCues,
  extractExplicitNsfwBoxes,
  NUDENET_CLASSES,
} from "../src/vision/nudenet-decoder";
import {
  computeFrameLumaDiff,
  decideEnsemble,
  decodeYuNetOutputs,
  evaluateSmartVisualShield,
  expandFemaleFaceToPersonBox,
  filterValidFaces,
  MIN_FACE_PX,
  YUNET_DEFAULT_SCORE,
  YUNET_SIDE,
  YUNET_STRIDES,
} from "../src/vision/yunet-decoder";

describe("Smart YuNet + InsightFace GenderAge Visual Shield", () => {
  it("decodes YuNet anchor-free outputs and applies NMS", () => {
    const cls = YUNET_STRIDES.map((s) => new Float32Array((YUNET_SIDE / s) ** 2));
    const obj = YUNET_STRIDES.map((s) => new Float32Array((YUNET_SIDE / s) ** 2));
    const box = YUNET_STRIDES.map((s) => new Float32Array(((YUNET_SIDE / s) ** 2) * 4));

    // Place strong face candidate at stride 16 (cols = 40), row = 10, col = 20 -> idx = 420
    const idx = 10 * 40 + 20;
    cls[1][idx] = 0.92;
    obj[1][idx] = 0.9;
    box[1][idx * 4 + 0] = 0; // dx
    box[1][idx * 4 + 1] = 0; // dy
    box[1][idx * 4 + 2] = Math.log(4); // bw = 4 * 16 = 64
    box[1][idx * 4 + 3] = Math.log(5); // bh = 5 * 16 = 80

    // Overlapping weaker face right next to it (should be suppressed by NMS)
    const idx2 = 10 * 40 + 21;
    cls[1][idx2] = 0.72;
    obj[1][idx2] = 0.7;
    box[1][idx2 * 4 + 0] = 0;
    box[1][idx2 * 4 + 1] = 0;
    box[1][idx2 * 4 + 2] = Math.log(4);
    box[1][idx2 * 4 + 3] = Math.log(5);

    const decoded = decodeYuNetOutputs(cls, obj, box, 640, 360, 0.58, 0.3);
    expect(decoded).toHaveLength(1);
    expect(decoded[0].score).toBeGreaterThan(0.85);
    expect(decoded[0].left).toBeCloseTo((320 - 32) / 640, 2);
  });

  it("filters out tiny background noise (< 14px or < 4.5% height) so icons never false-trigger", () => {
    const valid = { score: 0.9, left: 0.2, top: 0.2, right: 0.35, bottom: 0.45 };
    const tiny = { score: 0.85, left: 0.8, top: 0.8, right: 0.81, bottom: 0.82 }; // ~3x3.6 px in 320x180
    const filtered = filterValidFaces([valid, tiny], 320, 180, 0.5);
    expect(filtered).toEqual([valid]);
  });

  it("skips unchanged frames using fast luma diff while detecting scene cuts", () => {
    const f1 = new Uint8ClampedArray(32 * 18 * 4).fill(100);
    const f2 = new Uint8ClampedArray(32 * 18 * 4).fill(100);
    const f3 = new Uint8ClampedArray(32 * 18 * 4).fill(160);
    expect(computeFrameLumaDiff(null, f1)).toBe(255);
    expect(computeFrameLumaDiff(f1, f2)).toBe(0);
    expect(computeFrameLumaDiff(f1, f3)).toBeGreaterThan(25);
  });

  it("keeps bearded men and sheikhs 100% clear while veiling women with expanded person boxes", () => {
    const sheikh = { score: 0.93, left: 0.15, top: 0.12, right: 0.32, bottom: 0.38 };
    const woman = { score: 0.89, left: 0.58, top: 0.18, right: 0.72, bottom: 0.42 };

    // Male thumbnail -> BLUR=false
    const maleOnly = evaluateSmartVisualShield(
      [{ face: sheikh, femaleProb: 0.002, age: 42 }],
      [],
      "balanced",
      true,
    );
    expect(maleOnly.shouldBlur).toBe(false);

    // Mixed thumbnail -> veils ONLY the woman with expanded head+torso box, never the sheikh
    const mixed = evaluateSmartVisualShield(
      [
        { face: sheikh, femaleProb: 0.003, age: 38 },
        { face: woman, femaleProb: 0.88, age: 27 },
      ],
      [],
      "balanced",
      true,
    );
    expect(mixed.shouldBlur).toBe(true);
    expect(mixed.fullFrame).toBe(false);
    expect(mixed.boxes).toHaveLength(1);
    const expanded = expandFemaleFaceToPersonBox(woman);
    expect(mixed.boxes[0]).toEqual(expanded);
    expect(mixed.boxes[0].left).toBeGreaterThan(sheikh.right); // Sheikh stays cleanly unmasked
  });

  it("never triggers explicit NSFW on covered men's clothes (only exposed awrah)", () => {
    const clothed = {
      meta: NUDENET_CLASSES[16], // FEMALE_BREAST_COVERED (often fires falsely on men's shirts)
      score: 0.85,
      left: 0.2,
      top: 0.4,
      right: 0.6,
      bottom: 0.8,
    };
    const exposed = {
      meta: NUDENET_CLASSES[3], // FEMALE_BREAST_EXPOSED
      score: 0.72,
      left: 0.2,
      top: 0.4,
      right: 0.6,
      bottom: 0.8,
    };

    expect(extractExplicitNsfwBoxes([clothed], "balanced")).toHaveLength(0);
    expect(extractExplicitNsfwBoxes([clothed, exposed], "balanced")).toHaveLength(1);

    const nsfwVerdict = evaluateSmartVisualShield(
      [],
      extractExplicitNsfwBoxes([exposed], "balanced"),
      "balanced",
      true,
    );
    expect(nsfwVerdict.shouldBlur).toBe(true);
    expect(nsfwVerdict.fullFrame).toBe(true);
  });

  it("corroborates bearded sheikhs via FACE_MALE while catching unmatched profile & body-only women", () => {
    expect(YUNET_DEFAULT_SCORE).toBeCloseTo(0.44, 2);
    expect(MIN_FACE_PX).toBe(24);

    // Bearded sheikh in ghutra: ambiguous InsightFace (0.44) + strong NudeNet FACE_MALE (0.82) -> +1 (spare!)
    expect(decideEnsemble(0.44, 0.05, 0.82, false, 0.58, 0.48)).toBe(1);
    // Profile woman detected only by NudeNet -> -1 (cover!)
    expect(decideEnsemble(Number.NaN, 0.58, 0.05, false, 0.58, 0.48)).toBe(-1);
    // Female body beneath face overrides ambiguous male face -> -1 (cover!)
    expect(decideEnsemble(0.2, 0, 0.4, true, 0.58, 0.48)).toBe(-1);

    const cues = evaluateEnsembleFrameCues(
      [{ left: 0.1, top: 0.1, right: 0.3, bottom: 0.4 }],
      [
        { meta: NUDENET_CLASSES[12], score: 0.85, left: 0.1, top: 0.1, right: 0.3, bottom: 0.4 }, // FACE_MALE
        { meta: NUDENET_CLASSES[1], score: 0.62, left: 0.6, top: 0.15, right: 0.8, bottom: 0.45 }, // unmatched FACE_FEMALE
        { meta: NUDENET_CLASSES[16], score: 0.65, left: 0.58, top: 0.45, right: 0.84, bottom: 0.78 }, // female torso
      ],
      "strict",
    );
    expect(cues.perFaceMaleScore[0]).toBeCloseTo(0.85, 2);
    expect(cues.perFaceFemaleScore[0]).toBe(0);
    expect(cues.perFaceHasFemaleBody[0]).toBe(false);
    expect(cues.extraForcedBoxes.length).toBe(2);
  });
});
