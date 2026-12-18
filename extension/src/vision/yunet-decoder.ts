import type { NormalizedBox, VisualAnalysisResult, VisualStrictness } from "../shared/types";

export const YUNET_SIDE = 640;
export const YUNET_STRIDES = [8, 16, 32] as const;
export const YUNET_DEFAULT_SCORE = 0.5;
export const YUNET_NMS_IOU = 0.3;

export interface YuNetFaceBox {
  score: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
}

export interface VerifiedFaceGender {
  face: YuNetFaceBox;
  femaleProb: number;
  age: number;
}

function clamp01(value: number): number {
  return Math.max(0, Math.min(1, value));
}

function computeBoxIoU(a: YuNetFaceBox, b: YuNetFaceBox): number {
  const x1 = Math.max(a.left, b.left);
  const y1 = Math.max(a.top, b.top);
  const x2 = Math.min(a.right, b.right);
  const y2 = Math.min(a.bottom, b.bottom);
  const inter = Math.max(0, x2 - x1) * Math.max(0, y2 - y1);
  if (inter <= 0) return 0;
  const areaA = Math.max(0, a.right - a.left) * Math.max(0, a.bottom - a.top);
  const areaB = Math.max(0, b.right - b.left) * Math.max(0, b.bottom - b.top);
  const union = areaA + areaB - inter;
  return union > 0 ? inter / union : 0;
}

/**
 * Decodes OpenCV Zoo YuNet anchor-free outputs across strides `[8, 16, 32]` with Greedy NMS,
 * returning normalized `[0..1]` face boxes relative to `contentW x contentH`.
 */
export function decodeYuNetOutputs(
  clsByStride: readonly ArrayLike<number>[],
  objByStride: readonly ArrayLike<number>[],
  boxByStride: readonly ArrayLike<number>[],
  contentW: number,
  contentH: number,
  scoreThresh = YUNET_DEFAULT_SCORE,
  nmsIou = YUNET_NMS_IOU,
): YuNetFaceBox[] {
  if (contentW <= 0 || contentH <= 0) return [];
  const raw: YuNetFaceBox[] = [];

  for (let sIdx = 0; sIdx < YUNET_STRIDES.length; sIdx++) {
    const stride = YUNET_STRIDES[sIdx];
    const cols = Math.floor(YUNET_SIDE / stride);
    const cls = clsByStride[sIdx];
    const obj = objByStride[sIdx];
    const box = boxByStride[sIdx];
    if (!cls || !obj || !box) continue;

    for (let i = 0; i < cls.length; i++) {
      const score = Math.sqrt(clamp01(cls[i]) * clamp01(obj[i]));
      if (score < scoreThresh) continue;

      const row = Math.floor(i / cols);
      const col = i % cols;
      const cx = (col + box[4 * i]) * stride;
      const cy = (row + box[4 * i + 1]) * stride;
      const w = Math.exp(box[4 * i + 2]) * stride;
      const h = Math.exp(box[4 * i + 3]) * stride;

      const left = clamp01((cx - w * 0.5) / contentW);
      const top = clamp01((cy - h * 0.5) / contentH);
      const right = clamp01((cx + w * 0.5) / contentW);
      const bottom = clamp01((cy + h * 0.5) / contentH);
      if (right > left && bottom > top) {
        raw.push({ score, left, top, right, bottom });
      }
    }
  }

  raw.sort((a, b) => b.score - a.score);
  const kept: YuNetFaceBox[] = [];
  for (const cand of raw) {
    let overlaps = false;
    for (const k of kept) {
      if (computeBoxIoU(cand, k) > nmsIou) {
        overlaps = true;
        break;
      }
    }
    if (!overlaps) kept.push(cand);
  }
  return kept;
}

/**
 * Discards micro background faces/icons (< 14px or < 4.5% of shorter image edge) whose lack of
 * facial detail causes false female classifications when upscaled into InsightFace 96x96.
 */
export function filterValidFaces(
  faces: readonly YuNetFaceBox[],
  imgWidth: number,
  imgHeight: number,
  minScore = YUNET_DEFAULT_SCORE,
): YuNetFaceBox[] {
  const minEdge = Math.max(1, Math.min(imgWidth, imgHeight));
  return faces.filter((f) => {
    if (f.score < minScore) return false;
    const pxW = (f.right - f.left) * imgWidth;
    const pxH = (f.bottom - f.top) * imgHeight;
    const longestPx = Math.max(pxW, pxH);
    const edgeFrac = longestPx / minEdge;
    return longestPx >= 14 && edgeFrac >= 0.045;
  });
}

/**
 * Computes fast mean absolute luminance difference (0..255) on tiny RGBA thumbnails
 * (e.g. 32x18) so unchanged video scenes skip ONNX inference completely.
 */
export function computeFrameLumaDiff(
  prevRgba: Uint8ClampedArray | null,
  currRgba: Uint8ClampedArray,
): number {
  if (!prevRgba || prevRgba.length !== currRgba.length || currRgba.length < 4) {
    return 255;
  }
  const pixelCount = currRgba.length >> 2;
  let totalDiff = 0;
  for (let i = 0; i < currRgba.length; i += 4) {
    const lPrev = prevRgba[i] * 0.299 + prevRgba[i + 1] * 0.587 + prevRgba[i + 2] * 0.114;
    const lCurr = currRgba[i] * 0.299 + currRgba[i + 1] * 0.587 + currRgba[i + 2] * 0.114;
    totalDiff += Math.abs(lCurr - lPrev);
  }
  return totalDiff / pixelCount;
}

/**
 * Expands a verified female face bounding box to shield hair, neck, shoulders, and upper torso
 * (inspired by Porda-AI person-box expansion).
 */
export function expandFemaleFaceToPersonBox(face: YuNetFaceBox): NormalizedBox {
  const w = face.right - face.left;
  const h = face.bottom - face.top;
  return {
    left: clamp01(face.left - w * 0.85),
    top: clamp01(face.top - h * 0.55),
    right: clamp01(face.right + w * 0.85),
    bottom: clamp01(face.bottom + h * 2.6),
    kind: "face",
    label: "FEMALE_PERSON",
    score: face.score,
  };
}

/**
 * Combines YuNet + InsightFace GenderAge verdicts with explicit exposed NSFW boxes.
 * Confirmed males/sheikhs are never veiled, while verified women are expanded to head+torso shields.
 */
export function evaluateSmartVisualShield(
  facesWithGender: readonly VerifiedFaceGender[],
  explicitNsfwBoxes: readonly NormalizedBox[],
  strictness: VisualStrictness,
  nsfwEnabled: boolean,
): VisualAnalysisResult {
  const femaleThresh = strictness === "strict" ? 0.46 : strictness === "low" ? 0.72 : 0.56;
  const minAge = strictness === "strict" ? 10 : strictness === "low" ? 14 : 12;

  const boxes: NormalizedBox[] = [];
  let explicitFound = false;
  let femaleFound = false;

  if (nsfwEnabled && explicitNsfwBoxes.length > 0) {
    explicitFound = true;
    boxes.push(...explicitNsfwBoxes);
  }

  for (const item of facesWithGender) {
    if (item.femaleProb >= femaleThresh && item.age >= minAge) {
      femaleFound = true;
      boxes.push(expandFemaleFaceToPersonBox(item.face));
    }
  }

  return {
    shouldBlur: boxes.length > 0,
    fullFrame: explicitFound,
    reason: explicitFound ? "محتوى غير لائق" : femaleFound ? "امرأة محجوبة" : "آمن",
    boxes,
  };
}
