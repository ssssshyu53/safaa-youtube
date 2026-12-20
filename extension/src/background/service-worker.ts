import {
  areSpleeterModelsReady,
  clearCachedSpleeterModels,
  ensureSpleeterModelsCached,
} from "../offscreen/model-cache";
import {
  getSessionState,
  getSettings,
  incrementStats,
  isChannelTrusted,
  updateSessionState,
  updateSettings,
} from "../shared/storage";
import type { SafaaSettings } from "../shared/types";

let pendingOffscreenCreation: Promise<void> | null = null;

async function ensureOffscreenDocument(): Promise<void> {
  if (await chrome.offscreen.hasDocument()) {
    return;
  }
  if (pendingOffscreenCreation) {
    return pendingOffscreenCreation;
  }
  pendingOffscreenCreation = (async () => {
    try {
      if (!(await chrome.offscreen.hasDocument())) {
        await chrome.offscreen.createDocument({
          url: "offscreen/offscreen.html",
          reasons: [
            chrome.offscreen.Reason.USER_MEDIA,
            chrome.offscreen.Reason.AUDIO_PLAYBACK,
          ],
          justification: "تشغيل عزل الموسيقى والحجب البصري محلياً على جهازك",
        });
      }
    } finally {
      pendingOffscreenCreation = null;
    }
  })();
  return pendingOffscreenCreation;
}

async function sendToOffscreen<T = Record<string, unknown>>(
  type: string,
  payload: Record<string, unknown> = {},
): Promise<T> {
  await ensureOffscreenDocument();
  return chrome.runtime.sendMessage({
    target: "offscreen",
    type,
    ...payload,
  }) as Promise<T>;
}

function isYouTubeUrl(url?: string): boolean {
  if (!url) return false;
  return (
    url.startsWith("https://www.youtube.com/") ||
    url.startsWith("https://m.youtube.com/") ||
    url.startsWith("https://music.youtube.com/")
  );
}

async function ensureYouTubeContentInjected(tabId: number): Promise<boolean> {
  try {
    await chrome.tabs.sendMessage(tabId, { type: "PING_SAFAA" });
    return true;
  } catch {
    try {
      await chrome.scripting.insertCSS({
        target: { tabId },
        files: ["content/youtube-shield.css"],
      });
      await chrome.scripting.executeScript({
        target: { tabId },
        files: ["content/youtube-content.js"],
      });
      return true;
    } catch {
      return false;
    }
  }
}

async function injectAllOpenYouTubeTabs(): Promise<void> {
  const tabs = await chrome.tabs.query({
    url: [
      "https://www.youtube.com/*",
      "https://m.youtube.com/*",
      "https://music.youtube.com/*",
    ],
  });
  for (const tab of tabs) {
    if (tab.id !== undefined) {
      await ensureYouTubeContentInjected(tab.id);
    }
  }
}

async function syncAdBlockRules(enabled: boolean): Promise<void> {
  try {
    await chrome.declarativeNetRequest.updateEnabledRulesets(
      enabled
        ? { enableRulesetIds: ["youtube_ads"] }
        : { disableRulesetIds: ["youtube_ads"] },
    );
  } catch (err) {
    console.warn("DNR sync warning:", err);
  }
}

async function broadcastSettingsToYouTubeTabs(settings: SafaaSettings): Promise<void> {
  const tabs = await chrome.tabs.query({
    url: [
      "https://www.youtube.com/*",
      "https://m.youtube.com/*",
      "https://music.youtube.com/*",
    ],
  });
  for (const tab of tabs) {
    if (tab.id !== undefined) {
      try {
        await chrome.tabs.sendMessage(tab.id, {
          type: "SETTINGS_UPDATED",
          settings,
        });
      } catch {
        // Content script might not be loaded on discarded tab yet
      }
    }
  }
}

async function broadcastSpleeterModelsReady(): Promise<void> {
  const tabs = await chrome.tabs.query({
    url: [
      "https://www.youtube.com/*",
      "https://m.youtube.com/*",
      "https://music.youtube.com/*",
    ],
  });
  for (const tab of tabs) {
    if (tab.id !== undefined) {
      try {
        await chrome.tabs.sendMessage(tab.id, { type: "SPLEETER_MODELS_READY" });
      } catch {
        // Ignore unloaded tab
      }
    }
  }
}

let modelSeedPromise: Promise<{ ok: boolean; status?: string; error?: string }> | null = null;

