# المكوّنات والرخص

**لأن المحرك المضمّن يربط x264 وx265، يوزَّع التطبيق برخصة GNU GPL الإصدار 2 أو أحدث.** من يحصل على APK له حق الحصول على الشفرة المصدرية، وهي هذا المستودع مع سكربت البناء.

## محرك الفيديو (libffmpeg.so)

| المكوّن | الإصدار | الرخصة |
|---|---|---|
| FFmpeg | 8.1.2 | GPL-2.0-or-later بهذه التهيئة |
| x264 | 0.164 | GPL-2.0-or-later |
| x265 | 4.1 | GPL-2.0-or-later |
| SVT-AV1 | 4.3.0 (معالجات 64 بت) | BSD-3-Clause مع رخصة براءات AOM |
| dav1d | 1.5.3 | BSD-2-Clause |

عناوين الأرشيفات وبصماتها SHA-256 مثبتة في `native/build-ffmpeg.sh`.

H.264 وH.265 تشملهما براءات اختراع في بعض البلدان، ورخصة الشفرة لا تمنح ترخيص البراءات. انتبه لذلك قبل التوزيع التجاري.

## مكتبات Android

| المكوّن | الرخصة |
|---|---|
| AndroidX Media3 1.8.0 واعتمادياتها من AndroidX | Apache-2.0 |
| Guava وFailureAccess وError Prone Annotations | Apache-2.0 |
| Kotlin standard library وJetBrains Annotations | Apache-2.0 |
| Android core library desugaring | Apache-2.0 |
| خط IBM Plex Sans Arabic | SIL OFL 1.1 |

أدوات البناء والاختبار (Gradle وAndroid Gradle Plugin وNDK وJUnit) لا تدخل في APK.

[إشعارات الرخص داخل التطبيق](../app/src/main/assets/licenses/NOTICE.txt)
