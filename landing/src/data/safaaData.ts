export type ThemeMode = "dark" | "light";
export type CoverStyleId = "OUTLINE" | "BODY" | "FACE" | "FRAME";
export type AudioStrengthId = "BALANCED" | "STRONG" | "MAXIMUM";

export const SAFAA_LINKS = {
  version: "9.3.0",
  releaseTag: "v9.3.0-41",
  apkSizeLabel: "59.4 MB",
  debugApkSizeLabel: "104.7 MB",
  releaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/tag/v9.3.0-41",
  releaseApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v9.3.0-41/Safaa.apk",
  debugApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v9.3.0-41/Safaa-debug.apk",
  repoUrl: "https://github.com/ssssshyu53/safaa-youtube",
  modelReleaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/latest",
  extensionVersion: "1.3.0",
  extensionTag: "extension-v1.3.0-7",
  extensionReleaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/tag/extension-v1.3.0-7",
  extensionZipUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/extension-v1.3.0-7/Safaa-Chrome-Extension.zip",
  extensionSizeLabel: "57.1 MB",
} as const;

export const SAFAA_METRICS = [
  {
    value: "محلي 100%",
    label: "عزل صوتي فوري على جهازك بثلاث درجات قوة قابلة للتعديل لحظياً",
  },
  {
    value: "تحقق مزدوج",
    label: "تعرّف أدق يميّز الرجال والمشايخ ويحجب صور ومقاطع النساء دون تعليق",
  },
  {
    value: "تحميل سريع",
    label: "حفظ مباشر للفيديو والصوت حتى 100% بدون توقف عند 90% أو إعادة ترميز بطيئة",
  },
  {
    value: "كل الشاشات",
    label: "واجهة متجاوبة بالكامل للهواتف الصغيرة والقابلة للطي والأجهزة اللوحية",
  },
] as const;

export const AUDIO_STRENGTH_STAGES: Record<
  AudioStrengthId,
  {
    label: string;
    title: string;
    subtitle: string;
    badge: string;
    steps: { code: string; title: string; detail: string }[];
  }