async function triggerModelDownloadAndBroadcast(forceReload = false): Promise<{
  ok: boolean;
  status?: string;
  error?: string;
}> {
  if (modelSeedPromise && !forceReload) {
    return modelSeedPromise;
  }
  modelSeedPromise = (async () => {
    try {
      if (forceReload) {
        await clearCachedSpleeterModels();
        await updateSessionState({ modelStatus: "downloading", modelProgress: 1, modelError: null });
      } else {
        const alreadyReady = await areSpleeterModelsReady();
        if (alreadyReady) {
          await updateSessionState({ modelStatus: "ready", modelProgress: 100, modelError: null });
          await sendToOffscreen("RELOAD_SPLEETER_MODELS").catch(() => null);
          await broadcastSpleeterModelsReady();
          return { ok: true, status: "ready" };
        }
        await updateSessionState({ modelStatus: "downloading", modelProgress: 1, modelError: null });
      }

      // Run unpacking/download directly in Service Worker (instant offline bundled .onnx.gz + MV3 CORS bypass)
      await ensureSpleeterModelsCached((percent) => {
        void updateSessionState({
          modelStatus: percent >= 100 ? "ready" : "downloading",
          modelProgress: percent,
          modelError: null,
        });
      }, true);

      await sendToOffscreen("RELOAD_SPLEETER_MODELS").catch(() => null);
      await updateSessionState({ modelStatus: "ready", modelProgress: 100, modelError: null });
      await broadcastSpleeterModelsReady();
      return { ok: true, status: "ready" };
    } catch (err) {
      const rawMsg = err instanceof Error ? err.message : "";
      const friendly =
        rawMsg.includes("fetch") || rawMsg.includes("Failed")
          ? "تعذّر تجهيز ملفات العزل — تأكد من تحديث الإضافة أو الإنترنت ثم أعد المحاولة"
          : rawMsg || "تعذّر تجهيز ملفات العزل";
      await updateSessionState({ modelStatus: "error", modelProgress: 0, modelError: friendly });
      return { ok: false, status: "error", error: friendly };
    } finally {
      modelSeedPromise = null;
    }
  })();
  return modelSeedPromise;
}

async function showTabToast(tabId: number | undefined, text: string): Promise<void> {
  if (tabId === undefined) return;
  try {
    await chrome.tabs.sendMessage(tabId, {
      type: "SHOW_TOAST",
      text,
    });
  } catch {
    // Non-YouTube tab or unloaded content script
  }
}

async function startTabAudioCapture(tabId: number): Promise<{ ok: boolean; error?: string }> {
  const session = await getSessionState();
  if (session.captureState === "starting" || session.captureState === "stopping") {
    return { ok: false, error: "عملية الصوت قيد التنفيذ" };
  }

  const targetTab = await chrome.tabs.get(tabId).catch(() => null);
  const settings = await getSettings();

  // Preferred path on YouTube: direct Web Audio processing on <video> (works cleanly from Side Panel too)
  if (targetTab && isYouTubeUrl(targetTab.url)) {
    const injected = await ensureYouTubeContentInjected(tabId);
    if (!injected) {
      return { ok: false, error: "أعد تحميل صفحة يوتيوب ثم أعد المحاولة" };
    }
    try {
      const modelCheck = await sendToOffscreen<{ ok: boolean; status?: string }>("GET_MODEL_STATUS").catch(() => null);
      const aiReady = modelCheck?.status === "ready" || session.modelStatus === "ready";
      if (!aiReady) {
        void triggerModelDownloadAndBroadcast();
      }
      await chrome.tabs.sendMessage(tabId, {
        type: "SET_PAGE_AUDIO",
        enabled: true,
        mode: "ai_spleeter",
        strength: settings.suppressionStrength,
        aiReady,
      });
      await updateSessionState({
        captureState: "active",
        capturedTabId: tabId,
        activeAudioEngine: "ai_spleeter",
        modelStatus: aiReady ? "ready" : session.modelStatus,
      });
      await chrome.action.setBadgeText({ text: "عزل" });
      await chrome.action.setBadgeBackgroundColor({ color: "#00E5A3" });
      return { ok: true };
    } catch {
      return { ok: false, error: "تعذّر الاتصال بمشغّل يوتيوب — أعد تحميل الصفحة" };
    }
  }

  if (session.captureState === "active") {
    await stopTabAudioCapture();
  }

  await updateSessionState({ captureState: "starting" });
  try {
    const streamId = await new Promise<string>((resolve, reject) => {
      chrome.tabCapture.getMediaStreamId({ targetTabId: tabId }, (id) => {
        const err = chrome.runtime.lastError;
        if (err || !id) {
          reject(new Error(err?.message ?? "تعذّر الحصول على مسار الصوت"));
        } else {
          resolve(id);
        }
      });
    });
    const res = await sendToOffscreen<{ ok: boolean; aiReady?: boolean; error?: string }>(
      "START_AUDIO_CAPTURE",
      {
        streamId,
        settings: {
          audioEnabled: settings.audioEnabled,
          audioMode: settings.audioMode,
          suppressionStrength: settings.suppressionStrength,
        },
      },
    );

    if (!res?.ok) {
      throw new Error(res?.error ?? "تعذّر بدء معالجة الصوت");
    }

    await updateSessionState({
      captureState: "active",
      capturedTabId: tabId,
      activeAudioEngine: "ai_spleeter",
    });
    await chrome.action.setBadgeText({ text: settings.audioEnabled ? "عزل" : "" });
    await chrome.action.setBadgeBackgroundColor({ color: "#00E5A3" });
    return { ok: true };
  } catch (err) {
    await updateSessionState({
      captureState: "idle",
      capturedTabId: null,
      audioLevel: 0,
    });
    await chrome.action.setBadgeText({ text: "" });
    return {
      ok: false,
      error: "لتشغيل العزل خارج يوتيوب، اضغط أيقونة صفاء بشريط المتصفح",
    };
  }
}

