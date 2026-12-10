# التوقيع والإصدار

- معرّف الحزمة `org.lecturecompressor`. يتطلب تحديث التوزيع المباشر الحفاظ على هذا المعرّف وشهادة التوقيع وزيادة `versionCode`.
- البصمة SHA-256 لشهادة التوقيع العامة في [release-certificate.sha256](release-certificate.sha256). يتحقق سكربت الإصدار منها قبل النشر.
- مفتاح الإصدار مشفّر داخل ملف PKCS#12. احتفظ بنسختين آمنتين منه خارج المستودع، واحفظ كلمة المرور في مدير كلمات مرور منفصل. افحص النسخة الاحتياطية بقراءة البصمة العامة باستخدام `keytool -list -v`. فقدان المفتاح يمنع تحديث APK المثبّت بالتوقيع الحالي.
- في مساحة العمل الحالية يوجد المفتاح وملف كلمة المرور تحت `.private/` بأذونات المالك فقط، ومستبعدان من Git. انقل المفتاح وكلمة المرور إلى المخزن الخاص بك قبل انتهاء مدة بيئة العمل. احتفظ بسرية الملفين ولا تلصقهما في المحادثة أو في تذكرة عامة.

## GitHub Actions

في المستودع المستقل افتح **Settings → Secrets and variables → Actions → New repository secret** وأضف القيم الآتية. يسجّل GitHub الرمز Base64 كسر قابل للاستخدام في الإجراءات. Base64 تمثيل للملف وليس تشفيراً.

| السر | القيمة |
|---|---|
| `LECTURE_KEYSTORE_B64` | ترميز Base64 لمحتوى ملف PKCS#12 كاملاً |
| `LECTURE_STORE_PASSWORD` | كلمة مرور الحاوية |
| `LECTURE_KEY_ALIAS` | `lecture-release` |
| `LECTURE_KEY_PASSWORD` | كلمة مرور المفتاح، وهي نفسها كلمة مرور الحاوية لهذا الملف |

يمكن ضبط الأسرار من الطرفية الموثّقة للحساب المالك دون طباعتها. نفّذ الأوامر من جذر المشروع بعد ربط المستودع المستقل.

```bash
repo='OWNER/lecture-video-compressor'
base64 -w0 .private/release.p12 | gh secret set LECTURE_KEYSTORE_B64 --repo "$repo"
tr -d '\n' < .private/release-pass | gh secret set LECTURE_STORE_PASSWORD --repo "$repo"
printf %s lecture-release | gh secret set LECTURE_KEY_ALIAS --repo "$repo"
tr -d '\n' < .private/release-pass | gh secret set LECTURE_KEY_PASSWORD --repo "$repo"
```

سير العمل يستخدم خوادم GitHub القياسية `ubuntu-24.04`. تُشغّل تغييرات البناء والشفرة الفحص والوحدات، وتلغي النسخة الأحدث التشغيل المكرر للفرع نفسه. عند دفع وسم إصدار يطابق `versionName` ومن تاريخ الفرع `main`، تُنفّذ اختبارات المحاكي أولاً. يوقّع Gradle النسخة، ثم يفحص `apksigner` الشهادة ويفحص `zipalign` المحاذاة ويفحص `aapt` الصلاحيات، قبل نشر APK وSHA-256 على GitHub Releases.

عند الحاجة إلى نشر APK اختُبر ووُقّع مسبقاً، يمكن تشغيل **Android → Run workflow** من `main` مع معرّف كائن Git للملف العام وبصمته SHA-256. يتحقق المسار من بصمة الملف وشهادة التوقيع ورقم الإصدار، ثم يرفق الملف بمسودة إصدار موجودة وينشرها.

لبناء الإصدار محلياً اضبط `LECTURE_KEYSTORE` إلى المسار المطلق لحاوية PKCS#12 والمتغيرات الثلاثة الأخرى من مخزن الأسرار، ثم شغّل:

```sh
./gradlew :app:assembleRelease
scripts/verify-release.sh app/build/outputs/apk/release/app-release.apk
```

يحتوي APK على DEX وموارد Android ولا يضم مكتبات أصلية `.so`. لا يتقيّد بمعمارية JNI بعينها. يعتمد دعم H.265 أو HDR عملياً على مرمّزات Android المتاحة في الجهاز.
