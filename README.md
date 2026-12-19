<div align="center">

<a href="https://github.com/Mendashium/doppel">
    <img src="./desktop/src/main/resources/doppel.png" alt="Doppel logo" width="200" height="200" />
</a>

# Doppel

</div>

<div align="center">

A personal cross-platform manga reader for Windows & Android with optional two-way sync

[![Release](https://img.shields.io/github/v/release/Mendashium/doppel?maxAge=3600&label=Release&labelColor=06599d&color=043b69&filter=v*)](https://github.com/Mendashium/doppel/releases)
[![Windows](https://img.shields.io/badge/Windows-10%2F11%20(64--bit)-0078D6?labelColor=27303D&logo=windows&logoColor=white)](https://github.com/Mendashium/doppel/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?labelColor=27303D&logo=android&logoColor=white)](https://github.com/Mendashium/doppel/releases/latest)
[![License: Apache-2.0](https://img.shields.io/github/license/Mendashium/doppel?labelColor=27303D&color=0877d2)](/LICENSE)

## Download

[![Latest Release](https://img.shields.io/github/v/release/Mendashium/doppel?maxAge=3600&label=Latest&labelColor=06599d&color=043b69&filter=v*)](https://github.com/Mendashium/doppel/releases/latest)

| Platform | Download | Notes |
| --- | --- | --- |
| **Windows Installer** | [**Doppel-1.0.0-windows-setup.exe**](https://github.com/Mendashium/doppel/releases/latest/download/Doppel-1.0.0-windows-setup.exe) | Recommended one-click installer (Start Menu & Desktop shortcuts, no Java or tools required) |
| **Windows Portable** | [**Doppel-1.0.0-windows-portable.zip**](https://github.com/Mendashium/doppel/releases/latest/download/Doppel-1.0.0-windows-portable.zip) | Extract and run `Doppel.exe` directly with no installation |
| **Android (ARM64)** | [**Doppel-1.0.0-android-arm64-v8a.apk**](https://github.com/Mendashium/doppel/releases/latest/download/Doppel-1.0.0-android-arm64-v8a.apk) | Smaller APK for modern 64-bit Android phones |
| **Android (Universal)** | [**Doppel-1.0.0-android-universal.apk**](https://github.com/Mendashium/doppel/releases/latest/download/Doppel-1.0.0-android-universal.apk) | Works on all Android 8.0+ devices |

*Requires Windows 10/11 (64-bit) or Android 8.0 or higher. No extra tools, Java, or SDKs needed.*

</div>

## About Fork

**Doppel** is built from a fork of [null2264/yokai](https://github.com/null2264/yokai) for personal use across Windows and Android. It keeps Yokai's Android experience alongside a native Windows desktop app powered by Suwayomi-Server's `AndroidCompat` layer, plus an optional self-hosted Cloudflare Workers + D1 backend so your reading progress, library, and categories stay in sync between PC and phone.

## Features

<div align="left">

<details open="">
    <summary><h3>From Doppel</h3></summary>

* **Native Windows Desktop Client:** Built with Compose Multiplatform Desktop and packaged with a bundled runtime—run Android manga extensions directly on Windows with repository management (`index.pb` & JSON), signature verification, extension preferences, and an embedded Chromium (JCEF) Cloudflare challenge solver.
* **Long Strip & Single-Page Desktop Readers:** Zero-gap continuous vertical scrolling, readable max-width control, sliding bitmap memory window, smooth wheel and keyboard navigation, and fractional scroll position saving (`offset_fraction`) across restarts and window resizes.
* **Local-Only Offline Downloads (Windows):** Concurrent chapter downloader with Pause/Resume/Cancel, offline reading straight from disk, and optional auto-delete after reading (strictly local to Windows and never synced).
* **Desktop Library, Categories & Keyboard Shortcuts:** Manage library entries, categories, filters, search, and full Settings (`Ctrl+1..5` tabs, `Ctrl+F` filter, `F5` refresh, `Esc` back).
* **Optional Cross-Device Two-Way Sync:** Sync chapter read/unread state, bookmarks, page number, long-strip scroll fraction, library additions/removals, and categories between Windows and Android via your own private Cloudflare Worker + D1 database, with offline queuing and one-tap QR pairing (`More → Settings → Progress & Library Sync → Scan Pairing QR Code`).
* **Privacy-Focused Android Build:** Distinct package ID (`com.mendashium.doppel`) so it installs cleanly alongside official Yokai, with upstream auto-updater and Firebase telemetry disabled.

</details>

<details open="">
    <summary><h3>From Yōkai & upstream (Tachiyomi/Mihon/J2K)</h3></summary>

* NSFW/SFW library filter, ComicInfo.xml local source support, and Yokai UI theme.
* Local reading of downloaded content with configurable readers and reading directions.
* Categories, dynamic sorting/filtering, recents, and stats.
* Tracker support: [MyAnimeList](https://myanimelist.net/), [AniList](https://anilist.co/), [Kitsu](https://kitsu.app/explore/anime), [MangaUpdates](https://www.mangaupdates.com/), [Shikimori](https://shikimori.one), and [Bangumi](https://bgm.tv/).
* Local backups and restores.

</details>

<details>
    <summary><h3>Optional: Self-Hosted Cross-Device Sync</h3></summary>

Doppel works completely offline/standalone without setting up any server. If you also want two-way sync between your Windows PC and Android phone using Cloudflare's free plan:

1. From the [server](./server) directory, run:
   ```powershell
   cd server
   npm install
   npm run setup
   ```
   [setup.mjs](./server/scripts/setup.mjs) guides you through Wrangler login, provisions D1, deploys the Worker, configures Windows, and prints a pairing QR code in your terminal.
2. On Android, go to **More → Settings → Progress & Library Sync → Scan Pairing QR Code**.
3. On Windows, open **Sync** in the bottom-left rail if you skipped auto-configuration.

</details>

<details>
    <summary><h3>Building from Source (Developers Only)</h3></summary>

End users do not need any of these tools—download the prebuilt installers above instead.

* **Prerequisites:** JDK 21, Android SDK (`compileSdk 36`, `minSdk 26`, NDK `27.2.12479018`), WiX Toolset v3 (`candle.exe` / `light.exe` in `PATH` or `D:\wix`), and Node.js 20+.
* **Windows Installer & Portable Zip:**
  ```powershell
  .\gradlew.bat :desktop:packageExe :desktop:packagePortableZip
  ```
* **Android APK:**
  ```powershell
  .\gradlew.bat :app:assembleDevRelease
  ```
* **Tests:**
  ```powershell
  cd server
  npm run typecheck
  npm test
  cd ..
  .\gradlew.bat :sync:desktopTest :desktop:test
  ```

</details>

</div>

### Credits

* **[null2264/yokai](https://github.com/null2264/yokai)** — upstream Android codebase (Apache-2.0).
* **[Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server)** — `androidcompat` design & implementation patterns allowing Android extensions to run on JVM Desktop (Apache-2.0 / MPL-2.0 notices preserved in `androidcompat/`).
* **[Keiyoushi Extensions](https://github.com/keiyoushi/extensions)** — repository protobuf index compatibility.
* **[ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded)** — embedded QR pairing scanner (Apache-2.0).

### Disclaimer

The developer(s) of this application do not have any affiliation with the content providers available, and this application hosts zero content.

### License

```
Copyright © 2015 Javier Tomás
Copyright © 2024 null2264
Copyright © 2026 Mendashium

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
