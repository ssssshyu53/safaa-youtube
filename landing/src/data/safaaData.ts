export type ThemeMode = "dark" | "light";
export type CoverStyleId = "OUTLINE" | "BODY" | "FACE" | "FRAME";
export type AudioModeId = "ON_DEVICE" | "CLOUD_HLS";

export const SAFAA_LINKS = {
  version: "9.0.0",
  releaseTag: "v9.0.0-35",
  releaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/tag/v9.0.0-35",
  releaseApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v9.0.0-35/Safaa.apk",
  debugApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v9.0.0-35/Safaa_arm64-v8a.apk",
  apkSizeLabel: "49.6 MB",
  arm64SizeLabel: "36.8 MB",
  repoUrl: "https://github.com/ssssshyu53/safaa-youtube",
  modelReleaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/latest",
  extensionVersion: "1.2.0",
  extensionTag: "extension-v1.2.0-5",
  extensionReleaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/tag/extension-v1.2.0-5",
  extensionZipUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/extension-v1.2.0-5/Safaa-Chrome-Extension.zip",
  extensionSizeLabel: "22.3 MB",
} as const;

export const SAFAA_METRICS = [
  {
    value: "عزل فوري",
    label: "فصل الصوت البشري وإزالة الموسيقى مباشرة على هاتفك بدقة عالية",
  },
  {
    value: "تحقق ذكي",
    label: "تأكيد من عدة لقطات لرفع التعتيم عن وجوه الرجال والمشايخ دون خطأ",
  },
  {
    value: "Safaa.apk",
    label: "تطبيق موقّع بحجم 49.6 MB مع تحديث تلقائي متوافق دائماً",
  },
  {
    value: "0 تتبع",
    label: "خصوصية تامة على جهازك مع تصفح مخصّص لحسابك واشتراكاتك",
  },
] as const;

export const AUDIO_STAGES: Record<
  AudioModeId,
  {
    title: string;
    subtitle: string;
    latencyLabel: string;
    steps: { code: string; title: string; detail: string }[];
  }
> = {
  ON_DEVICE: {
    title: "العزل الفوري المحلي (على الجهاز)",
    subtitle:
      "يفصل الموسيقى عن الكلام مباشرة على هاتفك بخيارَي العزل الاحترافي الدقيق أو الوضع السريع الخفيف بدون رفع الصوت لأي خادم.",
    latencyLabel: "معالجة محلية 100% على جهازك",
    steps: [
      {
        code: "01",
        title: "التقاط الصوت قبل العرض",
        detail:
          "استلام تدفق الصوت مباشرة قبل خروجه لضمان أقصى سرعة استجابة.",
      },
      {
        code: "02",
        title: "تحليل طيفي متقدم",
        detail:
          "تقطيع الإشارة الصوتية ومعالجتها بنعومة تمنع التقطيع وتبقي مخارج الحروف واضحة.",
      },
      {
        code: "03",
        title: "احترافي أو سريع",
        detail:
          "وضع احترافي يزيل الموسيقى والإيقاعات الكثيفة، ووضع سريع أخف للأجهزة المتوسطة.",
      },
      {
        code: "04",
        title: "حفظ الفيديو والصوت",
        detail:
          "حفظ المقاطع أو الصوتيات بدون موسيقى مباشرة داخل مجلد التنزيلات.",
      },
    ],
  },
  CLOUD_HLS: {
    title: "العزل السحابي (أخف على البطارية)",
    subtitle:
      "خيار بديل لأجهزة المعالجة المحدودة؛ يرفع الصوت فقط ويستلم بثاً نقياً خالياً من الموسيقى.",
    latencyLabel: "معالجة سحابية سريعة · خيار احتياطي",
    steps: [
      {
        code: "01",
        title: "فحص التجهيز الفوري",
        detail:
          "التحقق إن كان المقطع مجهزاً مسبقاً لتشغيل الصوت الصافي في أقل من ثانية.",
      },
      {
        code: "02",
        title: "رفع الصوت الخفيف فقط",
        detail:
          "اختيار أخف جودة صوتية للرفع فقط لتوفير الباقة وذاكرة الهاتف.",
      },
      {
        code: "03",
        title: "عزل سحابي مزدوج",
        detail:
          "فصل الكلام عن الخلفيات الموسيقية بدقة عالية حتى في المقاطع الطويلة.",
      },
      {
        code: "04",
        title: "دمج ومزامنة تلقائية",
        detail:
          "تشغيل الفيديو بأعلى جودة صورة مع المسار الصوتي الصافي في نفس الثانية.",
      },
    ],
  },
};

