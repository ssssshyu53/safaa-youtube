import {
  getSessionState,
  getSettings,
  isChannelTrusted,
  updateSettings,
} from "../shared/storage";
import type { CoverStyle, SafaaSessionState, SafaaSettings, SuppressionStrength } from "../shared/types";
import { applyFontFamily, applyTheme, getActiveTabInfo, safeSendMessage } from "../shared/ui-helpers";

let currentSettings: SafaaSettings;
let currentSession: SafaaSessionState;
let activeTabId: number | undefined;
let activeWindowId: number | undefined;
let activeChannelName = "";
let isYouTubeTab = false;

function setSwitchVisual(btn: HTMLElement | null, on: boolean, onLabel = "مفعّل", offLabel = "متوقف"): void {
  if (!btn) return;
  btn.setAttribute("aria-checked", String(on));
  const span = btn.querySelector(".switch-label");
  if (span) span.textContent = on ? onLabel : offLabel;
}

function setStatusFeedback(msg: string): void {
  const el = document.getElementById("feedback-live");
  if (el) el.textContent = msg;
}

function renderUi(): void {
  applyTheme(currentSettings.theme);
  applyFontFamily(currentSettings.fontFamily);

  const themeBtn = document.getElementById("btn-theme");
  if (themeBtn) {
    const isLight = currentSettings.theme === "light";
    themeBtn.textContent = isLight ? "الوضع الداكن" : "الوضع النهاري";
    themeBtn.setAttribute("aria-pressed", String(isLight));
  }

  const audioActive =
    (isYouTubeTab && currentSettings.audioEnabled) || currentSession.captureState === "active";
  setSwitchVisual(document.getElementById("switch-audio-capture"), audioActive, "نشط", "إيقاف");
  const audioStatusEl = document.getElementById("audio-status-text");
  if (audioStatusEl) {
    if (currentSession.modelStatus === "downloading") {
      audioStatusEl.textContent = `جاري تجهيز ملفات العزل الذكي (${currentSession.modelProgress}%)…`;
    } else if (!isYouTubeTab) {
      audioStatusEl.textContent = "افتح تبويب يوتيوب ثم شغّل عزل الصوت";
    } else if (audioActive) {
      audioStatusEl.textContent =
        currentSession.modelStatus === "ready"
          ? "عزل موسيقى ذكي نشط ✓"
          : "جاري تجهيز ملفات العزل الذكي تلقائياً...";
    } else {
      audioStatusEl.textContent = "الصوت الأصلي — اضغط تشغيل لعزل الموسيقى";
    }
  }

  document.querySelectorAll<HTMLButtonElement>("[data-strength]").forEach((btn) => {
    btn.setAttribute("aria-pressed", String(btn.dataset.strength === currentSettings.suppressionStrength));
  });

  setSwitchVisual(document.getElementById("switch-visual-shield"), currentSettings.visualShieldEnabled);
  document.querySelectorAll<HTMLButtonElement>("[data-cover-style]").forEach((btn) => {
    btn.setAttribute("aria-pressed", String(btn.dataset.coverStyle === currentSettings.coverStyle));
  });

  setSwitchVisual(document.getElementById("switch-adblock"), currentSettings.adBlockEnabled);
  setSwitchVisual(document.getElementById("switch-sponsorblock"), currentSettings.sponsorBlockEnabled);

  const chText = document.getElementById("channel-name-text");
  const chBtn = document.getElementById("btn-trust-channel") as HTMLButtonElement | null;
  if (chText && chBtn) {
    if (activeChannelName) {
      const trusted = isChannelTrusted(currentSettings, activeChannelName);
      chText.textContent = trusted ? `${activeChannelName} (قناة موثوقة)` : activeChannelName;
      chBtn.disabled = false;
      chBtn.textContent = trusted ? "إزالة التوثيق" : "توثيق القناة";
    } else {
      chText.textContent = isYouTubeTab
        ? "شغّل فيديو للتعرف على اسم القناة"
        : "افتح فيديو في يوتيوب لإدارته من هنا";
      chBtn.disabled = true;
      chBtn.textContent = "توثيق القناة";
    }
  }
}

async function applySettingsPatch(patch: Partial<SafaaSettings>): Promise<void> {
  const res = await safeSendMessage<{ settings?: SafaaSettings }>({
    type: "SETTINGS_CHANGED",
    patch,
  });
  currentSettings = res?.settings ?? (await updateSettings(patch));
  renderUi();
}

