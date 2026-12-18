import type { SponsorCategoryKey } from "../shared/types";

export interface SponsorSegment {
  uuid: string;
  category: SponsorCategoryKey;
  categoryLabel: string;
  startSec: number;
  endSec: number;
}

const CATEGORY_LABELS: Record<SponsorCategoryKey, string> = {
  sponsor: "إعلان راعي",
  selfpromo: "ترويج ذاتي",
  interaction: "تذكير تفاعل",
};

interface RawSponsorEntry {
  videoID?: string;
  segments?: Array<{
    segment?: number[];
    UUID?: string;
    category?: string;
    actionType?: string;
  }>;
}

/**
 * Privacy-preserving k-anonymity prefix: computes lowercase SHA-256 hex digest of `videoId`
 * and returns only the first `prefixLength` characters (default 4).
 */
export async function computeSha256Prefix(videoId: string, prefixLength = 4): Promise<string> {
  if (prefixLength < 4 || prefixLength > 64) {
    throw new Error("SponsorBlock hash prefix length must be between 4 and 64");
  }
  const encoded = new TextEncoder().encode(videoId);
  const digest = await crypto.subtle.digest("SHA-256", encoded);
  const hex = Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  return hex.slice(0, prefixLength);
}

export function parseSkipSegmentsJson(
  rawJson: string,
  targetVideoId: string,
  enabledCategories: ReadonlySet<SponsorCategoryKey>,
): SponsorSegment[] {
  if (!rawJson || !targetVideoId || enabledCategories.size === 0) {
    return [];
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    return [];
  }
  if (!Array.isArray(parsed)) {
    return [];
  }

  const out: SponsorSegment[] = [];
  for (const item of parsed as RawSponsorEntry[]) {
    if (item.videoID !== targetVideoId || !Array.isArray(item.segments)) continue;
    for (const seg of item.segments) {
      if (seg.actionType && seg.actionType !== "skip") continue;
      const cat = (seg.category ?? "").toLowerCase() as SponsorCategoryKey;
      if (!enabledCategories.has(cat)) continue;
      if (!Array.isArray(seg.segment) || seg.segment.length < 2) continue;
      const startSec = Number(seg.segment[0]);
      const endSec = Number(seg.segment[1]);
      if (!Number.isFinite(startSec) || !Number.isFinite(endSec) || endSec <= startSec) {
        continue;
      }
      out.push({
        uuid: seg.UUID || `${cat}-${startSec}`,
        category: cat,
        categoryLabel: CATEGORY_LABELS[cat],
        startSec,
        endSec,
      });
    }
  }
  return out.sort((a, b) => a.startSec - b.startSec);
}

export async function fetchSponsorSegments(
  videoId: string,
  categoriesMap: Record<SponsorCategoryKey, boolean>,
): Promise<SponsorSegment[]> {
  const enabled = new Set<SponsorCategoryKey>(
    (Object.entries(categoriesMap) as Array<[SponsorCategoryKey, boolean]>)
      .filter(([, on]) => on)
      .map(([k]) => k),
  );
  if (!videoId || enabled.size === 0) return [];

  try {
    const prefix = await computeSha256Prefix(videoId, 4);
    const categoriesParam = encodeURIComponent(JSON.stringify(Array.from(enabled)));
    const url = `https://sponsor.ajay.app/api/skipSegments/${prefix}?categories=${categoriesParam}`;
    const resp = await fetch(url, { method: "GET" });
    if (!resp.ok) return [];
    const text = await resp.text();
    return parseSkipSegmentsJson(text, videoId, enabled);
  } catch {
    return [];
  }
}
