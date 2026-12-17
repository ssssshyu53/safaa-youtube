import { useEffect, useState } from "react";
import { MotionConfig } from "motion/react";
import { type ThemeMode } from "./data/safaaData";
import { Navbar } from "./components/Navbar";
import { Hero } from "./components/Hero";
import { MetricsStrip } from "./components/MetricsStrip";
import { EnginesSection } from "./components/EnginesSection";
import { FeaturesBento } from "./components/FeaturesBento";
import { DownloadSection } from "./components/DownloadSection";
import { Footer } from "./components/Footer";

const THEME_STORAGE_KEY = "safaa-landing-theme";

function resolveInitialTheme(): ThemeMode {
  if (typeof window === "undefined") return "dark";
  try {
    const saved = window.localStorage.getItem(THEME_STORAGE_KEY);
    if (saved === "light" || saved === "dark") return saved;
    if (window.matchMedia("(prefers-color-scheme: light)").matches) {
      return "light";
    }
  } catch {
    // Fallback to dark mode if storage/matchMedia is unavailable
  }
  return "dark";
}

export function App() {
  const [theme, setTheme] = useState<ThemeMode>(resolveInitialTheme);

  useEffect(() => {
    document.documentElement.setAttribute("data-theme", theme);
    const metaTheme = document.querySelector('meta[name="theme-color"]');
    if (metaTheme) {
      metaTheme.setAttribute("content", theme === "light" ? "#F9FAFB" : "#0F0F0F");
    }
    try {
      window.localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      // Ignore storage errors
    }
  }, [theme]);

  const toggleTheme = () =>
    setTheme((prev) => (prev === "dark" ? "light" : "dark"));

  return (
    <MotionConfig reducedMotion="user">
      <div className="min-h-dvh bg-[var(--bg)] text-[var(--text-primary)]">
        <Navbar theme={theme} onToggleTheme={toggleTheme} />
        <main>
          <Hero theme={theme} onToggleTheme={toggleTheme} />
          <MetricsStrip />
          <EnginesSection />
          <FeaturesBento theme={theme} onSetTheme={setTheme} />
          <DownloadSection />
        </main>
        <Footer theme={theme} onToggleTheme={toggleTheme} />
      </div>
    </MotionConfig>
  );
}

export default App;
