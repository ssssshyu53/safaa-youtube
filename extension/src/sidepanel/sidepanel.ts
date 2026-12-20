import {
  getSessionState,
  getSettings,
  getStats,
  resetStats,
  updateSettings,
} from "../shared/storage";
import type {
  CoverStyle,
  FontFamilyId,
  SafaaSessionState,
  SafaaSettings,
  SafaaStats,
  SuppressionStrength,
  VideoCoverMode,
  VisualStrictness,
} from "../shared/types";
import { applyFontFamily, applyTheme, getActiveTabInfo, safeSendMessage } from "../shared/ui-helpers";

let currentSettings: SafaaSettings;
let currentStats: SafaaStats;
let currentSession: SafaaSessionState;

function setLiveStatus(text: string): void {
  const el = document.getElementById("sp-live-status");
  if (el) el.textContent = text;
}

function setSwitchState(id: string, on: boolean, onLabel = "مفعّل", offLabel = "متوقف"): void {
  const btn = document.getElementById(id);
  if (!btn) return;
  btn.setAttribute("aria-checked", String(on));
  const txt = btn.querySelector(".sp-switch-text");
  if (txt) txt.textContent = on ? onLabel : offLabel;
}

function renderSidePanel(): void {
  applyTheme(currentSettings.theme);
  applyFontFamily(currentSettings.fontFamily);

  const fontSel = document.getElementById("sp-font-family") as HTMLSelectElement | null;
  if (fontSel) fontSel.value = currentSettings.fontFamily;

  const themeBtn = document.getElementById("sp-theme-btn");
  if (themeBtn) {
    const isLight = currentSettings.theme === "light";
    themeBtn.textContent = isLight ? "الوضع الداكن" : "الوضع النهاري";
    themeBtn.setAttribute("aria-pressed", String(isLight));
  }

  const audioActive = currentSettings.audioEnabled || currentSession.captureState === "active";
  setSwitchState("sp-audio-toggle", audioActive, "نشط", "إيقاف");
  const audioStateEl = document.getElementById("sp-audio-state");
  if (audioStateEl) {
    if (currentSession.modelStatus === "downloading") {
      audioStateEl.textContent = `جاري تجهيز ملفات العزل الذكي (${currentSession.modelProgress}%)…`;
    } else if (audioActive) {
      audioStateEl.textContent =
        currentSession.modelStatus === "ready"
          ? "عزل موسيقى ذكي نشط الآن ✓"
          : "جاري تجهيز ملفات العزل الذكي تلقائياً...";
    } else {
      audioStateEl.textContent = "الصوت الأصلي — اضغط تشغيل لعزل الموسيقى عن تبويب يوتيوب";
    }
  }

  const vuPct = audioActive ? Math.round(currentSession.audioLevel * 100) : 0;
  const meter = document.getElementById("sp-vu-meter") as HTMLProgressElement | null;
  const meterLbl = document.getElementById("sp-vu-percent");
  if (meter) meter.value = vuPct;
  if (meterLbl) meterLbl.textContent = `${vuPct}%`;

  const strengthSelect = document.getElementById("sp-strength") as HTMLSelectElement | null;
  if (strengthSelect) strengthSelect.value = currentSettings.suppressionStrength;

  const modelStatusEl = document.getElementById("sp-model-status");
  const downloadBtn = document.getElementById("sp-download-models") as HTMLButtonElement | null;
  const modelProg = document.getElementById("sp-model-progress") as HTMLProgressElement | null;
  if (modelStatusEl && downloadBtn && modelProg) {
    if (currentSession.modelStatus === "ready") {
      modelStatusEl.textContent = "جاهزة مدمجةً وتعمل محلياً على جهازك ✓";
      downloadBtn.textContent = "إعادة تهيئة";
      downloadBtn.disabled = false;
      modelProg.classList.add("sp-hidden");
    } else if (currentSession.modelStatus === "downloading") {
      modelStatusEl.textContent = `جاري التهيئة (${currentSession.modelProgress}%)…`;
      downloadBtn.textContent = "جاري التجهيز";
      downloadBtn.disabled = true;
      modelProg.classList.remove("sp-hidden");
      modelProg.value = currentSession.modelProgress;
    } else {
      modelStatusEl.textContent =
        currentSession.modelError ?? "اضغط تجهيز لتفعيل ملفات العزل المدمجة";
      downloadBtn.textContent = "تجهيز الملفات";
      downloadBtn.disabled = false;
      modelProg.classList.add("sp-hidden");
    }
  }

  setSwitchState("sp-visual-toggle", currentSettings.visualShieldEnabled);
  const strictSel = document.getElementById("sp-strictness") as HTMLSelectElement | null;
  if (strictSel) strictSel.value = currentSettings.visualStrictness;

  const coverSel = document.getElementById("sp-cover-style") as HTMLSelectElement | null;
  if (coverSel) coverSel.value = currentSettings.coverStyle;

  const videoCoverSel = document.getElementById("sp-video-cover-mode") as HTMLSelectElement | null;
  if (videoCoverSel) videoCoverSel.value = currentSettings.videoCoverMode;

  (document.getElementById("sp-nsfw-check") as HTMLInputElement).checked = currentSettings.nsfwEnabled;
  (document.getElementById("sp-adblock-check") as HTMLInputElement).checked = currentSettings.adBlockEnabled;
  (document.getElementById("sp-sponsor-check") as HTMLInputElement).checked = currentSettings.sponsorBlockEnabled;
  (document.getElementById("sp-cat-sponsor") as HTMLInputElement).checked =
    currentSettings.sponsorCategories.sponsor;
  (document.getElementById("sp-cat-selfpromo") as HTMLInputElement).checked =
    currentSettings.sponsorCategories.selfpromo;
  (document.getElementById("sp-cat-interaction") as HTMLInputElement).checked =
    currentSettings.sponsorCategories.interaction;

  const listEl = document.getElementById("sp-channels-list");
  if (listEl) {
    listEl.innerHTML = "";
    if (currentSettings.trustedChannels.length === 0) {
      const empty = document.createElement("li");
      empty.className = "sp-muted";
      empty.textContent = "لا توجد قنوات موثوقة بعد.";
      listEl.appendChild(empty);
    } else {
      for (const ch of currentSettings.trustedChannels) {
        const li = document.createElement("li");
        li.className = "sp-channel-item";
        const span = document.createElement("span");
        span.textContent = ch;
        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "sp-btn-outline";
        delBtn.textContent = "حذف";
        delBtn.setAttribute("aria-label", `إزالة ${ch} من القنوات الموثوقة`);
        delBtn.addEventListener("click", async () => {
          const next = currentSettings.trustedChannels.filter((c) => c !== ch);
          await patchSettings({ trustedChannels: next });
        });
        li.appendChild(span);
        li.appendChild(delBtn);
        listEl.appendChild(li);
      }
    }
  }

  document.getElementById("stat-thumbs")!.textContent = String(currentStats.thumbnailsScanned);
  document.getElementById("stat-veiled")!.textContent = String(currentStats.itemsVeiled);
  document.getElementById("stat-ads")!.textContent = String(currentStats.adsSkipped);
  document.getElementById("stat-sponsors")!.textContent = String(currentStats.sponsorsSkipped);
}

