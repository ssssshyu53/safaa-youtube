import { useState } from "react";
import {
  DownloadSimple,
  GithubLogo,
  List,
  Moon,
  Sun,
  X,
} from "@phosphor-icons/react";
import { SAFAA_LINKS, type ThemeMode } from "../data/safaaData";

interface NavbarProps {
  theme: ThemeMode;
  onToggleTheme: () => void;
}

export function Navbar({ theme, onToggleTheme }: NavbarProps) {
  const [menuOpen, setMenuOpen] = useState(false);
  const isLight = theme === "light";

  return (
    <header className="nav-glass sticky top-0 z-40 border-b border-[var(--border)]">
      <div className="mx-auto flex h-16 max-w-7xl items-center justify-between gap-4 px-4 sm:px-6 lg:px-8">
        <a
          href="#"
          className="flex shrink-0 items-center gap-3 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--accent)]"
        >
          <img
            src="./safaa-logo.jpg"
            alt="شعار صفاء"
            width={36}
            height={36}
            className="h-9 w-9 rounded-xl border border-[var(--border)] object-cover"
          />
          <div className="flex items-center gap-2">
            <span className="text-lg font-bold tracking-tight text-[var(--text-primary)]">
              صفاء
            </span>
            <span className="font-mono-tech rounded-lg border border-[var(--border)] bg-[var(--surface)] px-2 py-0.5 text-xs font-medium text-[var(--accent)]">
              v{SAFAA_LINKS.version}
            </span>
          </div>
        </a>

        <nav
          aria-label="التنقل الرئيسي"
          className="hidden items-center gap-7 text-sm font-medium text-[var(--text-secondary)] md:flex"
        >
          <a
            href="#engines"
            className="whitespace-nowrap transition-colors hover:text-[var(--text-primary)]"
          >
            المحرّكات
          </a>
          <a
            href="#privacy"
            className="whitespace-nowrap transition-colors hover:text-[var(--text-primary)]"
          >
            الخصوصية والوضع النهاري
          </a>
          <a
            href="#download"
            className="whitespace-nowrap transition-colors hover:text-[var(--text-primary)]"
          >
            التحميل
          </a>
          <a
            href={SAFAA_LINKS.repoUrl}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1.5 whitespace-nowrap transition-colors hover:text-[var(--text-primary)]"
          >
            <GithubLogo size={16} weight="bold" aria-hidden="true" />
            <span>الكود المصدري</span>
          </a>
        </nav>

        <div className="flex shrink-0 items-center gap-2.5">
          <button
            type="button"
            onClick={onToggleTheme}
            aria-label={isLight ? "التبديل إلى الوضع الداكن" : "التبديل إلى الوضع النهاري"}
            className="btn-tactile inline-flex h-10 items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--surface)] px-3.5 text-xs font-semibold text-[var(--text-primary)] hover:border-[var(--accent)] sm:text-sm"
          >
            {isLight ? (
              <Moon size={16} weight="bold" className="text-[var(--accent)]" aria-hidden="true" />
            ) : (
              <Sun size={16} weight="bold" className="text-[var(--accent)]" aria-hidden="true" />
            )}
            <span className="hidden whitespace-nowrap sm:inline">
              {isLight ? "الوضع الداكن" : "الوضع النهاري"}
            </span>
          </button>

          <a
            href={SAFAA_LINKS.releaseApkUrl}
            className="btn-tactile hidden h-10 items-center gap-2 rounded-full bg-[var(--accent)] px-5 text-sm font-bold whitespace-nowrap text-[var(--on-accent)] sm:inline-flex"
          >
            <DownloadSimple size={17} weight="bold" aria-hidden="true" />
            <span>حمّل صفاء v{SAFAA_LINKS.version}</span>
          </a>

          <button
            type="button"
            onClick={() => setMenuOpen((prev) => !prev)}
            aria-expanded={menuOpen}
            aria-label="قائمة التنقل"
            className="btn-tactile inline-flex h-10 w-10 items-center justify-center rounded-full border border-[var(--border)] bg-[var(--surface)] text-[var(--text-primary)] md:hidden"
          >
            {menuOpen ? <X size={18} weight="bold" /> : <List size={18} weight="bold" />}
          </button>
        </div>
      </div>

      {menuOpen && (
        <div className="border-t border-[var(--border)] bg-[var(--bg)] px-4 py-4 md:hidden">
          <div className="flex flex-col gap-3 text-sm font-medium">
            <a
              href="#engines"
              onClick={() => setMenuOpen(false)}
              className="rounded-lg px-3 py-2 text-[var(--text-primary)] hover:bg-[var(--surface)]"
            >
              المحرّكات
            </a>
            <a
              href="#privacy"
              onClick={() => setMenuOpen(false)}
              className="rounded-lg px-3 py-2 text-[var(--text-primary)] hover:bg-[var(--surface)]"
            >
              الخصوصية والوضع النهاري
            </a>
            <a
              href="#download"
              onClick={() => setMenuOpen(false)}
              className="rounded-lg px-3 py-2 text-[var(--text-primary)] hover:bg-[var(--surface)]"
            >
              التحميل
            </a>
            <a
              href={SAFAA_LINKS.repoUrl}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-2 rounded-lg px-3 py-2 text-[var(--text-secondary)] hover:bg-[var(--surface)]"
            >
              <GithubLogo size={16} weight="bold" aria-hidden="true" />
              <span>الكود المصدري</span>
            </a>
            <a
              href={SAFAA_LINKS.releaseApkUrl}
              className="btn-tactile mt-1 inline-flex h-11 items-center justify-center gap-2 rounded-full bg-[var(--accent)] px-5 font-bold whitespace-nowrap text-[var(--on-accent)]"
            >
              <DownloadSimple size={18} weight="bold" aria-hidden="true" />
              <span>حمّل صفاء v{SAFAA_LINKS.version}</span>
            </a>
          </div>
        </div>
      )}
    </header>
  );
}
