import { motion, useReducedMotion } from "motion/react";
import {
  CheckCircle,
  LockKey,
  Moon,
  SlidersHorizontal,
  Sun,
  YoutubeLogo,
} from "@phosphor-icons/react";
import { type ThemeMode, VERIFIED_MODELS } from "../data/safaaData";

interface FeaturesBentoProps {
  theme: ThemeMode;
  onSetTheme: (mode: ThemeMode) => void;
}

export function FeaturesBento({ theme, onSetTheme }: FeaturesBentoProps) {
  const reduceMotion = useReducedMotion();

  return (
    <section
      id="privacy"
      className="border-t border-[var(--border)] bg-[var(--surface)]/45 py-20 lg:py-24"
    >
      <div className="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
        <div className="mb-12 max-w-2xl">
          <p className="font-mono-tech text-xs font-semibold uppercase tracking-wider text-[var(--accent)]">
            HYBRID YOUTUBE + DAYLIGHT + PRIVACY
          </p>
          <h2 className="mt-3 text-3xl font-bold tracking-tight text-[var(--text-primary)] sm:text-4xl">
            هوية صفاء في الوضع النهاري والداكن، بلا إعلانات وبخصوصية تامة
          </h2>
        </div>

        {/* Exact 4-cell asymmetric Bento Grid (7+5, 5+7) */}
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          {/* Cell 1 (7 cols): Daylight & Dark Mode Showcase */}
          <motion.article
            initial={reduceMotion ? false : { opacity: 0, y: 18 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, ease: [0.16, 1, 0.3, 1] }}
            className="flex flex-col justify-between rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-6 lg:col-span-7"
          >
            <div>
              <div className="flex flex-wrap items-center justify-between gap-3">
                <span className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--bg)] px-3 py-1 text-xs font-semibold text-[var(--accent)]">
                  {theme === "light" ? (
                    <Sun size={15} weight="bold" aria-hidden="true" />
                  ) : (
                    <Moon size={15} weight="bold" aria-hidden="true" />
                  )}
                  <span>الوضع النهاري والداكن</span>
                </span>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => onSetTheme("light")}
                    className={`btn-tactile inline-flex h-8 items-center gap-1.5 rounded-full px-3 text-xs font-bold whitespace-nowrap ${
                      theme === "light"
                        ? "bg-[var(--accent)] text-[var(--on-accent)]"
                        : "border border-[var(--border)] bg-[var(--bg)] text-[var(--text-primary)]"
                    }`}
                  >
                    <Sun size={14} weight="bold" aria-hidden="true" />
                    <span>النهاري</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => onSetTheme("dark")}
                    className={`btn-tactile inline-flex h-8 items-center gap-1.5 rounded-full px-3 text-xs font-bold whitespace-nowrap ${
                      theme === "dark"
                        ? "bg-[var(--accent)] text-[var(--on-accent)]"
                        : "border border-[var(--border)] bg-[var(--bg)] text-[var(--text-primary)]"
                    }`}
                  >
                    <Moon size={14} weight="bold" aria-hidden="true" />
                    <span>الداكن</span>
                  </button>
                </div>
              </div>

              <h3 className="mt-4 text-xl font-bold text-[var(--text-primary)] sm:text-2xl">
                واجهة صفاء كما تعرفها، الآن مع وضع نهاري مريح تحت أشعة الشمس
              </h3>
              <p className="mt-2 text-sm leading-relaxed text-[var(--text-secondary)]">
                تبديل فوري بين الداكن، النهاري، أو حسب إعداد النظام مع مزامنة شاشة
                المشغّل والمتصفح الهجين (<span className="font-mono-tech">WebView PREF</span>).
              </p>
            </div>

            <div className="mt-6 grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div className="rounded-xl border border-[#2E2E2E] bg-[#0F0F0F] p-4 text-[#F1F1F1]">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-bold">الوضع الداكن</span>
                  <span className="font-mono-tech text-[11px] text-[#00E5A3]">
                    #0F0F0F · #00E5A3
                  </span>
                </div>
                <div className="mt-3 flex items-center gap-2">
                  <span className="h-3 w-3 rounded-full bg-[#00E5A3]" />
                  <span className="h-2.5 flex-1 rounded-full bg-[#272727]" />
                </div>
              </div>
              <div className="rounded-xl border border-[#D0D7DE] bg-[#F6F8FA] p-4 text-[#0F1419]">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-bold">الوضع النهاري</span>
                  <span className="font-mono-tech text-[11px] text-[#007A55]">
                    #F6F8FA · #007A55
                  </span>
                </div>
                <div className="mt-3 flex items-center gap-2">
                  <span className="h-3 w-3 rounded-full bg-[#008F64]" />
                  <span className="h-2.5 flex-1 rounded-full bg-[#DCE3EA]" />
                </div>
              </div>
            </div>
          </motion.article>

          {/* Cell 2 (5 cols): Hybrid YouTube + AdBlock + SponsorBlock */}
          <motion.article
            initial={reduceMotion ? false : { opacity: 0, y: 18 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.05, ease: [0.16, 1, 0.3, 1] }}
            className="flex flex-col justify-between rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-6 lg:col-span-5"
          >
            <div>
              <span className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--bg)] px-3 py-1 text-xs font-semibold text-[var(--accent)]">
                <YoutubeLogo size={15} weight="fill" aria-hidden="true" />
                <span>تجربة هجينة بدون إعلانات</span>
              </span>
              <h3 className="mt-4 text-xl font-bold text-[var(--text-primary)]">
                تصفح حسابك واشتراكاتك مع تخطي SponsorBlock التلقائي
              </h3>
              <p className="mt-2 text-sm leading-relaxed text-[var(--text-secondary)]">
                حظر الإعلانات على مستوى الشبكة والـ DOM قبل تحميلها، تشغيل مستمر في
                الخلفية عبر MediaSession، ومشغّل مقاطع قصيرة Shorts بسرعة التمرير.
              </p>
            </div>

            <div className="mt-6 space-y-2.5 border-t border-[var(--border)] pt-4 text-xs">
              <div className="flex items-center justify-between text-[var(--text-primary)]">
                <span>حظر إعلانات الشبكة و DOM</span>
                <CheckCircle size={16} weight="fill" className="text-[var(--accent)]" />
              </div>
              <div className="flex items-center justify-between text-[var(--text-primary)]">
                <span>تخطي المقاطع الدعائية + تراجع فوري</span>
                <CheckCircle size={16} weight="fill" className="text-[var(--accent)]" />
              </div>
              <div className="flex items-center justify-between text-[var(--text-primary)]">
                <span>مشغّل مصغّر و Shorts عمودي سريع</span>
                <CheckCircle size={16} weight="fill" className="text-[var(--accent)]" />
              </div>
            </div>
          </motion.article>

          {/* Cell 3 (5 cols): 4-Layer Stream Extraction */}
          <motion.article
            initial={reduceMotion ? false : { opacity: 0, y: 18 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.08, ease: [0.16, 1, 0.3, 1] }}
            className="flex flex-col justify-between rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-6 lg:col-span-5"
          >
            <div>
              <span className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--bg)] px-3 py-1 text-xs font-semibold text-[var(--accent)]">
                <SlidersHorizontal size={15} weight="bold" aria-hidden="true" />
                <span>ثبات البث H.264</span>
              </span>
              <h3 className="mt-4 text-xl font-bold text-[var(--text-primary)]">
                استخراج بـ 4 طبقات يمنع الشاشة السوداء وأخطاء 403
              </h3>
              <p className="mt-2 text-sm leading-relaxed text-[var(--text-secondary)]">
                أولوية تلقائية لترميز H.264 وتبديل فك التشفير البرمجي عند الحاجة لضمان
                عمل البث والتظليل بسلاسة على جميع الأجهزة.
              </p>
            </div>

            <div className="font-mono-tech mt-6 flex flex-wrap gap-2 text-[11px] text-[var(--text-secondary)]">
              <span className="rounded-lg border border-[var(--border)] bg-[var(--bg)] px-2.5 py-1">
                WebView Capture
              </span>
              <span className="rounded-lg border border-[var(--border)] bg-[var(--bg)] px-2.5 py-1">
                NewPipe v0.27
              </span>
              <span className="rounded-lg border border-[var(--border)] bg-[var(--bg)] px-2.5 py-1">
                Multi-Client InnerTube
              </span>
            </div>
          </motion.article>

          {/* Cell 4 (7 cols): SHA-256 Verified On-Device Models */}
          <motion.article
            initial={reduceMotion ? false : { opacity: 0, y: 18 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true, amount: 0.2 }}
            transition={{ duration: 0.45, delay: 0.1, ease: [0.16, 1, 0.3, 1] }}
            className="rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-6 lg:col-span-7"
          >
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="inline-flex items-center gap-2 rounded-lg border border-[var(--border)] bg-[var(--bg)] px-3 py-1 text-xs font-semibold text-[var(--accent)]">
                <LockKey size={15} weight="bold" aria-hidden="true" />
                <span>تحقق تشفيري SHA-256</span>
              </span>
              <span className="font-mono-tech text-xs text-[var(--text-secondary)]">
                noBackupFilesDir · Atomic Publish
              </span>
            </div>

            <h3 className="mt-4 text-xl font-bold text-[var(--text-primary)]">
              6 نماذج ذكاء اصطناعي موثّقة البصمة وقابلة للاستئناف
            </h3>

            <div className="mt-5 grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              {VERIFIED_MODELS.map((model) => (
                <div
                  key={model.name}
                  className="flex items-center justify-between gap-3 rounded-xl border border-[var(--border)] bg-[var(--bg)] px-3.5 py-2.5"
                >
                  <div className="min-w-0">
                    <p className="font-mono-tech truncate text-xs font-semibold text-[var(--text-primary)]">
                      {model.name}
                    </p>
                    <p className="truncate text-[11px] text-[var(--text-secondary)]">
                      {model.role}
                    </p>
                  </div>
                  <span className="font-mono-tech shrink-0 rounded-lg bg-[var(--accent-soft)] px-2 py-0.5 text-[10px] font-medium text-[var(--accent)]">
                    {model.shaPrefix}
                  </span>
                </div>
              ))}
            </div>
          </motion.article>
        </div>
      </div>
    </section>
  );
}
