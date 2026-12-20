export type ThemeMode = "dark" | "light";
export type FontFamilyId = "ibm_plex" | "cairo" | "tajawal" | "system";
export type AudioMode = "ai_spleeter";
export type SuppressionStrength = "balanced" | "strong" | "max";
export type VisualStrictness = "low" | "balanced" | "strict";
export type CoverStyle = "blur" | "pixelate" | "solid";
export type VideoCoverMode = "full" | "regional";
export type SponsorCategoryKey = "sponsor" | "selfpromo" | "interaction";
export type CaptureState = "idle" | "starting" | "active" | "stopping";
export type ModelCacheStatus = "not_downloaded" | "downloading" | "ready" | "error";

export interface SafaaSettings {
  theme: ThemeMode;
  fontFamily: FontFamilyId;
  audioEnabled: boolean;
  audioMode: AudioMode;
  suppressionStrength: SuppressionStrength;
  visualShieldEnabled: boolean;
  visualStrictness: VisualStrictness;
  coverStyle: CoverStyle;
  videoCoverMode: VideoCoverMode;
  nsfwEnabled: boolean;
  adBlockEnabled: boolean;
  sponsorBlockEnabled: boolean;
  sponsorCategories: Record<SponsorCategoryKey, boolean>;
  trustedChannels: string[];
}

export interface SafaaStats {
  thumbnailsScanned: number;
  itemsVeiled: number;
  framesScanned: number;
  sponsorsSkipped: number;
  adsSkipped: number;
}

export interface SafaaSessionState {
  captureState: CaptureState;
  capturedTabId: number | null;
  audioLevel: number;
  activeAudioEngine: AudioMode;
  modelStatus: ModelCacheStatus;
  modelProgress: number;
  modelError: string | null;
}

export const DEFAULT_SETTINGS: SafaaSettings = {
  theme: "dark",
  fontFamily: "ibm_plex",
  audioEnabled: true,
  audioMode: "ai_spleeter",
  suppressionStrength: "strong",
  visualShieldEnabled: true,
  visualStrictness: "balanced",
  coverStyle: "pixelate",
  videoCoverMode: "regional",
  nsfwEnabled: true,
  adBlockEnabled: true,
  sponsorBlockEnabled: true,
  sponsorCategories: {
    sponsor: true,
    selfpromo: true,
    interaction: true,
  },
  trustedChannels: [],
};

export const DEFAULT_STATS: SafaaStats = {
  thumbnailsScanned: 0,
  itemsVeiled: 0,
  framesScanned: 0,
  sponsorsSkipped: 0,
  adsSkipped: 0,
};

export const DEFAULT_SESSION_STATE: SafaaSessionState = {
  captureState: "idle",
  capturedTabId: null,
  audioLevel: 0,
  activeAudioEngine: "ai_spleeter",
  modelStatus: "not_downloaded",
  modelProgress: 0,
  modelError: null,
};

export interface NormalizedBox {
  left: number;
  top: number;
  right: number;
  bottom: number;
  kind: "face" | "nsfw" | "body";
  label: string;
  score: number;
}

export interface VisualAnalysisResult {
  shouldBlur: boolean;
  fullFrame: boolean;
  reason: string;
  boxes: NormalizedBox[];
}
