package eu.kanade.tachiyomi.ui.search.core

/**
 * The five kinds of content the global search returns.
 *
 * The declaration order is also the order the UI renders the result sections in.
 */
enum class SearchKind(val sectionOrder: Int) {
    NOVEL(0),
    MANGA(1),
    NOVEL_CHAPTER(2),
    MANGA_CHAPTER(3),
    SETTING(4),
    ;

    val isFile: Boolean get() = this == NOVEL || this == MANGA
    val isChapter: Boolean get() = this == NOVEL_CHAPTER || this == MANGA_CHAPTER
    val isSetting: Boolean get() = this == SETTING

    /** The file kind that owns a chapter result. */
    val fileKind: SearchKind
        get() = when (this) {
            NOVEL, NOVEL_CHAPTER -> NOVEL
            MANGA, MANGA_CHAPTER -> MANGA
            SETTING -> SETTING
        }
}

/**
 * Match types and their default priority tiers (P0..P10 plus the settings keyword tier).
 *
 * The tiers are the contract between the matcher and the UI:
 *  - P0..P2  direct file-name match (exact / prefix / contains)
 *  - P3..P5  direct chapter-name match (exact / prefix / contains)
 *  - P6..P7  complete pinyin (file / chapter)
 *  - P8..P9  pinyin initials (file / chapter)
 *  - P10     bounded fuzzy match (file names and setting titles only)
 *  - P11     settings alias / keyword hit (never outranks a real title match)
 *
 * Settings title hits reuse P0..P2 (and P6/P8 for pinyin) because the requested priority
 * list is defined for names in general; the UI still renders settings in their own section.
 */
enum class SearchMatchType(val tier: Int) {
    FILE_EXACT(0),
    FILE_PREFIX(1),
    FILE_CONTAINS(2),
    CHAPTER_EXACT(3),
    CHAPTER_PREFIX(4),
    CHAPTER_CONTAINS(5),
    FILE_PINYIN_FULL(6),
    CHAPTER_PINYIN_FULL(7),
    FILE_PINYIN_INITIALS(8),
    CHAPTER_PINYIN_INITIALS(9),
    FUZZY(10),
    SETTING_EXACT(0),
    SETTING_PREFIX(1),
    SETTING_CONTAINS(2),
    SETTING_KEYWORD(11),
    ;

    val isPinyin: Boolean
        get() = this == FILE_PINYIN_FULL ||
            this == CHAPTER_PINYIN_FULL ||
            this == FILE_PINYIN_INITIALS ||
            this == CHAPTER_PINYIN_INITIALS

    val isInitials: Boolean
        get() = this == FILE_PINYIN_INITIALS || this == CHAPTER_PINYIN_INITIALS

    val isFuzzy: Boolean get() = this == FUZZY

    companion object {
        fun forDirect(kind: SearchKind, exact: Boolean, prefix: Boolean): SearchMatchType = when {
            kind == SearchKind.SETTING -> when {
                exact -> SETTING_EXACT
                prefix -> SETTING_PREFIX
                else -> SETTING_CONTAINS
            }
            kind.isChapter -> when {
                exact -> CHAPTER_EXACT
                prefix -> CHAPTER_PREFIX
                else -> CHAPTER_CONTAINS
            }
            else -> when {
                exact -> FILE_EXACT
                prefix -> FILE_PREFIX
                else -> FILE_CONTAINS
            }
        }

        fun forPinyin(kind: SearchKind, initials: Boolean): SearchMatchType = when {
            kind.isChapter -> if (initials) CHAPTER_PINYIN_INITIALS else CHAPTER_PINYIN_FULL
            else -> if (initials) FILE_PINYIN_INITIALS else FILE_PINYIN_FULL
        }
    }
}

/** A half-open range `[start, end)` in the ORIGINAL (unfolded) text. */
data class HighlightRange(val start: Int, val end: Int) {
    init {
        require(start >= 0 && end >= start) { "invalid highlight range $start..$end" }
    }

    val isEmpty: Boolean get() = start == end
}

/**
 * One searchable entity. Pure data so the matcher can be unit tested without Android.
 *
 * [title] is what the user typed a query against and what the UI highlights. For chapter
 * documents that is the chapter name, NEVER the file name; the owning file name is carried in
 * [parentTitle] for display only.
 */
data class SearchDoc(
    val kind: SearchKind,
    /** Stable, unique id: `novel:12`, `novel-chapter:12:3`, `manga:7`, `manga-chapter:7:99`, `setting:...`. */
    val id: String,
    val title: String,
    /** Owning file name for chapter documents. */
    val parentTitle: String? = null,
    /** Owning novel / manga id for file and chapter documents. */
    val parentId: Long? = null,
    /** 1-based ordinal of the chapter inside its file (novels: reader chapter list; manga: source order). */
    val ordinal: Int? = null,
    /** Total chapter count of the owning file. */
    val total: Int? = null,
    /** 0-based chapter index used to open a novel chapter (`NovelReaderScreen.initialChapterIndex`). */
    val chapterIndex: Int? = null,
    /** Manga chapter id (`ReaderActivity.newIntent(..., chapterId)`). */
    val chapterId: Long? = null,
    /** EPUB chapter href used to open a novel chapter (`NovelReaderScreen.initialChapterHref`). */
    val chapterHref: String? = null,
    /** Extra searchable text (settings aliases, keywords, summaries). */
    val keywords: List<String> = emptyList(),
    /** Secondary text for settings (preference summary) — matched as a keyword, never as a title. */
    val subtitle: String? = null,
    /** Display-only breadcrumb for settings ("Screen › Group"); never matched or highlighted. */
    val breadcrumb: String? = null,
    /** Stable settings item key (see the settings registry). */
    val settingId: String? = null,
)

/** A matched result: the document, its match type, and the exact ranges the UI must highlight. */
data class SearchHit(
    val doc: SearchDoc,
    val matchType: SearchMatchType,
    /** Ranges in [SearchDoc.title] (half-open, original text offsets). */
    val highlights: List<HighlightRange>,
    /** Smallest highlight start; 0 for exact/prefix matches. */
    val matchStart: Int,
    /** Share of the title covered by the highlighted text (0..1). */
    val coverage: Float,
    /** For settings alias hits: the alias text that matched (null otherwise). */
    val keywordText: String? = null,
    /** Ranges inside [keywordText]. */
    val keywordHighlights: List<HighlightRange> = emptyList(),
    /**
     * For chapter hits: how many further chapters of the same file matched but are not listed
     * (they are collapsed into the best chapter of that file). Zero when nothing is hidden.
     */
    val extraMatchCount: Int = 0,
)

/**
 * Search result ordering.
 *
 * 1. match tier (P0..P11),
 * 2. earlier match position wins,
 * 3. higher coverage wins,
 * 4. shorter title wins,
 * 5. case-insensitive title, then id — a deterministic tail so database order can never
 *    influence the result order.
 */
val SearchHitComparator: Comparator<SearchHit> = compareBy<SearchHit>(
    { it.matchType.tier },
    { it.matchStart },
    { -it.coverage },
    { it.doc.title.length },
    { it.doc.title.lowercase() },
    { it.doc.id },
)