async function stopTabAudioCapture(): Promise<void> {
  const session = await getSessionState();
  await updateSessionState({ captureState: "stopping" });
  try {
    if (session.capturedTabId !== null) {
      try {
        await chrome.tabs.sendMessage(session.capturedTabId, {
          type: "SET_PAGE_AUDIO",
          enabled: false,
        });
      } catch {
        // Ignore
      }
    }
    if (await chrome.offscreen.hasDocument()) {
      await chrome.runtime.sendMessage({
        target: "offscreen",
        type: "STOP_AUDIO_CAPTURE",
      });
    }
  } catch {
    // Offscreen might already be closed
  } finally {
    await updateSessionState({
      captureState: "idle",
      capturedTabId: null,
      audioLevel: 0,
    });
    await chrome.action.setBadgeText({ text: "" });
  }
}

async function syncAudioSettingsWithOffscreen(settings: SafaaSettings): Promise<void> {
  const session = await getSessionState();
  if (session.captureState !== "active") return;
  try {
    const res = await sendToOffscreen<{ ok: boolean; aiReady?: boolean }>(
      "UPDATE_AUDIO_SETTINGS",
      {
        settings: {
          audioEnabled: settings.audioEnabled,
          audioMode: settings.audioMode,
          suppressionStrength: settings.suppressionStrength,
        },
      },
    );
    await updateSessionState({
      activeAudioEngine: "ai_spleeter",
    });
    await chrome.action.setBadgeText({ text: settings.audioEnabled ? "عزل" : "" });
  } catch {
    // Ignore transient message error
  }
}

function registerContextMenus(): void {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: "safaa-open-sidepanel",
      title: "فتح لوحة صفاء الجانبية",
      contexts: ["all"],
    });
    chrome.contextMenus.create({
      id: "safaa-toggle-visual",
      title: "تبديل صفاء البصري (حجب النساء والمشاهد)",
      contexts: ["all"],
    });
    chrome.contextMenus.create({
      id: "safaa-whitelist-channel",
      title: "توثيق / إلغاء توثيق القناة الحالية في صفاء",
      contexts: ["page"],
      documentUrlPatterns: [
        "https://www.youtube.com/*",
        "https://m.youtube.com/*",
        "https://music.youtube.com/*",
      ],
    });
  });
}

chrome.runtime.onInstalled.addListener(async () => {
  registerContextMenus();
  const settings = await getSettings();
  await syncAdBlockRules(settings.adBlockEnabled);
  await updateSessionState({ modelError: null });
  void triggerModelDownloadAndBroadcast(false);
  await injectAllOpenYouTubeTabs();
});

