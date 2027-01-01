package tachiyomi.domain.novel.annotation

import kotlinx.coroutines.flow.Flow

interface NovelAnnotationRepository {

    fun observeHighlights(novelId: Long): Flow<List<NovelHighlight>>

    fun observeNotes(novelId: Long): Flow<List<NovelNoteMark>>

    fun observeBookmarks(novelId: Long): Flow<List<NovelBookmarkMark>>

    /** Saves a highlight, replacing/trimming overlapping ranges in the same transaction. Returns the saved row. */
    suspend fun saveHighlight(
        item: NovelHighlight,
        chapterBlocks: List<AnchorBlock> = emptyList(),
    ): NovelHighlight

    suspend fun updateHighlightColor(id: String, colorArgb: Int): Boolean

    suspend fun deleteHighlights(ids: Collection<String>)

    /** Deletes highlight coverage intersecting [anchor] within [novelId]; notes/bookmarks are never touched. */
    suspend fun deleteHighlightsIntersecting(novelId: Long, anchor: TextAnchorV1)

    /** Inserts or updates one note by its UUID. Never touches highlights. */
    suspend fun upsertNote(item: NovelNoteMark)

    suspend fun getNoteById(id: String): NovelNoteMark?

    suspend fun deleteNote(id: String)

    /** Upserts by UUID, or merges with an existing bookmark at the exact same point. Returns the effective row. */
    suspend fun upsertBookmark(item: NovelBookmarkMark): NovelBookmarkMark

    suspend fun getBookmarkById(id: String): NovelBookmarkMark?

    suspend fun deleteBookmark(id: String)

    /**
     * Non-destructive backup merge: insert missing rows, never delete local rows and never
     * overwrite an existing UUID with an older/equal copy. Deduplicates identical natural keys.
     * Returns number of newly inserted rows.
     */
    suspend fun restoreHighlights(items: List<NovelHighlight>): Int

    suspend fun restoreNotes(items: List<NovelNoteMark>): Int

    suspend fun restoreBookmarks(items: List<NovelBookmarkMark>): Int
}
