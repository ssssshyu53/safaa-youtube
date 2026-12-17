import { useState } from "react";
import { motion, useReducedMotion } from "motion/react";
import {
  CloudArrowDown,
  Cpu,
  EyeSlash,
  ShieldCheck,
  Waveform,
} from "@phosphor-icons/react";
import {
  AUDIO_STAGES,
  COVER_STYLES,
  MODESTY_PIPELINE_STEPS,
  type AudioModeId,
  type CoverStyleId,
} from "../data/safaaData";

export function EnginesSection() {
  const [audioMode, setAudioMode] = useState<AudioModeId>("ON_DEVICE");
  const [coverStyle, setCoverStyle] = useState<CoverStyleId>("OUTLINE");
  const reduceMotion = useReducedMotion();

  const currentAudio = AUDIO_STAGES[audioMode];
  const currentCover =
    COVER_STYLES.find((c) => c.id === coverStyle) ?? COVER_STYLES[0];

  return (
    <section id="engines" className="mx-auto max-w-7xl px-4 py-20 sm:px-6 lg:px-8 lg:py-24">
      <div className="mb-14 max-w-2xl">
        <p className="font-mono-tech text-xs font-semibold uppercase tracking-wider text-[var(--accent)]">
          SAFAA V6.0 CORE PIPELINE
        </p>
        <h2 className="mt-3 text-3xl font-bold tracking-tight text-[var(--text-primary)] sm:text-4xl">
          محرّكان مستقلان يعملان في الخلفية قبل أن يصل الصوت والصورة إليك
        </h2>
      </div>

      {/* Zig-zag Row 1: Real-Time Audio Removal */}
      <motion.div
        initial={reduceMotion ? false : { opacity: 0, y: 20 }}
        whileInView={{ opacity: 1, y: 0 }}
        viewport={{ once: true, amount: 0.2 }}
        transition={{ duration: 0.5, ease: [0.16, 1, 0.3, 1] }}
        className="grid grid-cols-1 items-center gap-10 border-b border-[var(--border)] pb-16 lg:grid-cols-12 lg:gap-12"
      >
        <div className="lg:col-span-5">
          <div className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--surface)] px-3 py-1.5 text-xs font-semibold text-[var(--accent)]">
            <Waveform size={16} weight="bold" aria-hidden="true" />
            <span>01 · عزل الموسيقى</span>
          </div>
          <h3 className="mt-4 text-2xl font-bold text-[var(--text-primary)] sm:text-3xl">
            {currentAudio.title}
          </h3>
          <p className="mt-3 text-base leading-relaxed text-[var(--text-secondary)]">
            {currentAudio.subtitle}
          </p>

          <div className="mt-6 flex flex-wrap gap-2.5" role="group" aria-label="اختر محرك العزل الصوتي">
            <button
              type="button"
              onClick={() => setAudioMode("ON_DEVICE")}
              className={`btn-tactile inline-flex h-10 items-center gap-2 rounded-full px-4 text-xs font-bold whitespace-nowrap sm:text-sm ${
                audioMode === "ON_DEVICE"
                  ? "bg-[var(--accent)] text-[var(--on-accent)]"
                  : "border border-[var(--border)] bg-[var(--surface)] text-[var(--text-primary)]"
              }`}
            >
              <Cpu size={16} weight="bold" aria-hidden="true" />
              <span>محلي فوري · ONNX</span>
            </button>
            <button
              type="button"
              onClick={() => setAudioMode("CLOUD_HLS")}
              className={`btn-tactile inline-flex h-10 items-center gap-2 rounded-full px-4 text-xs font-bold whitespace-nowrap sm:text-sm ${
                audioMode === "CLOUD_HLS"
                  ? "bg-[var(--accent)] text-[var(--on-accent)]"
                  : "border border-[var(--border)] bg-[var(--surface)] text-[var(--text-primary)]"
              }`}
            >
              <CloudArrowDown size={16} weight="bold" aria-hidden="true" />
              <span>سحابي · BS-RoFormer</span>
            </button>
          </div>
        </div>

        <div className="lg:col-span-7">
          <div className="rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-5 sm:p-6">
            <div className="mb-4 flex items-center justify-between border-b border-[var(--border)] pb-3">
              <span className="font-mono-tech text-xs font-semibold text-[var(--accent)]">
                {currentAudio.latencyLabel}
              </span>
              <span className="text-xs text-[var(--text-secondary)]">
                44.1 kHz Stereo PCM16
              </span>
            </div>
            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              {currentAudio.steps.map((step) => (
                <div
                  key={step.code}
                  className="rounded-xl border border-[var(--border)] bg-[var(--bg)] p-4"
                >
                  <span className="font-mono-tech text-xs font-bold text-[var(--accent)]">
                    {step.code}
                  </span>
                  <h4 className="mt-1.5 text-sm font-bold text-[var(--text-primary)]">
                    {step.title}
                  </h4>
                  <p className="mt-1 text-xs leading-relaxed text-[var(--text-secondary)]">
                    {step.detail}
                  </p>
                </div>
              ))}
            </div>
          </div>
        </div>
      </motion.div>

      {/* Zig-zag Row 2: Surgical Women & Modesty Shield */}
      <motion.div
        initial={reduceMotion ? false : { opacity: 0, y: 20 }}
        whileInView={{ opacity: 1, y: 0 }}
        viewport={{ once: true, amount: 0.2 }}
        transition={{ duration: 0.5, ease: [0.16, 1, 0.3, 1] }}
        className="grid grid-cols-1 items-center gap-10 pt-16 lg:grid-cols-12 lg:gap-12"
      >
        <div className="order-2 lg:order-1 lg:col-span-7">
          <div className="rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-5 sm:p-6">
            <div className="mb-4 flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border)] pb-3">
              <span className="inline-flex items-center gap-1.5 text-xs font-bold text-[var(--accent)]">
                <ShieldCheck size={16} weight="fill" aria-hidden="true" />
                <span>الوضع المغلق افتراضياً (Fail-Closed)</span>
              </span>
              <span className="font-mono-tech text-xs text-[var(--text-secondary)]">
                {currentCover.engineTag}
              </span>
            </div>

            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              {MODESTY_PIPELINE_STEPS.map((step) => (
                <div
                  key={step.code}
                  className="rounded-xl border border-[var(--border)] bg-[var(--bg)] p-4"
                >
                  <span className="font-mono-tech text-xs font-bold text-[var(--accent)]">
                    {step.code}
                  </span>
                  <h4 className="mt-1.5 text-sm font-bold text-[var(--text-primary)]">
                    {step.title}
                  </h4>
                  <p className="mt-1 text-xs leading-relaxed text-[var(--text-secondary)]">
                    {step.detail}
                  </p>
                </div>
              ))}
            </div>

            <div className="mt-4 rounded-xl border border-[var(--border)] bg-[var(--elevated)]/60 px-4 py-3 text-xs text-[var(--text-secondary)]">
              تعمل نماذج <span className="font-mono-tech font-semibold text-[var(--text-primary)]">NudeNet v3 + InsightFace</span> المدمجة فوراً من أول ثانية حتى قبل اكتمال تنزيل نماذج <span className="font-mono-tech font-semibold text-[var(--text-primary)]">YOLO11n-seg</span>.
            </div>
          </div>
        </div>

        <div className="order-1 lg:order-2 lg:col-span-5">
          <div className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--surface)] px-3 py-1.5 text-xs font-semibold text-[var(--accent)]">
            <EyeSlash size={16} weight="bold" aria-hidden="true" />
            <span>02 · صَون البصري وتظليل الصور المصغرة</span>
          </div>
          <h3 className="mt-4 text-2xl font-bold text-[var(--text-primary)] sm:text-3xl">
            تظليل جراحي على حدود الجسم وتعتيم فوري للصور المصغّرة
          </h3>
          <p className="mt-3 text-base leading-relaxed text-[var(--text-secondary)]">
            {currentCover.description}
          </p>

          <div className="mt-6 flex flex-wrap gap-2" role="group" aria-label="أنماط التغطية البصرية">
            {COVER_STYLES.map((style) => {
              const active = coverStyle === style.id;
              return (
                <button
                  key={style.id}
                  type="button"
                  onClick={() => setCoverStyle(style.id)}
                  className={`btn-tactile h-10 rounded-full px-4 text-xs font-bold whitespace-nowrap sm:text-sm ${
                    active
                      ? "bg-[var(--accent)] text-[var(--on-accent)]"
                      : "border border-[var(--border)] bg-[var(--surface)] text-[var(--text-primary)]"
                  }`}
                >
                  {style.label}
                </button>
              );
            })}
          </div>
        </div>
      </motion.div>
    </section>
  );
}
