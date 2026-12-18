# Chrome Web Store Listing — صفاء — يوتيوب بلا موسيقى وحجب بصري

> Last Updated: 2026-12-18

## Store Listing

**Extension Name**
صفاء — يوتيوب بلا موسيقى وحجب بصري

**Short Description**
مشاهدة يوتيوب بدون موسيقى مع عزل فوري للصوت، حجب النساء والمشاهد غير اللائقة على جهازك، وتخطي الإعلانات.

**Detailed Description**
صفاء هي إضافة متكاملة لمتصفحات الكمبيوتر تمنحك تجربة مشاهدة هادئة ونقية على يوتيوب بالكامل على جهازك.

المزايا الرئيسية:
عزل الموسيقى الفوري عن الصوت البشري في التبويب الحالي مع خيار العزل المباشر أو العزل العميق عالي الدقة.
حجب بصري ذكي للنساء والمشاهد غير اللائقة في الصور المصغرة وداخل مشغّل الفيديو مع ثلاث طرق للتغطية (تمويه ناعم، مربعات، تغطية كاملة).
تخطي إعلانات يوتيوب التلقائي وإخفاء اللافتات الدعائية وتجاوز مقاطع الرعاة مع زر تراجع فوري.
قائمة للقنوات الموثوقة لاستثنائها بضغطة واحدة من الحجب البصري مع لوحة تحكم جانبية ووضع نهاري وليلي.

طريقة الاستخدام:
1. افتح أي فيديو أو صفحة على يوتيوب.
2. اضغط على أيقونة صفاء في شريط المتصفح لتشغيل عزل الموسيقى أو ضبط الحجب البصري.
3. افتح اللوحة الجانبية لإدارة القنوات الموثوقة ومتابعة الإحصائيات واختصارات لوحة المفاتيح.

الخصوصية أولاً:
تتم جميع عمليات تحليل الصور وعزل الصوت بالكامل داخل جهازك، ولا يتم إرسال صوتك أو الصور أو سجل مشاهدتك إلى أي خادم خارجي.

**Category**
Accessibility

**Single Purpose**
Provide real-time on-device vocal isolation, visual modesty filtering, and ad/sponsor skipping while browsing YouTube on desktop.

**Primary Language**
Arabic

## Graphics & Assets

| Asset | Dimensions | Status | Filename |
|-------|-----------|--------|----------|
| Store Icon [REQUIRED] | 128×128 PNG | ✅ Ready | `public/icons/icon-128.png` |
| Toolbar Icons | 16/32/48 PNG | ✅ Ready | `public/icons/icon-{16,32,48}.png` |
| Screenshot 1 [REQUIRED] | 1280×800 | ⬜ Capture from DevTools | |
| Small Promo Tile [RECOMMENDED] | 440×280 | ⬜ Optional | |

## Permissions Justification

| Permission | Type | Justification |
|------------|------|---------------|
| `storage` | permissions | Saves user preferences (audio isolation mode, visual shield strictness, cover style, theme, and trusted channel whitelist) and local protection statistics across sessions. |
| `tabs` | permissions | Reads the active tab's URL/title when the user clicks the toolbar popup or side panel so the extension detects YouTube tabs and displays channel controls. |
| `tabCapture` | permissions | Captures the audio stream of the user-selected active YouTube tab when the user turns on real-time vocal isolation. |
| `offscreen` | permissions | Runs the local Web Audio processor and local visual inspection engine inside a background offscreen context without modifying or slowing web pages. |
| `sidePanel` | permissions | Opens the persistent companion dashboard side panel next to YouTube for adjusting filters, trusted channels, and live audio controls. |
| `scripting` | permissions | Activates visual and audio protection cleanly on open YouTube tabs when the extension initializes or updates. |
| `declarativeNetRequest` | permissions | Blocks promotional ad and tracker requests on YouTube locally according to user toggle settings without reading user browsing history. |
| `contextMenus` | permissions | Provides quick right-click actions to open the side panel, toggle visual protection, or trust/untrust the current YouTube channel. |
| `https://www.youtube.com/*`, `https://m.youtube.com/*`, `https://music.youtube.com/*` | host_permissions | Applies visual protection overlays, in-player toggle button, and sponsor-segment skipping directly on YouTube pages. |
| `https://i.ytimg.com/*`, `https://yt3.ggpht.com/*` | host_permissions | Fetches YouTube video thumbnails and channel avatars for local visual screening before displaying them on the page. |
| `https://sponsor.ajay.app/*` | host_permissions | Looks up anonymous community-submitted sponsor timestamps using only a 4-character SHA-256 hash prefix of the video ID. |
| `https://github.com/*`, `https://*.githubusercontent.com/*` | host_permissions | Downloads optional enhanced audio isolation model files locally to browser storage (including official release asset redirects) only when requested by the user. |

## Privacy & Data Use

**Does the extension collect user data?** No

- [x] Data is NOT sold to third parties
- [x] Data is NOT used for purposes unrelated to the extension's core functionality
- [x] Data is NOT used for creditworthiness or lending purposes

**Privacy Policy Summary:** Safaa processes audio and video frames strictly locally in the user's browser. When sponsor skipping is enabled, only a truncated 4-character SHA-256 hash prefix of the video ID is sent to SponsorBlock to retrieve segment timestamps. No browsing history, cookies, or personal data are collected or transmitted.

## Version History

| Version | Date | Changes | Status |
|---------|------|---------|--------|
| 1.2.0 | 2026-12-18 | True local Spleeter vocal isolation (`[2, 1, 64, 1024]` tensor layout, verbatim `MusiclessDsp` RMS gain & centered STFT/ISTFT, removed telephone EQ), WebGPU+WASM dedicated workers, zero-drift GPU video/thumbnail veiling, and frame-diff skipping. | Draft |
| 1.1.0 | 2026-12-18 | Smart dedicated face detection + gender/age verification with regional person masking and pixel-exact video alignment (eliminates false positives on men/scholars). | Draft |
| 1.0.1 | 2026-12-18 | Direct YouTube Web Audio vocal isolation, auto-activation on open YouTube tabs, expanded 2026 thumbnail scanning, official model download redirect permissions, and custom Arabic font switcher. | Draft |
| 1.0.0 | 2026-12-18 | Initial Manifest V3 desktop release with local vocal isolation, visual shield, ad blocking, SponsorBlock, and accessible RTL Popup + Side Panel. | Draft |
