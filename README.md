# CallMirror Cloud & Screen (`v1.2.5`)

تطبيق أندرويد (Kotlin) لعكس المكالمات الواردة وإشعارات التطبيقات من هاتف الشريحة (**المرسل**) إلى هاتف/تابلت آخر (**المستقبل** — حتى 4 أجهزة محليًا عبر Wi-Fi / Hotspot أو عبر السحابة `ntfy.sh` / سيرفر `ntfy` خاص).

- **معرّف الحزمة الثابت (`applicationId`):** `io.github.tornedoo12.callmirror` (`targetSdk = 36`, `versionCode = 8`)
- **سياسة الخصوصية وتبرير الصلاحيات:** راجع [PRIVACY.md](PRIVACY.md) و[إعلانات Google Play Console](PLAY_STORE_DECLARATIONS.md).

## التوقيع الثابت (`Release Keystore`) وPlay Protect
لتجنّب تسليم نسخ `Debug` وتقليل تحذيرات Google Play Protect، يتم بناء نسخة **Release موقّعة بـ R8** تلقائيًا من GitHub Actions CI عند إضافة الأسرار التالية في **Settings → Secrets and variables → Actions**:

1. توليد مفتاح توقيع واحد ثابت محليًا (احتفظ به في مكان آمن ولا ترفعه أبدًا إلى Git):
```bash
keytool -genkeypair -v -keystore callmirror-release.jks \
  -keyalg RSA -keysize 4096 -validity 10000 -alias callmirror
base64 -w0 callmirror-release.jks > callmirror-release.jks.b64
```
2. إضافة 4 أسرار في GitHub Secrets:
   - `KEYSTORE_BASE64`: محتوى `callmirror-release.jks.b64`
   - `KEYSTORE_PASSWORD`: كلمة مرور الـ keystore
   - `KEY_ALIAS`: `callmirror`
   - `KEY_PASSWORD`: كلمة مرور المفتاح
3. بصمة الشهادة **SHA-256**: تُطبع تلقائيًا في مخرجات CI بعد التوقيع ليتم تسجيلها هنا وفي المناقشة.

## أبرز الميزات في `v1.2.4`
- **عكس حالة المكالمة بدقة (`CallStateMachine`):** `RINGING` ← `ANSWERED` / `MISSED` / `ENDED` مع `callId` وتصفية المكالمات الصادرة (`OFFHOOK`/`IDLE` بدون رنين سابق).
- **تسليم مضمون (`OutboxDb` + `ACK` + `WorkManager`):**
  - طابور SQLite مشفّر عند الراحة (`ENCKS:` عبر Android Keystore).
  - فصل `delivered_local` (ACK حقيقي) عن `accepted_cloud` (HTTP 2xx)، مع استمرار إعادة المحاولة المحلية بعد قبول السحابة.
  - فصل `sentAt` (يفحص الحداثة مع كل محاولة إرسال) عن `timestamp` الأصلي حتى تصل الأحداث المتأخرة 30 دقيقة مرة واحدة فقط (`seen_ids`).
  - استخدام `setExpedited` مع `getForegroundInfo()` لتقليل تأخير Doze، وتوليد معرف إشعار ثابت مشتق من `payload.id` لمنع تكدّس الإشعارات المكررة.
- **التشفير ما بعد الكمي الهجين (`PqKeyExchange` + `PqSessionManager`):**
  - مصافحة `ML-KEM-768` + `X25519` + كود الاقتران ← `HKDF-SHA256` ← `AES-256-GCM` (`BouncyCastle 1.79`)، مع حفظ المفاتيح الخاصة ملفوفة بـ Android Keystore.
  - يشمل **جميع القنوات**: الرسائل/المكالمات/الإشعارات/الشات/GPS/SMS (`PQ1:`) **وكذلك إطارات الشاشة المحلية والسحابية (`PQB1`)**.
  - **استعادة كسولة (Lazy Restore)** داخل `PqSessionManager` للعمل في الخدمات بعد إعادة التشغيل، و**وضع صارم (`Strict PQ`)** يرفض الرجوع الصامت إلى `ENC2:` بعد أول مصافحة ناجحة.