export const COVER_STYLES: {
  id: CoverStyleId;
  label: string;
  engineTag: string;
  description: string;
}[] = [
  {
    id: "OUTLINE",
    label: "حدود الجسم",
    engineTag: "تظليل دقيق للحدود",
    description:
      "تتبع دقيق لحدود الجسم الفعلية مع بقاء بقية المشهد والخلفية واضحة.",
  },
  {
    id: "BODY",
    label: "كامل الجسم",
    engineTag: "تغطية كاملة للجسم",
    description:
      "حجب الإطار الكامل للوجه والجسد المرتبط به فور ظهوره.",
  },
  {
    id: "FACE",
    label: "الوجه فقط",
    engineTag: "تغطية منطقة الوجه",
    description:
      "تغطية منطقة الوجه المكتشفة مع هامش أمان إضافي حولها.",
  },
  {
    id: "FRAME",
    label: "كامل الإطار",
    engineTag: "حماية شاملة للشاشة",
    description:
      "تعتيم الشاشة كاملة فور رصد أي وجه نسائي أو مشهد غير لائق.",
  },
];

export const MODESTY_PIPELINE_STEPS = [
  {
    code: "01",
    title: "فحص استباقي قبل العرض",
    detail:
      "فحص مقاطع الفيديو القادمة قبل وصول مؤشر التشغيل بـ 3 إلى 10 ثوانٍ.",
  },
  {
    code: "02",
    title: "تمييز مؤكد متعدد اللقطات",
    detail:
      "رصد الوجوه والتحقق من عدة لقطات متتالية قبل رفع التعتيم عن وجوه الرجال.",
  },
  {
    code: "03",
    title: "تظليل الحدود والمشاهد",
    detail:
      "عزل حدود الجسم وحجب المشاهد غير اللائقة تلقائياً قبل ظهورها.",
  },
  {
    code: "04",
    title: "حجب فوري على الشاشة",
    detail:
      "تطبيق التمويه مباشرة قبل رسم أي إطار لضمان عدم تسرب أي لقطة غير محجوبة.",
  },
] as const;

export const VERIFIED_MODELS = [
  {
    name: "عزل الموسيقى الاحترافي",
    role: "إزالة الإيقاعات والموسيقى الكثيفة (28.3 MB)",
    shaPrefix: "محلي ✓",
    group: "audio",
  },
  {
    name: "عزل الموسيقى السريع",
    role: "بديل خفيف وسريع للأجهزة الاقتصادية",
    shaPrefix: "محلي ✓",
    group: "audio",
  },
  {
    name: "كشف الوجوه الفوري",
    role: "رصد سريع ودقيق لوجوه الفيديو والصور",
    shaPrefix: "محلي ✓",
    group: "vision",
  },
  {
    name: "تمييز الوجوه المدمج",
    role: "تحقق تلقائي جاهز منذ لحظة التثبيت",
    shaPrefix: "مدمج ✓",
    group: "vision",
  },
  {
    name: "تحديد حدود الجسم",
    role: "تمويه دقيق لحدود الجسم بدون إخفاء الخلفية",
    shaPrefix: "محلي ✓",
    group: "vision",
  },
  {
    name: "فلتر المشاهد غير اللائقة",
    role: "حماية استباقية طوال مدة المشاهدة",
    shaPrefix: "مدمج ✓",
    group: "vision",
  },
] as const;
