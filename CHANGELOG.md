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
| 0.0.5-1 | 2026-12-26 | Novel text-selection highlight follows glyph metrics and underline ink instead of the scaled line box |
| 0.0.5-2 | 2026-12-30 | Bottom-bar swipe/tap fixes, novel text-selection tap rules, continuous solid underlines and double dashed underline |
| 0.0.5-3 | 2026-12-31 | TXT fast-open crash fix, unified novel/comic chapter statistics and sorting, comic file-management menu, reliable open-location, same-name novel/comic quick switch |
| 0.0.5-4 | 2026-12-31 | Novel detail fast-scroll thumb no longer runs off-screen when the TOC is folded; bottom bar drag restored to pre-0.0.5-2 behaviour and bottom-bar taps switch instantly |
| 0.0.5-5 | 2026-12-31 | Bottom-bar tab taps slide again (short tween instead of the 0.0.5-4 instant jump); tapping Manga on the Dashboard no longer pops the comics Filter/Sort/Display sheet; easier horizontal page swipes |
| 0.0.5-6 | 2026-12-31 | Tapping the already-selected Novels tab opens the novels library's Filter/Sort/Display panel, matching the comics tab |
| 0.0.5 | 2026-12-31 | Novel overall reading progress is monotonic and computed from read chapters; stable toolbar same-name switch, underline spacing/dashes and right-edge selection fixes |

## [Unreleased]

## [0.0.5] - 2026-12-31

### Fixed

- **Reopening a previously read novel chapter no longer rolls the overall reading progress
  backwards.** Saving a reading position now always updates the current chapter and
  within-chapter position (`current_chapter_path` / `current_chapter_position`), while the
  overall `reading_progress` is computed from the chapter-level read records:
  `(finished chapters + progress in the first unread frontier chapter) / chapter count`.
  The persisted value is retained as a historical high-water mark, so reopening chapter 1
  after finishing all 100 chapters keeps the overall progress at 100%, and revisiting chapter
  20 after reading 50 chapters keeps it at the previous level. Reading the first new chapter
  after that point grows the percentage normally.
- **Chapter read state is now loaded for every novel format.** Single-file TXT and EPUB
  chapters map their persisted `novel_chapters.read/position` back into the reader by
  `sort_index` / EPUB href (previously only directory novels did), preventing repeated
  completion credits and keeping the chapter list's read marks consistent across restarts.
- **Legacy progress is migrated into chapter read records once** via database migration 23:
  each novel's existing `reading_progress` marks the corresponding prefix of chapters as read
  without unmarking existing read chapters or deleting rows. Existing users therefore keep
  their progress and can continue increasing it.
- **Single-file TXT current-chapter tracking no longer depends on overall progress.** New
  saves store the current chapter index (`#i/<index>`); the detail page resolves that index
  directly, while the old byte-offset locator (`#@<offset>`) and legacy path-only records
  remain readable. This keeps “current chapter” correct when the overall percentage is 100%
  and the user is rereading chapter 1.
