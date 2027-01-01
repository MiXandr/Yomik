package tachiyomi.domain.novel.annotation

/**
 * Versioned logical text anchor.
 *
 * All character offsets are UTF-16 code-unit offsets inside the parser's block [rawText]
 * (TextSegment.rawText), i.e. WITHOUT layout indentation/list prefixes and WITHOUT
 * simplified/traditional display conversion. They are NOT raw file byte offsets and NOT
 * screen/pixel positions.
 */
data class TextAnchorV1(
    val version: Int = 1,
    val chapterKey: String,
    val contentRef: String? = null,
    val chapterIndexHint: Int = -1,
    val chapterTitleSnapshot: String = "",
    val startBlock: Int,
    val startUtf16: Int,
    val endBlock: Int,
    val endUtf16: Int,
    val quoteText: String = "",
    val quoteTail: String = "",
    val quoteLength: Int = 0,
    val quoteHash: String = "",
    val contextBefore: String = "",
    val contextAfter: String = "",
    val startElementId: String? = null,
    val endElementId: String? = null,
    val fallbackFraction: Float = 0f,
    val sourceSize: Long = 0L,
    val sourceMtime: Long = 0L,
)

data class NovelHighlight(
    val id: String,
    val novelId: Long,
    val anchor: TextAnchorV1,
    val colorArgb: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Independent note: intentionally has no foreign key to a highlight row. */
data class NovelNoteMark(
    val id: String,
    val novelId: Long,
    val anchor: TextAnchorV1,
    val noteText: String,
    val colorArgb: Int? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

data class NovelBookmarkMark(
    val id: String,
    val novelId: Long,
    val anchor: TextAnchorV1,
    val title: String = "",
    val remark: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val colorArgb: Int = DEFAULT_BOOKMARK_COLOR_ARGB,
)

/** Default bookmark color (#64B5F6, ARGB 0xFF64B5F6). Must match SQL DEFAULT in novel_bookmarks.sq. */
const val DEFAULT_BOOKMARK_COLOR_ARGB: Int = -10177034
