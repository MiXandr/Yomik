package tachiyomi.data.novel.annotation

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.novel.annotation.HighlightRangeMath
import tachiyomi.domain.novel.annotation.NovelAnnotationRepository
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.TextAnchorV1

class NovelAnnotationRepositoryImpl(
    private val database: Database,
) : NovelAnnotationRepository {

    override fun observeHighlights(novelId: Long): Flow<List<NovelHighlight>> =
        database.novel_highlightsQueries
            .getByNovelId(novelId, ::mapHighlight)
            .subscribeToList()

    override fun observeNotes(novelId: Long): Flow<List<NovelNoteMark>> =
        database.novel_notesQueries
            .getByNovelId(novelId, ::mapNote)
            .subscribeToList()

    override fun observeBookmarks(novelId: Long): Flow<List<NovelBookmarkMark>> =
        database.novel_bookmarksQueries
            .getByNovelId(novelId, ::mapBookmark)
            .subscribeToList()

    override suspend fun saveHighlight(
        item: NovelHighlight,
        chapterBlocks: List<tachiyomi.domain.novel.annotation.AnchorBlock>,
    ): NovelHighlight =
        database.transactionWithResult {
            val queries = database.novel_highlightsQueries
            val newRange = item.anchor.toBlockRange()
            val chapterRows = queries
                .getByNovelIdAndChapterKey(item.novelId, item.anchor.chapterKey, ::mapHighlight)
                .awaitAsList()
            val existingById = chapterRows.associateBy { it.id }

            val plan = HighlightRangeMath.normalizeForInsert(
                existing = chapterRows.map {
                    HighlightRangeMath.ColoredRange(
                        id = it.id,
                        range = it.anchor.toBlockRange(),
                        colorArgb = it.colorArgb,
                    )
                },
                newRange = newRange,
                newId = item.id,
                newColorArgb = item.colorArgb,
            )

            if (plan.deleteIds.isNotEmpty()) {
                queries.deleteByIds(plan.deleteIds)
            }

            plan.retained.forEach { fragment ->
                val source = existingById[fragment.sourceId] ?: return@forEach
                val row = source.copy(
                    id = fragment.id,
                    colorArgb = fragment.colorArgb,
                    updatedAt = item.updatedAt,
                    anchor = source.anchor.withRange(fragment.range, chapterBlocks),
                )
                upsertHighlightRow(row)
            }

            upsertHighlightRow(
                item.copy(
                    id = plan.main.id,
                    colorArgb = plan.main.colorArgb,
                    anchor = item.anchor.withRange(plan.main.range, chapterBlocks),
                ),
            )

            queries.getById(plan.main.id, ::mapHighlight).awaitAsOne()
        }

    override suspend fun updateHighlightColor(id: String, colorArgb: Int): Boolean =
        database.transactionWithResult {
            val queries = database.novel_highlightsQueries
            val existing = queries.getById(id, ::mapHighlight).awaitAsOneOrNull()
            if (existing == null) {
                false
            } else {
                queries.updateColor(colorArgb = colorArgb.toLong(), updatedAt = System.currentTimeMillis(), id = id)
                true
            }
        }

    override suspend fun deleteHighlights(ids: Collection<String>) {
        if (ids.isEmpty()) return
        database.novel_highlightsQueries.deleteByIds(ids.toList())
    }

    override suspend fun deleteHighlightsIntersecting(novelId: Long, anchor: TextAnchorV1) {
        val target = anchor.toBlockRange()
        if (!HighlightRangeMath.isValidNonEmpty(target)) return

        database.transaction {
            val queries = database.novel_highlightsQueries
            val candidates = queries
                .getByNovelIdAndChapterKey(novelId, anchor.chapterKey, ::mapHighlight)
                .awaitAsList()
            val idsToDelete = candidates
                .filter { HighlightRangeMath.overlaps(it.anchor.toBlockRange(), target) }
                .map { it.id }
            if (idsToDelete.isNotEmpty()) {
                queries.deleteByIds(idsToDelete)
            }
        }
    }

    override suspend fun upsertNote(item: NovelNoteMark) {
        database.transaction {
            upsertNoteRow(item)
        }
    }

    override suspend fun getNoteById(id: String): NovelNoteMark? =
        database.novel_notesQueries.getById(id, ::mapNote).awaitAsOneOrNull()

    override suspend fun deleteNote(id: String) {
        database.novel_notesQueries.deleteById(id)
    }

    override suspend fun upsertBookmark(item: NovelBookmarkMark): NovelBookmarkMark =
        database.transactionWithResult {
            val queries = database.novel_bookmarksQueries
            val byId = queries.getById(item.id, ::mapBookmark).awaitAsOneOrNull()
            val effective = if (byId != null) {
                item
            } else {
                val samePoint = queries
                    .getByExactPoint(
                        item.novelId,
                        item.anchor.chapterKey,
                        item.anchor.startBlock.toLong(),
                        item.anchor.startUtf16.toLong(),
                        ::mapBookmark,
                    )
                    .awaitAsOneOrNull()
                if (samePoint != null) {
                    item.copy(id = samePoint.id, createdAt = samePoint.createdAt)
                } else {
                    item
                }
            }
            upsertBookmarkRow(effective)
            queries.getById(effective.id, ::mapBookmark).awaitAsOne()
        }

    override suspend fun getBookmarkById(id: String): NovelBookmarkMark? =
        database.novel_bookmarksQueries.getById(id, ::mapBookmark).awaitAsOneOrNull()

    override suspend fun deleteBookmark(id: String) {
        database.novel_bookmarksQueries.deleteById(id)
    }

    override suspend fun restoreHighlights(items: List<NovelHighlight>): Int {
        if (items.isEmpty()) return 0
        return database.transactionWithResult {
            var insertedCount = 0
            val queries = database.novel_highlightsQueries
            for (group in items.groupBy { it.novelId }.values) {
                val existing = queries.getByNovelId(group.first().novelId, ::mapHighlight).awaitAsList()
                val knownIds = existing.mapTo(mutableSetOf()) { it.id }
                val knownKeys = existing.mapTo(mutableSetOf()) { highlightNaturalKey(it) }

                for (item in group) {
                    val naturalKey = highlightNaturalKey(item)
                    if (item.id in knownIds || naturalKey in knownKeys) continue
                    insertHighlightOrIgnore(item)
                    knownIds += item.id
                    knownKeys += naturalKey
                    insertedCount++
                }
            }
            insertedCount
        }
    }

    override suspend fun restoreNotes(items: List<NovelNoteMark>): Int {
        if (items.isEmpty()) return 0
        return database.transactionWithResult {
            var insertedCount = 0
            val queries = database.novel_notesQueries
            for (group in items.groupBy { it.novelId }.values) {
                val existing = queries.getByNovelId(group.first().novelId, ::mapNote).awaitAsList()
                val knownIds = existing.mapTo(mutableSetOf()) { it.id }
                val knownKeys = existing.mapTo(mutableSetOf()) { noteNaturalKey(it) }

                for (item in group) {
                    val naturalKey = noteNaturalKey(item)
                    if (item.id in knownIds || naturalKey in knownKeys) continue
                    insertNoteOrIgnore(item)
                    knownIds += item.id
                    knownKeys += naturalKey
                    insertedCount++
                }
            }
            insertedCount
        }
    }

    override suspend fun restoreBookmarks(items: List<NovelBookmarkMark>): Int {
        if (items.isEmpty()) return 0
        return database.transactionWithResult {
            var insertedCount = 0
            val queries = database.novel_bookmarksQueries
            for (group in items.groupBy { it.novelId }.values) {
                val existing = queries.getByNovelId(group.first().novelId, ::mapBookmark).awaitAsList()
                val knownIds = existing.mapTo(mutableSetOf()) { it.id }
                val knownKeys = existing.mapTo(mutableSetOf()) { bookmarkNaturalKey(it) }

                for (item in group) {
                    val naturalKey = bookmarkNaturalKey(item)
                    if (item.id in knownIds || naturalKey in knownKeys) continue
                    insertBookmarkOrIgnore(item)
                    knownIds += item.id
                    knownKeys += naturalKey
                    insertedCount++
                }
            }
            insertedCount
        }
    }

    private fun TextAnchorV1.toBlockRange() = HighlightRangeMath.BlockRange(
        startBlock = startBlock,
        startUtf16 = startUtf16,
        endBlock = endBlock,
        endUtf16 = endUtf16,
    )

    private fun TextAnchorV1.withRange(
        range: HighlightRangeMath.BlockRange,
        chapterBlocks: List<tachiyomi.domain.novel.annotation.AnchorBlock>,
    ) = if (chapterBlocks.isNotEmpty()) {
        tachiyomi.domain.novel.annotation.AnchorQuoteBuilder.forRange(this, range, chapterBlocks)
    } else {
        copy(
            startBlock = range.startBlock,
            startUtf16 = range.startUtf16,
            endBlock = range.endBlock,
            endUtf16 = range.endUtf16,
        )
    }

    private fun highlightNaturalKey(item: NovelHighlight) = HighlightNaturalKey(
        novelId = item.novelId,
        chapterKey = item.anchor.chapterKey,
        startBlock = item.anchor.startBlock,
        startUtf16 = item.anchor.startUtf16,
        endBlock = item.anchor.endBlock,
        endUtf16 = item.anchor.endUtf16,
        colorArgb = item.colorArgb,
    )

    private fun noteNaturalKey(item: NovelNoteMark) = NoteNaturalKey(
        novelId = item.novelId,
        chapterKey = item.anchor.chapterKey,
        startBlock = item.anchor.startBlock,
        startUtf16 = item.anchor.startUtf16,
        endBlock = item.anchor.endBlock,
        endUtf16 = item.anchor.endUtf16,
        noteText = item.noteText,
    )

    private fun bookmarkNaturalKey(item: NovelBookmarkMark) = BookmarkNaturalKey(
        novelId = item.novelId,
        chapterKey = item.anchor.chapterKey,
        startBlock = item.anchor.startBlock,
        startUtf16 = item.anchor.startUtf16,
    )

    private data class HighlightNaturalKey(
        val novelId: Long,
        val chapterKey: String,
        val startBlock: Int,
        val startUtf16: Int,
        val endBlock: Int,
        val endUtf16: Int,
        val colorArgb: Int,
    )

    private data class NoteNaturalKey(
        val novelId: Long,
        val chapterKey: String,
        val startBlock: Int,
        val startUtf16: Int,
        val endBlock: Int,
        val endUtf16: Int,
        val noteText: String,
    )

    private data class BookmarkNaturalKey(
        val novelId: Long,
        val chapterKey: String,
        val startBlock: Int,
        val startUtf16: Int,
    )

    private suspend fun upsertHighlightRow(row: NovelHighlight) {
        val a = row.anchor
        database.novel_highlightsQueries.upsert(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            colorArgb = row.colorArgb.toLong(),
        )
    }

    private suspend fun insertHighlightOrIgnore(row: NovelHighlight) {
        val a = row.anchor
        database.novel_highlightsQueries.insertOrIgnore(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            colorArgb = row.colorArgb.toLong(),
        )
    }

    private suspend fun upsertNoteRow(row: NovelNoteMark) {
        val a = row.anchor
        database.novel_notesQueries.upsert(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            noteText = row.noteText,
            colorArgb = row.colorArgb?.toLong(),
        )
    }

    private suspend fun insertNoteOrIgnore(row: NovelNoteMark) {
        val a = row.anchor
        database.novel_notesQueries.insertOrIgnore(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            noteText = row.noteText,
            colorArgb = row.colorArgb?.toLong(),
        )
    }

    private suspend fun upsertBookmarkRow(row: NovelBookmarkMark) {
        val a = row.anchor
        database.novel_bookmarksQueries.upsert(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            title = row.title,
            remark = row.remark,
            colorArgb = row.colorArgb.toLong(),
        )
    }

    private suspend fun insertBookmarkOrIgnore(row: NovelBookmarkMark) {
        val a = row.anchor
        database.novel_bookmarksQueries.insertOrIgnore(
            id = row.id,
            novelId = row.novelId,
            chapterKey = a.chapterKey,
            contentRef = a.contentRef,
            chapterIndexHint = a.chapterIndexHint.toLong(),
            chapterTitleSnapshot = a.chapterTitleSnapshot,
            startBlock = a.startBlock.toLong(),
            startUtf16 = a.startUtf16.toLong(),
            endBlock = a.endBlock.toLong(),
            endUtf16 = a.endUtf16.toLong(),
            quoteText = a.quoteText,
            quoteTail = a.quoteTail,
            quoteLength = a.quoteLength.toLong(),
            quoteHash = a.quoteHash,
            contextBefore = a.contextBefore,
            contextAfter = a.contextAfter,
            startElementId = a.startElementId,
            endElementId = a.endElementId,
            fallbackFraction = a.fallbackFraction.toDouble(),
            sourceSize = a.sourceSize,
            sourceMtime = a.sourceMtime,
            anchorVersion = a.version.toLong(),
            createdAt = row.createdAt,
            updatedAt = row.updatedAt,
            title = row.title,
            remark = row.remark,
            colorArgb = row.colorArgb.toLong(),
        )
    }
}

