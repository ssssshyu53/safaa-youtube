import { GithubLogo, Moon, Sun } from "@phosphor-icons/react";
import { SAFAA_LINKS, type ThemeMode } from "../data/safaaData";

interface FooterProps {
  theme: ThemeMode;
  onToggleTheme: () => void;
}

export function Footer({ theme, onToggleTheme }: FooterProps) {
  const isLight = theme === "light";

  return (
    <footer className="border-t border-[var(--border)] bg-[var(--surface)]/50">
      <div className="mx-auto flex max-w-7xl flex-col items-start justify-between gap-6 px-4 py-10 sm:flex-row sm:items-center sm:px-6 lg:px-8">
        <div className="flex items-center gap-3">
          <img
            src="./safaa-logo.jpg"
            alt="شعار صفاء"
            width={32}
            height={32}
            className="h-8 w-8 rounded-lg border border-[var(--border)] object-cover"
          />
          <div>
            <p className="text-sm font-bold text-[var(--text-primary)]">
              صفاء — Safaa {SAFAA_LINKS.releaseTag}
            </p>
            <p className="text-xs text-[var(--text-secondary)]">
              مشغّل يوتيوب نقي مفتوح المصدر للأندرويد · عزل موسيقي وتظليل بصري محلي
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-4 text-xs font-medium text-[var(--text-secondary)]">
          <a
            href={SAFAA_LINKS.releaseUrl}
            target="_blank"
            rel="noreferrer"
            className="hover:text-[var(--text-primary)]"
          >
            سجل الإصدارات
          </a>
          <a
            href={SAFAA_LINKS.repoUrl}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1.5 hover:text-[var(--text-primary)]"
          >
            <GithubLogo size={15} weight="bold" aria-hidden="true" />
            <span>الكود المصدري</span>
          </a>
          <button
            type="button"
            onClick={onToggleTheme}
            className="btn-tactile inline-flex items-center gap-1.5 rounded-full border border-[var(--border)] bg-[var(--surface)] px-3 py-1.5 text-xs font-semibold text-[var(--text-primary)] hover:border-[var(--accent)]"
          >
            {isLight ? (
              <Moon size={14} weight="bold" className="text-[var(--accent)]" aria-hidden="true" />
            ) : (
              <Sun size={14} weight="bold" className="text-[var(--accent)]" aria-hidden="true" />
            )}
            <span>{isLight ? "الوضع الداكن" : "الوضع النهاري"}</span>
          </button>
        </div>
      </div>
    </footer>
  );
}
