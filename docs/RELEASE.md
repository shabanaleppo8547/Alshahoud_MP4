# التوقيع والإصدار

- معرّف الحزمة `org.lecturecompressor`. يتطلب تحديث التوزيع المباشر الحفاظ على هذا المعرّف وشهادة التوقيع وزيادة `versionCode`.
- البصمة SHA-256 لشهادة التوقيع العامة في [release-certificate.sha256](release-certificate.sha256). يتحقق سكربت الإصدار منها قبل النشر.
- مفتاح الإصدار مشفّر داخل ملف PKCS#12 واسمه المستعار `lecture-release`. احتفظ بنسختين آمنتين منه خارج المستودع، واحفظ كلمة المرور في مدير كلمات مرور. افحص النسخة الاحتياطية بقراءة البصمة العامة باستخدام `keytool -list -v`. فقدان المفتاح يمنع تحديث التطبيق المثبّت.
- **تغيّر المفتاح في 2.0.0.** مفتاح الإصدار 1.0.0 غير متاح، فوُقّع 2.0.0 بمفتاح جديد. لا يثبَّت 2.0.0 فوق 1.0.0: يجب إزالة 1.0.0 أولاً. الفيديوهات المحفوظة تبقى، ويضيع سجل العمليات داخل التطبيق.
- لا يوضع المفتاح ولا كلمة المرور في Git أو في محادثة أو تذكرة عامة.

## النسخة التجريبية

`-Ptrial` يبني `org.lecturecompressor.trial` باسم «ضاغط الشحود (تجريبي)»، فيُثبَّت بجانب النسخة المنشورة ولا يمسّ قائمتها وإعداداتها. تُوقَّع بمفتاح تجريبي منفصل لا يُستخدم للنسخة المنشورة أبداً.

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
base64 -w0 lecture-release.p12 | gh secret set LECTURE_KEYSTORE_B64 --repo "$repo"
tr -d '\n' < keystore-password.txt | gh secret set LECTURE_STORE_PASSWORD --repo "$repo"
printf %s lecture-release | gh secret set LECTURE_KEY_ALIAS --repo "$repo"
tr -d '\n' < keystore-password.txt | gh secret set LECTURE_KEY_PASSWORD --repo "$repo"
```

سير العمل يستخدم خوادم GitHub القياسية `ubuntu-24.04`. تُشغّل تغييرات البناء والشفرة الفحص والوحدات، وتلغي النسخة الأحدث التشغيل المكرر للفرع نفسه. عند دفع وسم إصدار يطابق `versionName` ومن تاريخ الفرع `main`، تُنفّذ اختبارات المحاكي أولاً. يوقّع Gradle النسخة، ثم يفحص `apksigner` الشهادة ويفحص `zipalign` المحاذاة ويفحص `aapt` الصلاحيات، قبل نشر APK وSHA-256 على GitHub Releases.

دون هذه الأسرار يتخطى سير العمل خطوة النشر: تُوقَّع ملفات APK وتُنشر يدوياً، ثم يضع الناشر وسم الإصدار في `ci/release-smoke.txt` (سطر `tag=vX.Y.Z` وسطر `universal=` ببصمة SHA-256 للملف الشامل) فيثبّت `smoke.yml` الملف المنشور نفسه على محاكيين ويشغّله.

لبناء الإصدار محلياً اضبط `LECTURE_KEYSTORE` إلى المسار المطلق لحاوية PKCS#12 والمتغيرات الثلاثة الأخرى من مخزن الأسرار، ثم شغّل:

```sh
./gradlew :app:assembleRelease
scripts/verify-release.sh app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

قبل البناء شغّل `native/build-ffmpeg.sh`. يخرج APK لكل معمارية (arm64-v8a وarmeabi-v7a وx86_64) ونسخة شاملة. الهواتف الحديثة تستعمل arm64-v8a.
