import {
  AndroidLogo,
  ArrowUpLeft,
  CheckCircle,
  Desktop,
  DownloadSimple,
} from "@phosphor-icons/react";
import { SAFAA_LINKS } from "../data/safaaData";

const INSTALL_STEPS = [
  {
    num: "01",
    title: "نزّل ملف Safaa.apk",
    detail: "اضغط زر التحميل لتنزيل حزمة التطبيق الرسمية الموقّعة مباشرة.",
  },
  {
    num: "02",
    title: "تفعيل التثبيت من المتصفح",
    detail: "عند الطلب، اسمح بتثبيت التطبيقات من هذا المصدر لمرة واحدة فقط.",
  },
  {
    num: "03",
    title: "تحديث تلقائي متوافق دائماً",
    detail: "لو مثبت عندك v8.1 أو v8.2 التحديث يتثبت فوقه تلقائياً، وللإصدارات الأقدم احذفها أولاً لمرة واحدة فقط.",
  },
] as const;

export function DownloadSection() {
  return (
    <section id="download" className="mx-auto max-w-7xl px-4 py-20 sm:px-6 lg:px-8 lg:py-24">
      <div className="overflow-hidden rounded-[28px] border border-[var(--border)] bg-[var(--surface)] p-6 sm:p-10 lg:p-12">
        <div className="grid grid-cols-1 items-center gap-10 lg:grid-cols-12">
          <div className="lg:col-span-7">
            <span className="font-mono-tech inline-flex items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--bg)] px-3.5 py-1.5 text-xs font-semibold text-[var(--accent)]">
              <AndroidLogo size={16} weight="fill" aria-hidden="true" />
              <span>{SAFAA_LINKS.releaseTag} · أندرويد 6.0 والأحدث</span>
            </span>

            <h2 className="mt-5 text-3xl font-bold tracking-tight text-[var(--text-primary)] sm:text-4xl">
              جاهز للتثبيت المباشر على هاتفك الآن
            </h2>
            <p className="mt-3 max-w-[52ch] text-base leading-relaxed text-[var(--text-secondary)]">
              تطبيق موقّع بمفتاح دائم يدعم جميع الهواتف الحديثة والمتوسطة، بدون حسابات
              إجبارية أو اشتراكات مدفوعة.
            </p>

            <div className="mt-7 flex flex-wrap items-center gap-3.5">
              <a
                href={SAFAA_LINKS.releaseApkUrl}
                className="btn-tactile inline-flex h-12 items-center gap-2.5 rounded-full bg-[var(--accent)] px-6 text-sm font-bold whitespace-nowrap text-[var(--on-accent)] sm:px-7 sm:text-base"
              >
                <DownloadSimple size={20} weight="bold" aria-hidden="true" />
                <span>حمّل Safaa.apk (v{SAFAA_LINKS.version})</span>
              </a>

              <a
                href={SAFAA_LINKS.releaseUrl}
                target="_blank"
                rel="noreferrer"
                className="btn-tactile inline-flex h-12 items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--bg)] px-5 text-sm font-semibold whitespace-nowrap text-[var(--text-primary)] hover:border-[var(--accent)]"
              >
                <span>صفحة الإصدار الرسمي</span>
                <ArrowUpLeft size={16} weight="bold" aria-hidden="true" />
              </a>
            </div>

            <div className="mt-5 flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-[var(--text-secondary)]">
              <span className="inline-flex items-center gap-1.5">
                <CheckCircle size={15} weight="fill" className="text-[var(--accent)]" />
                <span>Safaa.apk · {SAFAA_LINKS.apkSizeLabel}</span>
              </span>
              <span className="inline-flex items-center gap-1.5">
                <CheckCircle size={15} weight="fill" className="text-[var(--accent)]" />
                <span>توقيع دائم متوافق مع التحديث التلقائي</span>
              </span>
              <a
                href={SAFAA_LINKS.debugApkUrl}
                className="font-mono-tech underline decoration-[var(--border)] underline-offset-4 hover:text-[var(--text-primary)]"
              >
                Safaa_arm64-v8a.apk ({SAFAA_LINKS.arm64SizeLabel})
              </a>
            </div>
          </div>

          <div className="space-y-3 lg:col-span-5">
            {INSTALL_STEPS.map((step) => (
              <div
                key={step.num}
                className="flex items-start gap-4 rounded-2xl border border-[var(--border)] bg-[var(--bg)] p-4"
              >
                <span className="font-mono-tech flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[var(--accent-soft)] text-xs font-bold text-[var(--accent)]">
                  {step.num}
                </span>
                <div>
                  <h3 className="text-sm font-bold text-[var(--text-primary)]">
                    {step.title}
                  </h3>
                  <p className="mt-1 text-xs leading-relaxed text-[var(--text-secondary)]">
                    {step.detail}
                  </p>
                </div>
              </div>
            ))}
          </div>
        </div>
      </div>

      {/* Desktop Browser Extension Card */}
      <div className="mt-8 overflow-hidden rounded-[28px] border border-[var(--border)] bg-[var(--surface)] p-6 sm:p-10 lg:p-12">
        <div className="grid grid-cols-1 items-center gap-10 lg:grid-cols-12">
          <div className="lg:col-span-7">
            <span className="font-mono-tech inline-flex items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--bg)] px-3.5 py-1.5 text-xs font-semibold text-[var(--accent)]">
              <Desktop size={16} weight="fill" aria-hidden="true" />
              <span>نسخة الكمبيوتر · {SAFAA_LINKS.extensionTag} · Chrome / Edge / Brave</span>
            </span>

            <h2 className="mt-5 text-2xl font-bold tracking-tight text-[var(--text-primary)] sm:text-3xl">
              إضافة صفاء لمتصفحات الكمبيوتر (Windows · Mac · Linux)
            </h2>
            <p className="mt-3 max-w-[52ch] text-base leading-relaxed text-[var(--text-secondary)]">
              عزل فوري للموسيقى، تظليل ذكي لصور ومقاطع الفيديو محلياً بالكامل، منع إعلانات يوتيوب،
              وتخطي مقاطع الرعاة مباشرة داخل متصفحك.
            </p>

            <div className="mt-7 flex flex-wrap items-center gap-3.5">
              <a
                href={SAFAA_LINKS.extensionZipUrl}
                className="btn-tactile inline-flex h-12 items-center gap-2.5 rounded-full bg-[var(--accent)] px-6 text-sm font-bold whitespace-nowrap text-[var(--on-accent)] sm:px-7 sm:text-base"
              >
                <DownloadSimple size={20} weight="bold" aria-hidden="true" />
                <span>حمّل إضافة الكمبيوتر (v{SAFAA_LINKS.extensionVersion})</span>
              </a>

              <a
                href={SAFAA_LINKS.extensionReleaseUrl}
                target="_blank"
                rel="noreferrer"
                className="btn-tactile inline-flex h-12 items-center gap-2 rounded-full border border-[var(--border)] bg-[var(--bg)] px-5 text-sm font-semibold whitespace-nowrap text-[var(--text-primary)] hover:border-[var(--accent)]"
              >
                <span>صفحة إصدار الكمبيوتر</span>
                <ArrowUpLeft size={16} weight="bold" aria-hidden="true" />
              </a>
            </div>

            <div className="mt-5 flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-[var(--text-secondary)]">
              <span className="inline-flex items-center gap-1.5">
                <CheckCircle size={15} weight="fill" className="text-[var(--accent)]" />
                <span>Safaa-Chrome-Extension.zip · {SAFAA_LINKS.extensionSizeLabel}</span>
              </span>
              <span className="inline-flex items-center gap-1.5">
                <CheckCircle size={15} weight="fill" className="text-[var(--accent)]" />
                <span>معالجة محلية 100% + لوحة جانبية ووضع نهاري</span>
              </span>
            </div>
          </div>

          <div className="space-y-3 lg:col-span-5">
            {[
              {
                num: "01",
                title: "نزّل وفك ضغط الملف",
                detail: "احفظ حزمة Safaa-Chrome-Extension.zip وفك الضغط داخل أي مجلد ثابت على جهازك.",
              },
              {
                num: "02",
                title: "افتح إدارة الإضافات",
                detail: "اكتب chrome://extensions في شريط العنوان (أو edge://extensions) وفعّل وضع المطوّر.",
              },
              {
                num: "03",
                title: "حمّل الإضافة وثبّتها",
                detail: "اضغط «تحميل إضافة غير محزمة» واختر المجلد المفكوك لتعمل فوراً على يوتيوب.",
              },
            ].map((step) => (
              <div
                key={step.num}
                className="flex items-start gap-4 rounded-2xl border border-[var(--border)] bg-[var(--bg)] p-4"
              >
                <span className="font-mono-tech flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[var(--accent-soft)] text-xs font-bold text-[var(--accent)]">
                  {step.num}
                </span>
                <div>
                  <h3 className="text-sm font-bold text-[var(--text-primary)]">{step.title}</h3>
                  <p className="mt-1 text-xs leading-relaxed text-[var(--text-secondary)]">
                    {step.detail}
                  </p>
                </div>
              </div>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}
