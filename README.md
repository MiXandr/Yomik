<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/logo-dark.png">
  <img src=".github/assets/logo-light.png" alt="Yomik" width="240">
</picture>

# Yomik

**An Android reader for your own novels and comics — local files or your own server.**

[![Version](https://img.shields.io/badge/version-1.0.0-06599d?style=flat-square)](CHANGELOG.md)
[![License](https://img.shields.io/badge/license-Apache--2.0-0877d2?style=flat-square)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#requirements)

</div>

---

## About

Yomik is a reading app for content you already own. It hosts nothing and ships no catalogue:
you point it at a folder, at archives, or at a server you run yourself, and it provides a
focused reader with one shared library, reading progress and full theming.

Novels and comics share that library:

* **Novels** — `.txt` and `.epub`, with chapter detection, typography controls and in-book search.
* **Comics** — local folders and archives, or comics stored on your own server.

Both use the same library root, dashboard and backup, so a mixed collection stays in one place
instead of being split across two apps.

> **Yomik is a derivative work based on [Mihon](https://github.com/mihonapp/mihon)**, the
> open-source manga reader, which descends from
> [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi). It is not an independently built
> reading engine. See [Relationship to Mihon](#relationship-to-mihon) for the full breakdown.

## Screenshots

<div align="center">

| Dashboard — light | Dashboard — dark |
|:---:|:---:|
| <img src=".github/assets/screenshots/dashboard-light.webp" alt="Reading dashboard in the light theme" width="260"> | <img src=".github/assets/screenshots/dashboard-dark.webp" alt="Reading dashboard in the dark theme" width="260"> |

<sub>The reading dashboard in both themes.</sub>

</div>

## Features

### Novels

* `.txt` and `.epub` from the local library root.
* Automatic chapter detection for TXT; EPUB tables of contents with NAV → NCX → spine fallback.
* Per-chapter progress, table of contents and percentage jump.
* Encoding detection for UTF-8, UTF-16, GB18030/GBK and Big5, with a per-book override.
* Streaming index for large TXT files, so a big book is not loaded whole.
* Typography controls: font, size, line height, paragraph spacing, margins, first-line indent,
  letter spacing, alignment and reading themes.
* In-book full-text search with hit positioning.
* Optional auto page turn and auto scroll, including across chapters.

### Comics

* Local folders and archives: `zip`, `cbz`, `rar`, `cbr`, `7z`, `cb7`, `tar`, `cbt`.
* Archives containing multiple reading units are split into one chapter per unit.
* `ComicInfo.xml` metadata is read when present — series, writer, description, genres and
  credits — so local comics arrive with real titles instead of file names.
* Reading modes: paged left-to-right, paged right-to-left, vertical, and continuous webtoon.
* The comic folder is scanned into the library automatically; no manual import per book.

### Server reading

* Browse and read comics from a server exposing a **YACReader-compatible HTTP API** (`/v2`) —
  a NAS, home server, PC or any reachable host.
* Separate LAN and remote addresses with automatic fallback and re-probing.
* Cache-first local index: previously seen libraries open from the local cache and sync in the
  background.
* Optional access token for servers that require authentication.
* The navigation entry can be hidden without affecting the feature or its saved configuration.

### Library

* One reading root shared by novels and comics (default `<shared storage>/Yomik`).
* Categories, filters, sorting and library search.
* Reading dashboard with time read, chapters read, current and longest streak, and a 7-day trend.
* Local backups, restorable on another device.
* Optional tracking: MangaBaka, MyAnimeList, AniList, Kitsu, MangaUpdates, Shikimori, Bangumi
  and Hikka.

### Appearance

* Light, dark and pure-black dark themes.
* Material You dynamic colour on Android 12+.
* Additional built-in colour themes (Catppuccin, Nord, Tokyo Night and others).
* Tablet layout with a navigation rail.

## Hidden space

Yomik has two hidden categories — one on the local-manga shelf and one on the novel shelf. To
open one, tap that shelf's title six times in a row. While it is open, its books appear only
there; they are filtered out of the ordinary library, dashboard, history, statistics, search
results and update notifications. Switching tabs or sending the app to the background locks the
space again.

This is an in-app visibility feature, not an encrypted vault. Hidden files are not encrypted or
moved: they stay in the library folder and can be read by anything with access to that folder.
There is no password. Hidden membership for novels is included in backups; for comics it is not
yet included, so a restore can put hidden comics back on the normal shelf.

## Requirements

| | |
| --- | --- |
| Android | 8.0 (API 26) or newer |
| Storage | A writable folder for the library. All-files access is only needed for the default shared folder — a folder picked through the system file picker works too. |

## Installation

Yomik is distributed as an APK; it is not available on any app store.

1. Download the APK for your device (`arm64-v8a` covers most phones).
2. Allow installs from your browser or file manager when prompted.
3. Install and open.

Builds are signed with a consistent key, so newer versions install over older ones without
uninstalling.

### First run

1. Complete the short setup: theme, storage location, notifications.
2. Keep the default library root or pick your own folder.
3. Add files and rescan:

```
<reading root>/
├── novel/        # .txt and .epub
│   └── <book>.epub
└── comic/        # folders or archives
    └── <comic>.cbz
```

To read comics from a server, add it under **More → Settings → Server**.

## Limitations

Worth knowing before installing:

* **Server reading needs a compatible server.** The client implements the YACReader `/v2` HTTP
  API. Without such a server the feature is unusable; there is no SMB, WebDAV or SFTP support.
* **Server reading is beta.** Configuration, diagnostics and recovery paths are implemented,
  but a full session against a live server was not verified for this release.
* **LAN server access uses cleartext HTTP**, so an access token is not encrypted on the local
  network. Avoid untrusted networks.
* **No in-app updater.** Updates are manual: download and install a new APK.
* **Local formats only.** Novels are limited to `.txt` and `.epub` — MOBI, AZW3, PDF, FB2 and
  DOCX are not supported. Yomik ships no catalogue, bundled sources or built-in extensions.
* **Verified on an emulator only.** Release 1.0.0 was tested on Android 15 in an emulator; a
  physical-device pass is still pending, and no phone performance figures are claimed.
* **Comic hidden-space membership is not yet included in backup/restore**, so hidden comics can
  reappear on the normal shelf after a restore.
* **Upgrading from an internal pre-1.0 build:** back up first. Some older database migrations
  are not idempotent and can fail, which may require clearing app data.

## Building from source

```bash
./gradlew assembleRelease
```

Output is written to `app/build/outputs/apk/release/`.

Release builds require a signing configuration. Create `keystore.properties` in the repository
root — it is git-ignored — with:

```properties
storeFile=your.keystore
storePassword=…
keyAlias=…
keyPassword=…
```

Without it the release build fails by design, rather than silently producing a debug-signed APK.

Optional build flags:

| Flag | Effect |
| --- | --- |
| `-Pinclude-telemetry` | Compile in Firebase Analytics / Crashlytics |
| `-Pinclude-dependency-info` | Embed dependency metadata in the APK |

## Relationship to Mihon

| | |
| --- | --- |
| Upstream | [Mihon](https://github.com/mihonapp/mihon), which descends from [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi) |
| Base | Mihon v0.21.3 |
| Relationship | Derivative work — Yomik modifies and extends Mihon |
| License | Apache License 2.0, unchanged |
| Copyright | © 2015 Javier Tomás; © 2024 Mihon Open Source Project; © 2026 Yomik contributors |

**From upstream:** the source and extension API, the database and repository layer, the core
reader infrastructure, local archive reading (including `ComicInfo.xml`), the reading modes, the
design system and colour themes, the library and browsing UI, the tracking integrations, and the
backup format.

**Added or changed by Yomik:** the novel reader and its parsers, the unified library root and
progress model for novels and comics, automatic local scanning, the hidden space, the YACReader
server client and its cache, the reading dashboard and statistics, the brand identity, and
packaging changes such as the `app.yomik` application id, the `Yomik` library folder and the
removal of the in-app updater. Network-facing scope is narrower than upstream: the Browse entry
is gone from the main navigation and extensions are managed from **More → Extensions**.

Yomik does not claim upstream work as its own. Mihon and Tachiyomi are credited above, and the
upstream licence text in [LICENSE](LICENSE) is unchanged.

## Credits

* **[Mihon](https://github.com/mihonapp/mihon)** — the direct upstream this project is built on.
* **[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi)** — the original project Mihon descends from.
* **[YACReader](https://github.com/YACReader/yacreader)** — the server API used by server reading.
* Third-party libraries are listed in the in-app **About → Open source licenses** screen.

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