> = {
  BALANCED: {
    label: "متوازن",
    title: "عزل محلي متوازن وناعم على الكلام",
    subtitle:
      "يحافظ على دفء صوت المتحدث ومخارج الحروف مع إزالة الموسيقى الخلفية بنعومة كاملة بدون أي طنين أو تقطيع.",
    badge: "مثالي للبودكاست والمحاضرات",
    steps: [
      {
        code: "01",
        title: "معالجة محلية بدون خادم",
        detail: "كل مراحل الفصل الصوتي تتم داخل هاتفك بخصوصية كاملة دون رفع أي ملفات.",
      },
      {
        code: "02",
        title: "تعديل فوري أثناء التشغيل",
        detail: "تغيير درجة العزل من الإعدادات ينعكس مباشرة على المقطع الحالي دون إعادة تحميل.",
      },
      {
        code: "03",
        title: "صوت بشري واضح وطبيعي",
        detail: "توازن دقيق يبقي النبرة الأصلية للمتحدث بدون بحة أو تآكل.",
      },
      {
        code: "04",
        title: "تحميل بدون موسيقى مباشرة",
        detail: "احفظ الصوت أو الفيديو الصافي داخل مجلد التنزيلات بضغطة واحدة.",
      },
    ],
  },
  STRONG: {
    label: "قوي (موصى به)",
    title: "عزل قوي ومتوازن للموسيقى والإيقاعات",
    subtitle:
      "الخيار الافتراضي في صفاء v9.3.0: يقمع الخلفيات الموسيقية والإيقاعات مع إبقاء الكلام نقياً ومستقراً.",
    badge: "الخيار الموصى به للاستخدام اليومي",
    steps: [
      {
        code: "01",
        title: "إزالة موسيقية فورية",
        detail: "بدء سريع بدون بفرينج طويل أو انتظار خوادم خارجية.",
      },
      {
        code: "02",
        title: "قمع الإيقاعات المتداخلة",
        detail: "قناع طيفي متزن يمنع بروز الموسيقى عند الصمت أو بين الجمل.",
      },
      {
        code: "03",
        title: "بدون أي زنة في الصمت",
        detail: "تخميد كامل للضجيج في الفترات الصامتة مع حفظ توازن الستيريو.",
      },
      {
        code: "04",
        title: "تتبّع دقيق لنسبة التصدير",
        detail: "مؤشر تقدم حقيقي من 0% إلى 100% أثناء تحميل المقاطع بدون موسيقى.",
      },
    ],
  },
  MAXIMUM: {
    label: "أقصى عزل",
    title: "أقصى درجة إخماد لبقايا الموسيقى",
    subtitle:
      "مصمم للمقاطع ذات الخلفية الموسيقية الكثيفة؛ يخمد أدق بقايا النغمات مع الحفاظ على سلامة البنية الصوتية.",
    badge: "للمقاطع ذات الموسيقى الكثيفة",
    steps: [
      {
        code: "01",
        title: "تشديد القناع الطيفي",
        detail: "يرفع وزن إزالة المرافقات الموسيقية فور اختياره من الإعدادات.",
      },
      {
        code: "02",
        title: "عزل مخصص للريلز والفيديو",
        detail: "يعمل بنفس القوة في الفيديوهات الطويلة ومقاطع الريلز القصيرة.",
      },
      {
        code: "03",
        title: "بدون تقطيع أو تهنيج",
        detail: "يعمل محلياً بالكامل مع إمكانية التبديل للصوت الأصلي بضغطة واحدة.",
      },
      {
        code: "04",
        title: "حفظ نظيف بصيغة قياسية",
        detail: "إخراج مباشر عالي التوافق يعمل على جميع مشغلات الهاتف.",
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
      "تتبع دقيق لحدود الجسم الفعلية مع بقاء بقية المشهد والخلفية والرجال واضحين.",
  },
  {
    id: "BODY",
    label: "كامل الجسم",
    engineTag: "تغطية كاملة للجسم",
    description:
      "حجب الإطار الكامل للوجه والجسد المشمول بالحجب فور ظهوره في المشهد.",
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
    title: "تمييز أذكى للرجال والمشايخ",
    detail:
      "خفض حد حجم الوجه مع قراءة مزدوجة تمنع حجب المشايخ أو الرجال في اللقطات المتوسطة والبعيدة.",
  },
  {
    code: "02",
    title: "رصد النساء حتى من الجانب أو الجسم",
    detail:
      "يدمج كشف الوجه والجسد معاً بحيث لا تفلت الوجوه الجانبية أو المقاطع دون وجه واضح.",
  },
  {
    code: "03",
    title: "إيقاف فوري بدون شاشة سوداء",
    detail:
      "زر العين يبدّل الحجب فوراً على نفس سطح العرض دون فصل الفيديو أو إظهار شاشة سوداء.",
  },
  {
    code: "04",
    title: "تحديث فوري لأي إعداد",
    detail:
      "تغيير النمط أو الشدة أو القنوات الموثوقة يُطبّق فوراً على الفيديو والصور المصغرة.",
  },
] as const;

export const VERIFIED_MODELS = [
  {
    name: "عزل الموسيقى المحلي الموحّد",
    role: "يعمل بالكامل على جهازك بثلاث درجات قوة (36 MB)",
    shaPrefix: "محلي ✓",
    group: "audio",
  },
  {
    name: "التنزيل والدمج السريع",
    role: "حفظ مباشر بدون إعادة ترميز عند التحميل بالصوت الأصلي",
    shaPrefix: "فوري ✓",
    group: "audio",
  },
  {
    name: "كشف الوجوه متعدد الزوايا",
    role: "يرصد الوجوه الأمامية والجانبية حتى في اللقطات المتوسطة",
    shaPrefix: "مدمج ✓",
    group: "vision",
  },
  {
    name: "تصنيف دقيق للوجوه والملامح",
    role: "تحقق مزدوج يحمي وجوه الرجال والمشايخ من الحجب الخاطئ",
    shaPrefix: "مدمج ✓",
    group: "vision",
  },
  {
    name: "تحديد حدود الجسم",
    role: "تمويه جراحي دقيق على حدود الشخص دون إخفاء الخلفية",
    shaPrefix: "محلي ✓",
    group: "vision",
  },
  {
    name: "رصد المشاهد والأجسام النسائية",
    role: "حماية شاملة حتى عندما يكون الوجه غير ظاهر أو جانبياً",
    shaPrefix: "مدمج ✓",
    group: "vision",
  },
] as const;