private fun mapHighlight(
    id: String,
    novel_id: Long,
    chapter_key: String,
    content_ref: String?,
    chapter_index_hint: Long,
    chapter_title_snapshot: String,
    start_block: Long,
    start_utf16: Long,
    end_block: Long,
    end_utf16: Long,
    quote_text: String,
    quote_tail: String,
    quote_length: Long,
    quote_hash: String,
    context_before: String,
    context_after: String,
    start_element_id: String?,
    end_element_id: String?,
    fallback_fraction: Double,
    source_size: Long,
    source_mtime: Long,
    anchor_version: Long,
    created_at: Long,
    updated_at: Long,
    color_argb: Long,
): NovelHighlight = NovelHighlight(
    id = id,
    novelId = novel_id,
    anchor = mapAnchor(
        chapterKey = chapter_key,
        contentRef = content_ref,
        chapterIndexHint = chapter_index_hint,
        chapterTitleSnapshot = chapter_title_snapshot,
        startBlock = start_block,
        startUtf16 = start_utf16,
        endBlock = end_block,
        endUtf16 = end_utf16,
        quoteText = quote_text,
        quoteTail = quote_tail,
        quoteLength = quote_length,
        quoteHash = quote_hash,
        contextBefore = context_before,
        contextAfter = context_after,
        startElementId = start_element_id,
        endElementId = end_element_id,
        fallbackFraction = fallback_fraction,
        sourceSize = source_size,
        sourceMtime = source_mtime,
        anchorVersion = anchor_version,
    ),
    colorArgb = color_argb.toInt(),
    createdAt = created_at,
    updatedAt = updated_at,
)