- **اقتران QR واكتشاف تلقائي (`mDNS`):**
  - `callmirror://pair` بصلاحية 10 دقائق، مع **`nonce` محفوظ على القرص** يُستهلك مرة واحدة لمنع إعادة الاستخدام، ورمز تأكيد مربوط بمفتاح الجهاز (`peerKeyTag`).
  - اكتشاف محلي عبر `NsdManager` (`_callmirror._tcp.`).
- **مشاركة الشاشة (محلي + سحابي مجاني):**
  - محليًا عبر Wi-Fi/Hotspot، وسحابيًا بلقطات JPEG تكيفية مضبوطة لحد `ntfy.sh` المجاني (`640px`، `q=38..20`، حد `120 KB`، تخطي الإطارات الثابتة `SHA-256` ← ~14–24 MB/ساعة).
  - تشخيص دعم `H.264 MediaCodec` داخل `LogActivity` (`ScreenCodecSupport`).
- **مزايا إضافية مقفولة افتراضيًا:**
  - **GPS تلقائي كل 5 دقائق (`auto_gps_enabled = false` افتراضيًا)** + سجل مشفّر (`LocationHistoryDb`) + `GeofenceHelper` داخل `ChatActivity` (مع تشفير `lat`/`lon` في `ChatDb`).
  - **بوابة SMS اختيارية (`switchSmsGateway` مقفولة افتراضيًا)** بصلاحيتي `SEND_SMS` و`RECEIVE_SMS` فقط (بدون `READ_SMS`).
- **واجهة زجاجية بـ 4 سمات ألوان (`ThemePrefs`)** ودعم كامل للعربية والإنجليزية (RTL).

## التوافق والبناء (CI + R8)
- `minSdk = 26` (Android 8.0 حتى Android 16+)، `compileSdk = 36`، `targetSdk = 36`.
- ميزات `camera` و`telephony` و`location.gps` معلّمة `required="false"` لدعم الهواتف والتابلتات.
- **بناء Release مصغّر بـ R8:** `isMinifyEnabled = true` مع قواعد `-keep` لـ `BouncyCastle` و`ZXing` ← حجم `app-release-unsigned.apk` ≈ **`4.5 MB`** (مقابل `11 MB` في Debug) و`app-release.aab` ≈ **`5.4 MB`**.
- تشغيل التحقق الكامل:
```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease bundleRelease
```

## التثبيت الشخصي (بدون متجر جوجل)
هذا التطبيق مخصّص **للاستخدام الشخصي الكامل** بدون حذف أي ميزة أو صلاحية لازمة. لأن التطبيق يُثبّت يدويًا خارج متجر جوجل ويستخدم صلاحيات حساسة (مكالمات، إشعارات، SMS، موقع، شاشة)، قد يظهر تحذير **Google Play Protect**.

**طرق التثبيت الصحيحة على أجهزتك الشخصية (بدون أي حيل داخل التطبيق):**
1. **التثبيت عبر ADB من الكمبيوتر (موصى به):**
   ```bash
   adb install -r callmirror-release.apk
   ```
   *(استخدام توقيع `Release` ثابت يسمح بتحديث التطبيق فوق النسخة السابقة بدون حذف البيانات أو الإعدادات.)*
2. **التثبيت اليدوي من الملف (Sideload):**
   - إذا حجب Play Protect التثبيت، يمكنك إيقاف **فحص التطبيقات** مؤقتًا من إعدادات **Google Play → Play Protect → الإعدادات**، إتمام التثبيت، ثم **إعادة تفعيل Play Protect فورًا**.
3. **إلغاء الإعدادات المقيدة (Android 13+):**
   - لتفعيل إذن قراءة الإشعارات أو SMS عند الحاجة: **الإعدادات → التطبيقات → CallMirror → القائمة (⋮) → السماح بالإعدادات المقيدة**.

## الحدود والصراحة التقنية
- **صوت المكالمة الخلوية:** غير متاح تقنيًا للتطبيقات العادية (`CAPTURE_AUDIO_OUTPUT`).
- **خارج الإصدار الحالي (مؤجّل بعد الاختبار الحي):** صوت `WebRTC` الحي، وبث الفيديو الحي `H.264` عبر الشبكة.
- **التوزيع:** نسخة واحدة كاملة للاستخدام الشخصي على أجهزتك الخاصة فقط (تم صرف النظر عن النشر على Google Play).

