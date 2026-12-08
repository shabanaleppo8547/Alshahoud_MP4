# مكتبات وأدوات البناء

| المكوّن | دوره | الرخصة |
|---|---|---|
| AndroidX Media3 ‏1.8.0، Transformer وEffect ووحداتهما التابعة | التحويل والتأثيرات وترميز الوسائط بمكوّنات Android | Apache-2.0 |
| AndroidX Core وLifecycle وAnnotations وConcurrent Futures وExifInterface | اعتماديات AndroidX غير مباشرة | Apache-2.0 |
| Guava ‏33.3.1-android وFailureAccess وError Prone Annotations | اعتماديات Media3 غير مباشرة | Apache-2.0 |
| Kotlin standard library وJetBrains Annotations | اعتماديات AndroidX غير مباشرة | Apache-2.0 |
| Android core library desugaring ‏2.1.5 | إتاحة بعض واجهات Java على إصدارات Android المدعومة | Apache-2.0 |
| Gradle Wrapper ‏8.11.1 وAndroid Gradle Plugin ‏8.9.2 | أدوات بناء | Apache-2.0 |
| AndroidX Test ‏1.6.2 وAndroidX JUnit ‏1.2.1 وJUnit ‏4.13.2 | الاختبارات فقط | Apache-2.0 لمكوّنات AndroidX وEPL-1.0 لـJUnit |
| FFmpeg وTesseract وDejaVu Sans | إنشاء عينات الاختبار وقياس نتائجها على جهاز البناء | FFmpeg بحسب تهيئة البنية، Tesseract Apache-2.0، وخطوط DejaVu بحسب رخص الخطوط المرفقة مع الحزمة |

يقرأ محرك التطبيق من واجهات Android المدرجة في النظام ويرمّز عبر `MediaCodec`. لا يشحن FFmpeg أو libx264 أو libx265 أو أدوات الاختبار داخل APK. اخترنا Media3 لأنه جزء من AndroidX، ويستفيد من دعم الجهاز ويسمح بتحويل تدريجي ونسخ المسارات المتوافقة. اختيار الترميز العتادي وإمكانية بديل برمجي تابعان لما يتيحه نظام الهاتف.

- [AndroidX Media3](https://github.com/androidx/media)
- [Gradle](https://github.com/gradle/gradle)
- [رسائل الترخيص المضمّنة في APK](../app/src/main/assets/licenses/NOTICE.txt)