private fun mapNote(
    id: String,
    novel_id: Long,
    chapter_key: String,
    content_ref: String?,
    chapter_index_hint: Long,
    chapter_title_snapshot: String,
    start_block: Long,
    start_utf16: Long,
    end_block: Long,
    end_utf16: Long,
    quote_text: String,
    quote_tail: String,
    quote_length: Long,
    quote_hash: String,
    context_before: String,
    context_after: String,
    start_element_id: String?,
    end_element_id: String?,
    fallback_fraction: Double,
    source_size: Long,
    source_mtime: Long,
    anchor_version: Long,
    created_at: Long,
    updated_at: Long,
    note_text: String,
    color_argb: Long?,
): NovelNoteMark = NovelNoteMark(
    id = id,
    novelId = novel_id,
    anchor = mapAnchor(
        chapterKey = chapter_key,
        contentRef = content_ref,
        chapterIndexHint = chapter_index_hint,
        chapterTitleSnapshot = chapter_title_snapshot,
        startBlock = start_block,
        startUtf16 = start_utf16,
        endBlock = end_block,
        endUtf16 = end_utf16,
        quoteText = quote_text,
        quoteTail = quote_tail,
        quoteLength = quote_length,
        quoteHash = quote_hash,
        contextBefore = context_before,
        contextAfter = context_after,
        startElementId = start_element_id,
        endElementId = end_element_id,
        fallbackFraction = fallback_fraction,
        sourceSize = source_size,
        sourceMtime = source_mtime,
        anchorVersion = anchor_version,
    ),
    noteText = note_text,
    colorArgb = color_argb?.toInt(),
    createdAt = created_at,
    updatedAt = updated_at,
)