async function initPopup(): Promise<void> {
  const [settings, session, tabInfo] = await Promise.all([
    getSettings(),
    getSessionState(),
    getActiveTabInfo(),
  ]);
  currentSettings = settings;
  currentSession = session;
  activeTabId = tabInfo.tabId;
  activeWindowId = tabInfo.windowId;
  activeChannelName = tabInfo.channelName;
  isYouTubeTab = tabInfo.isYouTube;
  renderUi();

  document.getElementById("btn-theme")?.addEventListener("click", async () => {
    const nextTheme = currentSettings.theme === "dark" ? "light" : "dark";
    await applySettingsPatch({ theme: nextTheme });
    setStatusFeedback(nextTheme === "light" ? "تم تفعيل الوضع النهاري" : "تم تفعيل الوضع الداكن");
  });

  document.getElementById("btn-sidepanel")?.addEventListener("click", async () => {
    if (typeof chrome !== "undefined" && chrome.sidePanel && activeWindowId !== undefined) {
      await chrome.sidePanel.open({ windowId: activeWindowId });
      window.close();
    } else {
      window.open("../sidepanel/sidepanel.html", "_blank");
    }
  });

  document.getElementById("switch-audio-capture")?.addEventListener("click", async () => {
    const isCurrentlyActive =
      (isYouTubeTab && currentSettings.audioEnabled) || currentSession.captureState === "active";
    if (isCurrentlyActive) {
      await applySettingsPatch({ audioEnabled: false });
      await safeSendMessage({ type: "STOP_TAB_AUDIO" });
      currentSession = await getSessionState();
      renderUi();
      setStatusFeedback("تم إيقاف عزل الصوت عن التبويب");
    } else {
      await applySettingsPatch({ audioEnabled: true });
      const res = await safeSendMessage<{ ok?: boolean; error?: string }>({
        type: "START_TAB_AUDIO",
        tabId: activeTabId,
      });
      currentSession = await getSessionState();
      renderUi();
      if (res && !res.ok) {
        setStatusFeedback(res.error ?? "تعذّر تفعيل العزل في هذه الصفحة");
      } else {
        setStatusFeedback("تم تفعيل عزل الموسيقى الفوري");
      }
    }
  });

  document.querySelectorAll<HTMLButtonElement>("[data-strength]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const strength = btn.dataset.strength as SuppressionStrength;
      await applySettingsPatch({ suppressionStrength: strength });
    });
  });

  void safeSendMessage({ type: "GET_MODEL_STATUS" }).then(async () => {
    currentSession = await getSessionState();
    renderUi();
  });

  if (typeof chrome !== "undefined" && chrome.storage?.onChanged) {
    chrome.storage.onChanged.addListener(async () => {
      currentSession = await getSessionState();
      renderUi();
    });
  }

  document.getElementById("switch-visual-shield")?.addEventListener("click", async () => {
    const next = !currentSettings.visualShieldEnabled;
    await applySettingsPatch({ visualShieldEnabled: next });
    setStatusFeedback(next ? "تم تفعيل صفاء البصري" : "تم إيقاف صفاء البصري");
  });

  document.querySelectorAll<HTMLButtonElement>("[data-cover-style]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const style = btn.dataset.coverStyle as CoverStyle;
      await applySettingsPatch({ coverStyle: style });
    });
  });

  document.getElementById("switch-adblock")?.addEventListener("click", async () => {
    await applySettingsPatch({ adBlockEnabled: !currentSettings.adBlockEnabled });
  });

  document.getElementById("switch-sponsorblock")?.addEventListener("click", async () => {
    await applySettingsPatch({ sponsorBlockEnabled: !currentSettings.sponsorBlockEnabled });
  });

  document.getElementById("btn-trust-channel")?.addEventListener("click", async () => {
    if (!activeChannelName) return;
    const trusted = isChannelTrusted(currentSettings, activeChannelName);
    const nextList = trusted
      ? currentSettings.trustedChannels.filter((x) => x.toLowerCase() !== activeChannelName.toLowerCase())
      : [...currentSettings.trustedChannels, activeChannelName];
    await applySettingsPatch({ trustedChannels: nextList });
    setStatusFeedback(trusted ? `تمت إزالة ${activeChannelName}` : `تم توثيق ${activeChannelName}`);
  });
}

void initPopup();
