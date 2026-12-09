<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/logo-dark.png">
  <img src=".github/assets/logo-light.png" alt="Yomik" width="240">
</picture>

# Yomik

**A reading app for the books you already own — novels and comics, local or on your own server.**

[![Version](https://img.shields.io/badge/version-1.0.0-06599d?style=flat-square)](CHANGELOG.md)
[![License](https://img.shields.io/badge/license-Apache--2.0-0877d2?style=flat-square)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#requirements)

</div>

---

## What Yomik is

Yomik reads **your own files**. It does not host content and it does not ship a content
catalogue. You point it at a folder, at archives, or at a server you already run, and it gives
you a fast, quiet reader for them — with the library management, progress tracking and theming
that make that pleasant to live with.

It is built for two kinds of reading that most readers treat as an afterthought:

* **Novels** — plain `.txt` and `.epub`, with real typography controls.
* **Comics** — local folders and archives, or comics that live on a server.

## Built on Mihon

> **Yomik is a derivative work.** It is based on [Mihon](https://github.com/mihonapp/mihon),
> the open-source manga reader, which itself descends from
> [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi).

To be explicit about what that means:

* The reading engine, the source/extension API, the database layer, the design system and a
  large part of the UI **come from Mihon and are not Yomik's work**. Credit for those belongs
  to the Mihon and Tachiyomi contributors.
* Yomik's own work is the layer on top: a novel reader (`.txt`/`.epub` parsing, chapter
  indexing, typography, TTS), a local comic library with archive support, a server-comics
  client, a reading dashboard with statistics, the current brand identity, and a substantial
  round of performance and stability work on the existing code.
* Yomik does **not** claim to be an independently built reading engine.

See [Relationship to Mihon](#relationship-to-mihon) for the full breakdown, and
[LICENSE](LICENSE) for the retained copyright notices.

## Features

### Novels

* `.txt` and `.epub` from the local library root.
* Automatic chapter detection, table of contents, and per-chapter progress.
* Typography controls: font, size, line height, paragraph spacing, margins, reading theme.
* Built-in text-to-speech.
* Large-file handling via streaming indexing, so a big `.txt` does not have to be fully loaded
  to be readable.

### Comics

* Local folders and archives: `zip`, `cbz`, `rar`, `cbr`, `7z`, `cb7`, `tar`, `cbt`.
* Multi-directory archives are split into one chapter per reading unit.
* Reading modes: paged left-to-right, paged right-to-left, vertical, continuous webtoon.
* Cover handling, categories, filters and sorting.

### Server comics

* Browse and read comics hosted on a server exposing a **YACReader-compatible HTTP API**
  (`/v2`). A NAS, a home server, a PC, or any reachable host works.
* Two address slots — LAN and remote — with automatic fallback and re-probing.
* Cache-first local index: the library opens instantly and syncs in the background.
* Optional access token for servers that require authentication.
* The navigation entry can be hidden without affecting the feature or its saved configuration.

### Library and interface

* One local reading root shared by novels and comics (default `<shared storage>/Yomik`).
* Reading dashboard with session statistics and streaks.
* Categories, filters, sorting, and a searchable settings screen.
* Light, dark and AMOLED themes; Material You dynamic colour on Android 12+.
* Tablet layout with a navigation rail.
* Local and cloud backups.
* Tracking integrations: MangaBaka, MyAnimeList, AniList, Kitsu, MangaUpdates, Shikimori,
  Bangumi, Hikka.

## Screenshots

<div align="center">

| Dashboard (light) | Dashboard (dark) |
|:---:|:---:|
| <img src=".github/assets/screenshots/dashboard-light.webp" width="260"> | <img src=".github/assets/screenshots/dashboard-dark.webp" width="260"> |

<sub>Reading dashboard — same screen in both themes.</sub>

</div>

## Requirements

| | |
| --- | --- |
| Android | 8.0 (API 26) or newer |
| Target SDK | 36 |
| Storage | A writable folder for the local library; all-files access is only needed for the *default* shared folder — a SAF folder works too |

## Installation

Yomik is distributed as an APK; it is not on any app store.

1. Download the APK for your device architecture (`arm64-v8a` covers most phones).
2. Allow installing apps from your file manager / browser when prompted.
3. Install and open.

Builds are signed with a consistent key, so later versions install over earlier ones without
uninstalling.

### Building from source

```bash
./gradlew assembleRelease
```

Output: `app/build/outputs/apk/release/`.

Release builds require a signing configuration. Create `keystore.properties` in the repository
root — it is git-ignored — containing:

```properties
storeFile=your.keystore
storePassword=…
keyAlias=…
keyPassword=…
```

Without it the release build **fails on purpose** rather than silently shipping a debug-signed
APK.

Optional build flags:

| Flag | Effect |
| --- | --- |
| `-Pinclude-telemetry` | Compile in Firebase Analytics / Crashlytics |
| `-Pinclude-dependency-info` | Embed dependency metadata in the APK |

## Getting started

1. Finish the short onboarding (theme, storage, notifications).
2. Keep the default library root, or pick your own folder.
3. Drop files in and rescan:

```
<your reading root>/
├── novel/        # .txt and .epub
│   └── <book>.epub
└── comic/        # folders or archives
    └── <comic>.cbz
```

4. Optional: add a server under **More → Settings → Server** to read comics stored elsewhere.

## Strengths

Based on what is actually implemented and verified in this codebase:

* **Novels are a first-class citizen, not a bolt-on.** TXT and EPUB both get real chapter
  indexing, and the reader has genuine typography controls rather than a single font size
  slider. Most manga-first readers treat prose as a fallback; here it is a primary mode.
* **Two reading domains share one library.** Novels and comics use the same root and the same
  shelf/progress machinery, so there is one place to manage everything.
* **Server reading is cache-first.** The local index means the library opens immediately and
  syncs afterwards, instead of blocking on the network every time.
* **Theming is genuinely complete.** Light, dark, AMOLED and Material You all work, and the
  brand marks follow the theme instead of being baked into a single bitmap.
* **Performance work is real and measured.** Cold-start blocking, database locking and
  list-recomposition costs were found by profiling and fixed; release builds are materially
  faster than debug builds and were measured as such.
* **Archive handling is broader than typical.** Seven archive formats, plus multi-directory
  archives split per reading unit.

## Limitations

Stated plainly, because a reader deserves to know before installing:

* **Server comics require a specific server.** The client speaks the YACReader `/v2` HTTP API.
  If you do not already run a compatible server, this feature is unusable — it is not a generic
  "connect to any share" implementation (no SMB, WebDAV or SFTP).
* **Server connectivity is not fully verified in the real world.** Configuration storage, the
  empty state and the diagnostics UI were tested; a real end-to-end session against a live
  server was **not** exercised in this build. Treat it as beta quality.
* **Not verified on physical devices in this release cycle.** Verification was done on an
  Android 15 emulator. A real-device pass (especially for scrolling smoothness and gestures) is
  still outstanding.
* **No in-app updater.** It was removed deliberately. Updates are manual — download and install
  a new APK.
* **Novel formats are limited to TXT and EPUB.** No MOBI/AZW3, no PDF, no DOCX.
* **Comics have no built-in online source catalogue.** Yomik ships no content source; it reads
  local files and your own server. Extension support inherited from Mihon still exists but is
  not the focus of this fork.
* **`QUERY_ALL_PACKAGES` is still declared** for extension discovery, which is a
  Play-Store-sensitive permission. This matters only if you intend to publish on Play.
* **Cleartext HTTP is permitted** for LAN server access, so an access token travels unencrypted
  on the local network. Do not use this over untrusted networks.
* **Some inherited areas are lightly tested.** SAF tree-URI edge cases, EPUB deletion paths and
  category count refresh in search results are known to be under-verified.
* **Only two languages are actively maintained** (English and Simplified Chinese); other
  locales are inherited from upstream and may lag behind newer strings.

## Relationship to Mihon

| | |
| --- | --- |
| Upstream | [Mihon](https://github.com/mihonapp/mihon) (which descends from [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi)) |
| Relationship | Derivative work — Yomik modifies and extends Mihon |
| Licence | Apache License 2.0, unchanged |
| Copyright | Original notices retained in [LICENSE](LICENSE); see the credits below |

**What comes from upstream:** the source/extension API, the database and repository layer, the
core reader infrastructure, the design system, the tracking integrations, and most of the
browsing/library UI.

**What Yomik adds:** the novel reader and its parsers, the local comic library and archive
support, the server-comics client and its cache, the reading dashboard and statistics, the
brand identity and theme-aware assets, and the performance/stability work recorded in
[CHANGELOG.md](CHANGELOG.md).

Yomik does not remove or reattribute the upstream copyright notices, and it does not claim
upstream work as its own.

## Credits

* **[Mihon](https://github.com/mihonapp/mihon)** — the direct upstream this project is built on.
* **[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi)** — the original project Mihon descends from.
* **[YACReader](https://github.com/YACReader/yacreader)** — the server API that the server-comics
  feature speaks.
* The many third-party libraries listed in the in-app **About → Open source licenses** screen.

## Disclaimer

The developers of this application have no affiliation with any content provider. The
application hosts no content and ships no content catalogue. You are responsible for the
material you choose to read with it.

## License

<pre>
Copyright © 2015 Javier Tomás
Copyright © 2024 Mihon Open Source Project
Copyright © 2026 Yomik contributors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
</pre>