private fun mapBookmark(
    id: String,
    novel_id: Long,
    chapter_key: String,
    content_ref: String?,
    chapter_index_hint: Long,
    chapter_title_snapshot: String,
    start_block: Long,
    start_utf16: Long,
    end_block: Long,
    end_utf16: Long,
    quote_text: String,
    quote_tail: String,
    quote_length: Long,
    quote_hash: String,
    context_before: String,
    context_after: String,
    start_element_id: String?,
    end_element_id: String?,
    fallback_fraction: Double,
    source_size: Long,
    source_mtime: Long,
    anchor_version: Long,
    created_at: Long,
    updated_at: Long,
    title: String,
    remark: String,
    color_argb: Long,
): NovelBookmarkMark = NovelBookmarkMark(
    id = id,
    novelId = novel_id,
    anchor = mapAnchor(
        chapterKey = chapter_key,
        contentRef = content_ref,
        chapterIndexHint = chapter_index_hint,
        chapterTitleSnapshot = chapter_title_snapshot,
        startBlock = start_block,
        startUtf16 = start_utf16,
        endBlock = end_block,
        endUtf16 = end_utf16,
        quoteText = quote_text,
        quoteTail = quote_tail,
        quoteLength = quote_length,
        quoteHash = quote_hash,
        contextBefore = context_before,
        contextAfter = context_after,
        startElementId = start_element_id,
        endElementId = end_element_id,
        fallbackFraction = fallback_fraction,
        sourceSize = source_size,
        sourceMtime = source_mtime,
        anchorVersion = anchor_version,
    ),
    title = title,
    remark = remark,
    createdAt = created_at,
    updatedAt = updated_at,
    colorArgb = color_argb.toInt(),
)