chrome.runtime.onStartup.addListener(async () => {
  const settings = await getSettings();
  await syncAdBlockRules(settings.adBlockEnabled);
  await updateSessionState({ modelError: null });
  void triggerModelDownloadAndBroadcast(false);
  await injectAllOpenYouTubeTabs();
});

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  if (info.menuItemId === "safaa-open-sidepanel") {
    if (tab?.windowId !== undefined) {
      await chrome.sidePanel.open({ windowId: tab.windowId });
    }
    await showTabToast(tab?.id, "تم فتح لوحة صفاء الجانبية");
    return;
  }

  if (info.menuItemId === "safaa-toggle-visual") {
    const current = await getSettings();
    const updated = await updateSettings({ visualShieldEnabled: !current.visualShieldEnabled });
    await broadcastSettingsToYouTubeTabs(updated);
    await showTabToast(
      tab?.id,
      updated.visualShieldEnabled ? "تم تفعيل صفاء البصري" : "تم إيقاف صفاء البصري مؤقتاً",
    );
    return;
  }

  if (info.menuItemId === "safaa-whitelist-channel" && tab?.id !== undefined) {
    try {
      const resp = (await chrome.tabs.sendMessage(tab.id, { type: "GET_PAGE_CHANNEL" })) as {
        channelName?: string;
      };
      const ch = resp?.channelName?.trim();
      if (!ch) {
        await showTabToast(tab.id, "لم يتم التعرف على اسم القناة في هذه الصفحة");
        return;
      }
      const settings = await getSettings();
      const trusted = isChannelTrusted(settings, ch);
      const nextList = trusted
        ? settings.trustedChannels.filter((x) => x.toLowerCase() !== ch.toLowerCase())
        : [...settings.trustedChannels, ch];
      const updated = await updateSettings({ trustedChannels: nextList });
      await broadcastSettingsToYouTubeTabs(updated);
      await showTabToast(
        tab.id,
        trusted ? `تمت إزالة «${ch}» من القنوات الموثوقة` : `تم توثيق قناة «${ch}»`,
      );
    } catch {
      await showTabToast(tab.id, "افتح فيديو أو صفحة قناة في يوتيوب لتوثيقها");
    }
  }
});

chrome.commands.onCommand.addListener(async (command) => {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });

  if (command === "open-sidepanel") {
    if (tab?.windowId !== undefined) {
      await chrome.sidePanel.open({ windowId: tab.windowId });
    }
    return;
  }

  if (command === "toggle-visual") {
    const current = await getSettings();
    const updated = await updateSettings({ visualShieldEnabled: !current.visualShieldEnabled });
    await broadcastSettingsToYouTubeTabs(updated);
    await showTabToast(
      tab?.id,
      updated.visualShieldEnabled ? "صفاء البصري: مفعّل" : "صفاء البصري: متوقف",
    );
    return;
  }

  if (command === "toggle-music" && tab?.id !== undefined) {
    const session = await getSessionState();
    if (session.captureState === "active" && session.capturedTabId === tab.id) {
      await stopTabAudioCapture();
      await showTabToast(tab.id, "تم إيقاف عزل الموسيقى عن التبويب");
    } else {
      const res = await startTabAudioCapture(tab.id);
      await showTabToast(
        tab.id,
        res.ok ? "تم تفعيل عزل الموسيقى الفوري" : res.error ?? "تعذّر تفعيل العزل",
      );
    }
  }
});

