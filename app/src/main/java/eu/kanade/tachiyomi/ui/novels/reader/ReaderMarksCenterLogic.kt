package eu.kanade.tachiyomi.ui.novels.reader

import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark

enum class MarkKind { HIGHLIGHT, NOTE, BOOKMARK }

enum class MarksSortMode { TIME_DESC, TIME_ASC, CHAPTER_ORDER }

data class UnifiedMarkItem(
    val kind: MarkKind,
    val id: String,
    val chapterKey: String,
    val chapterIndexHint: Int,
    val chapterTitle: String,
    val excerpt: String,
    val colorArgb: Int,
    val bodyText: String,
    val createdAt: Long,
    val updatedAt: Long,
    val startBlock: Int,
    val startUtf16: Int,
    val highlight: NovelHighlight? = null,
    val note: NovelNoteMark? = null,
    val bookmark: NovelBookmarkMark? = null,
)

/** Pure JVM logic for the unified marks center: mapping, filtering, sorting and selection. */
object ReaderMarksCenterLogic {

    const val CATEGORY_ALL: String = "all"
    const val CATEGORY_HIGHLIGHTS: String = "highlights"
    const val CATEGORY_NOTES: String = "notes"
    const val CATEGORY_BOOKMARKS: String = "bookmarks"

    fun chapterKeyOf(item: UnifiedMarkItem): String = item.chapterKey

    fun buildItems(
        highlights: List<NovelHighlight>,
        notes: List<NovelNoteMark>,
        bookmarks: List<NovelBookmarkMark>,
        defaultNoteColorArgb: Int = 0xFF6750A4.toInt(),
    ): List<UnifiedMarkItem> {
        val result = ArrayList<UnifiedMarkItem>(highlights.size + notes.size + bookmarks.size)
        highlights.forEach { hl ->
            val anchor = hl.anchor
            result += UnifiedMarkItem(
                kind = MarkKind.HIGHLIGHT,
                id = hl.id,
                chapterKey = anchor.chapterKey,
                chapterIndexHint = anchor.chapterIndexHint,
                chapterTitle = anchor.chapterTitleSnapshot.ifBlank { anchor.chapterKey },
                excerpt = anchor.quoteText,
                colorArgb = hl.colorArgb,
                bodyText = "",
                createdAt = hl.createdAt,
                updatedAt = hl.updatedAt,
                startBlock = anchor.startBlock,
                startUtf16 = anchor.startUtf16,
                highlight = hl,
            )
        }
        notes.forEach { note ->
            val anchor = note.anchor
            result += UnifiedMarkItem(
                kind = MarkKind.NOTE,
                id = note.id,
                chapterKey = anchor.chapterKey,
                chapterIndexHint = anchor.chapterIndexHint,
                chapterTitle = anchor.chapterTitleSnapshot.ifBlank { anchor.chapterKey },
                excerpt = anchor.quoteText,
                colorArgb = note.colorArgb ?: defaultNoteColorArgb,
                bodyText = note.noteText,
                createdAt = note.createdAt,
                updatedAt = note.updatedAt,
                startBlock = anchor.startBlock,
                startUtf16 = anchor.startUtf16,
                note = note,
            )
        }
        bookmarks.forEach { bm ->
            val anchor = bm.anchor
            result += UnifiedMarkItem(
                kind = MarkKind.BOOKMARK,
                id = bm.id,
                chapterKey = anchor.chapterKey,
                chapterIndexHint = anchor.chapterIndexHint,
                chapterTitle = anchor.chapterTitleSnapshot.ifBlank { anchor.chapterKey },
                excerpt = anchor.quoteText,
                colorArgb = bm.colorArgb,
                bodyText = listOf(bm.title, bm.remark).filter { it.isNotBlank() }.joinToString(" · "),
                createdAt = bm.createdAt,
                updatedAt = bm.updatedAt,
                startBlock = anchor.startBlock,
                startUtf16 = anchor.startUtf16,
                bookmark = bm,
            )
        }
        return result
    }

    fun filterAndSort(
        items: List<UnifiedMarkItem>,
        category: String,
        query: String,
        chapterFilterKey: String?,
        sortMode: MarksSortMode,
        colorFilterRgb: Int?,
        chapterIndexResolver: (UnifiedMarkItem) -> Int,
    ): List<UnifiedMarkItem> {
        val q = query.trim()
        val chapterFilter = chapterFilterKey?.takeIf { it.isNotBlank() }
        val colorMask = 0x00FFFFFF
        val filtered = items.filter { item ->
            val categoryMatch = when (category) {
                CATEGORY_HIGHLIGHTS -> item.kind == MarkKind.HIGHLIGHT
                CATEGORY_NOTES -> item.kind == MarkKind.NOTE
                CATEGORY_BOOKMARKS -> item.kind == MarkKind.BOOKMARK
                else -> true
            }
            if (!categoryMatch) return@filter false
            if (q.isNotEmpty() &&
                !item.excerpt.contains(q, ignoreCase = true) &&
                !item.bodyText.contains(q, ignoreCase = true) &&
                !item.chapterTitle.contains(q, ignoreCase = true)
            ) {
                return@filter false
            }
            if (chapterFilter != null && item.chapterKey != chapterFilter) return@filter false
            if (colorFilterRgb != null &&
                (item.colorArgb and colorMask) != (colorFilterRgb and colorMask)
            ) {
                return@filter false
            }
            true
        }
        val comparator: Comparator<UnifiedMarkItem> = when (sortMode) {
            MarksSortMode.TIME_DESC -> compareByDescending<UnifiedMarkItem> { it.createdAt }
                .thenByDescending { it.updatedAt }
                .thenBy { it.id }
            MarksSortMode.TIME_ASC -> compareBy<UnifiedMarkItem> { it.createdAt }
                .thenBy { it.updatedAt }
                .thenBy { it.id }
            MarksSortMode.CHAPTER_ORDER -> compareBy<UnifiedMarkItem> { chapterIndexResolver(it) }
                .thenBy { it.startBlock }
                .thenBy { it.startUtf16 }
                .thenBy { it.createdAt }
        }
        return filtered.sortedWith(comparator)
    }

    fun toggleSelection(selected: Set<String>, id: String): Set<String> =
        if (id in selected) selected - id else selected + id
}
