# 🎬 ani-core

<p align="center">
  <img src="ani-core-banner.png" alt="Ani-Core — Stream, Discover, Enjoy" width="100%">
</p>

<p align="center">
  <b>Ani-Core — Native Android anime discovery, streaming, offline download, and subtitle translation app</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue.svg?logo=gnu" alt="License: GNU AGPL-3.0">
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-purple.svg?logo=kotlin" alt="Kotlin">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-blueviolet?logo=android" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/AGP-9.1.1-green" alt="AGP 9.1.1">
  <img src="https://img.shields.io/badge/SDK-24%20to%2036-orange" alt="SDK 24-36">
  <img src="https://img.shields.io/badge/ABIs-arm64--v8a%2C%20armeabi--v7a%2C%20x86_64-red" alt="Supported ABIs">
</p>

<p align="center">
  <a href="#readme-fa">
    <img src="https://img.shields.io/badge/README-فارسی-blue?logo=readthedocs" alt="Persian README">
  </a>
</p>

---

## 📖 Table of Contents

- [Project Overview](#project-overview)
- [App Identity](#app-identity)
- [Features](#features)
- [Architecture and Project Structure](#architecture-and-project-structure)
- [Installation and Setup](#installation-and-setup)
- [Build Commands](#build-commands)
- [Build Outputs](#build-outputs)
- [Release Signing Environment Variables](#release-signing-environment-variables)
- [Configuration and Usage](#configuration-and-usage)
- [Troubleshooting and Known Limitations](#troubleshooting-and-known-limitations)
- [License](#license)
- [Upstream Projects & Attribution](#upstream-projects--attribution)
- [Disclaimer](#disclaimer)

---

## 🎯 Project Overview

**Ani-Core** (`ani-core`) is a native Android application for anime discovery, video streaming, offline downloading, and subtitle translation. Built with **Kotlin** and **Jetpack Compose (Material 3)**, it combines multiple content/metadata providers, browser-backed session verification via **Mozilla GeckoView**, video playback via **Media3 / ExoPlayer**, AI-assisted subtitle translation across 32 languages, and an optional app-local **Aether** tunnel engine.

### 🆔 App Identity

| Field | Value |
|------|--------|
| Display Name | `AniCore` |
| Project / Folder Name | `AniCore` |
| Namespace | `com.example` |
| Application ID | `com.aistudio.anicore.uepbnw` |
| Version | `1.0` (`versionCode = 1`) |
| Min / Target / Compile SDK | `24` / `36` / `36` |
| Supported ABIs | `arm64-v8a`, `armeabi-v7a`, `x86_64` |
| UI Locale | English (`en`), LTR |

---

## ✨ Features

### 🔍 Discovery, Search, and Details

- **Home Screen:** Miruro as primary provider with optional HiAnime as secondary.
- **Category Browsing:** Featured carousel and deduplicated provider sections with independent loading/error states, caching, and pagination.
- **Multi-Provider Search:** Search Miruro, Animeko (Bangumi API), and optional HiAnime.
- **Unified Anime Details:** Enriches ratings and descriptions via AniList GraphQL (no API key required).

### 🌐 Providers and GeckoView Verification

- **Miruro (Default Provider):** Kotlin adaptation of `ani-cli v5.2` for `https://miruro.cx`.
- **HiAnime (Optional Legacy Provider):** Kotlin adaptation of `ani-cli v5.1.8` for `https://hianime.at`. Disabled by default.
- **Animeko / Bangumi (Catalog & Search):** Uses `https://api.bgm.tv` for catalog search, metadata, and schedule data.
- **Global GeckoView Verification:** Mozilla GeckoView `143.0` with bundled `miruro-bridge@anicore.local` WebExtension. When Miruro requires Cloudflare verification, an app-level prompt opens a verification session.

### 🎬 Playback and Controls

- Powered by **Media3 / ExoPlayer `1.5.1`** (HLS and local file playback).
- Adaptive and manual video quality selection.
- Sub / Dub audio variant selection.
- Subtitle track selection and delay adjustment.
- 10-second seek controls, fullscreen, orientation handling, keep-screen-awake.
- Save/resume watch progress, Previous/Next episode navigation, Auto Play Next Episode.
- Dedicated offline playback mode from Download Manager.

### 📝 Subtitles and AI Translation

- Subtitle presets: Default, High Contrast, Minimal, Large Text.
- Typography: font size, weight (Normal/Medium/Bold), family (Default/Sans-Serif/Serif/Monospace).
- 32 target languages: `en`, `fa`, `ar`, `tr`, `az`, `ru`, `de`, `fr`, `es`, `it`, `pt`, `nl`, `pl`, `uk`, `el`, `he`, `hi`, `ur`, `bn`, `id`, `ms`, `vi`, `th`, `zh-Hans`, `zh-Hant`, `ja`, `ko`, `sv`, `cs`, `ro`, `hu`, `tl`.
- Backends: Google AI Studio, NVIDIA NIM, Custom OpenAI-Compatible.
- API keys encrypted with Android Keystore AES-256-GCM.

### ⬇️ Offline Downloads

- Background execution via `DownloadForegroundService` with progress notifications.
- Queue controls: pause, resume, cancel, retry, delete, Wi-Fi Only toggle, max concurrent downloads.
- Storage layout under `Downloads/AniCore/<Anime Name>/E<ep>/Videos/` and `.../Subtitles/`.

### 🔒 Aether Internal Tunnel / VPN

- Runs prebuilt **Aether `v2.5.0`** (`libaether.so`) as app-local SOCKS5 proxy on `127.0.0.1:1819`.
- Optional secondary **Psiphon** tunnel on `127.0.0.1:1821`.
- No system-wide Android `BIND_VPN_SERVICE` permission required.

---

## 🏗️ Architecture and Project Structure

```text
ani-core-project/
├── app/
│   ├── build.gradle.kts          # App config, ABIs, signing, dependencies
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/miruro_bridge/    # Built-in GeckoView WebExtension
│       │   ├── jniLibs/
│       │   │   ├── arm64-v8a/           # libaether.so, libpsiphon.so
│       │   │   ├── armeabi-v7a/         # libaether.so, libpsiphon.so
│       │   │   └── x86_64/              # libaether.so, libpsiphon.so
│       │   ├── java/com/example/
│       │   │   ├── core/                # CoreVersionInfo & app-wide constants
│       │   │   ├── data/                # Providers, database, lists, metadata, models, repository, schedule
│       │   │   ├── download/            # Download service, persistence, storage
│       │   │   ├── network/             # Aether bridge, network manager
│       │   │   ├── translation/         # Subtitle translation (cache, chunker, providers, security)
│       │   │   └── ui/                  # Components, screens, theme (Compose)
│       │   └── res/                     # Strings, icons, drawables
│       └── test/                      # Unit / Robolectric / Roborazzi tests
├── Aether-repo/                       # Upstream Aether reference source (not a Gradle module)
├── gradle/
│   ├── libs.versions.toml           # Version catalog
│   └── wrapper/                     # Gradle 9.3.1 wrapper
├── .env.example                     # Secrets Gradle Plugin template
├── build.gradle.kts                 # Root Gradle script
├── settings.gradle.kts              # Project name & repositories
└── LICENSE                          # GNU AGPL-3.0
```

---

## 🚀 Installation and Setup

### Prerequisites

- **Android Studio** with support for **AGP 9.1.1** and **Gradle 9.3.1**.
- **JDK 17+** (to run Gradle 9 / AGP 9).
- **Android SDK:** Compile SDK `36`, Target SDK `36`, Min SDK `24`.
- **NDK:** version `30.0.16248370` (already in Android SDK, no network download needed).

### Cloning and Opening

```bash
git clone https://github.com/Mahdi123-py/ani-core.git
cd ani-core
```

1. Open the repository root folder in Android Studio.
2. Sync Gradle using the included wrapper (`gradle/wrapper/gradle-wrapper.properties`, Gradle 9.3.1).
3. Copy `.env.example` to `.env` (do not commit secrets to version control).

### Optional Configuration Files

| File | Description |
|------|-------------|
| `.env` | Secrets (Secrets Gradle Plugin). Copy from `.env.example`. |
| `google-services.json` | Google Services (optional; builds proceed with a warning if absent). |
| `debug.keystore` | Debug signing key (for release builds, set `KEYSTORE_PATH` and related env vars). |

---

## 🔧 Build Commands

All commands run from the project root using the Gradle wrapper.

```bash
# Set environment variables (Android SDK)
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk

# Build 3 separate debug APKs — one per architecture
./gradlew :app:assembleDebug --max-workers=4

# Build release APK (requires release keystore env vars)
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
./gradlew :app:assembleRelease

# Run local unit tests
./gradlew :app:testDebugUnitTest
```

### Build Outputs

After `./gradlew :app:assembleDebug`, 3 APKs are produced in `app/build/outputs/apk/debug/`:

| File | Architecture | Path |
|------|--------------|------|
| `app-arm64-v8a-debug.apk` | arm64-v8a | `app/build/outputs/apk/debug/` |
| `app-armeabi-v7a-debug.apk` | armeabi-v7a | `app/build/outputs/apk/debug/` |
| `app-x86_64-debug.apk` | x86_64 | `app/build/outputs/apk/debug/` |

> 💡 Each APK contains only the native libraries for its own architecture, so they are smaller (~110–140 MB each vs ~296 MB universal APK).

---

## ⚙️ Configuration and Usage

1. **Providers:** Miruro is active by default. Enable HiAnime from Settings → Sources & Providers.
2. **Miruro Verification:** Follow the GeckoView verification prompt if Cloudflare challenges appear.
3. **Aether Tunnel:** Enable from the floating VPN control or Network/VPN settings.
4. **Offline Downloads:** Use the download button on an episode to pick quality and subtitle tracks.
5. **Subtitles & AI Translation:** Select a backend (Google AI Studio / NVIDIA NIM / Custom OpenAI-Compatible), paste your API key, test the connection, and choose from 32 target languages.
6. **Help & Support:** Use the offline Help guide and About screen inside Settings.

---

## 🛠️ Troubleshooting and Known Limitations

| Issue | Solution |
|------|----------|
| Cloudflare 403 / Miruro challenge | Complete GeckoView verification, clear browser data, verify again. |
| HiAnime missing | HiAnime is disabled by default; enable in Settings → Sources & Providers. |
| Aether tunnel failing | Check network throughput and selected protocol. Aether is app-local, not system-wide. |
| Offline file deleted | Download Manager marks it missing and shows an error. |
| AI translation 401/403/404/429 | Check API key, endpoint URL, and model name. |
| armeabi-v7a (32-bit) | Supported — separate APK available for armeabi-v7a. |

---

## 📄 License

This project is licensed under **GNU AGPL-3.0**. The full license text is in the `LICENSE` file at the repository root.

> 📌 Note: Prebuilt binaries (`libaether.so` from Aether and `libpsiphon.so` from Psiphon) are under their respective licenses (AGPL-3.0 and GPL-3.0). Please review them before commercial use.

---

## 🔗 Upstream Projects & Attribution

| Project | Role / Lineage in Ani-Core | License |
|---------|---------------------------|---------|
| Aether (CluvexStudio) | Embedded native tunnel engine (`libaether.so`, v2.5.0) | GNU AGPL-3.0 |
| Animeko | Metadata/catalog lineage and architecture inspiration | AGPL-3.0 |
| ani-cli | Native Kotlin provider adaptation (Miruro & HiAnime) | GPL-3.0 |
| Mozilla GeckoView | Embedded browser engine (v143.0) | MPL-2.0 |
| Psiphon Tunnel Core | Optional secondary API tunnel (`libpsiphon.so`) | GPL-3.0 |

---

## ⚠️ Disclaimer

- Ani-Core does **not** host, store, or claim ownership over any anime video files, artwork, metadata, or subtitles fetched from third-party services.
- All third-party trademarks, APIs, native binaries, and upstream open-source components belong to their respective authors and maintainers.
- Users are responsible for complying with applicable laws, copyright regulations, and terms of service of any external provider or AI API.

---


<a id="readme-fa"></a>

## 🇮🇷 README فارسی / Persian README

<p align="center">
  <b>نسخه کامل فارسی این README در زیر آمده است:</b>
</p>

---

### 🎯 بررسی universities پروژه

**Ani-Core** (`ani-core`) یک برنامه-native اندروید برای کشف انیمه، پخش ویدیو، دانلود آفلains و ترجمه زیرنویس است که با **Kotlin** و **Jetpack Compose (Material 3)** نوشته شده است. این پروژه متعددة provider و بازیابی متاداگا، تایید-cutdjne مرورگر با **Mozilla GeckoView**، پخش ویدیو با **Media3 / ExoPlayer**، ترجمه هوش مصنوعی زیرنویس در ۳۲ زبان، و موتور تونل داخلی **Aether** را به هم چسبانده است.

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

### ✨ ویژگی‌ها

#### 🔍 کشف، جستجو و جزئیات
- **صفحه اصلی:** Miruro به عنوان provider اصلی با HiAnime به عنوان provider اختیاری ثانویه.
- **مرور دسته‌بندی:** کarusell featured و بخش‌های پرونده با بارگذاری/خطای مستقل، ذخیره‌سازی موقت و صفحه‌بندی.
- **جستجوی چند-provider:** جستجو در Miruro، Animeko (از طریق Bangumi API) و HiAnime اختیاری.
- **جزئیات یکپارچه انیمه:** غنی‌سازی رتبه‌بندی و توضیحات از طریق AniList GraphQL (بدون نیاز به کلید API).

#### 🌐 Providerها و تایید GeckoView
- **Miruro (Provider پیش‌فرض):** تطبیق Kotlinetz از ani-cli v5.2 برای `https://miruro.cx`.
- **HiAnime (Provider قدیمی اختیاری):** تطبیق Kotlinetz از ani-cli v5.1.8 برای `https://hianime.at` (غیرفعال به صورت پیش‌فرض).
- **Animeko / Bangumi (كتالوگ و جستجو):** استفاده از `https://api.bgm.tv` برای جستجوی کتالوگ، متاداگا و برنامه airing.
- **تایید جهانی GeckoView:** مرورگر GeckoView `143.0` با WebExtension تایید Miruro. هنگام چالش Cloudflare، پرامپت تایید باز می‌شود و جلسه تایید شده حفظ می‌گردد.

#### 🎬 پخش و کنترل‌ها
- ممکن‌سازی با **Media3 / ExoPlayer `1.5.1`** (پخش HLS و فایل محلی).
- انتخاب کیفیت ویدیو نتوان و دستی.
- انتخاب évadور صوتی Sub/Dub.
- انتخاب مسیر زیرنویس و تنظیم تاخیر زیرنویس.
- کنترل جستجو ۱۰ ثانیه‌ای، تمام‌برای و نگه داشتن بیدار صفحه.
- ذخیره و برگشت به 진행 watched progress، ناوبری قبلی/بعدی chapitre و **Auto Play Next Episode** با شمارش‌معکوس ۱۰ ثانیه‌ای.

#### 📝 زیرنویس و ترجمه هوش مصنوعی
- Preset‌های زیرنویس: Default, High Contrast, Minimal, Large Text.
- تایپوگرافی: اندازه فونت، وزن (Normal/Medium/Bold) و خانواده (Default/Sans-Serif/Serif/Monospace).
- ۳۲ زبان هدف: en, fa, ar, tr, az, ru, de, fr, es, it, pt, nl, pl, uk, el, he, hi, ur, bn, id, ms, vi, th, zh-Hans, zh-Hant, ja, ko, sv, cs, ro, hu, tl.
- Backend‌های ترجمه: Google AI Studio, NVIDIA NIM, Custom OpenAI-Compatible.
- کلیدهای API رمزگذاری شده با Android Keystore AES-256-GCM.

#### ⬇️ دانلود آفلains
- اجرا در پس‌زمینه با DownloadForegroundService و نوتیفیکیشن پیشرفت.
- صف و کنترل‌ها: توقف، ادامه، لغو، تلاش مجدد، حذف، Wi-Fi Only و حداکثر دانلود همزمان.
- stored در `Downloads/AniCore/<نام انیمه>/E<قسمت>/Videos/` و `.../Subtitles/`.

#### 🔒 تونل Aether / VPN داخلی
- اجرای Aether `v2.5.0` به عنوان腦作 فرآیند محلی با SOCKS5 روی `127.0.0.1:1819`.
- Psiphon اختیاری روی `127.0.0.1:1821`.
- بدون نیاز به مجوز VPN سیستمی (`BIND_VPN_SERVICE`).

---

### 🏗️ معماری و ساختار پروژه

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
├── Aether-repo/                       # منبع پیشنهادی Aether (ماژول Gradle نیست)
├── gradle/
│   ├── libs.versions.toml           # کتالوگ نسخه‌ها
│   └── wrapper/                     # Gradle 9.3.1
├── .env.example                     # الگو برای فایل رازها (.env)
├── build.gradle.kts                 # اسکریپت Gradle ریشه
├── settings.gradle.kts              # نام پروژه و مخازن
└── LICENSE                          # GNU AGPL-3.0
```

---

### 🚀 نصب و راه‌اندازی

#### پیش‌نیازها

- **Android Studio** با پشتیبانی از **AGP 9.1.1** و **Gradle 9.3.1**.
- **JDK 17+** (برای اجرای Gradle 9 / AGP 9).
- **Android SDK:** Compile SDK `36`، Target SDK `36`، Min SDK `24`.
- **NDK:** نسخه `30.0.16248370` (در Android SDK نصب شده، دانلود شبکه‌ای نیازی ندارد).

#### کلون و باز کردن

```bash
git clone https://github.com/Mahdi123-py/ani-core.git
cd ani-core
```

1. پوشه ریشه پروژه را در Android Studio باز کنید.
2. synchronization Gradle را با wrapper داخلی انجام دهید (`gradle/wrapper/gradle-wrapper.properties`).
3. فایل `.env` را از `.env.example` کپی کنید (رازها در کنترل نسخه ذخیره نشوند).

#### فایل‌های پیکربندی اختیاری

| فایل | توضیحات |
|------|----------|
| `.env` | رازها (Secrets Gradle Plugin). کپی از `.env.example` با مقادیر خالی. |
| `google-services.json` | Google Services (اختیاری؛ بدون آن با Warning بیلد می‌شود). |
| `debug.keystore` | کلید امضای دیباگ (برای بیلد release، `KEYSTORE_PATH` و متغیرهای مربوطه را تنظیم کنید). |

---

### 🔧 دستورات بیلد

تمام دستورات از ریشه پروژه با Gradle wrapper اجرا می‌شوند.

```bash
# تنظیم متغیرهای محیطی ( SDK )
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk

# ۱) بیلد ۳ APK جداگانه (Debug) — برای هر架构 یک فایل
./gradlew :app:assembleDebug --max-workers=4

# ۲) بیلد Release (نیاز به متغیرهای امضاء)
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
./gradlew :app:assembleRelease

# ۳) تست‌های محلی
./gradlew :app:testDebugUnitTest
```

#### خروجی‌های بیلد

بعد از `./gradlew :app:assembleDebug`، ۳ فایل APK در مسیر زیر ساخته می‌شوند:

| فایل | معماری | مسیر |
|------|--------|------|
| `app-arm64-v8a-debug.apk` | arm64-v8a | `app/build/outputs/apk/debug/` |
| `app-armeabi-v7a-debug.apk` | armeabi-v7a | `app/build/outputs/apk/debug/` |
| `app-x86_64-debug.apk` | x86_64 | `app/build/outputs/apk/debug/` |

> 💡 هر APK فقط کتابخانه‌های native مربوط به همان معماری را دارد، بنابراین حجم کوچک‌تر است (حدود ۱۱۰–۱۴۰ مگابایت به‌جای ۲۹۶ مگابایت APK universale).

#### متغیرهای محیطی برای Release

```bash
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
```

---

### ⚙️ پیکربندی و استفاده

1. **Providerها:** Miruro به صورت پیش‌فرض فعال است. HiAnime را از تنظیمات → منابع و Providerها فعال کنید.
2. **تایید Miruro:** در صورت چالش Cloudflare، پرامپت تایید GeckoView را دنبال کنید تا جلسه حفظ شود.
3. **تونل Aether:** از کنترل فلوتینگ VPN یا تنظیمات شبکه/VPN فعال کنید.
4. **دانلود آفلains:** دکمه دانلود روی قسمت-borne را بزنید و کیفیت و مسیر زیرنویس را انتخاب کنید.
5. **ترجمه زیرنویس:** backend را انتخاب کنید، کلید API را وارد کنید، اتصال را تست کنید و زبان هدف را از ۳۲ زبان انتخاب کنید.
6. **راهنما و پشتیبانی:** راهنمای آفلains و صفحه About در تنظیمات را استفاده کنید.

---

### 🛠️ اشکال‌زدایی و محدودیت‌ها

| مشکل | راه حل |
|------|--------|
| Cloudflare 403 / چالش Miruro | پرامپت تایید GeckoView را انجام داده، سپس کش مرورگر را پاک کنید و دوباره تایید کنید. |
| HiAnime غائب است | HiAnime به صورت پیش‌فرض غیرفعال است؛ از تنظیمات فعال کنید. |
| تونل Aether خراب است | بررسی کنید محط-throughput و پروتکل انتخاب شده؛ Aether سرویسی system-wide نیست. |
| فایل آفلains پاک شده | Download Manager آن را označ می‌کند و خطا نشان می‌دهد. |
| خطا ۴۰۱/۴۰۳/۴۰۴/۴۲۹ ترجمه | کلید API، آدرس endpoint و مدل را بررسی کنید. |
| ۳۲ بیتی (armeabi-v7a) | پشتیبانی می‌شود؛ APK جداگانه برای armeabi-v7a موجود است. |

---

### 📄 مجوز

این پروژه تحت مجوز **GNU AGPL-3.0** منتشر می‌شود. متن کامل مجوز در فایل `LICENSE` در ریشه پروژه قابل دسترس است.

> 📌 توجه: کدهای باینری پیش‌ ساخت شده (`libaether.so` از Aether و `libpsiphon.so` از Psiphon) تحت مجوزهای rispettین خود هستند (AGPL-3.0 و GPL-3.0). لطفاً قبل از استفاده تجاری، موارد مجوز آن‌ها را بررسی کنید.

---

### 🔗 منابع بالام و شناسانлення‌ها

| پروژه | نقش / نسب در Ani-Core | مجوز |
|---------|---------------------------|--------|
| Aether (CluvexStudio) | موتور تونل native embedded (`libaether.so`, نسخه ۲.۵.۰) | GNU AGPL-3.0 |
| Animeko | نسب متاداگا/كتالوگ و الهام معماری | AGPL-3.0 |
| ani-cli | تطبیق Kotlinetz provider (Miruro و HiAnime) | GPL-3.0 |
| Mozilla GeckoView | موتور مرورگر embedded (نسخه ۱۴۳.۰) | MPL-2.0 |
| Psiphon Tunnel Core | تونل ثانویه اختیاری API (`libpsiphon.so`) | GPL-3.0 |

---

### ⚠️ exeni (deniclaimer)

- Ani-Core فایل‌های ویدیویی انیمه، نگاره‌ها، متاداگا یا زیرنویس را میزبانی، ذخیره یا مالکیت ندارد.
- کلیه علامت‌های تجاریerson، APIها، باینری‌هایnative و اجزای اپن‌سورس منابع بالا به نویسندگان و نگهدارندگان مربوطه تعلق دارد.
- کاربران مسئولیت هماهنگی با قوانین Applied، قواعد کپی‌رایت و شرایط سرویس هر provider یا API هوش مصنوعی را دارند.
