import { useState } from "react";
import { motion, useReducedMotion } from "motion/react";
import {
  CheckCircle,
  EyeSlash,
  MusicNotesSimple,
  Play,
  ShieldCheck,
  SpeakerHigh,
  Sun,
  Moon,
  Waveform,
} from "@phosphor-icons/react";
import { COVER_STYLES, type CoverStyleId, type ThemeMode } from "../data/safaaData";

interface HeroPhoneMockupProps {
  theme: ThemeMode;
  onToggleTheme: () => void;
}

const WAVE_HEIGHTS = [0.42, 0.85, 0.6, 0.94, 0.5, 0.78, 0.9, 0.45, 0.72, 0.88, 0.56, 0.68];

export function HeroPhoneMockup({ theme, onToggleTheme }: HeroPhoneMockupProps) {
  const [musicRemoved, setMusicRemoved] = useState(true);
  const [coverStyle, setCoverStyle] = useState<CoverStyleId>("OUTLINE");
  const reduceMotion = useReducedMotion();

  return (
    <motion.div
      initial={reduceMotion ? false : { opacity: 0, y: 18 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.55, ease: [0.16, 1, 0.3, 1] }}
      className="relative mx-auto w-full max-w-[400px]"
    >
      <div
        className="relative overflow-hidden rounded-[28px] border border-[var(--border)] bg-[var(--surface)] p-4 shadow-[var(--shadow-tint)]"
      >
        {/* Top app bar mimicking Safaa watch screen */}
        <div className="mb-3 flex items-center justify-between border-b border-[var(--border)] pb-3">
          <div className="flex items-center gap-2.5">
            <img
              src="./safaa-logo.jpg"
              alt="أيقونة صفاء"
              width={28}
              height={28}
              className="h-7 w-7 rounded-lg object-cover"
            />
            <div>
              <p className="text-xs font-bold text-[var(--text-primary)]">
                مشغّل صفاء المباشر
              </p>
              <p className="font-mono-tech text-[10px] text-[var(--text-secondary)]">
                {theme === "light" ? "الوضع النهاري" : "الوضع الداكن"} · 720p HD
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onToggleTheme}
            aria-label="تبديل مظهر العرض داخل التطبيق"
            className="btn-tactile inline-flex items-center gap-1 rounded-full border border-[var(--border)] bg-[var(--elevated)] px-2.5 py-1 text-[11px] font-medium text-[var(--text-primary)] hover:border-[var(--accent)]"
          >
            {theme === "light" ? (
              <Moon size={13} weight="bold" className="text-[var(--accent)]" />
            ) : (
              <Sun size={13} weight="bold" className="text-[var(--accent)]" />
            )}
            <span>{theme === "light" ? "داكن" : "نهاري"}</span>
          </button>
        </div>

        {/* Simulated video surface with OpenGL ES 2.0 CensorRenderer */}
        <div className="relative overflow-hidden rounded-2xl border border-[var(--border)] bg-[var(--bg)] p-3.5">
          {/* Status badge overlay matching PlayerScreen */}
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <span className="inline-flex items-center gap-1.5 rounded-full border border-[var(--accent)]/40 bg-[var(--accent-soft)] px-2.5 py-1 text-[11px] font-bold text-[var(--accent)]">
              <ShieldCheck size={14} weight="fill" aria-hidden="true" />
              <span>صفاء البصري · ذكي</span>
            </span>
            <span className="font-mono-tech rounded-lg border border-[var(--border)] bg-[var(--surface)] px-2 py-0.5 text-[10px] text-[var(--text-secondary)]">
              فحص استباقي محلي
            </span>
          </div>

          {/* Scene diagram showing Male verified vs Female surgical censor */}
          <div className="grid grid-cols-2 gap-3">
            {/* Cleared male subject (5 agreeing InsightFace votes) */}
            <div className="relative flex flex-col justify-between rounded-xl border border-[var(--border)] bg-[var(--surface)] p-3">
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-semibold text-[var(--text-primary)]">
                  المتحدث الرئيسي
                </span>
                <CheckCircle size={15} weight="fill" className="text-[var(--accent)]" />
              </div>

              <div className="my-3 flex flex-col items-center">
                <div className="h-9 w-9 rounded-full border-2 border-[var(--accent)] bg-[var(--accent-soft)]" />
                <div className="mt-1.5 h-10 w-14 rounded-t-xl border border-[var(--border)] bg-[var(--elevated)]" />
              </div>

              <div className="font-mono-tech flex items-center justify-between text-[10px] text-[var(--accent)]">
                <span>واضح</span>
                <span>تحقق مزدوج</span>
              </div>
            </div>

            {/* Covered subject responding to coverStyle */}
            <div className="relative flex flex-col justify-between overflow-hidden rounded-xl border border-[var(--border)] bg-[var(--surface)] p-3">
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-semibold text-[var(--text-primary)]">
                  حجب جراحي
                </span>
                <EyeSlash size={15} weight="bold" className="text-[var(--accent)]" />
              </div>

              <div className="relative my-3 flex flex-col items-center">
                {/* Base silhouette */}
                <div className="h-9 w-9 rounded-full bg-[var(--elevated)]" />
                <div className="mt-1.5 h-10 w-14 rounded-t-xl bg-[var(--elevated)]" />

                {/* Dynamic cover overlay depending on coverStyle */}
                {coverStyle === "FACE" && (
                  <div
                    aria-label="تغطية الوجه"
                    className="absolute top-0 h-10 w-11 rounded-lg border border-[var(--accent)] bg-[var(--bg)]/95"
                    style={{
                      backgroundImage:
                        "radial-gradient(var(--accent) 1.2px, transparent 1.2px)",
                      backgroundSize: "6px 6px",
                    }}
                  />
                )}
                {coverStyle === "BODY" && (
                  <div
                    aria-label="تغطية الجسم بالكامل"
                    className="absolute inset-x-1 -top-1 bottom-0 rounded-lg border border-[var(--accent)] bg-[var(--bg)]/95"
                    style={{
                      backgroundImage:
                        "radial-gradient(var(--accent) 1.3px, transparent 1.3px)",
                      backgroundSize: "7px 7px",
                    }}
                  />
                )}
                {coverStyle === "OUTLINE" && (
                  <div
                    aria-label="تغطية حدود الجسم"
                    className="absolute inset-x-2 -top-1 bottom-0 rounded-t-full border-2 border-[var(--accent)] bg-[var(--bg)]/95"
                    style={{
                      backgroundImage:
                        "repeating-linear-gradient(45deg, var(--accent-soft) 0px, var(--accent-soft) 4px, transparent 4px, transparent 8px)",
                    }}
                  />
                )}
              </div>

              <div className="font-mono-tech flex items-center justify-between text-[10px] text-[var(--text-secondary)]">
                <span>{COVER_STYLES.find((c) => c.id === coverStyle)?.label}</span>
                <span>مباشر</span>
              </div>

              {coverStyle === "FRAME" && (
                <div className="absolute inset-0 flex flex-col items-center justify-center bg-[var(--bg)]/96 p-2 text-center">
                  <EyeSlash size={20} weight="bold" className="mb-1 text-[var(--accent)]" />
                  <span className="text-[11px] font-bold text-[var(--text-primary)]">
                    تعتيم كامل الإطار
                  </span>
                </div>
              )}
            </div>
          </div>

          {/* Seek bar & SponsorBlock marker */}
          <div className="mt-3.5 flex items-center gap-2">
            <Play size={14} weight="fill" className="text-[var(--accent)]" aria-hidden="true" />
            <div className="relative h-1.5 flex-1 overflow-hidden rounded-full bg-[var(--elevated)]">
              <div className="h-full w-3/5 rounded-full bg-[var(--accent)]" />
              <div
                title="مقطع دعائي تم تخطيه"
                className="absolute top-0 right-[22%] h-full w-5 bg-[var(--text-primary)]/45"
              />
            </div>
            <span className="font-mono-tech text-[10px] text-[var(--text-secondary)]">
              04:18
            </span>
          </div>
        </div>

        {/* Interactive Spleeter ONNX Stem Visualizer */}
        <div className="mt-3 rounded-2xl border border-[var(--border)] bg-[var(--bg)] p-3.5">
          <div className="mb-2.5 flex items-center justify-between gap-2">
            <div className="flex items-center gap-1.5">
              <Waveform size={15} weight="bold" className="text-[var(--accent)]" aria-hidden="true" />
              <span className="text-xs font-bold text-[var(--text-primary)]">
                عزل الصوت الحي
              </span>
            </div>
            <button
              type="button"
              onClick={() => setMusicRemoved((prev) => !prev)}
              className={`btn-tactile inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-[11px] font-bold whitespace-nowrap ${
                musicRemoved
                  ? "bg-[var(--accent)] text-[var(--on-accent)]"
                  : "border border-[var(--border)] bg-[var(--surface)] text-[var(--text-primary)]"
              }`}
            >
              {musicRemoved ? (
                <>
                  <SpeakerHigh size={13} weight="bold" aria-hidden="true" />
                  <span>بدون موسيقى (محلي)</span>
                </>
              ) : (
                <>
                  <MusicNotesSimple size={13} weight="bold" aria-hidden="true" />
                  <span>الصوت الأصلي</span>
                </>
              )}
            </button>
          </div>

          {/* 2 stem tracks */}
          <div className="space-y-2">
            <div className="flex items-center gap-2.5">
              <span className="w-16 shrink-0 text-[11px] font-medium text-[var(--text-primary)]">
                الصوت البشري
              </span>
              <div className="flex h-6 flex-1 items-end gap-1">
                {WAVE_HEIGHTS.map((h, idx) => (
                  <motion.span
                    key={`vocal-${idx}`}
                    className="flex-1 origin-bottom rounded-full bg-[var(--accent)]"
                    style={{ height: "100%" }}
                    animate={
                      reduceMotion
                        ? { scaleY: h }
                        : {
                            scaleY: [h * 0.72, h, h * 0.8],
                          }
                    }
                    transition={
                      reduceMotion
                        ? undefined
                        : {
                            duration: 1.3 + idx * 0.08,
                            repeat: Infinity,
                            repeatType: "reverse",
                            ease: "easeInOut",
                          }
                    }
                  />
                ))}
              </div>
              <span className="font-mono-tech w-9 text-left text-[10px] font-semibold text-[var(--accent)]">
                100%
              </span>
            </div>

            <div className="flex items-center gap-2.5">
              <span className="w-16 shrink-0 text-[11px] font-medium text-[var(--text-secondary)]">
                الموسيقى
              </span>
              <div className="flex h-5 flex-1 items-end gap-1">
                {WAVE_HEIGHTS.map((h, idx) => (
                  <motion.span
                    key={`music-${idx}`}
                    className="flex-1 origin-bottom rounded-full bg-[var(--text-secondary)]/45"
                    style={{ height: "100%" }}
                    animate={{
                      scaleY: musicRemoved ? 0.14 : h * 0.82,
                      opacity: musicRemoved ? 0.35 : 0.85,
                    }}
                    transition={{ duration: 0.3, ease: [0.16, 1, 0.3, 1] }}
                  />
                ))}
              </div>
              <span className="font-mono-tech w-9 text-left text-[10px] text-[var(--text-secondary)]">
                {musicRemoved ? "0%" : "100%"}
              </span>
            </div>
          </div>
        </div>

        {/* Cover Style selector strip */}
        <div className="mt-3">
          <div className="grid grid-cols-4 gap-1.5" role="group" aria-label="اختر نمط التظليل البصري">
            {COVER_STYLES.map((style) => {
              const active = coverStyle === style.id;
              return (
                <button
                  key={style.id}
                  type="button"
                  onClick={() => setCoverStyle(style.id)}
                  className={`btn-tactile rounded-full px-2 py-1.5 text-[11px] font-semibold whitespace-nowrap ${
                    active
                      ? "bg-[var(--accent-soft)] text-[var(--accent)] border border-[var(--accent)]/50"
                      : "border border-[var(--border)] bg-[var(--bg)] text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                  }`}
                >
                  {style.label}
                </button>
              );
            })}
          </div>
        </div>
      </div>
    </motion.div>
  );
}
