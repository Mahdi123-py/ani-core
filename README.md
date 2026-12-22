# 🎬 ani-core

<p align="center">
  <b>برنامه-native اندروید برای کشف، پخش، دانلود آفلاین و ترجمه زیرنویس انیمه</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue.svg?logo=gnu" alt="License: GNU AGPL-3.0">
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-purple.svg?logo=kotlin" alt="Kotlin">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-blueviolet?logo=android" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/AGP-9.1.1-green" alt="AGP 9.1.1">
  <img src="https://img.shields.io/badge/SDK-24%20to%2036-orange" alt="SDK 24-36">
  <img src="https://img.shields.io/badge/ABIs-arm64--v8a%2C%20armeabi--v7a%2C%20x86_64-red" alt="Supported ABIs">
</p>

---

## 🎯 درباره پروژه

**Ani-Core** (`ani-core`) یک برنامه-native اندروید برای کشف انیمه، پخش ویدیو، دانلود آفلاین و ترجمه زیرنویس است که با **Kotlin** و **Jetpack Compose (Material 3)** نوشته شده است. این پروژه متعددة provider و بازیابی متاداگا، تایید-cutdjne مرورگر با **Mozilla GeckoView**، پخش ویدیو با **Media3 / ExoPlayer**، ترجمه هوش مصنوعی زیرنویس در ۳۲ زبان، و موتور تونل داخلی **Aether** را به هم چسبانده است.

### 🆔 هویت برنامه

| فیلد | مقدار |
|------|--------|
| نام نمایشی | `AniCore` |
| نام پوشه / پروژه | `AniCore` |
| فضای نام | `com.example` |
| شناسه برنامه | `com.aistudio.anicore.uepbnw` |
| نسخه | `1.0` (`versionCode = 1`) |
| Min / Target / Compile SDK | `24` / `36` / `36` |
| معماری‌های پشتیبانی‌شده | `arm64-v8a`, `armeabi-v7a`, `x86_64` |
|Localized | انگلیسی (`en`)، چپ‌به‌راست (LTR) |

---

## ✨ ویژگی‌ها

### 🔍 کشف، جستجو و جزئیات
- **صفحه اصلی:** Miruro به عنوان provider اصلی با HiAnime به عنوان provider اختیاری ثانویه.
- **مرور دسته‌بندی:** کarusell featured و بخش‌های پرونده با بارگذاری/خطای مستقل، ذخیره‌سازی موقت و صفحه‌بندی.
- **جستجوی چند-provider:** جستجو در Miruro، Animeko (از طریق Bangumi API) و HiAnime اختیاری.
- **جزئیات یکپارچه انیمه:** غنی‌سازی رتبه‌بندی و توضیحات از طریق AniList GraphQL (بدون نیاز به کلید API).

### 🌐 Providerها و تایید GeckoView
- **Miruro (Provider پیش‌فرض):** تطبیق Kotlinetz از ani-cli v5.2 برای `https://miruro.cx`.
- **HiAnime (Provider قدیمی اختیاری):** تطبیق Kotlinetz از ani-cli v5.1.8 برای `https://hianime.at` (غیرفعال به صورت پیش‌فرض).
- **Animeko / Bangumi (كتالوگ و جستجو):** استفاده از `https://api.bgm.tv` برای جستجوی کتالوگ، متاداگا و برنامه airing.
- **تایید جهانی GeckoView:** مرورگر GeckoView `143.0` با WebExtension تایید Miruro. هنگام چالش Cloudflare، پرامپت تایید باز می‌شود و جلسه تایید شده حفظ می‌گردد.

### 🎬 پخش و کنترل‌ها
- ممکن‌سازی با **Media3 / ExoPlayer `1.5.1`** (پخش HLS و فایل محلی).
- انتخاب کیفیت ویدیو نتوان و دستی.
- انتخاب évadور صوتی Sub/Dub.
- انتخاب مسیر زیرنویس و تنظیم تاخیر زیرنویس.
- کنترل جستجو ۱۰ ثانیه‌ای، تمام‌برای و نگه داشتن بیدار صفحه.
- ذخیره و برگشت به 진행 watched progress، ناوبری قبلی/بعدی chapitre و **Auto Play Next Episode** با شمارش‌معکوس ۱۰ ثانیه‌ای.

