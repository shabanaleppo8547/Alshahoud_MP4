# ضغط المحاضرات | Lecture Compressor

تطبيق Android مجاني لضغط فيديوهات الشرح على الجهاز. يبدأ بالمستوى المتوازن الموصى به، ويعرض تقدير الحجم والدقة قبل البدء. واجهته عربية افتراضياً مع الإنجليزية والوضعين النهاري والليلي.

## الاستخدام

1. افتح **ضغط فيديو المحاضرة** أو اختر دفعة. اختر الفيديوهات من متصفح ملفات Android.
2. راجع التقدير واختر مستوى الضغط. من **الإعدادات المتقدمة** تستطيع القص وتحديد الحجم أو معدل البت وتغيير الدقة والترميز والصوت ومكان الحفظ.
3. ابدأ الضغط. تظهر المرحلة والتقدم في التطبيق، وفي إشعار النظام إذا أُتيح إذن الإشعارات.
4. افتح **السجل** لمعاينة النسختين ومشاهدة الحجم الفعلي ومشاركة الناتج. الحفظ الافتراضي في `Movies/Lecture Compressor` للفيديو و`Music/Lecture Compressor` للصوت.

يدعم Android 10 فأحدث. الناتج MP4 باستخدام H.264 أو H.265 مع AAC، أو M4A للصوت. توافق H.265 وHDR ومدخلات 4K مرتبط بقدرات الجهاز. يقبل هذا الإصدار مسار صورة واحداً ومسار صوت واحداً على الأكثر. لا يتطلب اتصالاً أو حساباً، ولا يطلب صلاحية الإنترنت.

## بناء المشروع

استخدم JDK 17 أو 21 وAndroid SDK ‏35 وأدوات البناء ‏35.0.0. يشغّل Gradle Wrapper الإصدار المثبّت ويتحقق من بصمته.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

لاختبار الترميز على محاكي أو هاتف موصول، ثبّت FFmpeg وخط DejaVu Sans على جهاز البناء.

```sh
scripts/generate-test-fixtures.sh
./gradlew :app:connectedDebugAndroidTest
```

- [إدارة التوقيع والإصدارات](docs/RELEASE.md)
- [مكوّنات التطبيق والرخص](docs/LICENSES.md)
- [الاختبارات وحدود التحقق](docs/TESTING.md)

## بنية المشروع

- `VideoInspector` و`Planner` يقرآن خصائص الملف ويحسبان إعدادات الضغط المتناسبة معه.
- `MediaEngine` يدير التصدير المحلي عبر AndroidX Media3 وMediaCodec.
- `CompressionService` وخزن الطابور يديران المهام المتسلسلة، والإلغاء، والتحقق من الناتج، والاسترداد بعد الانقطاع.
- `MainActivity` و`ExportForm` يقدّمان المعاينة والإعدادات والسجل. توجد النصوص العربية والإنجليزية في موارد Android.

## English

Offline Android lecture-video compressor with Arabic and English interfaces. It uses Android MediaCodec through AndroidX Media3, exports MP4 or AAC/M4A, and processes one queued video at a time. Java 17 and Android SDK 35 are required to build. See the release and test documents for signing and device coverage.
