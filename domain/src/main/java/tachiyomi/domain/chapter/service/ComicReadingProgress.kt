package tachiyomi.domain.chapter.service

/**
 * One chapter's contribution to a comic's overall reading progress.
 *
 * [lastPageRead] is the zero-based index persisted by the reader (0 means either unopened or
 * the first page, so it is not counted as within-chapter progress). [pageCount] is optional
 * because local archive page counts are resolved asynchronously; when it is unknown only the
 * completed/not-completed state is counted and no fraction is invented.
 */
data class ComicProgressChapter(
    val read: Boolean,
    val lastPageRead: Long,
    val pageCount: Int? = null,
)

/**
 * Overall comic reading progress (0..1), matching the chapter-based semantics used by novels:
 *
 *     completed chapters + within-chapter pages of unread chapters
 *     -------------------------------------------------------------
 *                        total chapters
 *
 * - All unread chapters are 0.0 (never a fixed placeholder value).
 * - A chapter counts as 1.0 only when its persisted `read` flag is true.
 * - For an unread chapter with a known page count, `lastPageRead + 1` pages are credited.
 *   Unknown page counts contribute 0.0 instead of guessing.
 * - With at least one unread chapter, the result is capped below 1.0 so a half-saved final
 *   chapter cannot briefly claim "100%". Marking the last chapter read returns exactly 1.0.
 */
fun comicReadingProgress(chapters: List<ComicProgressChapter>): Double {
    if (chapters.isEmpty()) return 0.0

    val readCount = chapters.count { it.read }
    if (readCount >= chapters.size) return 1.0

    val partial = chapters.sumOf { chapter ->
        if (chapter.read || chapter.lastPageRead <= 0L) {
            0.0
        } else {
            val totalPages = chapter.pageCount?.takeIf { it > 0 } ?: return@sumOf 0.0
            ((chapter.lastPageRead + 1).toDouble() / totalPages.toDouble()).coerceIn(0.0, 1.0)
        }
    }

    val progress = (readCount + partial) / chapters.size.toDouble()
    return progress.coerceIn(0.0, 0.999)
}
