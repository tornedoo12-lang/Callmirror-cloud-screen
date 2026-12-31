# سياسة الخصوصية — Privacy Policy (`CallMirror`)

**تطبيق:** CallMirror (`io.github.tornedoo12.callmirror`)
**آخر تحديث:** 2026-12-31

---

## العربية

### 1. لا يوجد خادم خاص بنا ولا جمع بيانات
تطبيق **CallMirror** مفتوح المصدر ويعمل بين أجهزتك الشخصية فقط. لا يجمع التطبيق أي بيانات تحليلات أو إعلانات، ولا يرسل أي بيانات إلى خادم يملكه المطور.

### 2. التشفير من طرف إلى طرف
- جميع الرسائل وحالات المكالمات والإشعارات والشات وإحداثيات GPS وإطارات الشاشة تُشفَّر قبل مغادرة الجهاز باستخدام **AES-256-GCM** ومفاتيح جلسة هجينة ما بعد كمية (**ML-KEM-768 + X25519 + HKDF-SHA256**) عند إتمام المصافحة.
- البيانات المحلية الحساسة (كود الاقتران، مفاتيح الجلسة، الطابور، الأرشيف، الشات، وسجل المواقع) محفوظة مشفّرة عند الراحة باستخدام **Android Keystore**.
- عند تفعيل المزامنة السحابية الاختيارية، تُمرَّر الحزم المشفّرة فقط عبر `https://ntfy.sh` (أو سيرفر `ntfy` خاص بك تختاره أنت).

### 3. تبرير كل صلاحية في التطبيق
| الصلاحية | السبب |
|---|---|
| `READ_PHONE_STATE` / `READ_CALL_LOG` / `READ_CONTACTS` | رصد المكالمات الواردة وعرض اسم/رقم المتصل على أجهزتك المقترنة فقط. |
| `ANSWER_PHONE_CALLS` | تنفيذ أمر رفض المكالمة عن بُعد عند ضغطك على زر الرفض. |
| `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | الاتصال المحلي (Wi-Fi/Hotspot) والسحابة المشفّرة الاختيارية (`ntfy`). |
| `FOREGROUND_SERVICE` / `SPECIAL_USE` / `MEDIA_PROJECTION` / `WAKE_LOCK` / `RECEIVE_BOOT_COMPLETED` | إبقاء خدمة المزامنة نشطة وإتاحة مشاركة الشاشة عند طلبك فقط. |
| `POST_NOTIFICATIONS` / `SYSTEM_ALERT_WINDOW` / `USE_FULL_SCREEN_INTENT` / `VIBRATE` | عرض تنبيه المكالمة والإشعارات المعكوسة على الجهاز المستقبل. |
| `CAMERA` *(اختيارية)* | تُطلب فقط عند الضغط على مسح رمز QR للاقتران. |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` *(اختيارية)* | تُطلب فقط عند تفعيل ميزة GPS يدويًا أو إرسال الموقع من الشات (مقفولة افتراضيًا). |
| `SEND_SMS` / `RECEIVE_SMS` *(اختيارية)* | تُطلب فقط عند تفعيل مفتاح بوابة SMS يدويًا (مقفول افتراضيًا). |

---

## English

**CallMirror** (`io.github.tornedoo12.callmirror`) is an open-source personal device-to-device app. We operate no backend server, run no analytics or ads, and collect no personal data. All payloads and screen frames are encrypted end-to-end (`AES-256-GCM` with hybrid `ML-KEM-768 + X25519` session keys after handshake), and local stores (`SecurePrefs`, `OutboxDb`, `ArchiveDb`, `ChatDb`, `LocationHistoryDb`) are encrypted at rest via Android Keystore. Optional cloud relay uses only `https://ntfy.sh` or your own HTTPS `ntfy` server. Sensitive features (GPS auto-tracking, SMS gateway) are disabled by default and request permissions only when explicitly enabled.

### Contact & Source
- Source code: https://github.com/tornedoo12-lang/Callmirror-cloud-screen
- Issues: https://github.com/tornedoo12-lang/Callmirror-cloud-screen/issues
