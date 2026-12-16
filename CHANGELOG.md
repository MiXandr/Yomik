# Changelog

**Yomik — based on Mihon v0.21.3**

Yomik is a derivative of [Mihon](https://github.com/mihonapp/mihon), which descends from
[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi). This file records changes made in Yomik
itself: user-visible features, behaviour changes and notable fixes.

It deliberately does not mirror the upstream changelog. Routine maintenance inherited from Mihon
is not repeated here, and upstream features are not presented as Yomik's own work. For the
upstream history see the
[Mihon changelog](https://github.com/mihonapp/mihon/blob/main/CHANGELOG.md).

## Version history

Development builds made before the first public release carried Mihon's version numbering
(`0.21.3.x`). During the December 2026 brand rework the tree briefly used a `1.0.0` label, but no
`1.0.0` build was ever published and no `v1.0.0` tag exists. The public history starts at `0.0.1`.

| Version | Date | Notes |
| --- | --- | --- |
| [0.0.1] | 2026-12-12 | First public release |
| [0.0.2] | 2026-12-15 | Reading interaction and usability |

## [Unreleased]

## [0.0.2] - 2026-12-15

### Added

- Text selection and copy in the novel reader: long-press to select, drag the selection handles
  to adjust the range, and copy the selection.
- Optional auto-hide for the novel reader toolbar, which can be turned off in the reading
  settings.

### Changed

- The "Continue reading" entry on the dashboard now opens the corresponding reading screen
  directly instead of an intermediate list.
- The reading centre no longer shows unrelated entries.
- The extensions entry was removed from **More**.

### Fixed

- Fixed text at the top and bottom edges of the screen appearing suddenly or being clipped while
  scrolling a novel.
- Fixed the reading position being wrong after moving to the next chapter; reading now starts at
  the target chapter's title and first paragraph.
- Fixed the reading position being lost when the screen orientation changes.

## [0.0.1] - 2026-12-12

First public release. It keeps Mihon's core manga-reading infrastructure while narrowing
network-dependent features and expanding local reading: novels, local comic libraries, an in-app
hidden space and an optional self-hosted server client.

### Added

- Novel reading for local TXT and EPUB: chapter detection, EPUB tables of contents, per-chapter
  progress, typography controls, in-book full-text search, and a streaming index for large TXT
  files.
- Multi-level directory recognition, including archives with nested folders.
- Text encoding detection for UTF-8, UTF-16, GB18030/GBK and Big5, with a per-book override.
- Automatic scanning of the local comic folder into the library, with archives containing
  multiple reading units split into separate chapters.
- A unified local library: novels and comics share one root directory, one dashboard and one
  reading-progress model.
- Hidden space: separate hidden categories for comics and novels, opened by tapping the shelf
  title six times. Hidden items are filtered from the library, dashboard, history, statistics,
  search results and update notifications. The unlock is session-only and is dropped when
  leaving the shelf, switching tabs or backgrounding the app.
- Server reading through a YACReader-compatible `/v2` client: LAN and remote addresses with
  automatic fallback, a cache-first local index, an optional access token, and a navigation
  entry that can be hidden.
- Reading dashboard with time read, chapters read, current and longest streak, and a 7-day
  trend, plus reading history and statistics.
- Yomik identity: a new `app.yomik` application id, adaptive and legacy launcher icons, a
  matching launch screen and a theme-aware in-app mark.

### Changed

- Network-facing scope is narrower than upstream: the Browse tab was removed, the download-queue
  and incognito entries were dropped from More, and extensions are managed from
  **More → Extensions**. Local files and self-hosted servers are the primary content paths.
- The application is now `app.yomik` / version `0.0.1`, a standalone app that installs
  alongside any other build and keeps its own data.
- The default library folder is now `Yomik` (was `Hihon`). Existing data in the old folder is
  detected and offered as a copy-only import source; it is never moved or deleted.
- Server feature wording is no longer tied to a specific device or VPN product: "computer
  manga" is now "server manga", the two address slots are described as LAN and remote, and the
  YACReader API, port and token details are kept where they are genuinely needed.
- All translations use the Yomik name, and the support/donation copy describes this project's
  maintainers instead of the upstream ones.
- Deleting a book is fail-closed: only files inside the library root are removed, and the
  database record is kept when file presence cannot be confirmed.

### Removed

- The in-app updater: no update check, prompt, APK download or install flow, and no startup
  update check. The version row in About remains.
- The upstream Firebase configuration file, which carried the upstream project's API key.

### Fixed

- Stale `Hihon` storage paths in comments, tests and documentation now reference `Yomik`.

[Unreleased]: https://github.com/MiXandr/Yomik/compare/v0.0.2...HEAD
[0.0.1]: https://github.com/MiXandr/Yomik/releases/tag/v0.0.1
[0.0.2]: https://github.com/MiXandr/Yomik/releases/tag/v0.0.2
