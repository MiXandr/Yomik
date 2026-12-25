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
| 0.0.4-1 | 2026-12-23 | Novel reading aids, page swipes, draggable navigation, settings redesign |
| 0.0.4-2 | 2026-12-24 | Navigation order, EPUB reading-aid performance and loader recycle-race fixes |
| 0.0.4-3 | 2026-12-24 | Underline visibility, phrase-aware script choice, unified settings home, server default, continuous home drag |
| 0.0.4-4 | 2026-12-24 | Underline geometry, pinyin annotation layer, settings cleanup, cover-transition and dashboard-bar fixes |
| 0.0.4-5 | 2026-12-24 | Remote deletion auth fix, library settings cleanup/unification, reader spacing and mode refinements |
| 0.0.4 | 2026-12-25 | Unified comic/novel library UI, single-choice reading filters and stable library settings sheet |

## [Unreleased]

## [0.0.4] - 2026-12-25

### Fixed

- **Library Filter / Sort / Display sheet no longer changes height between tabs or display
  modes**: the shared sheet reserves the height of its tallest state (the Display page with
  mode chips and the per-row count slider, 254dp below the 48dp tab row). Filter, Sort and
  the List state (which hides the slider) keep that same height, leaving whitespace at the
  bottom instead of collapsing. The top of the sheet and the library content behind it no
  longer move when switching tabs or display modes. Dashboard, library pages, headers,
  margins and navigation keep their original layout and top positions.
- **Comic library Filter page** no longer shows the aggregate chapter count above the filters.
  Per-work chapter counts, chapter lists, reading and the underlying chapter statistics are
  unchanged.

### Changed

- **Novel library now follows the comic library's design through shared components**:
  `LibraryCollection` owns all four display modes (compact grid, comfortable grid, cover-only
  grid, list), lazy grid/list containers, fast scroll, item spacing, selection overlay,
  locate highlighting and global-search row for both libraries. `LibrarySettingsDialogContent`
  with its shared filter, sort and display pages owns the sheet container, sort rows,
  display-mode chips, per-row count slider, spacing and icons for both.
  `LibraryScrollableTabRow` is the single category-tab implementation. Novel-specific data,
  sorting fields, local cover source, categories and reading features remain.
- **Single-choice reading filter shared by manga and novels**: the only options are Unread,
  Reading and Completed. Clicking a new option replaces the previous one; clicking the
  selected option clears the filter; only one value is persisted per library and restored on
  re-entry. Manga maps readCount 0 → Unread, 0 < readCount < totalChapters → Reading,
  readCount ≥ totalChapters (with readCount > 0) → Completed, independent of publication
  status. Novels use the existing persisted readingStatus one-to-one. Legacy multi-state
  filters are no longer read and cannot leak into the new single selection.
- **Removed tri-state/combinable Favorites and other filter dimensions** from both library
  filter pages, along with the comic `unread/started` tri-state preference flow. Novel display
  mode uses the shared `LibraryDisplayMode` and migrates legacy GRID → Comfortable grid and
  LIST → List.

## [0.0.4-5] - 2026-12-24

### Fixed

- **Remote server deletion was blocked locally**: the Android guard treated "no access token
  configured" as unauthorized. Token-less YACReader servers allow anonymous access, so delete
  requests were never sent. Anonymous reads/deletes are now sent and decided by the server
  (401/403 still map to Unauthorized); a configured token is still transport-gated and is sent
  when probing `/v2/version` and when testing the server form. The always-visible delete badge on
  server comic cards is removed; long-press delete with confirmation remains.
- **Pinyin changed body layout when toggled**: covered by the existing line-geometry contract;
  conversion mode switching only updates the conversion preference and never resets reading
  settings. Regression tests updated for the new line-spacing anchors.

### Changed

- **Settings cleanup**: removed settings intros and verbose summaries (appearance, local
  library, server, novel reader, toolbar auto-hide, underline, pinyin); the Chinese conversion
  switch now appears only in the reader. Background texture was removed from preferences, UI and
  the novel page renderer — backgrounds are controlled by the theme only.
- **Novel typography**: default/minimum comfortable line spacing moved from 0.86× to 1.08× the
  natural line box (maximum stays 1.80×); the independent 0.86× physical-overlap safety floor is
  preserved.
- **Novel reader TOC** gained a visible fast-scroll thumb with end padding so it does not cover
  chapter titles or take over list scrolling.
- **Comic reader modes/tap zones**: removed Default and gapped webtoon; legacy 0/5 resolve to
  the single "Webtoon" mode. Default tap zone is Off, legacy 0 maps to Off, and the five
  remaining options are ordered Off / L / Kindle / Both edges / Left & right in one row.
