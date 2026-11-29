<div align="center">

# 🎧 صفاء — Safaa
### مشغّل يوتيوب هجين للأندرويد بدون إعلانات مع عزل موسيقي احترافي بالذكاء الاصطناعي المحلي (On-Device AI)

![Android](https://img.shields.io/badge/Android-API%2024%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3%20ExoPlayer-1.8.0-FF6F00?style=for-the-badge)
![ONNX Runtime](https://img.shields.io/badge/ONNX%20Runtime-1.20.0%20XNNPACK-005CED?style=for-the-badge)
![RTL Arabic](https://img.shields.io/badge/UI-Arabic%20RTL%20%7C%20Obsidian%20Dark-10B981?style=for-the-badge)

**صفاء** هو تطبيق أندرويد مفتوح المصدر يجمع بين **تصفح يوتيوب الأصلي الكامل بحسابك (اشتراكاتك، اقتراحاتك، قوائمك، التعليقات)** وبين **مشغّل أصلي فائق السرعة بدون إعلانات** ومحرّك **عزل صوتي محلي (MDX-Net — `Kim_Vocal_2.onnx`)** يعمل بالكامل على معالج هاتفك دون أي خوادم خارجية أو اشتراكات أو FFmpeg.

</div>

---

## 📑 فهرس المحتويات

- [المزايا الرئيسية](#-المزايا-الرئيسية)
- [المعمارية التقنية](#-المعمارية-التقنية)
- [محرك العزل الصوتي المحلي وتسريع المعالج](#-محرك-العزل-الصوتي-المحلي-وتسريع-المعالج)
- [هيكل المشروع](#-هيكل-المشروع)
- [متطلبات التشغيل والبناء المحلي](#-متطلبات-التشغيل-والبناء-المحلي)
- [تجهيز نموذج الذكاء الاصطناعي وبوابة الجودة](#-تجهيز-نموذج-الذكاء-الاصطناعي-وبوابة-الجودة)
- [البناء والنشر التلقائي (GitHub Actions)](#-البناء-والنشر-التلقائي-github-actions)
- [الاختبارات الآلية](#-الاختبارات-الآلية)
- [الخصوصية والأمان](#-الخصوصية-والأمان)
- [حل المشكلات الشائعة](#-حل-المشكلات-الشائعة)

---

## ✨ المزايا الرئيسية

### 🎙️ 1. عزل موسيقي احترافي 100% محلياً (On-Device AI)
- يعتمد على نموذج **`Kim_Vocal_2.onnx` (MDX-Net)** عبر **ONNX Runtime Android (`XNNPACK`)** مع معالجة إشارات **STFT / iSTFT** دقيقة باستخدام **JTransforms** بتردد `44.1kHz Stereo`.
- **تبديل فوري بين وضعين:**
  - **الصوت الأصلي (Original Audio):** تشغيل مباشر وفوري للفيديو دون إشراك محرك العزل مطلقاً لتوفير البطارية وضمان عدم وجود أي تأخير.
  - **بدون موسيقى (AI Vocals):** يجهّز **المقطع الأول فقط** مع شريط تقدم ونسبة مئوية (`جاري تجهيز العزل الصوتي... XX%`) ثم يبدأ التشغيل فوراً بينما يستكمل العزل المسبق في الخلفية مع كاش قرصي (Disk LRU Cache بسعة 200MB).
- **مؤشر سرعة حي (Live Telemetry):** يعرض سرعة المعالجة اللحظية على هاتفك (مثل `سرعة العزل: 1.4x (XXXms)`)، وحجم البفر المسبق، والدقة النشطة، ومزوّد التنفيذ (`XNNPACK` / `CPU`).
- **بديل طيفي فوري (STFT Spectral DSP Fallback):** يعمل تلقائياً في حال عدم تضمين ملف `.onnx` في النسخة التجريبية (Debug)، لضمان فاعلية العزل الصوتي في كل الحالات.

### 🌐 2. تجربة يوتيوب هجينة بدون إعلانات (Hybrid YouTube Client)
- تصفح يوتيوب بواجهته المألوفة مع تسجيل الدخول الكامل بحساب جوجل (الاشتراكات، الصفحة الرئيسية، القوائم، التعليقات).
- **حظر إعلانات متعدد الطبقات:** حظر نطاقات ومسارات الإعلانات والتتبع على مستوى الشبكة (`shouldInterceptRequest`) وحقن DOM ذكي لإزالة البطاقات الترويجية وإعلانات منتصف الفيديو.
- **مبدّل User-Agent نظيف:** إزالة وسوم `; wv` و`Version/4.0` لتجاوز خطأ جوجل `403 disallowed_useragent`، مع خيار التبديل السريع بين **Chrome Mobile** و**Firefox Android** من الإعدادات.
- **وضع التراجع السلس للمتصفح (Web Fallback + Web Audio Vocal Isolation):** في حال قيّد يوتيوب استخراج بث معين مؤقتاً، يمكن تشغيل الفيديو بدون إعلانات داخل المتصفح مع فلتر عزل صوتي حي عبر Web Audio API.

### 🎬 3. مشغّل فيديو أصلي متين (`Media3 ExoPlayer` + `TextureView`)
- **عرض مستقر بدون شاشة سوداء:** يستخدم `TextureView` (`safaa_texture_player_view.xml`) في المشغّل المدمج وشاشة المشغّل الكامل لتجنب تعارض `SurfaceView` مع `WebView` وحركة Jetpack Compose، مع تفريغ آمن للموارد في `onRelease`.
- **أولوية ترميز H.264 (`avc1`):** يختار مسارات `H.264 / MP4` (720p / 480p / 360p) افتراضياً ويستبعد `AV1 (av01)` عند توفر بدائل متوافقة، مع تفعيل **التبديل التلقائي لفك التشفير البرمجي** (`DefaultRenderersFactory.setEnableDecoderFallback(true)`).
- **استخراج بث مقاوم للأخطاء (4 طبقات):**
  1. التقاط مباشر من جلسة WebView الموثقة (مع تنظيف معاملات `range` و`ump` غير الموقّعة).
  2. **NewPipeExtractor** (البث التكيفي Adaptive ثم Progressive MP4).
  3. **Multi-Client InnerTube** (`ANDROID_VR` ← `TVHTML5_AUTH` ← `TV_EMBEDDED` ← `IOS` مع HLS ← `WEB_EMBEDDED` ← `MWEB_AUTH`) مع فحص مسبق `HTTP 200/206` قبل التسليم لـ ExoPlayer.
  4. إعادة محاولة موثقة بتوقيع `SAPISIDHASH` عند تسجيل الدخول.
- **تخطي المقاطع الدعائية تلقائياً (SponsorBlock):** يدعم فئات `Sponsor` و`Self-Promo` و`Interaction` مع علامات ملونة على شريط التقدم وإشعار **تراجع (Undo)** فوري.
- **تشغيل في الخلفية ومشغّل مصغّر (Mini-Player):** عبر `MediaSessionService` مع تحكم من شريط الإشعارات وشاشة القفل.

---

## 🏗️ المعمارية التقنية

يتبع المشروع معمارية **MVVM + Unidirectional StateFlow** نظيفة وخفيفة باستخدام Constructor Injection (`SafaaContainer`) بدون تعقيد غير ضروري:

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                        UI Layer (Jetpack Compose / M3)                     │
│  HybridMainScreen ──► DockedExoPlayerSection (TextureView) + MiniPlayer    │
│  YouTubeHybridWebView (AdBlock + SPA Bridge) │ HomeScreen │ SettingsScreen │
└───────────────────────┬────────────────────────────────┬───────────────────┘
                        │ StateFlow / Events             │ Stream Extraction
                        ▼                                ▼
┌────────────────────────────────────┐   ┌───────────────────────────────────┐
│     PlaybackController (Media3)    │   │   Multi-Layer Stream Extractors   │
│  • ExoPlayer + Decoder Fallback    │   │  • NewPipeRepository (H.264 prio) │
│  • DefaultHttpDataSource (No 403)  │   │  • InnerTubeFallbackExtractor     │
│  • Original: Direct Video+Audio    │   │  • WebViewStreamCaptureCache      │
│  • AI Mode: Video + Virtual WAV    │   │  • SponsorBlockRepository         │
│  • SafaaPlaybackService (Media3)   │   └───────────────────────────────────┘
└───────────────────────┬────────────┘
                        │ Seekable PCM Stream (44.1kHz Stereo WAV)
                        ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                  On-Device AI Separation Pipeline                          │
│  VirtualVocalWavDataSource ──► AudioChunkPipeline (Single-Pass OLA + LRU)  │
│      ├── MediaExtractor + MediaCodec (Zero-FFmpeg Audio Decode/Resample)   │
│      ├── StftProcessor (JTransforms 6144-pt FFT / Mono & Stereo Modes)     │
│      ├── MdxNetVocalSeparator (ONNX Runtime · XNNPACK · 2-4 CPU Threads)   │
│      ├── SpectralVocalIsolator (Zero-Model Instant STFT DSP Fallback)      │
│      └── AudioDiskLruCache (200 MB On-Device Separated Chunk Cache)        │
└────────────────────────────────────────────────────────────────────────────┘
```

---

## ⚡ محرك العزل الصوتي المحلي وتسريع المعالج

تم هندسة خط العزل الصوتي خصيصاً ليعمل بسلاسة على معالجات الهواتف المتوسطة والرائدة:

1. **بدون `FP16` البطيء على ARM CPU:** تحويل النموذج إلى FP16 يؤدي إلى محاكاة برمجية بطيئة جداً على أغلب معالجات الهواتف؛ لذلك يعتمد خط التجهيز على **`FP32_OPT`** (تحسين الرسم البياني `ORT_ENABLE_EXTENDED`) ومقارنته آلياً مع **`INT8_DYNAMIC`** لاختيار الأسرع فعلياً.
2. **تمريرة استدلال واحدة (Single-Pass Overlap-Add):** إلغاء التشغيل المزدوج للنموذج لكل مقطع وتخزين ذيل المقطع السابق لعمل دمج Hann سلس — مما يضاعف سرعة العزل فوراً (**2x**).
3. **ضبط دقيق لـ ONNX Runtime:** تفعيل **`XNNPACK`** مع بديل `CPU`، ضبط `intra_op_num_threads` بين `2` و`4` أنوية (`cores / 2`)، و`inter_op_num_threads = 1`، و`ExecutionMode.SEQUENTIAL`، وتحميل ملف النموذج مباشرة عبر مساره من `filesDir` بدون ضغط داخل الـ APK (`noCompress += "onnx"`).

### أوضاع جودة وسرعة العزل في الإعدادات

| الوضع | المعرّف | نسبة التداخل | معالجة STFT | مقاطع التجهيز المسبق | الاستخدام الموصى به |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **عزل فائق السرعة (افتراضي)** | `ULTRA_FAST` | `10%` | أحادية سريعة (`Mono Fast`) | `1` | موصى به لمعظم هواتف أندرويد لتشغيل فوري بدون تقطيع |
| **متوازن ستيريو** | `ECO_FAST` | `12%` | ستيريو (`Stereo`) | `1` | توازن ممتاز بين نقاء الستيريو واستهلاك البطارية |
| **جودة استوديو ستيريو** | `HIGH_OVERLAP` | `15%` | ستيريو (`Stereo`) | `2` | الهواتف الرائدة لأقصى نعومة في الانتقالات الصوتية |

---

## 📂 هيكل المشروع

```text
.
├── .github/
│   └── workflows/
│       └── build.yml                     # خط CI/CD (تجهيز النموذج، الاختبارات، بناء APK، النشر)
├── scripts/
│   ├── prepare_model.py                  # تنزيل Kim_Vocal_2.onnx + مقارنة FP32_OPT/INT8 + بوابة الجودة
│   └── requirements.txt                  # اعتماديات Python (onnx, onnxruntime, numpy, huggingface_hub)
├── app/
│   ├── build.gradle.kts                  # إعدادات Android (API 24..36, Compose, noCompress onnx)
│   ├── proguard-rules.pro                # قواعد حماية ONNX Runtime و @JavascriptInterface و NewPipe
│   └── src/
│       ├── main/
│       │   ├── assets/
│       │   │   ├── model_config.json     # إعدادات النموذج والأبعاد وتقرير بوابة الجودة
│       │   │   └── kim_vocal_2.onnx      # (يُولّد تلقائياً عبر prepare_model.py أو GitHub Actions)
│       │   ├── res/layout/
│       │   │   └── safaa_texture_player_view.xml  # PlayerView بـ TextureView لمنع الشاشة السوداء
│       │   └── java/com/example/
│       │       ├── MainActivity.kt       # نقطة الدخول + Edge-to-Edge + معالجة روابط YouTube
│       │       ├── SafaaContainer.kt     # حاوية الاعتماديات (DI خفيف)
│       │       ├── audio/                # محرك العزل الصوتي الكامل
│       │       │   ├── AudioChunkPipeline.kt
│       │       │   ├── MdxNetVocalSeparator.kt
│       │       │   ├── StftProcessor.kt
│       │       │   ├── SpectralVocalIsolator.kt
│       │       │   ├── VirtualVocalWavDataSource.kt
│       │       │   ├── WavHeaderBuilder.kt
│       │       │   ├── AudioDiskLruCache.kt
│       │       │   └── ModelConfig.kt
│       │       ├── data/                 # استخراج البث، SponsorBlock، الإعدادات
│       │       │   ├── NewPipeRepository.kt
│       │       │   ├── InnerTubeFallbackExtractor.kt
│       │       │   ├── OkHttpDownloader.kt
│       │       │   ├── SponsorBlockRepository.kt
│       │       │   └── SettingsRepository.kt
│       │       ├── player/               # مشغّل Media3 والخدمة الخلفية
│       │       │   ├── PlaybackController.kt
│       │       │   └── SafaaPlaybackService.kt
│       │       ├── web/                  # المتصفح الهجين ومانع الإعلانات
│       │       │   ├── YouTubeHybridWebView.kt
│       │       │   ├── WebViewAdBlocker.kt
│       │       │   └── WebViewUserAgentMode.kt
│       │       └── ui/                   # واجهات Jetpack Compose (RTL Studio Obsidian)
│       │           ├── hybrid/           # الشاشة الرئيسية الهجينة والمشغّل المدمج
│       │           ├── home/             # البحث المباشر ولصق الروابط
│       │           ├── player/           # شاشة المشغّل الكامل والقياسات الحية
│       │           ├── settings/         # الإعدادات وتشخيص النموذج
│       │           ├── components/       # SponsorSeekBar ومكونات مشتركة
│       │           └── theme/            # ألوان Studio Obsidian والخطوط العربية
│       └── test/java/com/example/        # اختبارات الوحدة (JUnit + Robolectric)
│           ├── StftProcessorTest.kt
│           ├── VirtualVocalWavDataSourceTest.kt
│           ├── SponsorBlockManagerTest.kt
│           ├── HybridWebViewSecurityAndAdBlockTest.kt
│           ├── ExampleRobolectricTest.kt
│           └── ExampleUnitTest.kt
└── gradle/
    └── libs.versions.toml                # فهرس إصدارات المكتبات (AGP 9.1.1, Kotlin 2.4, Media3 1.8.0)
```

---

## 🛠️ متطلبات التشغيل والبناء المحلي

### المتطلبات الأساسية
- **JDK 21** (Temurin أو ما يعادله)
- **Android SDK** (`compileSdk = 36`, `minSdk = 24`, `targetSdk = 36`)
- **Gradle 9.3.1** (مثبّت في النظام أو عبر Android Studio)
- **Python 3.11+** *(اختياري — مطلوب فقط لتضمين نموذج `kim_vocal_2.onnx` محلياً)*

### خطوات البناء السريع

1. **استنساخ المستودع:**
   ```bash
   git clone https://github.com/<your-username>/safaa-youtube.git
   cd safaa-youtube
   ```

2. **(اختياري) تجهيز وتضمين نموذج الذكاء الاصطناعي `Kim_Vocal_2.onnx`:**
   ```bash
   python3 -m pip install -r scripts/requirements.txt
   python3 scripts/prepare_model.py
   ```
   > في حال تخطي هذه الخطوة، سيعمل التطبيق مباشرةً باستخدام **محرك العزل الطيفي الفوري (STFT DSP)**، بينما يقوم **GitHub Actions** بتضمين نموذج ONNX تلقائياً في نسخ الـ Release.

3. **تشغيل الاختبارات الآلية:**
   ```bash
   gradle :app:testDebugUnitTest
   ```

4. **بناء ملف الـ APK:**
   ```bash
   # نسخة التجربة (Debug)
   gradle :app:assembleDebug

   # نسخة الإنتاج (Release — arm64-v8a & armeabi-v7a)
   gradle :app:assembleRelease
   ```
   تجد الملفات الناتجة داخل:
   - `app/build/outputs/apk/debug/`
   - `app/build/outputs/apk/release/`

---

## 🧠 تجهيز نموذج الذكاء الاصطناعي وبوابة الجودة

يقوم السكربت [`scripts/prepare_model.py`](scripts/prepare_model.py) بالخطوات التالية تلقائياً:
1. تنزيل نموذج `Kim_Vocal_2.onnx` الأصلي (بصيغة FP32) وفحص أبعاد الإدخال والإخراج (`[1, 4, dim_f, dim_t]`).
2. إنشاء مرشحَين محسّنَين لمعالجات الهواتف بدون تحويل FP16 البطيء:
   - **`FP32_OPT`:** تحسين الرسم البياني الكامل عبر `ORT_ENABLE_EXTENDED`.
   - **`INT8_DYNAMIC`:** تكميم ديناميكي لعمليات `MatMul` و`Gemm` و`Conv` عبر `onnxruntime.quantization.quantize_dynamic`.
3. قياس الأداء الحقيقي على معالج بـ 4 أنوية (**Real-Time Factor — RTF** وسرعة العزل `1.xx`) ومقارنة الدقة الصوتية (SNR / Max Abs Error / NaN-Inf Check).
4. اختيار **أسرع مرشّح يجتاز بوابة الجودة** تلقائياً وتوليد:
   - `app/src/main/assets/kim_vocal_2.onnx`
   - `app/src/main/assets/model_config.json`
   - `app/src/main/assets/test_stft_reference.json`
   - `model_report.md` (تقرير مفصّل يُنشر تلقائياً في ملخص GitHub Actions ووصف الـ Release).

---

## 🚀 البناء والنشر التلقائي (GitHub Actions)

يحتوي المستودع على مسار CI/CD متكامل في [`.github/workflows/build.yml`](.github/workflows/build.yml) يعمل تلقائياً عند كل `push` على `main`/`master` أو يدوياً عبر `workflow_dispatch`:

| المرحلة | المهام المنفّذة |
| :--- | :--- |
| **1. تجهيز النموذج** | تثبيت Python 3.11 وتشغيل `prepare_model.py` والتحقق من وجود ملفات الأصول وطباعة `model_report.md`. |
| **2. الاختبارات** | إعداد JDK 21 وAndroid SDK وGradle 9.3.1 وتشغيل `gradle :app:testDebugUnitTest`. |
| **3. بناء APKs** | توليد مفاتيح التوقيع (أو استخدام الأسرار المخصّصة) وبناء `assembleDebug` و`assembleRelease`. |
| **4. النشر والإصدار** | رفع ملفات الـ APK وتقرير النموذج كـ Artifacts وإنشاء **GitHub Release** تلقائي مع رابط تحميل مباشر. |

> **توقيع مخصّص اختياري:** يمكنك إضافة الأسرار `KEYSTORE_PASSWORD` و`KEY_PASSWORD` في **Settings → Secrets and variables → Actions** لتوقيع نسخ Release بكلمة مرور مخصّصة.

---

## 🧪 الاختبارات الآلية

يغطي المشروع 6 ملفات اختبار وحدة (JVM / Robolectric) تعمل بدون الحاجة لمحاكي:

| ملف الاختبار | نطاق التغطية |
| :--- | :--- |
| `StftProcessorTest.kt` | دقة التحويل `STFT ↔ iSTFT`، إعادة البناء المثالي، وتوافق الأبعاد مع `Kim_Vocal_2`. |
| `VirtualVocalWavDataSourceTest.kt` | ترويسة WAV 44-byte، حساب الإزاحات والـ Seek، سياسة الإخلاء في `AudioDiskLruCache`، ووضع `ULTRA_FAST`. |
| `HybridWebViewSecurityAndAdBlockTest.kt` | حظر روابط الإعلانات، نظافة User-Agent، تحقق `videoId`، حساب `SAPISIDHASH`، تنظيف `ump=1`، أولوية `H.264/avc1` واستبعاد `AV1`، وفعالية `SpectralVocalIsolator`. |
| `SponsorBlockManagerTest.kt` | تشفير البادئة (Prefix Hashing) لـ SponsorBlock وتصفية فئات المقاطع الدعائية. |
| `ExampleRobolectricTest.kt` | اختبارات مكونات أندرويد محلياً عبر Robolectric. |

---

## 🔒 الخصوصية والأمان

- **معالجة صوتية محلية 100%:** لا يتم رفع أي صوت أو فيديو إلى أي خادم خارجي.
- **عزل كوكيز حساب جوجل:** خيار تمرير كوكيز الحساب للمستخرج **معطّل افتراضياً**، ولا يُسمح بإرسال أي كوكيز إلا لنطاقات `https://*.youtube.com` و`https://*.googlevideo.com` فقط، ولا تُسجّل أبداً في السجلات (`Logcat`).
- **حماية جسر JavaScript:** التحقق الصارم من صيغة `videoId` (11 حرفاً فقط)، تقييد حجم حمولة JSON، والتحقق من أن الأصل (Origin) نطاق يوتيوب رسمي فقط.
- **حماية نسخة Release (`proguard-rules.pro`):** حفظ صريح لفئات `ai.onnxruntime.**` والدوال المعلمة بـ `@JavascriptInterface` وفئات `NewPipeExtractor` و`kotlinx.serialization`.

---

## 🔧 حل المشكلات الشائعة

<details>
<summary><b>1. رفض جوجل لتسجيل الدخول برسالة <code>403 disallowed_useragent</code></b></summary>

افتح **الإعدادات ← التصفح الهجين وتسجيل الدخول** وبدّل ملف التعريف إلى **Firefox Android (بديل 403)**، ثم أعد تحميل صفحة تسجيل الدخول.
</details>

<details>
<summary><b>2. يوتيوب يطلب التحقق (<code>LOGIN_REQUIRED</code>) أو فشل استخراج البث (<code>403</code>)</b></summary>

- اضغط على **تشغيل بالمتصفح** من شاشة الخطأ لتشغيل الفيديو بدون إعلانات داخل المتصفح مع تفعيل زر **«بدون موسيقى»** الحي.
- أو سجّل دخولك بحسابك داخل تبويب يوتيوب لإزالة قيود الـ IP السحابي والمحتوى المقيّد.
</details>

<details>
<summary><b>3. بطء العزل الصوتي على الأجهزة المتوسطة</b></summary>

تأكد من اختيار وضع **«عزل فائق السرعة (خفيف — موصى به للهواتف)»** من **الإعدادات ← جودة وسرعة محرك العزل**، وتأكد من تثبيت نسخة **Release APK** المبنية عبر GitHub Actions (التي تتضمن نموذج `FP32_OPT` / `INT8_DYNAMIC` المحسّن).
</details>

<details>
<summary><b>4. ظهور رسالة <code>Failed to open rendernode</code> في سجلات المحاكي السحابي</b></summary>

هذه رسالة طبيعية من طبقة الرسوميات في المحاكيات السحابية (SwiftShader) وليست خطأً في التطبيق؛ تم تفعيل `setEnableDecoderFallback(true)` في ExoPlayer للتبديل التلقائي لفك التشفير البرمجي بسلاسة.
</details>

---

<div align="center">

صُنع بحب لتجربة استماع ومشاهدة نقية وهادئة 🌿

</div>
