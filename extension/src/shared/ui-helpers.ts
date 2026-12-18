import type { FontFamilyId, ThemeMode } from "./types";

export function applyTheme(theme: ThemeMode): void {
  document.documentElement.setAttribute("data-theme", theme);
}

export function applyFontFamily(fontFamily: FontFamilyId): void {
  document.documentElement.setAttribute("data-font", fontFamily);
}

export async function safeSendMessage<T = Record<string, unknown>>(
  payload: Record<string, unknown>,
): Promise<T | null> {
  if (typeof chrome === "undefined" || !chrome.runtime?.id) {
    return null;
  }
  try {
    return (await chrome.runtime.sendMessage(payload)) as T;
  } catch {
    return null;
  }
}

export async function getActiveTabInfo(): Promise<{
  tabId?: number;
  windowId?: number;
  url?: string;
  isYouTube: boolean;
  channelName: string;
}> {
  if (typeof chrome === "undefined" || !chrome.tabs?.query) {
    return { isYouTube: false, channelName: "" };
  }
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    const url = tab?.url ?? "";
    const isYouTube =
      url.startsWith("https://www.youtube.com") ||
      url.startsWith("https://m.youtube.com") ||
      url.startsWith("https://music.youtube.com");

    let channelName = "";
    if (isYouTube && tab?.id !== undefined) {
      try {
        const res = (await chrome.tabs.sendMessage(tab.id, {
          type: "GET_PAGE_CHANNEL",
        })) as { channelName?: string } | undefined;
        channelName = res?.channelName?.trim() ?? "";
      } catch {
        // Tab might still be loading
      }
    }
    return {
      tabId: tab?.id,
      windowId: tab?.windowId,
      url,
      isYouTube,
      channelName,
    };
  } catch {
    return { isYouTube: false, channelName: "" };
  }
}