- **The same-name comic/novel switch now stays in one fixed spot on both detail pages.**
  The switch no longer lives inside the chapter overview header (whose vertical position
  follows each page's different cover/info/action layout). Both pages use the shared
  `BookSwitchButton`, a fixed 48dp icon-only action placed after all other actions (the
  right-most slot) in the novel toolbar and in the manga toolbar for phone list, phone grid
  and tablet layouts. Tapping the same position twice switches there and back; the comic
  multi-select action mode keeps its existing toolbar and hides the switch.
- **All underline styles now sit with a clearly visible gap below the text.** The shared
  underline baseline offset increased from 0.17em to 0.28em, moving single, double, dashed,
  double-dashed and legacy wavy rules away from the glyph bottoms. Selection bands follow
  `NovelUnderlineGeometry.lowestInkOffset`, so the highlight still contains the decoration.
- **Dashed and double-dashed underlines are now continuous per line instead of per glyph.**
  Each line is drawn as one run across its body glyphs (spaces included); dashes are longer
  (0.32em) with a separate 0.16em horizontal gap, flat ends and equal full-length dashes
  centred in the run with no clipped final stub. The horizontal gap is independent of the
  vertical double-row spacing; legacy wavy is also continuous with the same offset.
- **The right-most glyph on a justified novel line can be selected directly again.** Strict
  long-press/tap hit testing now bounds the stretched text by the real drawn glyph edges
  (`stretched.first()..stretched.last()`) instead of the natural `Layout.getLineRight()`,
  which the rendered line exceeds whenever justification adds spacing.

## [0.0.5-6] - 2026-12-31

### Added

- **Tapping the already-selected Novels tab now opens the novels library's Filter/Sort/Display
  panel**, the same way the comics tab does: `NovelsTab.onReselect` sends a non-buffered
  rendezvous event (`requestSettingsSheetEvent.trySend(Unit)` — dropped if the novels page is not
  composed to receive it, never queued), `NovelLibraryScreen` collects it and opens its own
  settings dialog only while the novels slot is the selected tab, and closes that dialog again
  if the selected tab stops being the novels tab (mirroring the comics library's stale-sheet
  guard). The 0.0.5-5 reselect anti-mis-touch window is shared by both library tabs, so quickly
  tapping Novels on the Dashboard still just switches to the novels shelf without popping a
  panel. The previous no-op behaviour of a second tap on the selected Novels tab is replaced.

## [0.0.5-5] - 2026-12-31

### Fixed

- **Switching tabs from the bottom bar had lost its animation (0.0.5-4)**: the 0.0.5-4 fix made
  bottom-bar taps jump with `scrollToPage`, which removed the slide. Bottom-bar taps now animate
  again with a short fixed-duration tween (`BOTTOM_BAR_TAP_SCROLL_MILLIS = 280`,
  `FastOutSlowInEasing`): the page and the highlighted slab slide to the tapped tab, while rapid
  alternating taps on the leftmost/rightmost tabs each start a fresh 280 ms slide instead of
  restarting the long default spring, so the last tap still lands quickly. External tab changes
  (open-tab events, back to Dashboard, sidebar, same-name switch, the Dashboard library cards)
  keep the default Pager animation.
- **Tapping Manga on the Dashboard could pop the comics Filter/Sort/Display sheet again**: with
  the 0.0.5-4 instant switch, a quick second tap on the Manga tab arrived when the pager was
  already resting on the Manga page, so it was treated as "tap the already-selected tab again"
  (the deliberate reselect that opens the comics library sheet). The reselect action now only
  fires when the selected tab has been committed for at least 500 ms
  (`RESELECT_MIN_STABLE_MILLIS`), and taps that arrive during a switch animation simply re-target
  the slide to the tapped tab. Tapping the Manga tab (or the Dashboard "My comic library → Open
  library" card) from the Dashboard no longer shows that sheet, even when tapped twice quickly.
- **Swiping between pages (Manga ↔ Dashboard ↔ Novels) often needed two swipes**: the Pager used
  the default snap positional threshold of 50 % of the page width, so a normal swipe that moved
  less than half a page and did not fling hard enough snapped back. The home Pager now uses
  `PagerDefaults.flingBehavior(snapPositionalThreshold = 0.3f)`: dragging past roughly 30 % of the
  page width commits to the next page. Only the user-gesture snap decision changed; the bottom
  bar drag / tap behaviour and page content are untouched.

## [0.0.5-4] - 2026-12-31

### Fixed

- **The fast-scroll thumb could slide out of the screen while the novel TOC was collapsed**: the
  chapter list's `VerticalFastScroller` estimated "remaining" content from the full scroller
  height instead of the list's real viewport. The novel detail applies its bottom insets (the
  Scaffold bottom inset plus the 88 dp reserved for the floating button) as modifier padding on
  the `LazyColumn`, which moves the inner viewport bottom up; with an EPUB whose table of contents
  is folded down to a handful of top-level groups (e.g. 总目录 + 14 groups of an 1346-chapter book)
  that constant error is a large fraction of the whole list, so the thumb reached the end while
  the list still had rows to scroll, and any further scrolling pushed it below the screen.
  The list scroller now derives the visible range from `LazyListState.layoutInfo`'s real
  `viewportStartOffset` / `viewportEndOffset` (so it is correct whether padding is applied via
  the list's modifier or its `contentPadding`), clamps the thumb position to its track, and the
  novel detail passes the bottom clearance to the scroller so the track ends at the list's visible
  bottom. Expanded lists, manga chapter lists and the reader TOC sheet keep the same behaviour
  (their viewport bounds equal the previous calculation).
- **Bottom navigation bar drag regression (0.0.5-2) reverted**: the 0.0.5-2 change that made the
  bar's highlight follow the finger *relatively* and added a velocity-based one-page flick was a
  misreading of the earlier report ("taps on the leftmost / rightmost tabs don't keep up"). It made
  an ordinary short drag from 漫画 to 仪表盘 fail to switch, and a longer drag jump straight to
  小说. `FloatingNavigationBar` is back to its pre-0.0.5-2 implementation (absolute slot mapping,
  spring settle), unchanged in look and geometry.
- **Quick taps on the bottom bar now register immediately**: switching tabs from the bottom bar
  uses `scrollToPage` (instant) instead of `animateScrollToPage`, and a tap on the already
  selected tab while the pager is still moving lands on that page at once. Rapidly alternating
  taps between 漫画 (leftmost) and 小说 (rightmost) no longer keep restarting a two-page slide
  animation, so the last tap always wins right away. External tab changes (open-tab events, back
  to Dashboard, sidebar, same-name switch) still animate as before, and the 0.0.5-2 fix that
  prevents a repeated Dashboard tap from firing the comics filter sheet during an animation is
  kept.

## [0.0.5-3] - 2026-12-31

### Fixed

- **Opening a TXT quickly could crash with `NovelEncodingOverrideStore.overrideOf(long)` on a
  null object reference**: `NovelReaderViewModel` started `initialize()` from an `init` block
  that sat before `encodingOverrides` (and `largeCache`, `_encodingOverride`, `epubParser`, …)
  were assigned, using the immediate main dispatcher. On a synchronous SQLite driver the initial
  query can finish without suspending, so `loadChapters()` could read those fields before the
  constructor had finished (a retry worked only because the object was then complete). The
  start is now an `init` block placed after every field declaration and posts with
  non-immediate `Dispatchers.Main`; it cannot run before construction completes. A source-level
  regression test pins both properties.
- **Novel and comic chapter headers differed**: both now share `ChapterOverviewHeader`,
  `ChapterStats` and the same gap algorithm. Left: total chapters, ascending/descending toggle
  and read progress (`read/total`), with the missing-chapter count shown inline on the same
  second line. Right: quick switch to the same-name book of the other type; that region sizes to
  its label (so English labels are never truncated) and the left region takes the remaining width.
  The header's height is determined by the always-present two-line content, so showing or
  hiding the missing count never changes the layout height; text, icons and both click areas
  are vertically centred. Manga chapter numbering still uses `Chapter.chapterNumber`; novels
  parse their titles (`第X章/回/节/话`, `Chapter N`, `Ch. N`, `Part N`, Chinese numerals)
  through `NovelChapterNumbers` and then reuse the same missing-chapter calculation. Novel sort
  direction is persisted per book by `NovelChapterSortStore`; manga keeps its existing
  `chapterFlags` direction. Clicking the stats area always flips the direction for both.
- **Comic missing-chapter dashed separators are removed**: the `MissingChapterCountListItem`
  rows and the `insertSeparators` pass are gone. Missing chapters are reported only in the
  shared stats area (still respecting "Hide missing chapter indicators").
- **「打开所在位置」 failed for the default library root**: the default root is a `file://`
  URI, which cannot be put into an outgoing `ACTION_VIEW` on Android 7+ (the old code swallowed
  `FileUriExposedException`). Opening now goes through one shared helper for novels and local
  comics: resolve the real entry under `root/novel` or `root/comic` and first map its containing
  folder to an ExternalStorageProvider document URI (`primary:Yomik/novel`, `primary:Yomik/comic/…`),
  which makes the system file manager (DocumentsUI) open directly at that folder. When the root is
  not external storage or the file manager does not accept the URI, the fallback uses a narrow
  FileProvider grant for file-based roots (or the SAF content URI for tree roots), tries the file
  first and its folder next, tries resolved/directory/fallback MIME types, and reports distinct
  messages for missing files, no handling app, or an unusable root. `provider_paths.xml` only
  exposes `Yomik/novel/` and `Yomik/comic/`.

### Added

- **Comic file-management button**: the comic chapter screen's top-right now has a file
  management button (the same overflow icon and `BookFileMenuButton` used by the novel detail
  toolbar) immediately to the left of the existing view-mode switch, available for local comics.
  It offers the same four actions as novels — rescan, open location, reset progress, remove from
  shelf or delete files — using the same confirmation dialogs and `UnifiedBookActionHandler`
  for the current comic only.
- **Quick switch between same-name novel and comic**: when the shelf has a novel and a local
  comic whose normalized file names match (known extension stripped, NFKC, case and whitespace
  insensitive), the unified chapter header shows the target type on the right. Switching replaces
  the current detail screen with the counterpart (new ViewModel, progress and sort state remain
  per-book) and posts the matching Home tab (`Novels` / `Comics`) so returning to the shelf
  lands on the correct side. A different name, an empty name, or a book not on the shelf hides the
  button rather than guess; when several shelf comics share the same normalized name, an exact
  raw-name candidate is preferred, otherwise the first one in book order is used.
- **Setting**: `同名小说与漫画快速切换` (default on) in Library → Behavior, also indexed by
  settings search.

## [0.0.5-2] - 2026-12-30

### Fixed

- **Bottom navigation bar was sluggish to swipe left/right**: the bar used the finger's absolute
  x to pick a page, so a short quick swipe stopped on the same page and the highlight jumped to
  the touched slot. Dragging is now relative to where the gesture starts, follows the finger 1:1
  after touch slop, moves the pager by the same continuous offset, and a flick faster than
  250 dp/s switches one page in the flick direction. Taps still reach the buttons (horizontal
  drag detection only claims the gesture after touch slop and consumes its movement, so a
  drag never fires a click and a tap never turns into a drag). Layout, icons and visual styling
  are unchanged.
- **Repeatedly tapping the Dashboard could leave the comics Filter / Sort / Display sheet on
  screen**: the "tap the already-selected tab again" decision used the eagerly updated
  `TabNavigator.current` while the pager could still be in transit, and the comics tab's reselect
  request waited (suspended) in a rendezvous channel that could deliver it later. A reselect is
  now recognised only when the pager is idle and resting on the tapped page; the reselect event
  is delivered immediately or dropped (never queued), and a stale comics settings sheet is closed
  as soon as the selected tab leaves the comics slot. Tapping Dashboard only switches to it (or
  refreshes it when already resting there); tapping the already-selected comics slot still opens
  the filter sheet as before.
- **Novel text selection auto-selected a new sentence when tapping outside the selection**: once
  a selection existed, any tap on body text queued "expand to sentence". Now only a tap inside
  the current selection expands it (by union with the sentence, so a manually dragged, larger
  selection never shrinks and neighbouring sentences are not pulled in). A tap on blank space or
  unselected text clears the selection immediately, hides its toolbar and both handles, and
  suppresses page-turn/control toggling for that touch. Long-pressing a character selects exactly
  that character (one code point, never the layout indent prefix); drag handles still extend the
  selection manually across sentences and paragraphs.
- **Novel solid underlines were drawn per character with gaps**: Single Solid and Double Solid
  are now painted once per laid-out line as continuous rules from the first to the last body
  glyph, crossing ordinary and repeated spaces, punctuation and mixed CJK/Latin text, and at
  justified glyph positions. Dashed styles keep their dashed character pattern; the old dashed
  style is now "Single Dashed" and a new "Double Dashed" draws two parallel dashed rules with the
  same dash length, gap and row spacing as the solid pair. Wavy stays readable for already-saved
  preferences. Line wrapping, paragraph spacing, fonts and the underline preference key are
  unchanged.

## [0.0.5-1] - 2026-12-26

### Fixed

- **Novel text-selection highlight covered the line spacing below the text**: the highlight
  rectangle used the scaled line box (`getLineTop/getLineBottom` after the reader's line-spacing
  multiplier), and this reader's line spacing adds all extra leading below the baseline. The
  old highlight therefore extended into the gap between the current and next line, most visibly
  at large font sizes and larger line spacing. Selection bands now come from the actual text
  render geometry — the line's scaled baseline plus the segment paint's `ascent`/`descent` — for
  single-character, continuous, multi-line, wrapped and cross-paragraph selections. The band
  follows font size, zoom/scale and typeface changes (no fixed height or clipping), and adjacent
  lines keep the leading gap unhighlighted. When a selected slice contains a drawn underline,
  the band bottom is extended by the same geometry the renderer uses (`NovelUnderlineGeometry`,
  including DOUBLE and WAVY ink below `descent`), so decorations never fall outside the
  highlight. Selection handles are anchored to the same band bottom. Copy text, selection
  expansion, dragging and all reader layout are unchanged.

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
