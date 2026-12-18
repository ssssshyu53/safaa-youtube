import {
  DEFAULT_SESSION_STATE,
  DEFAULT_SETTINGS,
  DEFAULT_STATS,
  type SafaaSessionState,
  type SafaaSettings,
  type SafaaStats,
} from "./types";

const SETTINGS_KEY = "safaa_settings_v1";
const STATS_KEY = "safaa_stats_v1";
const SESSION_KEY = "safaa_session_v1";

function hasChromeStorage(): boolean {
  return typeof chrome !== "undefined" && Boolean(chrome.storage?.local);
}

function normalizeSettings(raw: Partial<SafaaSettings> | undefined): SafaaSettings {
  const merged = {
    ...DEFAULT_SETTINGS,
    ...raw,
    audioMode: "ai_spleeter" as const,
    videoCoverMode:
      raw?.videoCoverMode === "regional" ? ("regional" as const) : ("full" as const),
    sponsorCategories: {
      ...DEFAULT_SETTINGS.sponsorCategories,
      ...(raw?.sponsorCategories ?? {}),
    },
    trustedChannels: Array.isArray(raw?.trustedChannels)
      ? Array.from(new Set(raw.trustedChannels.map((c) => String(c).trim()).filter(Boolean)))
      : [],
  };
  return merged;
}

export function normalizeChannelName(name: string): string {
  return name.trim().replace(/^@/, "").toLowerCase();
}

export function isChannelTrusted(settings: SafaaSettings, channelName: string): boolean {
  const target = normalizeChannelName(channelName);
  if (!target) return false;
  return settings.trustedChannels.some((entry) => normalizeChannelName(entry) === target);
}

export async function getSettings(): Promise<SafaaSettings> {
  if (!hasChromeStorage()) {
    try {
      const saved = globalThis.localStorage?.getItem(SETTINGS_KEY);
      if (saved) return normalizeSettings(JSON.parse(saved));
    } catch {
      // Ignore storage access errors in restricted contexts
    }
    return { ...DEFAULT_SETTINGS };
  }
  const result = await chrome.storage.local.get(SETTINGS_KEY);
  return normalizeSettings(result[SETTINGS_KEY] as Partial<SafaaSettings> | undefined);
}

export async function updateSettings(patch: Partial<SafaaSettings>): Promise<SafaaSettings> {
  const current = await getSettings();
  const next = normalizeSettings({
    ...current,
    ...patch,
    sponsorCategories: {
      ...current.sponsorCategories,
      ...(patch.sponsorCategories ?? {}),
    },
  });
  if (!hasChromeStorage()) {
    try {
      globalThis.localStorage?.setItem(SETTINGS_KEY, JSON.stringify(next));
    } catch {
      // Ignore
    }
    return next;
  }
  await chrome.storage.local.set({ [SETTINGS_KEY]: next });
  return next;
}

export async function getStats(): Promise<SafaaStats> {
  if (!hasChromeStorage()) {
    return { ...DEFAULT_STATS };
  }
  const result = await chrome.storage.local.get(STATS_KEY);
  return {
    ...DEFAULT_STATS,
    ...(result[STATS_KEY] as Partial<SafaaStats> | undefined),
  };
}

export async function incrementStats(delta: Partial<SafaaStats>): Promise<SafaaStats> {
  const current = await getStats();
  const next: SafaaStats = {
    thumbnailsScanned: current.thumbnailsScanned + (delta.thumbnailsScanned ?? 0),
    itemsVeiled: current.itemsVeiled + (delta.itemsVeiled ?? 0),
    framesScanned: current.framesScanned + (delta.framesScanned ?? 0),
    sponsorsSkipped: current.sponsorsSkipped + (delta.sponsorsSkipped ?? 0),
    adsSkipped: current.adsSkipped + (delta.adsSkipped ?? 0),
  };
  if (hasChromeStorage()) {
    await chrome.storage.local.set({ [STATS_KEY]: next });
  }
  return next;
}

export async function resetStats(): Promise<SafaaStats> {
  if (hasChromeStorage()) {
    await chrome.storage.local.set({ [STATS_KEY]: { ...DEFAULT_STATS } });
  }
  return { ...DEFAULT_STATS };
}

export async function getSessionState(): Promise<SafaaSessionState> {
  if (typeof chrome === "undefined" || !chrome.storage?.session) {
    return { ...DEFAULT_SESSION_STATE };
  }
  const result = await chrome.storage.session.get(SESSION_KEY);
  return {
    ...DEFAULT_SESSION_STATE,
    ...(result[SESSION_KEY] as Partial<SafaaSessionState> | undefined),
  };
}

export async function updateSessionState(
  patch: Partial<SafaaSessionState>,
): Promise<SafaaSessionState> {
  const current = await getSessionState();
  const next: SafaaSessionState = { ...current, ...patch };
  if (typeof chrome !== "undefined" && chrome.storage?.session) {
    await chrome.storage.session.set({ [SESSION_KEY]: next });
  }
  return next;
}
