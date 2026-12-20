import { motion, useReducedMotion } from "motion/react";
import { ArrowDownLeft, DownloadSimple } from "@phosphor-icons/react";
import { SAFAA_LINKS, type ThemeMode } from "../data/safaaData";
import { HeroPhoneMockup } from "./HeroPhoneMockup";

interface HeroProps {
  theme: ThemeMode;
  onToggleTheme: () => void;
}

export function Hero({ theme, onToggleTheme }: HeroProps) {
  const reduceMotion = useReducedMotion();

  return (
    <section className="relative overflow-hidden">
      <div className="mx-auto grid min-h-[calc(100dvh-4rem)] max-w-7xl grid-cols-1 items-center gap-10 px-4 pt-8 pb-12 sm:px-6 lg:grid-cols-12 lg:gap-12 lg:px-8 lg:pt-12 lg:pb-16">
        <motion.div
          initial={reduceMotion ? false : { opacity: 0, y: 16 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.5, ease: [0.16, 1, 0.3, 1] }}
          className="flex flex-col items-start lg:col-span-6"
        >
          <span className="font-mono-tech inline-flex items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--surface)] px-3.5 py-1.5 text-[11px] font-medium whitespace-nowrap text-[var(--accent)] sm:text-xs">
            <span className="h-2 w-2 rounded-full bg-[var(--accent)]" aria-hidden="true" />
            <span>الإصدار {SAFAA_LINKS.version} · هواتف وتابلت أندرويد · Safaa.apk</span>
          </span>

          <h1 className="mt-5 max-w-[18ch] text-4xl font-bold leading-[1.18] tracking-tight text-[var(--text-primary)] sm:text-5xl xl:text-[3.35rem]">
            يوتيوب صافٍ بلا موسيقى وبحجبٍ بصري ذكي
          </h1>

          <p className="mt-5 max-w-[48ch] text-base leading-relaxed text-[var(--text-secondary)] sm:text-lg">
            عزل محلي 100% للموسيقى بثلاث درجات قوة قابلة للتعديل فوراً، حجب أدق يميّز الرجال
            والمشايخ ويحجب النساء، تحميل سريع يكتمل حتى 100%، وتصميم متجاوب لكل أحجام الشاشات.
          </p>

          <div className="mt-8 flex flex-wrap items-center gap-3.5">
            <a
              href={SAFAA_LINKS.releaseApkUrl}
              className="btn-tactile inline-flex h-12 items-center gap-2.5 rounded-full bg-[var(--accent)] px-6 text-sm font-bold whitespace-nowrap text-[var(--on-accent)] sm:px-7 sm:text-base"
            >
              <DownloadSimple size={20} weight="bold" aria-hidden="true" />
              <span>حمّل Safaa.apk</span>
            </a>

            <a
              href="#engines"
              className="btn-tactile inline-flex h-12 items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--surface)] px-6 text-sm font-semibold whitespace-nowrap text-[var(--text-primary)] hover:border-[var(--accent)] sm:text-base"
            >
              <span>شاهد كيف يعمل</span>
              <ArrowDownLeft size={18} weight="bold" aria-hidden="true" />
            </a>
          </div>
        </motion.div>

        <div className="lg:col-span-6">
          <HeroPhoneMockup theme={theme} onToggleTheme={onToggleTheme} />
        </div>
      </div>
    </section>
  );
}
