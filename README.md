<div align="center">

# 🎧 صفاء — Safaa
### مشغّل يوتيوب هجين للأندرويد بدون إعلانات مع عزل موسيقي سحابي فائق الجودة (BS-RoFormer + HLS)

![Android](https://img.shields.io/badge/Android-API%2024%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3%20ExoPlayer%20%2B%20HLS-1.8.0-FF6F00?style=for-the-badge)
![BS-RoFormer](https://img.shields.io/badge/Cloud%20AI-BS--RoFormer%20HLS-00BFA5?style=for-the-badge)
![RTL Arabic](https://img.shields.io/badge/UI-Arabic%20RTL%20%7C%20Obsidian%20Dark-10B981?style=for-the-badge)

**صفاء (v5.0.0)** هو تطبيق أندرويد متكامل يجمع بين **تصفح يوتيوب الأصلي الكامل بحسابك (اشتراكاتك، اقتراحاتك، قوائمك، التعليقات)** وبين **مشغّل أصلي فائق السرعة بدون إعلانات** ومحرّك **عزل صوتي سحابي (BS-RoFormer + ZeroGPU + HLS Cache عبر Cloudflare Worker)** ومحرّك **صفاء البصري المدمج محلياً (NudeNet v3 + InsightFace GenderAge + Google ML Kit)** لحجب النساء والمشاهد غير اللائقة تلقائياً 100% على الجهاز بدون رفع أي صورة.

</div>

---

## 📑 فهرس المحتويات

- [المزايا الرئيسية](#-المزايا-الرئيسية)
- [المعمارية التقنية](#-المعمارية-التقنية)
- [تدفق العزل السحابي (BS-RoFormer HLS)](#-تدفق-العزل-السحابي-bs-roformer-hls)
- [هيكل المشروع](#-هيكل-المشروع)
- [متطلبات التشغيل والبناء المحلي](#-متطلبات-التشغيل-والبناء-المحلي)
- [إعداد مفتاح العزل السحابي (SAFAA_API_KEY)](#-إعداد-مفتاح-العزل-السحابي-safaa_api_key)
- [البناء والنشر التلقائي (GitHub Actions)](#-البناء-والنشر-التلقائي-github-actions)
- [الاختبارات الآلية](#-الاختبارات-الآلية)
- [الخصوصية والأمان](#-الخصوصية-والأمان)
- [حل المشكلات الشائعة](#-حل-المشكلات-الشائعة)

---

## ✨ المزايا الرئيسية

### ☁️ 1. عزل موسيقي سحابي فائق الجودة (BS-RoFormer + HLS)
- **تطبيق خفيف (< 15 MB):** لا يضمّن أي نماذج ضخمة داخل الـ APK ولا يستهلك معالج الهاتف أو البطارية.
- **فحص الكاش السحابي أولاً:** إذا سبق عزل الفيديو من قبل، يعيد الخادم رابط بث **HLS (`.m3u8`)** في أقل من ثانية واحدة ليبدأ التشغيل الفوري.
- **رفع متدفق ذكي (Zero-RAM Streaming Upload):** يختار أخف مسار صوتي خام (`48–70 kbps` M4A/Opus) بحد أمان `44 MB` ويرفعه بالتدفق المباشر من ملف مؤقت يُحذف تلقائياً فور الانتهاء أو الإلغاء.
- **مقاومة انقطاع الاتصال والمهلات:** في حال رد الخادم بـ `HTTP 202` أو انتهاء مهلة القراءة بعد اكتمال الرفع، يتحول التطبيق تلقائياً لاستطلاع `/status/{videoId}` كل 5 ثوانٍ دون فقدان العملية.
- **تبديل فوري بين وضعين مع الحفاظ على موضع التشغيل:**
  - **الصوت الأصلي:** تشغيل مباشر وفوري للفيديو بدون أي طلبات للخادم السحابي.
  - **بدون موسيقى (صفاء AI):** دمج مسار الفيديو (`H.264`) مع بث الصوت المعزول (`HLS .m3u8`) عبر `MergingMediaSource` مع الاحتفاظ بالثانية الحالية (`currentPositionMs`) وإمكانية العودة السريعة للصوت الأصلي أثناء الانتظار.

### 🌐 2. تجربة يوتيوب هجينة بدون إعلانات (Hybrid YouTube Client)
- تصفح يوتيوب بواجهته المألوفة مع تسجيل الدخول الكامل بحساب جوجل (الاشتراكات، الصفحة الرئيسية، القوائم، التعليقات).
- **حظر إعلانات متعدد الطبقات:** حظر نطاقات ومسارات الإعلانات والتتبع على مستوى الشبكة (`shouldInterceptRequest`) وحقن DOM ذكي لإزالة البطاقات الترويجية وإعلانات منتصف الفيديو.
- **مبدّل User-Agent نظيف:** إزالة وسوم `; wv` و`Version/4.0` لتجاوز خطأ جوجل `403 disallowed_useragent`، مع خيار التبديل السريع بين **Chrome Mobile** و**Firefox Android** من الإعدادات.
- **وضع التراجع السلس للمتصفح (Web Fallback + Web Audio Vocal Isolation):** في حال قيّد يوتيوب استخراج بث معين مؤقتاً، يمكن تشغيل الفيديو بدون إعلانات داخل المتصفح مع فلتر عزل صوتي حي عبر Web Audio API.

### 🎬 3. مشغّل فيديو أصلي متين (`Media3 ExoPlayer` + `TextureView`)
- **عرض مستقر بدون شاشة سوداء:** يستخدم `TextureView` (`res/layout/view_safaa_player.xml`) في المشغّل المدمج وشاشة المشغّل الكامل لتجنب تعارض `SurfaceView` مع `WebView` وحركة Jetpack Compose، مع تفريغ آمن (`playerView.player = null`) في `onRelease`.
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

يتبع المشروع معمارية **MVVM + Unidirectional StateFlow** خفيفة باستخدام Constructor Injection (`SafaaContainer`):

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
│  • AI Mode: MergingMediaSource     │   │  • SponsorBlockRepository         │
│    (H.264 Video + Cloud HLS .m3u8) │   └───────────────────────────────────┘
│  • SafaaPlaybackService (Media3)   │
└───────────────────────┬────────────┘
                        │ HTTPS + X-Safaa-Key (Origin-Scoped)
                        ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                  CloudVocalRepository (OkHttp Streaming)                   │
│  1. GET  {WORKER_BASE_URL}/status/{videoId}  ──► Instant HLS Cache Hit     │
│  2. GET  Lightest Audio (48-70kbps, <= 44MB) ──► cacheDir/cloud_uploads    │
│  3. POST {WORKER_BASE_URL}/process?videoId=  ──► Zero-RAM File Stream      │
│  4. Poll /status/{videoId} (4s/5s, max 5m)   ──► BS-RoFormer ZeroGPU HLS   │
└────────────────────────────────────────────────────────────────────────────┘
```

---

## ☁️ تدفق العزل السحابي (BS-RoFormer HLS)

| المرحلة | الحالة الظاهرة للمستخدم | الإجراء التقني |
| :--- | :--- | :--- |
| **1. فحص الكاش** | `جاري التحقق من الكاش السحابي...` | `GET /status/{videoId}` مع ترويسة `X-Safaa-Key`. إذا كان `cached == true && status == "ready"` يبدأ البث فوراً. |
| **2. تجهيز ورفع** | `جاري تجهيز ورفع الصوت (XX%)...` | تنزيل أخف مسار صوتي (`48–70kbps`, حد أقصى `44 MB`) إلى ملف مؤقت ورفعه بالتدفق لـ `POST /process?videoId=...`. |
| **3. عزل BS-RoFormer** | `جاري عزل الموسيقى بالذكاء الاصطناعي (BS-RoFormer)...` | انتظار استجابة العامل السحابي أو الاستطلاع الدوري `/status/{videoId}` عند `202` أو مهلة الشبكة. |
| **4. جاهز للبث** | `تم العزل السحابي ✨` | تشغيل `MergingMediaSource(videoSource, HlsMediaSource)` في ExoPlayer مع الحفاظ على موضع الفيديو وحذف الملف المؤقت فوراً. |

---

## 📂 هيكل المشروع

```text
.
├── .env.example                          # تعريف متغير SAFAA_API_KEY لـ Secrets Gradle Plugin
├── .github/
│   └── workflows/
│       └── build.yml                     # خط CI/CD (الاختبارات، بناء Debug/Release APK، النشر)
├── app/
│   ├── build.gradle.kts                  # إعدادات Android (API 24..36, Compose, Media3 HLS)
│   ├── proguard-rules.pro                # قواعد حماية @JavascriptInterface و NewPipe و OkHttp
│   └── src/
│       ├── main/
│       │   ├── res/layout/
│       │   │   └── view_safaa_player.xml # PlayerView بـ TextureView لمنع الشاشة السوداء
│       │   └── java/com/example/
│       │       ├── MainActivity.kt       # نقطة الدخول + Edge-to-Edge + معالجة روابط YouTube
│       │       ├── SafaaContainer.kt     # حاوية الاعتماديات (DI خفيف)
│       │       ├── data/                 # العزل السحابي، استخراج البث، SponsorBlock، الإعدادات
│       │       │   ├── CloudVocalRepository.kt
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
│       │           ├── player/           # شاشة المشغّل الكامل وحالة العزل السحابي
│       │           ├── settings/         # إعدادات الخادم السحابي والمتصفح و SponsorBlock
│       │           ├── components/       # SponsorSeekBar ومكونات مشتركة
│       │           └── theme/            # ألوان Studio Obsidian والخطوط العربية
│       └── test/java/com/example/        # اختبارات الوحدة (JUnit)
│           ├── CloudVocalRepositoryTest.kt
│           ├── HybridWebViewSecurityAndAdBlockTest.kt
│           ├── SponsorBlockManagerTest.kt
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

### خطوات البناء السريع

1. **استنساخ المستودع:**
   ```bash
   git clone https://github.com/<your-username>/safaa-youtube.git
   cd safaa-youtube
   ```

2. **تشغيل الاختبارات الآلية:**
   ```bash
   gradle :app:testDebugUnitTest
   ```

3. **بناء ملف الـ APK:**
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

## 🔑 إعداد مفتاح العزل السحابي (`SAFAA_API_KEY`)

لا يتم تضمين مفتاح الـ API السري كنص ثابت داخل الكود المصدري لحماية أمن المستودع. يمكنك ضبطه بأحد ثلاث طرق:

1. **لوحة Secrets في AI Studio:** أضف المتغير `SAFAA_API_KEY` في لوحة **Secrets** ليُحقن تلقائياً في `BuildConfig.SAFAA_API_KEY`.
2. **في GitHub Actions:** أضف السر `SAFAA_API_KEY` داخل **Settings → Secrets and variables → Actions** لتضمينه في نسخ الـ Release المبنية سحابياً.
3. **من داخل التطبيق مباشرةً:** افتح **الإعدادات ← إعدادات خادم العزل السحابي (BS-RoFormer HLS)** وأدخل رابط الـ Worker ومفتاح `X-Safaa-Key` (يُحفظ محلياً في DataStore مع إخفاء المفتاح تلقائياً).

---

## 🚀 البناء والنشر التلقائي (GitHub Actions)

يحتوي المستودع على مسار CI/CD سريع وخفيف في [`.github/workflows/build.yml`](.github/workflows/build.yml) يعمل تلقائياً عند كل `push` على `main`/`master` أو يدوياً عبر `workflow_dispatch`:

| المرحلة | المهام المنفّذة |
| :--- | :--- |
| **1. الاختبارات** | إعداد JDK 21 وAndroid SDK وGradle 9.3.1 وحقن `.env` ثم تشغيل `gradle :app:testDebugUnitTest`. |
| **2. بناء APKs** | توليد مفاتيح التوقيع (أو استخدام الأسرار المخصّصة) وبناء `assembleDebug` و`assembleRelease` بحجم خفيف (< 15 MB). |
| **3. النشر والإصدار** | رفع ملفات الـ APK كـ Artifacts وإنشاء **GitHub Release** تلقائي مع رابط تحميل مباشر. |

> **أسرار اختيارية في GitHub Actions:** `SAFAA_API_KEY`، `KEYSTORE_PASSWORD`، و`KEY_PASSWORD`.

---

## 🧪 الاختبارات الآلية

يغطي المشروع 5 ملفات اختبار وحدة تعمل بدون الحاجة لمحاكي:

| ملف الاختبار | نطاق التغطية |
| :--- | :--- |
| `CloudVocalRepositoryTest.kt` | تحليل استجابات Cloudflare Worker (`/status`, `/process`, `202`, `error`)، رفض الروابط غير HTTPS، عزل ترويسة `X-Safaa-Key`، واختيار أخف مسار صوتي (`48–70kbps`, حد `44 MB`). |
| `HybridWebViewSecurityAndAdBlockTest.kt` | حظر روابط الإعلانات، نظافة User-Agent، تحقق `videoId`، حساب `SAPISIDHASH`، تنظيف `ump=1`، وأولوية `H.264/avc1` واستبعاد `AV1`. |
| `SponsorBlockManagerTest.kt` | تشفير البادئة (Prefix Hashing) لـ SponsorBlock وتصفية فئات المقاطع الدعائية. |
| `ExampleRobolectricTest.kt` | التحقق من موارد العربية (`صفاء`) وتهيئة `view_safaa_player.xml` على `texture_view`. |

---

## 🔒 الخصوصية والأمان

- **عدم تضمين الأسرار في المستودع:** يتم تمرير `SAFAA_API_KEY` عبر `.env` / Secrets أو شاشة الإعدادات، ولا يُرسل الهيدر `X-Safaa-Key` إلا لنفس نطاق خادم العزل عبر `HTTPS` فقط.
- **حذف تلقائي للملفات المؤقتة:** يُحذف ملف الصوت المؤقت من `cacheDir/cloud_uploads` فور انتهاء الرفع أو فشل الشبكة أو إلغاء المستخدم داخل بلوك `finally`.
- **عزل كوكيز حساب جوجل:** خيار تمرير كوكيز الحساب للمستخرج **معطّل افتراضياً**، ولا يُسمح بإرسال أي كوكيز إلا لنطاقات `https://*.youtube.com` و`https://*.googlevideo.com` فقط.
- **حماية جسر JavaScript ونسخة Release:** التحقق الصارم من صيغة `videoId` (11 حرفاً فقط) وقواعد `-keep` صريحة في `proguard-rules.pro`.

---

## 🔧 حل المشكلات الشائعة

<details>
<summary><b>1. رسالة "مفتاح API السحابي غير مضبوط" أو خطأ 401/403 عند تفعيل العزل السحابي</b></summary>

افتح **الإعدادات ← إعدادات خادم العزل السحابي (BS-RoFormer HLS)** وتأكد من إدخال رابط الخادم (`https://...`) ومفتاح `X-Safaa-Key` الصحيح ثم اضغط **حفظ إعدادات الخادم**.
</details>

<details>
<summary><b>2. رفض جوجل لتسجيل الدخول برسالة <code>403 disallowed_useragent</code></b></summary>

افتح **الإعدادات ← التصفح الهجين وتسجيل الدخول** وبدّل ملف التعريف إلى **Firefox Android (بديل 403)**، ثم أعد تحميل صفحة تسجيل الدخول.
</details>

<details>
<summary><b>3. يوتيوب يطلب التحقق (<code>LOGIN_REQUIRED</code>) أو فشل استخراج البث (<code>403</code>)</b></summary>

- اضغط على **تشغيل بالمتصفح** من شاشة الخطأ لتشغيل الفيديو بدون إعلانات داخل المتصفح مع تفعيل زر **«بدون موسيقى»** الحي.
- أو سجّل دخولك بحسابك داخل تبويب يوتيوب لإزالة قيود الـ IP والمحتوى المقيّد.
</details>

<details>
<summary><b>4. ظهور رسالة <code>Failed to open rendernode</code> في سجلات المحاكي السحابي</b></summary>

هذه رسالة طبيعية من طبقة الرسوميات في المحاكيات السحابية (SwiftShader) وليست خطأً في التطبيق؛ تم تفعيل `setEnableDecoderFallback(true)` في ExoPlayer للتبديل التلقائي لفك التشفير البرمجي بسلاسة.
</details>

---

<div align="center">

صُنع بحب لتجربة استماع ومشاهدة نقية وهادئة 🌿

</div>
