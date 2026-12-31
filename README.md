<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/logo-dark.png">
  <img src=".github/assets/logo-light.png" width="104" alt="Yomik">
</picture>

# Yomik · 页屿

**A reader for the novels and comics you already own.**

Local folders, local archives, or a server you run yourself — one library, no catalogue.<br>
Android 8.0+ · Apache-2.0 · based on Mihon v0.21.3

<p>
  <img src=".github/assets/screenshots/reading-center-light.webp" width="256" alt="Yomik's reading center in the light theme">
  <img src=".github/assets/screenshots/reading-center-dark.webp" width="256" alt="Yomik's reading center in the dark theme">
</p>

</div>

## What it is

Yomik opens files you already have. Point it at a folder, at archives, or at a server you run
yourself, and it gives you one library and a reader built for long sessions.

Novels and comics share that library — the same root folder, the same dashboard, the same
backup — so a mixed collection does not need two apps.

Yomik is a derivative of Mihon, not a new reading engine. See
[Yomik and Mihon](#yomik-and-mihon).

## Features

**Novels** — `.txt` and `.epub`, chapter detection for TXT, EPUB tables of contents with
NAV → NCX → spine fallback, typography controls, in-book full-text search, percentage jump,
optional auto page turn and auto scroll. Encoding detection for UTF-8, UTF-16, GB18030/GBK and
Big5 with a per-book override, and a streaming index so a large book is never loaded whole.
Reading aids include single/double/dashed/wavy underlines that follow the current text colour,
have per-character visual gaps and clear double-line spacing, and update in place without
relaying out the chapter; an explicit **Original / Simplified / Traditional** display-script
choice; and tone-marked pinyin with contextual polyphone readings. Pinyin is drawn as a separate
annotation layer above the glyphs: the body font, size, weight, letter spacing, first-line
indent, alignment and first-line baseline are unchanged, and only annotation bands between body
lines reserve vertical room. These affect only the reading display and never edit the source
file. The script choice is word-aware (official OpenCC ST/TS phrase and character tables,
bundled with their Apache-2.0 licence), length-preserving, and retains the reading anchor when
switching. On phones the bottom navigation keeps **Comics on the left, Dashboard in the centre
and Novels on the right**.

**Comics** — local folders and archives (`zip`, `cbz`, `rar`, `cbr`, `7z`, `cb7`, `tar`, `cbt`),
one chapter per reading unit inside multi-unit archives, `ComicInfo.xml` metadata when present,
and paged left-to-right, right-to-left, vertical or continuous webtoon.

**One library** — a single reading root for both kinds of content (`<shared storage>/Yomik` by
default), automatic scanning of the comic folder, categories, filters, sorting and library
search.

**Reading center** — time read, chapters read, current and longest streak, a 7-day trend, and a
comic/novel split, all from your own reading history.

**Your own server** — comics from a server exposing the **YACReader `/v2`** HTTP API: separate
LAN and remote addresses with automatic fallback, a cache-first index, an optional access token,
and a navigation entry that is **off by default on fresh installs** (existing installs keep
their saved choice, or the previous visible default when it was never saved). Enable it in
**Reading center → Settings → Server**.

**One unified settings home** — the gear button in Reading center opens the new dark, rounded-
card settings home directly. The old More/legacy first-level directory is gone, and the home
lists concrete categories directly without broad section headings. **Reading appearance** and
**Local library** use the same card layout as the home; App language is no longer a setting
(the app follows the system language), while every other appearance and library preference is
kept. Categories live in **Settings → Local library → Edit categories**, and Data and storage /
About are cards on the new home. Back returns category → settings home → Reading center.
Page transitions use only the current outgoing/incoming screen (material shared-axis); the old
cross-page cover shared-element animation was removed because the home pager keeps several
tabs composed and the same cover could match more than one source.

**Appearance and data** — light, dark and pure-black themes, Material You colour on Android 12+,
built-in palettes, a tablet layout with a navigation rail, local backups restorable on another
device, and optional tracking (MangaBaka, MyAnimeList, AniList, Kitsu, MangaUpdates, Shikimori,
Bangumi, Hikka).

**Floating navigation** — the bottom bar has an opaque surface so dashboard cards never bleed
through as rectangular blocks, and its items have no large bounded ripple; the moving highlight
slab and icon emphasis remain. Taps, content swipes and bar dragging still drive the same
continuous Pager offset.

## Hidden space

Two hidden categories, one per shelf: tap that shelf's title six times in a row to open it.
While open, its books appear only there — filtered out of the library, dashboard, history,
statistics, search results and update notifications. Switching tabs or backgrounding the app
locks it again.

This is in-app visibility, not an encrypted vault. Hidden files are neither encrypted nor moved,
and there is no password. Hidden membership is included in backups for both shelves.

## Install

Yomik is distributed as an APK. It is not on any app store.

1. Download the APK for your device (`arm64-v8a` covers most phones).
2. Allow installs from your browser or file manager when prompted.
3. Install and open.

Release APKs are signed with the Yomik release key, so a newer version installs over an older
one. **About → Version** only shows the installed build (and copies debug information when
tapped); the app has no built-in update checker. To update, download a newer APK from
[GitHub Releases](https://github.com/MiXandr/Yomik/releases) yourself.

### First run

1. Complete the short setup: theme, library folder, notifications.
2. Keep the default library root or pick your own folder.
3. Add files, then rescan:

```
<reading root>/
├── novel/        # .txt and .epub
│   └── <book>.epub
└── comic/        # folders or archives
    └── <comic>.cbz
```

Server reading is configured under **Reading center → Settings (gear) → Server**. Fresh installs
hide the server entry until you turn on **Show server manga in navigation** there.

## Limitations

Worth knowing before installing:

- **Server reading needs a compatible server.** Yomik implements the YACReader `/v2` HTTP API
  and nothing else — no SMB, WebDAV or SFTP.
- **Server reading is beta.** Configuration, diagnostics and recovery exist, but a full session
  against a live server has not been verified for this release.
- **LAN server access uses cleartext HTTP** by default, so an access token is not encrypted on
  the local network. Avoid untrusted networks.
- **Novels are `.txt` and `.epub` only.** MOBI, AZW3, PDF, FB2 and DOCX are not supported, and
  Yomik ships no catalogue, bundled sources or built-in extensions.
- **Verified on an emulator.** The current release was checked on Android 15 in an emulator; a
  full physical-device pass is still pending, and no phone performance figures are claimed.
- **Coming from an internal pre-1.0 build?** Back up first: some older database migrations are
  not idempotent and a failed migration may require clearing app data.

## Build from source

```bash
./gradlew assembleRelease
```

Output goes to `app/build/outputs/apk/release/`. Release builds need signing with the existing
Yomik release key. Either provide `ANDROID_RELEASE_KEYSTORE_BASE64`,
`ANDROID_RELEASE_STORE_PASSWORD`, `ANDROID_RELEASE_KEY_ALIAS` and
`ANDROID_RELEASE_KEY_PASSWORD` (or `ANDROID_RELEASE_KEYSTORE_PATH` instead of the base64) as
environment variables, or create `keystore.properties` in the repository root (git-ignored) with
`storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without a key the release build fails
on purpose rather than silently producing a debug-signed APK. Never create a new release key for
an existing install: updates must be signed with the same key.

For CI or a quick check without a key, build the debug variant instead:

```bash
./gradlew assembleDebug
```

See the [help guide](./meta/HELP.md) for storage, local files, tracking and updates.

| Flag | Effect |
| --- | --- |
| `-Pinclude-telemetry` | Compile in Firebase Analytics / Crashlytics |
| `-Pinclude-dependency-info` | Embed dependency metadata in the APK |

## Yomik and Mihon

Yomik is **not** an independently built reading engine. It is a derivative work based on
[Mihon](https://github.com/mihonapp/mihon) v0.21.3, which descends from
[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi).

The core reader, the source/extension API, the database and repository layer, the archive
readers, the design system and the library UI come from upstream. Yomik's own work is the novel
reader, the unified local library and progress model, automatic local scanning, the hidden
space, the server client, the reading center, and the branding. Network-facing scope is
narrower than upstream: there is no Browse entry in the main navigation, and extensions are
managed from **More → Extensions**.

| | |
| --- | --- |
| Upstream | [Mihon](https://github.com/mihonapp/mihon), based on [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi) |
| Base | Mihon v0.21.3 |
| Relationship | Derivative work — Yomik modifies and extends Mihon |
| License | Apache License 2.0, unchanged |
| Copyright | © 2015 Javier Tomás; © 2024 Mihon Open Source Project; © 2026 Yomik contributors |

Upstream work is credited here and in the [LICENSE file](./meta/LICENSE); it is not presented as Yomik's.

## Credits

- **[Mihon](https://github.com/mihonapp/mihon)** — the upstream this project is built on.
- **[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi)** — the project Mihon descends from.
- **[YACReader](https://github.com/YACReader/yacreader)** — the server API used by server reading.
- Third-party libraries are listed in-app under **About → Open source licenses**.

## Disclaimer

Yomik is not affiliated with any content provider, hosts no content and ships no catalogue. You
are responsible for the material you choose to read with it.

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
