<div align="center">

<img src="https://raw.githubusercontent.com/Mahdi123-py/ani-core/main/ani-core-banner.png" alt="Ani-Core Banner" width="100%" />

# Ani-Core

**Modern, open-source Android anime streaming, offline downloads, and AI subtitle translation.**

[![Latest Release](https://img.shields.io/github/v/release/Mahdi123-py/ani-core?label=release)](https://github.com/Mahdi123-py/ani-core/releases/latest)
[![Platform](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-3DDC84?logo=android&logoColor=white)](https://github.com/Mahdi123-py/ani-core/releases/latest)
[![License](https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue.svg)](LICENSE)

[Download Latest APK](https://github.com/Mahdi123-py/ani-core/releases/latest) · [Setup Guide](#quick-start) · [Troubleshooting](#troubleshooting) · [Build from Source](#for-developers)

</div>

---

## What is Ani-Core?

**Ani-Core** is an independent Android app built with Kotlin and Jetpack Compose for discovering, streaming, downloading, and organizing anime. It combines rich Home browsing, a release schedule, custom anime lists, a Media3/ExoPlayer video player with full audio/subtitle controls, streaming offline downloads, optional built-in Aether/Psiphon networking, and bring-your-own-key AI subtitle translation.

> **Note:** Ani-Core does not host any video content. It integrates with upstream open-source scraping engines and user-configured APIs.

---

## Highlights

- **Discover & Browse**: Multi-section **Home** feed powered primarily by **Miruro**, **Schedule** release calendar with tracking, **Search** across **Animeko** and **Miruro** (plus optional legacy **HiAnime**), and **My Lists** collections with cover previews.
- **Media3 / ExoPlayer Playback**: Adaptive HLS and direct playback with master-playlist audio track switching (sub/dub/multi-audio), subtitle track selection (`.vtt`, `.srt`, `.ass`/`.ssa`, `.ttml`), real-time vertical subtitle positioning, subtitle delay adjustment, auto-next episode countdown, and resume progress.
- **Offline Downloads**: Pause, resume, cancel, and manage episode downloads with persistent notifications. HLS streams download directly to disk using buffered streaming I/O (including streaming AES-128 decryption) to keep memory usage low.
- **AI Subtitle Translation (BYO Key)**: Translate subtitle tracks into your preferred language using **Google AI Studio (Gemini)**, **NVIDIA NIM**, or any **OpenAI-compatible** endpoint. Completed cues are saved incrementally so retries only request missing or failed cues.
- **Built-in Aether & Psiphon Networking**: Optional in-process **Aether v2.5.0** proxy (native HTTP CONNECT + SOCKS5) and optional **Psiphon** tunnel for API access—no system `VpnService` required.
- **Persistent Browser Verification**: Uses Mozilla **GeckoView** in a persistent non-private runtime to handle Miruro Cloudflare checks and reuse verified sessions across app restarts.
- **Adaptive UI**: Edge-to-edge Material 3 design with dynamic glass styling, bottom navigation bar on phones, and navigation rail on tablets/foldables (`>= 600 dp`).

---

## Download

Grab the latest release (**v1.0.4**) from [GitHub Releases](https://github.com/Mahdi123-py/ani-core/releases/latest):

| APK File | Recommended For |
| --- | --- |
| `app-arm64-v8a-debug.apk` | Most modern Android phones & tablets (recommended) |
| `app-armeabi-v7a-debug.apk` | Older 32-bit ARM Android devices |
| `app-x86_64-debug.apk` | x86_64 emulators & ChromeOS devices |
| `app-universal-debug.apk` | All ABIs in one APK (larger download size) |

> **Not sure which to pick?** Try `app-arm64-v8a-debug.apk` first. If your device reports an incompatible architecture, install `app-universal-debug.apk`.

### System Requirements
- **Android 7.0 (API 24)** or newer (targeting API 36)
- Internet connection for streaming, browsing, and AI translation
- Notification permission (optional, Android 13+) for download progress updates

---

## Quick Start

1. **Install the APK**: Download the matching APK from [Releases](https://github.com/Mahdi123-py/ani-core/releases/latest), allow installing from your browser/file manager if prompted, and open **AniCore**.
2. **Complete Onboarding**: Step through the quick setup tour (you can replay it anytime from **Settings**).
3. **Verify Miruro (if prompted)**: If Miruro presents a Cloudflare challenge, tap the floating verification badge in the **bottom-right corner** to complete verification inside the built-in browser. Your session is persisted automatically.
4. **Pick a Title & Watch**: Browse **Home**, check **Schedule**, open **My Lists**, or **Search** across Animeko and Miruro.
5. **Optional — Enable Aether / Psiphon**: Open **Settings** or use the VPN quick-access indicator to toggle the built-in tunnel if your network blocks providers.
6. **Optional — Configure AI Translation**: In **Settings → AI & Translation**, add your own API key for Google AI Studio, NVIDIA NIM, or any OpenAI-compatible server, pick a model ID, and run **Test Connection**.

---

## Feature Guide

### Navigation
- **Home**: Curated Miruro categories, latest episodes, continue watching, and discovery sections.
- **Schedule**: Release calendar for tracking airing anime and upcoming episodes.
- **My Lists**: Manage your default **Favorites** list and create, rename, or delete custom collections with cover previews.
- **Search**: Search Animeko metadata and Miruro streams (plus optional legacy **HiAnime** toggled in Settings).
- **Downloads & Settings**: Accessible from the top app bar icons for quick access without crowding bottom navigation.

### Video Player & Subtitles
- Preserves the HLS master playlist whenever separate audio or subtitle tracks are advertised, allowing in-place audio switching without tearing down playback.
- Supports WebVTT (`.vtt`), SubRip (`.srt`), SSA/ASS (`.ass`/`.ssa`), and TTML (`.ttml`/`.xml`/`.dfxp`), including query-string URLs.
- Adjust subtitle vertical height and timing delay directly from the player or Settings.
- Re-runs host-aware header sanitization per CDN request so cookies and auth headers are never leaked to third-party media hosts.

### AI Subtitle Translation
- Bring your own key for:
  - **Google AI Studio** (`https://generativelanguage.googleapis.com/v1beta`)
  - **NVIDIA NIM** (`https://integrate.api.nvidia.com/v1`)
  - **OpenAI-Compatible** endpoints (any valid `http://` or `https://` base URL)
- Handles temporary HTTP `5xx` / `503` / `408` and incomplete-chunk responses with bounded exponential backoff, jitter, and `Retry-After` support (capped at 30 seconds).
- Retries **only** missing or failed cues while saving completed cues incrementally.
- Permanent errors (`400`, `401`, `403`, `404`, `422`, `429` quota) stop immediately without switching providers silently.

### Networking (Aether & Psiphon)
- **Aether v2.5.0** runs locally as a native binary (`libaether.so`) inside the app process—no system VPN dialog required.
- Uses Aether's native **HTTP CONNECT** proxy for OkHttp traffic when ready (with automatic **SOCKS5** fallback on `127.0.0.1:1819`).
- Optional **Psiphon** tunnel (`libpsiphon.so`) supports API routing (`127.0.0.1:1821`).
- Enforces staged readiness checks and never silently falls back to direct connections while Aether is enabled.

### Offline Downloads
- Direct and HLS downloads write incrementally to disk using 64 KB buffered streaming.
- AES-128 HLS segments decrypt via streaming `CipherInputStream` to avoid loading full segments into RAM.
- Temporary `.segs` folders are deleted immediately after appending and cleaned up on pause, cancel, error, or completion.
- Subtitle downloads are size-capped at 16 MB for safety.

---

## Troubleshooting

| Issue | What to Try |
| --- | --- |
| **Miruro asks for verification** | Tap the verification badge in the bottom-right corner and finish the browser check. Valid sessions are reused across restarts. |
| **Miruro streams or subtitles return 403/404** | Re-run browser verification to refresh cookies, then retry playback. |
| **Audio or subtitle switch doesn't apply** | Make sure you're on the latest release. Restarting the episode re-resolves the master playlist with full track metadata. |
| **Aether connects but providers fail** | Toggle Aether off and back on to reset the local proxy lifecycle. Check the Aether logs in Settings for proxy readiness status (`HTTP+SOCKS5` vs `SOCKS5`). |
| **AI translation stops with HTTP 429 or 401/403** | HTTP `401`/`403` means an invalid API key or missing model access. HTTP `429` indicates quota/rate exhaustion. Completed cues remain saved for resuming later. |
| **AI translation sees HTTP 503** | Temporary server overload—Ani-Core automatically retries failed/missing cues with backoff and `Retry-After` guidance. |

---

## Screenshots

<div align="center">
<img src="app/src/main/res/drawable/ic_anicore_logo.png" alt="Ani-Core App Icon" width="120" />
</div>

---

## For Developers

### Project Identity & Versions
- **App Name**: `AniCore`
- **Namespace**: `com.example`
- **Application ID**: `com.aistudio.anicore.uepbnw`
- **SDK**: `minSdk 24` · `targetSdk 36` · `compileSdk 36.1`
- **ABIs**: `arm64-v8a`, `armeabi-v7a`, `x86_64`
- **Toolchain**: Gradle `9.3.1` · AGP `9.1.1` · Kotlin `2.2.10` · NDK `30.0.16248370`
- **Key Libraries**: Jetpack Compose (Material 3), Media3/ExoPlayer `1.5.1`, Mozilla GeckoView `143.0`, OkHttp, Coil, Haze

### Architecture Overview
```text
app/src/main/java/com/example/
├── data/
│   ├── anicli/          # Miruro & optional HiAnime providers, GeckoView session manager, HLS downloader
│   ├── lists/           # AnimeListManager (local JSON-backed user collections)
│   ├── models/          # AnimeItem, EpisodeItem, PlaybackStream, SubtitleTrack, etc.
│   └── repository/      # AnimeRepository coordinating discovery, details, progress & history
├── download/            # DownloadManager, storage helpers, foreground notifications
├── network/             # AniCoreNetworkManager, AetherNativeBridge, AetherConfigMapper
├── translation/         # TranslationEngine, chunker, parser, partial/final caches & AI providers
└── ui/
    ├── components/      # Media3PlayerView, AnimekoNavigationBar/Rail, dialogs & floating indicators
    ├── onboarding/      # First-run onboarding & optional HiAnime migration prompt
    ├── screens/         # Home, Schedule, My Lists, Search, Detail & Settings
    └── theme/           # Material 3 theming, glass palette & motion specs
```

### Build & Test Commands
```bash
# Build debug APKs
./gradlew :app:assembleDebug

# Run local JVM unit tests
./gradlew :app:testDebugUnitTest
```

> **Note:** Instrumented Android tests (`androidTest/`) are not required for core logic verification; unit tests run directly on the JVM.

---

## Upstream Credits & Licenses

Ani-Core is licensed under the **GNU AGPL-3.0**. Full credit goes to the upstream open-source projects that make it possible:

- **[Aether](https://github.com/CluvexStudio/Aether)** by CluvexStudio (`libaether.so` v2.5.0) — GNU AGPL-3.0
- **Animeko** — scraping architecture adapted under GNU AGPL-3.0
- **ani-cli** — native Kotlin Miruro (v5.2) and optional legacy HiAnime (v5.1.8) engines adapted under GPL-3.0
- **Mozilla GeckoView** (`v143.0`) — MPL-2.0
- **Psiphon Tunnel Core** (`libpsiphon.so`) — GPL-3.0

All upstream trademarks and copyrights belong to their respective owners.
