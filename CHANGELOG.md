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
| [0.0.3] | 2026-12-20 | Smart search, neutral themes and local-only core |

## [Unreleased]

## [0.0.3] - 2026-12-20

### Added

- Global smart search from the dashboard across novels, local comics, chapters and app
  settings: exact, prefix and substring matching, full pinyin and initials, bounded fuzzy
  matching, multi-keyword AND queries, ranked results, highlighted matches and search
  history. Long-press a book result to reveal it in its shelf; hidden-space items stay
  excluded.
- A refined data visual language for the reading centre, with its own semantic colours
  for charts, cards and statistics in both light and dark themes.

### Changed

- Interface-wide neutral theming: a near-black neutral dark palette with an AMOLED option
  and a warm neutral light palette, sharing semantic colour roles across Compose, XML
  palettes, selectors and widgets. Layout, typography and named themes are preserved.
- The novel reader now pre-renders and draws lines above and below the viewport, so text at
  the screen edges is no longer clipped or appears late while scrolling.
- New installs default to justified novel text, removing the uneven right margin produced
  by left-aligned CJK lines.
- Dashboard pull-to-refresh passes the scroll to the list first, so reversing a pull at a
  top or bottom boundary responds immediately instead of waiting for the pull to unwind.
- Performance: the novel reader no longer recomposes the whole screen on every scroll
  tick; database row mapping and chapter-cache size calculation moved off the main thread;
  the settings search index is no longer rebuilt for every keystroke.

### Removed

- Third-party online catalogue sources, the extensions/plugin system, tracking services,
  WebView/cookie/user-agent/rate-limit helpers and optional telemetry, together with their
  UI entries, permissions, backup fields and dependencies. Local files, LAN/Tailscale
  access and the YACReader-compatible personal server integration remain.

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

[Unreleased]: https://github.com/MiXandr/Yomik/compare/v0.0.3...HEAD
[0.0.1]: https://github.com/MiXandr/Yomik/releases/tag/v0.0.1
[0.0.2]: https://github.com/MiXandr/Yomik/releases/tag/v0.0.2
[0.0.3]: https://github.com/MiXandr/Yomik/releases/tag/v0.0.3
