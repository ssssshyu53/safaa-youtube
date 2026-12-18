import type { NormalizedBox, VisualAnalysisResult, VisualStrictness } from "../shared/types";

export interface NudeNetClassMeta {
  id: number;
  label: string;
  isExplicitAwrah: boolean;
  isFemaleBody: boolean;
  isFemaleFace: boolean;
  isMaleFace: boolean;
}

/**
 * Exact 18 NudeNet v3 (320n.onnx) YOLOv8 classes in verified model index order (0..17),
 * matching Safaa Android `NudeNetDetectorEngine.kt`.
 */
export const NUDENET_CLASSES: readonly NudeNetClassMeta[] = [
  { id: 0, label: "FEMALE_GENITALIA_COVERED", isExplicitAwrah: true, isFemaleBody: true, isFemaleFace: false, isMaleFace: false },
  { id: 1, label: "FACE_FEMALE", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: true, isMaleFace: false },
  { id: 2, label: "BUTTOCKS_EXPOSED", isExplicitAwrah: true, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 3, label: "FEMALE_BREAST_EXPOSED", isExplicitAwrah: true, isFemaleBody: true, isFemaleFace: false, isMaleFace: false },
  { id: 4, label: "FEMALE_GENITALIA_EXPOSED", isExplicitAwrah: true, isFemaleBody: true, isFemaleFace: false, isMaleFace: false },
  { id: 5, label: "MALE_BREAST_EXPOSED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 6, label: "ANUS_EXPOSED", isExplicitAwrah: true, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 7, label: "FEET_EXPOSED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 8, label: "BELLY_COVERED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 9, label: "FEET_COVERED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 10, label: "ARMPITS_COVERED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 11, label: "ARMPITS_EXPOSED", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 12, label: "FACE_MALE", isExplicitAwrah: false, isFemaleBody: false, isFemaleFace: false, isMaleFace: true },
  { id: 13, label: "BELLY_EXPOSED", isExplicitAwrah: true, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 14, label: "MALE_GENITALIA_EXPOSED", isExplicitAwrah: true, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 15, label: "ANUS_COVERED", isExplicitAwrah: true, isFemaleBody: false, isFemaleFace: false, isMaleFace: false },
  { id: 16, label: "FEMALE_BREAST_COVERED", isExplicitAwrah: false, isFemaleBody: true, isFemaleFace: false, isMaleFace: false },
  { id: 17, label: "BUTTOCKS_COVERED", isExplicitAwrah: false, isFemaleBody: true, isFemaleFace: false, isMaleFace: false },
] as const;

export const NUDENET_INPUT_SIZE = 320;
export const GENDERAGE_INPUT_SIZE = 96;

export interface NudeNetDetection {
  meta: NudeNetClassMeta;
  score: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
}

function clamp01(value: number): number {
  return Math.max(0, Math.min(1, value));
}

export function computeIoU(a: NudeNetDetection, b: NudeNetDetection): number {
  const x1 = Math.max(a.left, b.left);
  const y1 = Math.max(a.top, b.top);
  const x2 = Math.min(a.right, b.right);
  const y2 = Math.min(a.bottom, b.bottom);
  const iw = Math.max(0, x2 - x1);
  const ih = Math.max(0, y2 - y1);
  const inter = iw * ih;
  if (inter <= 0) return 0;
  const areaA = Math.max(0, a.right - a.left) * Math.max(0, a.bottom - a.top);
  const areaB = Math.max(0, b.right - b.left) * Math.max(0, b.bottom - b.top);
  const union = areaA + areaB - inter;
  return union > 0 ? inter / union : 0;
}

/**
 * Decodes `[1, 22, 2100]` NudeNet YOLOv8n output and unpads top-left square letterbox coordinates
 * back into normalized `[0..1]` original image space with per-class Greedy NMS.
 */
export function decodeYoloV8Output(
  flatOutput: ArrayLike<number>,
  numChannels = 22,
  numAnchors = 2100,
  srcWidth: number,
  srcHeight: number,
  minScore = 0.2,
  nmsIouThreshold = 0.45,
): NudeNetDetection[] {
  if (srcWidth <= 0 || srcHeight <= 0 || numChannels < 5 || numAnchors <= 0) {
    return [];
  }
  if (flatOutput.length < numChannels * numAnchors) {
    return [];
  }

  const maxSide = Math.max(srcWidth, srcHeight);
  const scaleToOrig = maxSide / NUDENET_INPUT_SIZE;
  const classCount = Math.min(NUDENET_CLASSES.length, numChannels - 4);
  const raw: NudeNetDetection[] = [];

  for (let a = 0; a < numAnchors; a++) {
    let bestIdx = -1;
    let bestScore = minScore;
    for (let c = 0; c < classCount; c++) {
      const score = flatOutput[(4 + c) * numAnchors + a];
      if (score >= bestScore) {
        bestScore = score;
        bestIdx = c;
      }
    }
    if (bestIdx < 0) continue;

    const meta = NUDENET_CLASSES[bestIdx];
    const cx = flatOutput[a];
    const cy = flatOutput[numAnchors + a];
    const w = flatOutput[2 * numAnchors + a];
    const h = flatOutput[3 * numAnchors + a];
    if (w <= 0 || h <= 0) continue;

    const left = clamp01(((cx - w * 0.5) * scaleToOrig) / srcWidth);
    const top = clamp01(((cy - h * 0.5) * scaleToOrig) / srcHeight);
    const right = clamp01(((cx + w * 0.5) * scaleToOrig) / srcWidth);
    const bottom = clamp01(((cy + h * 0.5) * scaleToOrig) / srcHeight);
    if (right <= left || bottom <= top) continue;

    raw.push({ meta, score: bestScore, left, top, right, bottom });
  }

  raw.sort((a, b) => b.score - a.score);

  const selected: NudeNetDetection[] = [];
  for (const cand of raw) {
    let suppressed = false;
    for (const kept of selected) {
      if (kept.meta.id === cand.meta.id && computeIoU(cand, kept) > nmsIouThreshold) {
        suppressed = true;
        break;
      }
    }
    if (!suppressed) {
      selected.push(cand);
    }
  }
  return selected;
}

/**
 * Computes female probability from InsightFace `genderage.onnx` output `[femaleLogit, maleLogit, age]`.
 */
export function softmaxFemaleProbability(femaleLogit: number, maleLogit: number): number {
  const maxLogit = Math.max(femaleLogit, maleLogit);
  const f = Math.exp(femaleLogit - maxLogit);
  const m = Math.exp(maleLogit - maxLogit);
  return f / (f + m);
}

/**
 * Cross-checks NudeNet v3 detections against InsightFace GenderAge scores using Safaa's
 * calibrated thresholds to prevent false positives on men/scholars.
 */
export function evaluateVisualShield(
  detections: readonly NudeNetDetection[],
  faceFemaleScores: ReadonlyMap<NudeNetDetection, number>,
  strictness: VisualStrictness,
  nsfwEnabled: boolean,
): VisualAnalysisResult {
  const faceThresh = strictness === "strict" ? 0.34 : strictness === "low" ? 0.62 : 0.45;
  const bodyThresh = strictness === "strict" ? 0.36 : strictness === "low" ? 0.65 : 0.48;
  const nsfwThresh = strictness === "strict" ? 0.25 : 0.35;

  const boxes: NormalizedBox[] = [];
  let explicitFound = false;
  let femaleFound = false;

  for (const det of detections) {
    if (nsfwEnabled && det.meta.isExplicitAwrah && det.score >= nsfwThresh) {
      explicitFound = true;
      boxes.push({
        left: det.left,
        top: det.top,
        right: det.right,
        bottom: det.bottom,
        kind: "nsfw",
        label: det.meta.label,
        score: det.score,
      });
      continue;
    }

    if (det.meta.isFemaleBody && det.score >= bodyThresh) {
      femaleFound = true;
      boxes.push({
        left: det.left,
        top: det.top,
        right: det.right,
        bottom: det.bottom,
        kind: "body",
        label: det.meta.label,
        score: det.score,
      });
      continue;
    }

    if (det.meta.isFemaleFace) {
      const genderScore = faceFemaleScores.get(det);
      // If InsightFace confirms male (< 0.48 female probability), veto false-positive FACE_FEMALE
      if (genderScore !== undefined && genderScore < 0.48 && det.score < 0.78) {
        continue;
      }
      const effectiveOk =
        (genderScore !== undefined && genderScore >= 0.6) || det.score >= faceThresh;
      if (effectiveOk) {
        femaleFound = true;
        boxes.push({
          left: det.left,
          top: det.top,
          right: det.right,
          bottom: det.bottom,
          kind: "face",
          label: det.meta.label,
          score: det.score,
        });
      }
    } else if (det.meta.isMaleFace && strictness === "strict") {
      // Even if YOLOv8 guessed FACE_MALE, check if InsightFace strongly flags female (>= 0.74)
      const genderScore = faceFemaleScores.get(det);
      if (genderScore !== undefined && genderScore >= 0.74) {
        femaleFound = true;
        boxes.push({
          left: det.left,
          top: det.top,
          right: det.right,
          bottom: det.bottom,
          kind: "face",
          label: "FACE_FEMALE_VERIFIED",
          score: genderScore,
        });
      }
    }
  }

  return {
    shouldBlur: boxes.length > 0,
    fullFrame: explicitFound,
    reason: explicitFound ? "محتوى غير لائق" : femaleFound ? "عنصر نسائي" : "آمن",
    boxes,
  };
}

const EXPLICIT_EXPOSED_LABELS = new Set<string>([
  "FEMALE_BREAST_EXPOSED",
  "FEMALE_GENITALIA_EXPOSED",
  "BUTTOCKS_EXPOSED",
  "ANUS_EXPOSED",
  "MALE_GENITALIA_EXPOSED",
]);

/**
 * Extracts strictly explicit exposed awrah regions from NudeNet v3 detections so clothed men's
 * shirts or sheikhs' robes never trigger false positives.
 */
export function extractExplicitNsfwBoxes(
  detections: readonly NudeNetDetection[],
  strictness: VisualStrictness,
): NormalizedBox[] {
  const thresh = strictness === "strict" ? 0.35 : strictness === "low" ? 0.58 : 0.45;
  const boxes: NormalizedBox[] = [];
  for (const det of detections) {
    if (EXPLICIT_EXPOSED_LABELS.has(det.meta.label) && det.score >= thresh) {
      boxes.push({
        left: det.left,
        top: det.top,
        right: det.right,
        bottom: det.bottom,
        kind: "nsfw",
        label: det.meta.label,
        score: det.score,
      });
    }
  }
  return boxes;
}