### 📝 زیرنویس و ترجمه هوش مصنوعی
- Preset‌های زیرنویس: Default, High Contrast, Minimal, Large Text.
- تایپوگرافی: اندازه فونت، وزن (Normal/Medium/Bold) و خانواده (Default/Sans-Serif/Serif/Monospace).
- ۳۲ زبان هدف: en, fa, ar, tr, az, ru, de, fr, es, it, pt, nl, pl, uk, el, he, hi, ur, bn, id, ms, vi, th, zh-Hans, zh-Hant, ja, ko, sv, cs, ro, hu, tl.
- Backend‌های ترجمه: Google AI Studio, NVIDIA NIM, Custom OpenAI-Compatible.
- کلیدهای API رمزگذاری شده با Android Keystore AES-256-GCM.

### ⬇️ دانلود آفلاین
- اجرا در پس‌زمینه با DownloadForegroundService و نوتیفیکیشن پیشرفت.
- صف و کنترل‌ها: توقف، ادامه، لغو، تلاش مجدد، حذف، Wi-Fi Only و حداکثر دانلود همزمان.
- stored در `Downloads/AniCore/<نام انیمه>/E<قسمت>/Videos/` و `.../Subtitles/`.

### 🔒 تونل Aether / VPN داخلی
- اجرای Aether `v2.5.0` به عنوان腦作 فرآیند محلی با SOCKS5 روی `127.0.0.1:1819`.
- Psiphon اختیاری روی `127.0.0.1:1821`.
- بدون نیاز به مجوز VPN سیستمی (`BIND_VPN_SERVICE`).

---

## 🏗️ معماری و ساختار پروژه

```text
ani-core-project/
├── app/
│   ├── build.gradle.kts          # تنظیمات برنامه، ABIs، امضاء و وابستگی‌ها
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/miruro_bridge/    # WebExtension تایید GeckoView
│       │   ├── jniLibs/
│       │   │   ├── arm64-v8a/           # libaether.so, libpsiphon.so
│       │   │   ├── armeabi-v7a/         # libaether.so, libpsiphon.so
│       │   │   └── x86_64/              # libaether.so, libpsiphon.so
│       │   ├── java/com/example/
│       │   │   ├── core/                # CoreVersionInfo و ثابت‌های برنامه
│       │   │   ├── data/                # لایه داده‌ها (providers, database, lists, …)
│       │   │   ├── download/            # سرویس دانلود و ذخیره‌سازی
│       │   │   ├── network/             # AetherNativeBridge و مدیریت شبکه
│       │   │   ├── translation/         # ترجمه زیرنویس (کلید، Cache, Providers)
│       │   │   └── ui/                  # کامپوننت‌ها، صفحه‌ها، تم (Compose)
│       │   └── res/                     # رشته‌ها، آیکون‌ها، drawableها
│       └── test/                      # تست‌های Unit / Robolectric / Roborazzi
├── Aether-repo/                       # منبع উপ 제안 Aether (ماژول Gradle نیست)
├── gradle/
│   ├── libs.versions.toml           # کتالوگ نسخه‌ها
│   └── wrapper/                     # Gradle 9.3.1
├── .env.example                     # الگو برای فایل رازها (.env)
├── build.gradle.kts                 # اسکریپت Gradle ریشه
├── settings.gradle.kts              # نام پروژه و مخازن
└── LICENSE                          # GNU AGPL-3.0
```

---

## 🚀 نصب و راه‌اندازی

### پیش‌نیازها

- **Android Studio** با پشتیبانی از **AGP 9.1.1** و **Gradle 9.3.1**.
- **JDK 17+** (برای اجرای Gradle 9 / AGP 9).
- **Android SDK:** Compile SDK `36`، Target SDK `36`، Min SDK `24`.
- **NDK:** نسخه `30.0.16248370` (در Android SDK نصب شده، دانلود شبکه‌ای نیازی نیست).

### کلون و باز کردن

```bash
git clone https://github.com/Mahdi123-py/ani-core.git
cd ani-core
```

1. پوشه ریشه پروژه را در Android Studio باز کنید.
2. synchronization Gradle را با wrapper داخلی انجام دهید (`gradle/wrapper/gradle-wrapper.properties`).
3. فایل `.env` را از `.env.example` کپی کنید (رازها در کنترل نسخه ذخیره نشوند).

### فایل‌های پیکربندی اختیاری

| فایل | توضیحات |
|------|----------|
| `.env` | رازها (Secrets Gradle Plugin). کپی از `.env.example` با مقادیر خالی. |
| `google-services.json` | Google Services (اختیاری؛ بدون آن با Warning بیلد می‌شود). |
| `debug.keystore` | کلید امضای دیباگ (برای بیلد release، `KEYSTORE_PATH` و متغیرهای مربوطه را تنظیم کنید). |

---

## 🔧 دستورات بیلد

تمام دستورات از ریشه پروژه با Gradle wrapper اجرا می‌شوند.