chrome.tabs.onRemoved.addListener(async (tabId) => {
  const session = await getSessionState();
  if (session.capturedTabId === tabId) {
    await stopTabAudioCapture();
  }
});

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (!message || typeof message.type !== "string" || message.target === "offscreen") {
    return false;
  }

  (async () => {
    try {
      switch (message.type) {
        case "AUDIO_TELEMETRY": {
          await updateSessionState({
            audioLevel: Number(message.level ?? 0),
            activeAudioEngine: "ai_spleeter",
          });
          sendResponse({ ok: true });
          break;
        }
        case "PAGE_AUDIO_TELEMETRY": {
          const active = Boolean(message.active);
          await updateSessionState({
            captureState: active ? "active" : "idle",
            capturedTabId: active ? (sender.tab?.id ?? null) : null,
            audioLevel: active ? Number(message.level ?? 0) : 0,
            activeAudioEngine: "ai_spleeter",
          });
          await chrome.action.setBadgeText({ text: active ? "عزل" : "" });
          if (active) {
            await chrome.action.setBadgeBackgroundColor({ color: "#00E5A3" });
          }
          sendResponse({ ok: true });
          break;
        }
        case "PROCESS_SPLEETER_CHUNK": {
          const res = await sendToOffscreen<{
            ok: boolean;
            pcmBase64?: string;
            token?: number;
            error?: string;
          }>("PROCESS_SPLEETER_CHUNK", {
            pcmBase64: message.pcmBase64,
            strength: message.strength,
            token: message.token,
            sampleRate: message.sampleRate,
          });
          sendResponse(res);
          break;
        }
        case "ENSURE_SPLEETER_DOWNLOAD": {
          const res = await triggerModelDownloadAndBroadcast();
          sendResponse(res);
          break;
        }
        case "MODEL_DOWNLOAD_PROGRESS": {
          await updateSessionState({
            modelStatus: message.status,
            modelProgress: Number(message.progress ?? 0),
            modelError: message.error ?? null,
          });
          sendResponse({ ok: true });
          break;
        }
        case "START_TAB_AUDIO": {
          const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
          const targetId = typeof message.tabId === "number" ? message.tabId : tab?.id;
          if (targetId === undefined) {
            sendResponse({ ok: false, error: "لا يوجد تبويب نشط" });
            break;
          }
          const result = await startTabAudioCapture(targetId);
          sendResponse(result);
          break;
        }
        case "STOP_TAB_AUDIO": {
          await stopTabAudioCapture();
          sendResponse({ ok: true });
          break;
        }
        case "SETTINGS_CHANGED": {
          const updated = await updateSettings(message.patch as Partial<SafaaSettings>);
          await syncAdBlockRules(updated.adBlockEnabled);
          await syncAudioSettingsWithOffscreen(updated);
          await broadcastSettingsToYouTubeTabs(updated);
          sendResponse({ ok: true, settings: updated });
          break;
        }
        case "ANALYZE_THUMBNAIL": {
          const settings = await getSettings();
          if (!settings.visualShieldEnabled) {
            sendResponse({ ok: true, result: { shouldBlur: false, fullFrame: false, reason: "معطّل", boxes: [] } });
            break;
          }
          const res = await sendToOffscreen<{
            ok: boolean;
            result?: { shouldBlur: boolean; fullFrame: boolean; reason: string; boxes: unknown[] };
          }>("ANALYZE_THUMBNAIL_URL", {
            url: message.url,
            settings: {
              visualStrictness: settings.visualStrictness,
              nsfwEnabled: settings.nsfwEnabled,
            },
          });
          if (res?.ok && res.result) {
            await incrementStats({
              thumbnailsScanned: 1,
              itemsVeiled: res.result.shouldBlur ? 1 : 0,
            });
          }
          sendResponse(res);
          break;
        }
        case "ANALYZE_VIDEO_FRAME": {
          const settings = await getSettings();
          if (!settings.visualShieldEnabled) {
            sendResponse({ ok: true, result: { shouldBlur: false, fullFrame: false, reason: "معطّل", boxes: [] } });
            break;
          }
          const res = await sendToOffscreen<{
            ok: boolean;
            skipped?: boolean;
            result?: { shouldBlur: boolean; fullFrame: boolean; reason: string; boxes: unknown[] };
          }>("ANALYZE_VIDEO_FRAME", {
            dataUrl: message.dataUrl,
            runNsfw: Boolean(message.runNsfw),
            settings: {
              visualStrictness: settings.visualStrictness,
              nsfwEnabled: settings.nsfwEnabled,
            },
          });
          if (res?.ok && res.result && !res.skipped) {
            await incrementStats({
              framesScanned: 1,
              itemsVeiled: res.result.shouldBlur ? 1 : 0,
            });
          }
          sendResponse(res);
          break;
        }
        case "INCREMENT_STAT": {
          await incrementStats(message.delta ?? {});
          sendResponse({ ok: true });
          break;
        }
        case "GET_MODEL_STATUS": {
          const ready = await areSpleeterModelsReady();
          if (ready) {
            await updateSessionState({ modelStatus: "ready", modelProgress: 100, modelError: null });
            sendResponse({ ok: true, status: "ready" });
          } else {
            const cur = await getSessionState();
            if (cur.modelStatus !== "downloading") {
              void triggerModelDownloadAndBroadcast(false);
            }
            sendResponse({ ok: true, status: "downloading" });
          }
          break;
        }
        case "DOWNLOAD_SPLEETER_MODELS": {
          const res = await triggerModelDownloadAndBroadcast(false);
          sendResponse(res);
          break;
        }
        case "RESET_SPLEETER_MODELS": {
          const res = await triggerModelDownloadAndBroadcast(true);
          sendResponse(res);
          break;
        }
        default:
          sendResponse({ ok: false });
      }
    } catch (err) {
      sendResponse({
        ok: false,
        error: err instanceof Error ? err.message : "Service worker error",
      });
    }
  })();

  return true;
});