async function patchSettings(patch: Partial<SafaaSettings>): Promise<void> {
  const res = await safeSendMessage<{ settings?: SafaaSettings }>({
    type: "SETTINGS_CHANGED",
    patch,
  });
  currentSettings = res?.settings ?? (await updateSettings(patch));
  renderSidePanel();
}

async function initSidePanel(): Promise<void> {
  const [settings, stats, session] = await Promise.all([
    getSettings(),
    getStats(),
    getSessionState(),
  ]);
  currentSettings = settings;
  currentStats = stats;
  currentSession = session;
  renderSidePanel();

  void safeSendMessage({ type: "GET_MODEL_STATUS" }).then(async () => {
    currentSession = await getSessionState();
    renderSidePanel();
  });

  document.getElementById("sp-theme-btn")?.addEventListener("click", async () => {
    const next = currentSettings.theme === "dark" ? "light" : "dark";
    await patchSettings({ theme: next });
    setLiveStatus(next === "light" ? "تم التبديل إلى الوضع النهاري" : "تم التبديل إلى الوضع الداكن");
  });

  document.getElementById("sp-audio-toggle")?.addEventListener("click", async () => {
    const active = currentSettings.audioEnabled || currentSession.captureState === "active";
    if (active) {
      await patchSettings({ audioEnabled: false });
      await safeSendMessage({ type: "STOP_TAB_AUDIO" });
      setLiveStatus("تم التبديل إلى الصوت الأصلي");
    } else {
      await patchSettings({ audioEnabled: true });
      const tab = await getActiveTabInfo();
      const res = await safeSendMessage<{ ok?: boolean; error?: string }>({
        type: "START_TAB_AUDIO",
        tabId: tab.tabId,
      });
      if (res && !res.ok) {
        setLiveStatus(res.error ?? "تعذّر تفعيل العزل في التبويب الحالي");
      } else {
        setLiveStatus("تم تفعيل عزل الموسيقى الفوري");
      }
    }
    currentSession = await getSessionState();
    renderSidePanel();
  });

  document.getElementById("sp-strength")?.addEventListener("change", async (e) => {
    const strength = (e.target as HTMLSelectElement).value as SuppressionStrength;
    await patchSettings({ suppressionStrength: strength });
  });

  document.getElementById("sp-download-models")?.addEventListener("click", async () => {
    const isReset = currentSession.modelStatus === "ready";
    setLiveStatus(isReset ? "جاري إعادة تهيئة ملفات العزل المحلية…" : "جاري تجهيز ملفات العزل المحلية…");
    currentSession = { ...currentSession, modelStatus: "downloading", modelProgress: 1, modelError: null };
    renderSidePanel();
    await safeSendMessage({
      type: isReset ? "RESET_SPLEETER_MODELS" : "DOWNLOAD_SPLEETER_MODELS",
    });
    currentSession = await getSessionState();
    renderSidePanel();
    if (currentSession.modelStatus === "ready") {
      setLiveStatus("تم تجهيز ملفات العزل الذكي بنجاح ✓");
    }
  });

  document.getElementById("sp-visual-toggle")?.addEventListener("click", async () => {
    await patchSettings({ visualShieldEnabled: !currentSettings.visualShieldEnabled });
  });

  document.getElementById("sp-strictness")?.addEventListener("change", async (e) => {
    await patchSettings({
      visualStrictness: (e.target as HTMLSelectElement).value as VisualStrictness,
    });
  });

  document.getElementById("sp-cover-style")?.addEventListener("change", async (e) => {
    await patchSettings({ coverStyle: (e.target as HTMLSelectElement).value as CoverStyle });
  });

  document.getElementById("sp-video-cover-mode")?.addEventListener("change", async (e) => {
    await patchSettings({
      videoCoverMode: (e.target as HTMLSelectElement).value as VideoCoverMode,
    });
  });

  document.getElementById("sp-font-family")?.addEventListener("change", async (e) => {
    const fontFamily = (e.target as HTMLSelectElement).value as FontFamilyId;
    await patchSettings({ fontFamily });
    setLiveStatus("تم تحديث نوع الخط بنجاح");
  });

  document.getElementById("sp-nsfw-check")?.addEventListener("change", async (e) => {
    await patchSettings({ nsfwEnabled: (e.target as HTMLInputElement).checked });
  });

  document.getElementById("sp-adblock-check")?.addEventListener("change", async (e) => {
    await patchSettings({ adBlockEnabled: (e.target as HTMLInputElement).checked });
  });

  document.getElementById("sp-sponsor-check")?.addEventListener("change", async (e) => {
    await patchSettings({ sponsorBlockEnabled: (e.target as HTMLInputElement).checked });
  });

  const bindSponsorCat = (id: string, key: "sponsor" | "selfpromo" | "interaction") => {
    document.getElementById(id)?.addEventListener("change", async (e) => {
      await patchSettings({
        sponsorCategories: {
          ...currentSettings.sponsorCategories,
          [key]: (e.target as HTMLInputElement).checked,
        },
      });
    });
  };
  bindSponsorCat("sp-cat-sponsor", "sponsor");
  bindSponsorCat("sp-cat-selfpromo", "selfpromo");
  bindSponsorCat("sp-cat-interaction", "interaction");

  document.getElementById("sp-channel-form")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const input = document.getElementById("sp-channel-input") as HTMLInputElement;
    const val = input.value.trim();
    if (!val) return;
    await patchSettings({ trustedChannels: [...currentSettings.trustedChannels, val] });
    input.value = "";
    setLiveStatus(`تمت إضافة «${val}» إلى القنوات الموثوقة`);
  });

  document.getElementById("sp-reset-stats")?.addEventListener("click", async () => {
    currentStats = await resetStats();
    renderSidePanel();
    setLiveStatus("تم تصفير الإحصائيات");
  });

  if (typeof chrome !== "undefined" && chrome.storage?.onChanged) {
    chrome.storage.onChanged.addListener(async () => {
      const [s, st, ses] = await Promise.all([getSettings(), getStats(), getSessionState()]);
      currentSettings = s;
      currentStats = st;
      currentSession = ses;
      renderSidePanel();
    });
  }

  window.setInterval(async () => {
    const [st, ses] = await Promise.all([getStats(), getSessionState()]);
    currentStats = st;
    currentSession = ses;
    renderSidePanel();
  }, 1200);
}

void initSidePanel();
