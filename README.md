<div align="center">

<img src="./desktop/src/main/resources/doppel.png" alt="Doppel logo" width="160" height="160" />

# Doppel

**Personal Manga Reader for Windows & Android with Two-Way Progress, Library & Category Sync**

Built from a fork of [null2264/yokai](https://github.com/null2264/yokai), adding a native Windows Compose Desktop client powered by Suwayomi-Server's AndroidCompat layer and a private Cloudflare Workers + D1 sync backend.

</div>

---

## Features (Version 1)

- **Windows Desktop Client (`Doppel`):**
  - Runs Android manga extensions natively on Windows via `AndroidCompat` + Dex2Jar, with repository management (`index.pb` & JSON), signature trust checks, extension preferences, and JCEF WebView Cloudflare challenge solving.
  - **Long Strip & Single-Page Readers:** Zero-gap continuous vertical scrolling, readable max-width control, sliding bitmap memory window, smooth wheel + keyboard navigation, and fractional in-page scroll persistence (`offset_fraction`) across restarts and window resizes.
  - **Library & Categories:** Full add/remove support, category management, filtering, search, keyboard shortcuts (`Ctrl+1..5` tabs, `Ctrl+F` filter, `F5` refresh, `Esc` back), and Desktop Settings modeled after Yokai Android.
  - **Local-Only Offline Downloads:** Concurrent chapter downloader with Pause/Resume/Cancel, offline reader playback straight from disk, and optional auto-delete after reading (strictly local to Windows, never synced).
- **Android Client (`Doppel`):**
  - Built alongside official Yokai with its own release ID (`com.mendashium.doppel`), custom icon/name, zero upstream updater or Firebase telemetry, Long Strip `offset_fraction` save/restore, and one-tap QR pairing.
- **Two-Way Sync (`server/` + `:sync` KMP module):**
  - Syncs **chapter read/unread status, bookmarks, last page, long-strip in-page fraction, library additions/removals, and categories** between your two devices.
  - Offline queue with retryable batches, deferred application for unknown manga, permanent category IDs (`legacy:<sha256>` pre-sync, random UUIDs post-sync, immutable across renames), atomic SQL conditional upserts, server clock-skew correction, and full conflict logs (`conflict_log`, `library_conflict_log`).
  - *Excluded from v1:* double-page mode, trackers, download syncing, and history sync.

---

## Architecture

```mermaid
flowchart LR
    subgraph PC["Windows Desktop (:desktop)"]
        DUI["Compose Multiplatform UI\n(Library, Long Strip, Settings, Offline Downloads)"]
        DC["DesktopRepository\n(yokai-desktop.db)"]
        AC["AndroidCompat + JCEF\n(Runs Android Extensions)"]
        DUI --> DC
        DUI --> AC
    end

    subgraph Phone["Android App (:app)"]
        AUI["Yokai UI + WebtoonViewer\n(offset_fraction + QR Scanner)"]
        ADB["Upstream Android DB"]
        AUI --> ADB
    end

    subgraph SharedSync["Shared Kotlin Multiplatform (:sync)"]
        SE["SyncEngine + Outbox Queue\n(yokai-sync.db)"]
    end

    subgraph CF["Cloudflare Free Plan (server/)"]
        W["Cloudflare Worker\n(TypeScript HTTPS API + SHA-256 Bearer Auth)"]
        D1[("Cloudflare D1\n(chapter_progress, library_entries,\nsync_categories, conflict_log)")]
        W --> D1
    end

    DC <--> SE
    ADB <--> SE
    SE <-->|"HTTPS JSON (Batch <= 10)"| W
```

---

## Prerequisites

- **JDK 21** (used for both Desktop packaging and Android builds; Android compiles to Java 17 bytecode)
- **Android SDK** (compileSdk 36, minSdk 26, NDK 27.2.12479018)
- **WiX Toolset v3** (`candle.exe` + `light.exe` in `PATH` or `D:\wix`, needed only for building the Windows `.exe` installer)
- **Node.js 20+** and a free **Cloudflare** account (`workers.dev` + D1 free tier)

---

## Setup Guide

### 1. Deploy the Private Sync Server (One Command)

Run inside `server/`:

```powershell
cd server
npm install
npm run setup
```

`npm run setup` ([setup.mjs](./server/scripts/setup.mjs)):
1. Verifies your Cloudflare Wrangler login (`wrangler login` if needed).
2. Creates/reuses the `yokai-sync-db` D1 database and stores your `database_id` inside gitignored `server/wrangler.local.toml` (keeping [server/wrangler.toml](./server/wrangler.toml) clean).
3. Applies [schema.sql](./server/schema.sql) remotely and deploys the Worker.
4. Registers two SHA-256 hashed device keys (`Windows PC` and `Android Phone`), optionally writes `%APPDATA%\Doppel\sync-config.json`, and prints a **pairing QR code** in the terminal.

### 2. Install & Run on Windows

Build the standalone Setup installer (requires WiX Toolset v3) or portable app-image:

```powershell
# Single-file Windows setup installer -> desktop/build/jpackage/Doppel-1.0.0.exe
.\gradlew.bat :desktop:packageExe

# Or portable folder -> desktop/build/jpackage/Doppel/Doppel.exe
.\gradlew.bat :desktop:packageAppImage
```

In **Doppel** on Windows, click **Sync** in the bottom-left rail (if you skipped auto-writing during `npm run setup`) and paste your Worker URL and PC Bearer key.

### 3. Build & Pair Android

Debug and release builds have distinct application IDs (`com.mendashium.doppel.debug` vs `com.mendashium.doppel`), so if migrating from debug to release, create a backup in debug and restore it inside release.

```powershell
# Debug APK
.\gradlew.bat :app:assembleDevDebug

# Signed Release APK (configure keystore/keystore.properties on disk; never commit keystores)
.\gradlew.bat :app:assembleDevRelease
```

On Android, open **More → Settings → Progress & Library Sync → Scan Pairing QR Code** and scan the QR printed by `npm run setup`.

---

## Testing & Verification

```powershell
# Cloudflare Worker conflict & endpoint unit tests (Vitest + node:sqlite)
cd server
npm run typecheck
npm test

# Shared KMP sync engine + Desktop tests
.\gradlew.bat :sync:desktopTest :desktop:test
```

---

## Credits & Licenses

- **[null2264/yokai](https://github.com/null2264/yokai)** — upstream Android codebase (Apache-2.0).
- **[Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server)** — `androidcompat` design & implementation patterns allowing Android extensions to run on JVM Desktop (Apache-2.0 / MPL-2.0 notices preserved in `androidcompat/`).
- **[Keiyoushi Extensions](https://github.com/keiyoushi/extensions)** — repository protobuf index compatibility.
- **[ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded)** — embedded QR pairing scanner (Apache-2.0).
