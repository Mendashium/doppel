# Third-Party Notices for `androidcompat`

This module adapts `AndroidCompat` from **Suwayomi-Server** (`https://github.com/Suwayomi/Suwayomi-Server`), which combines:

1. **Mozilla Public License Version 2.0 (MPL 2.0)** — Contributions by the Suwayomi project (see [`LICENSE`](LICENSE) and MPL 2.0 file headers).
2. **Apache License, Version 2.0** — Original `AndroidCompat` / TachiWeb components (copyright 2016 Andy Bao / `xyz.nulldev`) and Android Open Source Project (`AOSP`) stub/compatibility classes (see Apache 2.0 file headers in individual source files, full text at <https://www.apache.org/licenses/LICENSE-2.0>).

Modifications for `yokai-win`:
- Replaced `typesafe-config` / `config4k` configuration with a lightweight `CompatConfig` object (`xyz.nulldev.androidcompat.config`).
- Removed JCEF (`Kcef*` / `Cef*` / `org.chromium.*`) WebView implementation for Stage 1 extension-loading tests; removed unused Jackson `@JsonIgnore` annotations from `androidx.preference.*` stubs.
