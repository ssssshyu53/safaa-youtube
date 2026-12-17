export type ThemeMode = "dark" | "light";
export type CoverStyleId = "OUTLINE" | "BODY" | "FACE" | "FRAME";
export type AudioModeId = "ON_DEVICE" | "CLOUD_HLS";

export const SAFAA_LINKS = {
  version: "8.0.0",
  releaseTag: "v8.0.0-25",
  releaseUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/tag/v8.0.0-25",
  releaseApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.0.0-25/app-release.apk",
  debugApkUrl:
    "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.0.0-25/app-debug.apk",
  repoUrl: "https://github.com/ssssshyu53/safaa-youtube",
  modelReleaseUrl:
    "https://github.com/TRvlvr/model_repo/releases/tag/all_public_uvr_models",
} as const;

export const SAFAA_METRICS = [
  {
    value: "6144 FFT",
    label: "نموذج UVR MDX-Net HQ الخفيف (28.3 MB) مع خيار Spleeter السريع",
  },
  {
    value: "5/5 أصوات",
    label: "إجماع إطارات لرفع التعتيم دون إيجابيات كاذبة",
  },
  {
    value: "65.3 MB",
    label: "حجم APK موقّع وجاهز مع محدّث تلقائي مرن من 3 مصادر",
  },
  {
    value: "0 تتبع",
    label: "تخصيص لحسابك في يوتيوب وتصفح غير محدود للقنوات والريلز",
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
    title: "العزل الفوري المحلي (UVR\u00A0MDX-Net\u00A0HQ + Spleeter)",
    subtitle:
      "يعمل الصوت الأصلي منزوع الموسيقى محلياً بنموذج UVR_MDXNET_1_9703 الأخف والأدق (أو Spleeter Fast) بدون رفع الصوت لأي خادم.",
    latencyLabel: "ONNX Runtime 1.32.0 · محلي 100%",
    steps: [
      {
        code: "01",
        title: "Media3 AudioSink",
        detail:
          "استلام تدفق PCM قبل الإخراج الصوتي عبر MusiclessAudioSink المعزول.",
      },
      {
        code: "02",
        title: "STFT 6144 + Hann",
        detail:
          "تحويل سريع مختلط الجذور 6144=3×2048 مع تداخل متقاطع ناعم لإعادة بناء نقية.",
      },
      {
        code: "03",
        title: "UVR MDX-Net HQ / Spleeter",
        detail:
          "عزل عميق للموسيقى والإبقاء على الصوت البشري الصافي عبر نموذج 28.3 MB موثّق.",
      },
      {
        code: "04",
        title: "MusiclessLead & Gate",
        detail:
          "تخزين مسبق ذكي لمنع التقطيع مع دعم التحميل الصوتي والفيديو بدون موسيقى.",
      },
    ],
  },
  CLOUD_HLS: {
    title: "العزل السحابي الاحتياطي (BS-RoFormer\u00A0HLS)",
    subtitle:
      "خيار بديل لأجهزة المعالجة المحدودة؛ يرفع أخف مسار صوتي (48–70 kbps) ويستلم بث HLS مخزّن.",
    latencyLabel: "Cloudflare Worker + ZeroGPU · احتياطي",
    steps: [
      {
        code: "01",
        title: "فحص الكاش الفوري",
        detail:
          "طلب الحالة /status/{videoId} لإعادة بث HLS المجهز مسبقاً في أقل من ثانية.",
      },
      {
        code: "02",
        title: "رفع متدفق خفيف",
        detail:
          "اختيار أخف مسار صوتي فقط (بحد 44 MB) دون استهلاك الذاكرة العشوائية.",
      },
      {
        code: "03",
        title: "BS-RoFormer 2-Stem",
        detail:
          "معالجة عالية الدقة بالذكاء الاصطناعي مع استطلاع دوري مقاوم لانقطاع الشبكة.",
      },
      {
        code: "04",
        title: "دمج MergingMediaSource",
        detail:
          "مزامنة الفيديو عالي الجودة H.264 مع الصوت المعزول في نفس الثانية.",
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
    engineTag: "YOLO11n-seg Contour Mask",
    description:
      "تتبع دقيق لحدود الجسم الفعلية عبر شبكة تجزئة 32x32 دون حجب كامل الشاشة.",
  },
  {
    id: "BODY",
    label: "كامل الجسم",
    engineTag: "YOLO Person Box",
    description:
      "حجب الصندوق المحيط الكامل للوجه والجسد المرتبط به عند الاشتباه.",
  },
  {
    id: "FACE",
    label: "الوجه فقط",
    engineTag: "YuNet Face ROI",
    description:
      "تغطية منطقة الوجه المكتشفة مع هامش أمان إضافي %25 عبر YuNet.",
  },
  {
    id: "FRAME",
    label: "كامل الإطار",
    engineTag: "Full Scene Fail-Safe",
    description:
      "تعتيم الشاشة كاملة فور رصد أي وجه نسائي أو مشهد غير لائق.",
  },
];

export const MODESTY_PIPELINE_STEPS = [
  {
    code: "01",
    title: "قراءة مسبقة لـ DASH Index",
    detail:
      "فك مقاطع الفيديو القادمة (sidx + moov) قبل وصول مؤشر التشغيل بـ 3–10 ثوانٍ.",
  },
  {
    code: "02",
    title: "YuNet + 5-Vote InsightFace",
    detail:
      "رصد الوجوه ثم اشتراط 5 أصوات متطابقة لكون الشخص ذكراً قبل السماح بالظهور.",
  },
  {
    code: "03",
    title: "YOLO11n-seg + NSFW",
    detail:
      "عزل حدود الجسم مع كاشف MobileNetV2 الذي يغطي نافذة زمنية قبل وبعد اللقطة.",
  },
  {
    code: "04",
    title: "OpenGL ES 2.0 CensorRenderer",
    detail:
      "تطبيق التعتيم على بطاقة الرسوميات مباشرة قبل عرض أي إطار (Fail-Closed).",
  },
] as const;

export const VERIFIED_MODELS = [
  {
    name: "UVR_MDXNET_1_9703.onnx",
    role: "عزل الموسيقى الاحترافي (افتراضي 28.3 MB)",
    shaPrefix: "229ad3bb96a0",
    group: "audio",
  },
  {
    name: "vocals.onnx",
    role: "عزل الصوت البشري (Spleeter السريع)",
    shaPrefix: "f6fce89a06c9",
    group: "audio",
  },
  {
    name: "accompaniment.onnx",
    role: "حساب قناع الموسيقى (Spleeter)",
    shaPrefix: "5e3f3048bf29",
    group: "audio",
  },
  {
    name: "yunet.onnx",
    role: "كشف الوجوه السريع",
    shaPrefix: "8f2383e4dd3c",
    group: "vision",
  },
  {
    name: "genderage.onnx",
    role: "تصنيف الجنس 5/5 (مدمج مسبقاً)",
    shaPrefix: "4fde69b1c810",
    group: "vision",
  },
  {
    name: "yolo11n-seg.onnx",
    role: "تحديد حدود الجسم",
    shaPrefix: "868986795800",
    group: "vision",
  },
  {
    name: "nsfw_mnv2_140_int8.onnx",
    role: "فلتر المحتوى غير اللائق",
    shaPrefix: "6070dd6da875",
    group: "vision",
  },
] as const;