- **Comic library settings/filters**: removed Last update, Latest chapter, Chapter fetch date
  and Date added sorts plus Completed, Custom interval and Bookmarked filters; removed display
  toggles for badges, continue-reading button, category tabs and item counts. The filter page
  now shows the library's total chapter count.
- **Novel and comic libraries now share** the same ReadingCenter page background, tri-state
  filter rows, sort rows, display chips and filter-empty state (with a clear-filters action).
  Novel's single-choice category is replaced by persistent, combinable Favorites / Unread /
  Reading / Completed tri-state filters; novel-specific data and categories remain.
- **Removed launcher long-press shortcuts** for Continue reading, Manga shelf and Novel shelf;
  startup clears already-registered dynamic shortcuts. Dashboard/library continue-reading
  features remain.

## [0.0.4-4] - 2026-12-24

### Fixed

- **Underlines were thin and merged into one rule**: stroke was `max(1.2px, 0.034em)` and every
  character's round-capped line touched its neighbour. It is now `max(1.8px, 0.055em)` and each
  glyph gets a horizontal inset (at least 1.4px / 0.065em, capped for narrow punctuation), so
  adjacent underlines keep a visible gap. The baseline offset moved from 0.11em to 0.17em. The
  double rule's centre gap was 0.85×stroke (overlapping); it is now `max(1.7×stroke, 0.10em)`,
  clearly separating two lines. Dashed dash/gap and wavy amplitude/period/thickness were scaled
  with the new stroke and inset. Still pure draw-time decoration: no text/space insertion, no
  relayout, no line-height/indent/scroll change.
- **Pinyin changed body layout**: the annotation band was added above *every* line including line
  0, moving the first baseline down and changing paragraph height. `LineGeometry` now inserts the
  band only *between* body lines (`line i top = naturalTop×mult + i×band`; height
  `naturalHeight×mult + (lineCount−1)×band`). The first line keeps its exact baseline, the font,
  size, weight, letter spacing, first-line indent and alignment are untouched, and a one-line
  paragraph does not grow. Pinyin is drawn as a separate overlay in each line's band (the first
  line uses the paragraph's existing top gap); band factor is 1.3× annotation size. Turning pinyin
  off restores the original geometry with no leftover blank or offset. Anchors, hit-testing,
  overscan and progressive relayout all use the same updated geometry; phrase-aware tone-marked
  pinyin and polyphone readings are unchanged.
- **Returning from novels/settings showed duplicated or flying covers**: the root navigation
  wrapped every screen in `SharedTransitionLayout`, and home's Pager keeps Dashboard and the
  Novels/Comics shelf composed together, so the same `novel_<id>`/`manga_<id>` cover existed at
  several source bounds. Returning from detail matched multiple sources, painting several large
  covers and animating them toward the wrong tab. All cover shared-element transitions were
  removed (`SharedCover.kt` deleted, `sharedCover` call sites removed, `ScreenTransition` is a
  plain `AnimatedContent`); only the current outgoing/incoming screen participates in the normal
  material shared-axis transition. Back from novel detail/search, manga detail and settings was
  re-recorded on a real phone; no duplicate cover, no dashboard↔novels pager transition.
- **Dashboard bottom bar showed three large blocks with smaller inner areas**: the bar was
  92% opaque, so the three bright continue-reading cards behind it bled through as three rounded
  rectangles with cover shapes inside; each full-slot nav item also had a large bounded ripple.
  The bar is now opaque (`CONTAINER_ALPHA = 1f`) and nav items use `indication = null`; the moving
  selection slab and icon emphasis remain, and clicks/content swipes/bar dragging are unchanged.
  Mid-swipe and post-tap recordings show no rectangles or bleed-through.

### Changed

- **Settings home cleanup**: removed the broad section headings (Appearance & reading / Content
  & data / System & about); concrete category cards are listed directly. Renamed the two cards
  to **Reading appearance** / **Local library** (zh: 阅读外观 / 本地书库) and rebuilt both category
  screens with the same dark neutral rounded-card layout and controls. All existing appearance
  and library preferences were kept (theme mode/palette/AMOLED, tablet UI, date format, relative
  timestamps, note images; category edit/default/per-category display, chapter swipe start/end,
  duplicate-read multi-select, missing-chapter indicators). The App language item, its screen
  (`AppLanguageScreen`) and its search alias were removed; no other screen exposed it. Search
  still indexes the live preferences of both restyled screens.

## [0.0.4-3] - 2026-12-24

### Changed

