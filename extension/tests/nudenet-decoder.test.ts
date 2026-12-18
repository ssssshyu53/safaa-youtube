import { describe, expect, it } from "vitest";
import {
  decodeYoloV8Output,
  evaluateVisualShield,
  NUDENET_CLASSES,
  softmaxFemaleProbability,
} from "../src/vision/nudenet-decoder";

describe("NudeNet v3 & GenderAge Visual Shield logic", () => {
  it("decodes YOLOv8 [1, 22, 2100] square-letterbox detections with NMS", () => {
    const numChannels = 22;
    const numAnchors = 2100;
    const flat = new Float32Array(numChannels * numAnchors);

    // Put FACE_FEMALE (class index 1 -> channel 5) at anchor 42 in 16:9 image (640x360)
    // In 320x320 top-left letterbox, 640x360 occupies [0..320] x [0..180]
    flat[0 * numAnchors + 42] = 160; // cx -> 0.50 normalized
    flat[1 * numAnchors + 42] = 90;  // cy -> 0.50 normalized
    flat[2 * numAnchors + 42] = 64;  // w  -> 0.20 normalized
    flat[3 * numAnchors + 42] = 36;  // h  -> 0.20 normalized
    flat[(4 + 1) * numAnchors + 42] = 0.88;

    // Put overlapping duplicate at anchor 43 (should be suppressed by NMS)
    flat[0 * numAnchors + 43] = 161;
    flat[1 * numAnchors + 43] = 91;
    flat[2 * numAnchors + 43] = 64;
    flat[3 * numAnchors + 43] = 36;
    flat[(4 + 1) * numAnchors + 43] = 0.72;

    const dets = decodeYoloV8Output(flat, numChannels, numAnchors, 640, 360, 0.25, 0.45);
    expect(dets).toHaveLength(1);
    expect(dets[0].meta.label).toBe("FACE_FEMALE");
    expect(dets[0].left).toBeCloseTo(0.4, 2);
    expect(dets[0].top).toBeCloseTo(0.4, 2);
    expect(dets[0].right).toBeCloseTo(0.6, 2);
    expect(dets[0].bottom).toBeCloseTo(0.6, 2);
  });

  it("uses InsightFace gender probability to prevent false positives on men", () => {
    const faceDet = {
      meta: NUDENET_CLASSES[1], // FACE_FEMALE
      score: 0.52,
      left: 0.3,
      top: 0.1,
      right: 0.5,
      bottom: 0.4,
    };

    // Female probability 0.18 (clearly male beard/face) vetoes ambiguous detection
    const maleScores = new Map([[faceDet, 0.18]]);
    const safeRes = evaluateVisualShield([faceDet], maleScores, "balanced", true);
    expect(safeRes.shouldBlur).toBe(false);

    // Female probability 0.89 triggers blur
    const femaleScores = new Map([[faceDet, 0.89]]);
    const veilRes = evaluateVisualShield([faceDet], femaleScores, "balanced", true);
    expect(veilRes.shouldBlur).toBe(true);
    expect(veilRes.fullFrame).toBe(false);
    expect(veilRes.boxes).toHaveLength(1);
  });

  it("computes softmax female probability accurately", () => {
    expect(softmaxFemaleProbability(3.0, -1.0)).toBeGreaterThan(0.95);
    expect(softmaxFemaleProbability(-2.0, 2.0)).toBeLessThan(0.05);
  });
});
