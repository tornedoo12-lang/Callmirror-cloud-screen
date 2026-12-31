# إعلانات الصلاحيات الحساسة — Google Play Console (`CallMirror`)

**الحزمة الثابتة (`applicationId`):** `io.github.tornedoo12.callmirror`
**الإصدار:** `1.2.5` (`versionCode = 8`, `targetSdk = 36`)
**سياسة الخصوصية:** https://github.com/tornedoo12-lang/Callmirror-cloud-screen/blob/main/PRIVACY.md

---

## 1. ملخص الاستخدام الأساسي (Core Functionality)
**CallMirror** تطبيق شخصي لعكس المكالمات الواردة وإشعارات التطبيقات من هاتف الشريحة الخاص بالمستخدم إلى هاتفه/تابلته الآخر عبر الشبكة المحلية أو وسيط سحابي مشفّر من طرف إلى طرف (`ML-KEM-768 + X25519 + AES-256-GCM`). لا يوجد خادم خاص بنا ولا إعلانات ولا جمع بيانات.

## 2. جدول إعلانات الصلاحيات الحساسة ودليلها من الكود

| الصلاحية / النوع | مبرر Play Console | الدليل في الكود | الحالة الافتراضية |
|---|---|---|---|
| `READ_CALL_LOG` | قراءة رقم المتصل عند ورود مكالمة لعرضه على جهاز المستخدم الآخر المقترن فقط (لا يُخزن على خادم خارجي). | `CallStateReceiver.kt`, `TransmitterService.kt` | مطلوبة فقط في وضع المرسل |
| `READ_PHONE_STATE` | رصد تغيّر حالة المكالمة (`RINGING` / `OFFHOOK` / `IDLE`) وتجاهل المكالمات الصادرة. | `CallStateReceiver.kt`, `CallStateMachine.kt` | مطلوبة فقط في وضع المرسل |
| `READ_CONTACTS` | تحويل رقم المتصل إلى اسمه المحلي لعرضه في تنبيه المكالمة على جهاز المستخدم الآخر. | `TransmitterService.kt` | اختيارية للعرض |
| `ANSWER_PHONE_CALLS` | تنفيذ أمر رفض المكالمة عن بُعد عند ضغط المستخدم صراحةً على زر الرفض. | `TransmitterService.kt`, `CallAlertActivity.kt` | تُنفَّذ بأمر المستخدم فقط |
| `SEND_SMS` | إرسال رسالة نصية عبر هاتف الشريحة فقط عند تفعيل بوابة SMS يدويًا وأمر إرسال صريح من الجهاز المقترن. | `SmsGateway.kt`, `TransmitterService.kt` | **مقفولة افتراضيًا** (`sms_gateway_enabled = false`) |
| `RECEIVE_SMS` | تحويل الرسالة النصية الواردة إلى جهاز المستخدم الآخر المقترن عند تفعيل بوابة SMS يدويًا فقط. | `SmsReceiver.kt` | **مقفولة افتراضيًا** |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | مشاركة موقع GPS بين أجهزتك الشخصية (عند الطلب في الشات أو تتبع تلقائي اختياري كل 5 دقائق). | `LocationHelper.kt`, `ChatActivity.kt`, `TransmitterService.kt`, `ReceiverService.kt` | **مقفولة افتراضيًا** (`auto_gps_enabled = false`) |
| `NotificationListenerService` | عكس إشعارات التطبيقات (مثل واتساب) بين أجهزتك الشخصية مع فلترة وساعات هدوء. | `AppNotificationListener.kt`, `NotificationFilter.kt` | يفعّلها المستخدم يدويًا من إعدادات النظام |
| `SYSTEM_ALERT_WINDOW` / `USE_FULL_SCREEN_INTENT` | إظهار شاشة تنبيه المكالمة الواردة فوق الشاشة المغلقة على الجهاز المستقبل. | `CallAlertActivity.kt`, `OverlayCallManager.kt`, `ReceiverService.kt` | يفعّلها المستخدم في وضع المستقبل |
| `FOREGROUND_SERVICE_SPECIAL_USE` | إبقاء خدمة المزامنة والاستماع للمكالمات نشطة في الخلفية بدون انقطاع. | `TransmitterService.kt`, `ReceiverService.kt`, `AndroidManifest.xml` | عند تشغيل الخدمة يدويًا فقط |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | بث لقطات الشاشة المشفّرة عند ضغط المستخدم على زر مشاركة الشاشة فقط (يتوقف ويُمسح آخر إطار عند قفل الشاشة). | `ScreenShareService.kt`, `ScreenProtocol.kt` | عند الطلب اليدوي فقط |
| `CAMERA` | مسح رمز QR للاقتران بين الجهازين فقط. | `MainActivity.kt`, `QrPairingCodec.kt` | تُطلب عند الضغط على زر المسح فقط |

*(تم حذف `READ_SMS` بالكامل لأنها غير مستخدمة في أي مسار في الكود، ولم تُضَف `ACCESS_LOCAL_NETWORK` بعد لأنها مخصصة لـ `targetSdk 37`.)*

## 3. مسار النشر المقترح على Google Play
1. إضافة أسرار التوقيع الأربعة في GitHub Secrets لاستخراج أول `.aab` موقّع من CI مع بصمة **SHA-256**.
2. رفع الـ `.aab` إلى **Play Console → Internal testing** أولًا، ثم **Closed testing**.
3. ملء نموذج **Permissions Declaration Form** لـ `READ_CALL_LOG` و`SEND_SMS`/`RECEIVE_SMS` بنفس النصوص أعلاه مع فيديو قصير يوضح الاستخدام بين هاتفين.
4. تسجيل بصمة الشهادة النهائية **SHA-256** في `README.md` ومستند المناقشة.
