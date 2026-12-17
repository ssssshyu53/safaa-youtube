import { SAFAA_METRICS } from "../data/safaaData";

export function MetricsStrip() {
  return (
    <section
      aria-label="المؤشرات التقنية الأساسية"
      className="border-y border-[var(--border)] bg-[var(--surface)]/70"
    >
      <div className="mx-auto grid max-w-7xl grid-cols-2 divide-y divide-[var(--border)] px-4 sm:px-6 lg:grid-cols-4 lg:divide-y-0 lg:divide-x lg:divide-x-reverse lg:px-8">
        {SAFAA_METRICS.map((item) => (
          <div key={item.value} className="px-4 py-6 sm:px-6">
            <p className="font-mono-tech text-2xl font-bold tracking-tight text-[var(--accent)] sm:text-3xl">
              {item.value}
            </p>
            <p className="mt-1.5 text-sm leading-snug text-[var(--text-secondary)]">
              {item.label}
            </p>
          </div>
        ))}
      </div>
    </section>
  );
}
