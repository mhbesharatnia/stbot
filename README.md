# ST Bot — ضبط، گفتار به متن و خلاصه‌سازی

اپلیکیشن اندروید برای:
1. **ضبط صدا** — میکروفون، صدای داخلی دستگاه (وبینار/پخش) یا هر دو (اندروید ۱۰+)
2. **استخراج صدا** از هر فایل ویدئویی → خروجی M4A
3. **تبدیل گفتار به متن (آفلاین)** با موتور [tinyasr](https://github.com/dkaraush/tinyasr) تلگرام — فارسی، انگلیسی، عربی، ترکی استانبولی، ترکی آذربایجانی
4. **خلاصه‌سازی** متن با هر API سازگار با OpenAI (OpenAI, OpenRouter, Groq, سرور محلی…)

## ساختار

```
app/            کد اندروید (Kotlin + Jetpack Compose)
native/tinyasr  سورس موتور tinyasr (Rust) — GPL-3.0
native/jni      پل JNI بین Kotlin و tinyasr
scripts/        بیلد کتابخانه‌های نیتیو برای اندروید
```

## بیلد

**پیش‌نیازها:** JDK 17، Android SDK (platform 34, build-tools 34)، Gradle (از طریق wrapper).

```bash
./gradlew :app:assembleDebug
```

کتابخانه نیتیو `libtinyasr_jni.so` به‌صورت جداگانه بیلد می‌شود (نیازمند Rust + Android NDK):

```bash
export ANDROID_HOME=/path/to/sdk
scripts/build-native.sh
```

یا به‌سادگی GitHub Action آماده (`.github/workflows/build.yml`) را اجرا کنید — خروجی jniLibs و APK را به‌صورت artifact تحویل می‌دهد و در پوشه `app/src/main/jniLibs` قرار دهید.

**نکته برای شبکه‌های بدون دسترسی به dl.google.com:** فایل `settings.gradle.kts` از آینه‌های Aliyun استفاده می‌کند.

## مدل‌های زبانی

اپ در اولین استفاده، مدل‌ها را از مخزن tinyasr دانلود و gunzip می‌کند (هر بسته ~۳۰MB):
- `en-fa` → فارسی + انگلیسی
- `ar` → عربی
- `tr-az` → ترکی استانبولی + ترکی آذربایجانی

## لایسنس

GPL-3.0 (به دلیل tinyasr و مدل‌های آن). اگر اپ را توزیع می‌کنید، کد آن را هم آزاد منتشر کنید.
VAD: Silero (MIT). دیتای آموزشی مدل‌ها: YODAS v3 (CC BY 3.0).