- **Unified settings**: the Reading center gear now opens the new rounded-card settings home
  directly. The old More/legacy first-level directory (`MoreScreen`/`MoreTab`) is removed.
  Categories, Data and storage and About are all reachable from the new home (Categories through
  **Settings → Library → Edit categories**, where it already lived), with no duplicate entry.
  Back/top-bar back/system back now follow category → settings home → Reading center.
- **Novel script choice**: the old auto-direction switch is replaced by three mutually exclusive
  options, **Original / Simplified / Traditional**, defaulting to Original. Simplified always
  shows simplified and Traditional always shows traditional, regardless of the source script.
  Conversion is display-only and word-aware, using the bundled official OpenCC ST/TS phrase and
  character tables (Apache-2.0); phrase forms such as 頭髮/乾淨/幹活/一隻/復辟 are chosen from
  context instead of one-character replacement. Paragraph structure, punctuation and UTF-16
  length are preserved, and the reading anchor is retained across switches. The retired boolean
  preference is left untouched; the new mode key defaults to Original.
- **Home navigation**: dragging the floating bottom navigation now moves the real pager by the
  same fractional offset as the finger instead of jumping at the nearest-slot threshold. Native
  content swipes remain continuous and settle by distance/velocity; both neighbours are
  pre-composed so the entering page does not appear late. The capsule and icon selection follow
  the same fractional pager position.

### Fixed

- **Underlines were invisible on dark/theme backgrounds**: `underlinePaint` never received a
  colour, so Android's default black was drawn on dark text backgrounds. It now follows the
  current text colour (with the segment's readable contrast colour). Switching
  None/Single/Double/Dashed/Wavy updates already-laid-out segments in place — no relayout, line
  height, scroll, selection or reading-position change. Verified in light and dark themes, at
  fonts 18/24, on Chinese, English, punctuation and pinyin text.
- **Server entry default**: fresh installs no longer show server-related navigation (the
  Comics Local/Server selector stays hidden). Enabling **Show server manga in navigation** in
  Server settings persists and makes it appear. A one-time migration distinguishes fresh
  installs (persist off) from upgrades (persist the legacy visible default if no value was ever
  saved); explicitly saved true/false is never overwritten.

## [0.0.4-2] - 2026-12-24

### Changed

- The floating bottom navigation now reads **Comics on the left, Dashboard in the middle,
  Novels on the right**. Dashboard is still the default page; taps, swipes and dragging all
  use the same three-page order. More and Server remain reachable through the existing
  overlay path.

### Fixed

- Opening a real long EPUB chapter (for example *神秘复苏* Part 0609) with simplified/traditional
  conversion and pinyin annotations enabled no longer freezes or triggers an ANR. The previous
  conversion path called JPinyin's `ChineseHelper.convertToTraditionalChinese(String)`, which
  scans the entire character dictionary for every character. Yomik now builds two O(1)
  character maps from the bundled dictionary once and uses them for direction detection,
  display conversion and pinyin lookup. A 110k-character conversion regression test completes
  in a few milliseconds on JVM.
- Loading a remote manga page on an already recycled page loader no longer throws
  `IllegalStateException: Check failed.` and crashes the app when a Webtoon holder's coroutine
  races with closing or switching the reader. Stale loads are dropped; the local EPUB and
  archive loaders use the same guard.

## [0.0.4-1] - 2026-12-23

### Added

- Novel reading aids: optional single, double, dashed and wavy underlines; a one-switch
  simplified/traditional display conversion; and tone-marked pinyin above Han characters with
  contextual readings for common polyphonic words and extra line spacing. All three only change
  the reading display and never rewrite a book file.
- Horizontal page swipes across Dashboard, Comics and Novels, sharing the same animated page
  position with the bottom navigation.
- Press-and-drag switching on the floating bottom navigation bar: the selection slab follows
  the finger, previews pages while dragging and settles smoothly on release. Taps still work.
  The outer container is now a rounded rectangle with the same floating treatment and neutral
  palette.

### Changed

- Settings home rebuilt as a deep neutral surface with independent rounded cards, rounded-square
  icon containers, clear title/description hierarchy and chevrons. Destinations are organised
  into Appearance & reading, Content & data, and System & about; a back-to-top button clears the
  bottom navigation area.
- Pull-to-refresh now shares a minimum-display controller across Dashboard, comics, novels,
  manga chapters and remote browsing. Reaching the threshold always runs the full refresh
  animation even when data is unchanged or finishes immediately; exceptional completion always
  releases the indicator.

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
[0.0.4-1]: https://github.com/MiXandr/Yomik/compare/v0.0.3...HEAD