```bash
# تنظیم متغیرهای محیطی ( SDK )
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk

# ۱) بیلد ۳ APK جداگانه (Debug) — برای هر架构 یک فایل
./gradlew :app:assembleDebug --max-workers=4

# ۲) بیلد APK ייחודי (Universal) — حاوی همه معماری‌ها
./gradlew :app:assembleDebug -PuniversalApk=true   # اگر فعال باشد

# ۳) بیلد Release (نیاز به متغیرهای امضاء)
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
./gradlew :app:assembleRelease

# ۴) تست‌های محلی
./gradlew :app:testDebugUnitTest
```

### خروجی‌های بیلد

بعد از `./gradlew :app:assembleDebug`، ۳ فایل APK در مسیر زیر ساخته می‌شوند:

| فایل | معماری | مسیر |
|------|--------|------|
| `app-arm64-v8a-debug.apk` | arm64-v8a | `app/build/outputs/apk/debug/` |
| `app-armeabi-v7a-debug.apk` | armeabi-v7a | `app/build/outputs/apk/debug/` |
| `app-x86_64-debug.apk` | x86_64 | `app/build/outputs/apk/debug/` |

> 💡 هر APK فقط کتابخانه‌های native مربوط به همان معماری را دارد، بنابراین حجم کوچک‌تر است (حدود ۱۱۰–۱۴۰ مگابایت به‌جای ۲۹۶ مگابایت APK universale).

### متغیرهای محیطی برای Release

```bash
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
```

---

## ⚙️ پیکربندی و استفاده

1. **Providerها:** Miruro به صورت پیش‌فرض فعال است. HiAnime را از تنظیمات → منابع و Providerها فعال کنید.
2. **تایید Miruro:** در صورت چالش Cloudflare، پرامپت تایید GeckoView را دنبال کنید تا جلسه حفظ شود.
3. **تونل Aether:** از کنترل فلوتینگ VPN یا تنظیمات شبکه/VPN فعال کنید.
4. **دانلود آفلاین:** دکمه دانلود روی قسمت-borne را بزنید و کیفیت و مسیر زیرنویس را انتخاب کنید.
5. **ترجمه زیرنویس:** backend را انتخاب کنید، کلید API را وارد کنید، اتصال را تست کنید و زبان هدف را از ۳۲ زبان انتخاب کنید.
6. **راهنما و پشتیبانی:** راهنمای آفلاین و صفحه About در تنظیمات را استفاده کنید.

---

## 🛠️ اشکال‌زدایی و محدودیت‌ها

| مشکل | راه حل |
|------|--------|
| Cloudflare 403 / چالش Miruro | پرامپت تایید GeckoView را انجام داده، سپس کش مرورگر را پاک کنید و دوباره تایید کنید. |
| HiAnime غائب است | HiAnime به صورت پیش‌فرض غیرفعال است؛ از تنظیمات فعال کنید. |
| تونل Aether خراب است | بررسی کنید محط-throughput و پروتکل انتخاب شده؛ Aether سرویسی system-wide نیست. |
| فایل آفلاین پاک شده | Download Manager آن را označ می‌کند و خطا نشان می‌دهد. |
| خطا ۴۰۱/۴۰۳/۴۰۴/۴۲۹ ترجمه | کلید API، آدرس endpoint و مدل را بررسی کنید. |
| ۳۲ بیتی (armeabi-v7a) | پشتیبانی می‌شود؛ APK جداگانه برای armeabi-v7a موجود است. |

---

## 📄 مجوز

این پروژه تحت مجوز **GNU AGPL-3.0** منتشر می‌شود. متن کامل مجوز در فایل `LICENSE` در ریشه پروژه قابل دسترس است.

> 📌 توجه: کدهای باینری پیش‌ ساخت شده (`libaether.so` از Aether و `libpsiphon.so` از Psiphon) تحت مجوزهای rispettین خود هستند (AGPL-3.0 و GPL-3.0). لطفاً قبل از استفاده تجاری، موارد مجوز آن‌ها را بررسی کنید.

---

## ⚠️ deniclaimer

- Ani-Core فایل‌های ویدیویی انیمه، نگاره‌ها، متاداگا یا زیرنویس را میزبانی، ذخیره یا مالکیت ندارد.
- کلیه علامت‌های تجاریerson، APIها، باینری‌هایnative و اجزای اپن‌سورس منابع بالا به نویسندگان و نگهدارندگان مربوطه تعلق دارند.
- کاربران مسئولیت هماهنگی با قوانین Applied، قواعد کپی‌رایت و شرایط سرویس هر provider یا API هوش مصنوعی را دارند.