private fun mapAnchor(
    chapterKey: String,
    contentRef: String?,
    chapterIndexHint: Long,
    chapterTitleSnapshot: String,
    startBlock: Long,
    startUtf16: Long,
    endBlock: Long,
    endUtf16: Long,
    quoteText: String,
    quoteTail: String,
    quoteLength: Long,
    quoteHash: String,
    contextBefore: String,
    contextAfter: String,
    startElementId: String?,
    endElementId: String?,
    fallbackFraction: Double,
    sourceSize: Long,
    sourceMtime: Long,
    anchorVersion: Long,
): TextAnchorV1 = TextAnchorV1(
    version = anchorVersion.toInt(),
    chapterKey = chapterKey,
    contentRef = contentRef,
    chapterIndexHint = chapterIndexHint.toInt(),
    chapterTitleSnapshot = chapterTitleSnapshot,
    startBlock = startBlock.toInt(),
    startUtf16 = startUtf16.toInt(),
    endBlock = endBlock.toInt(),
    endUtf16 = endUtf16.toInt(),
    quoteText = quoteText,
    quoteTail = quoteTail,
    quoteLength = quoteLength.toInt(),
    quoteHash = quoteHash,
    contextBefore = contextBefore,
    contextAfter = contextAfter,
    startElementId = startElementId,
    endElementId = endElementId,
    fallbackFraction = fallbackFraction.toFloat(),
    sourceSize = sourceSize,
    sourceMtime = sourceMtime,
)
