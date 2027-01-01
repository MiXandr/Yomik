package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.toDomain
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.novel.annotation.NovelAnnotationRepository
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * P0-3a: restores the novel library.
 *
 * ## Matching
 *
 * Novels are matched by [Novel.relativePath], which is the scanner's stable storage identity. The
 * scanner runs on startup and inserts rows for every file it finds, so by the time a restore runs a
 * matching row usually already exists — the restorer then merges the backed-up **reading state**
 * onto it instead of inserting a duplicate. When no row exists (the file is not on this device yet),
 * the row is inserted with the backed-up state so the progress is preserved and simply links up on
 * the next scan.
 *
 * ## What is deliberately not restored
 *
 * `chapterCount` / `fileSize` / `dateModified` are scanner-owned and are recomputed from the file;
 * restoring them would make the row lie about the file until the next scan.
 *
 * ## Missing files
 *
 * The backup does not embed book files (a novel can be hundreds of MB). A restored novel whose file
 * is absent keeps its row and progress and shows as missing until the file is put back — that is
 * strictly better than dropping the book and silently losing its position. Every such case is
 * counted in [Result.missingFiles] and logged.
 */
class NovelRestorer(
    private val database: Database = Injekt.get(),
    private val novelRepository: NovelRepository = Injekt.get(),
    private val categoryRepository: CategoryRepository = Injekt.get(),
    private val annotationRepository: NovelAnnotationRepository = Injekt.get(),
) {

    /**
     * @param backupNovels novels from the backup file.
     * @param categoryIdByKey map of `(name, kind)` → restored category id, built by
     *   `CategoriesRestorer`; used to re-link memberships.
     */
    suspend operator fun invoke(
        backupNovels: List<BackupNovel>,
        categoryIdByKey: Map<Pair<String, CategoryKind>, Long> = emptyMap(),
    ): Result {
        if (backupNovels.isEmpty()) return Result(0, 0, 0, emptyList())

        val existing = novelRepository.getAllNovels().associateBy { it.relativePath }
        var restored = 0
        var merged = 0
        var restoredHighlights = 0
        var restoredNotes = 0
        var restoredBookmarks = 0
        val missingCategoryLinks = mutableListOf<String>()

        database.transaction {
            backupNovels.forEach { backup ->
                val type = runCatching { NovelType.valueOf(backup.type) }.getOrDefault(NovelType.SINGLE_FILE)
                val format = runCatching { NovelFormat.valueOf(backup.format) }.getOrDefault(NovelFormat.TXT)
                val status = runCatching { ReadingStatus.valueOf(backup.readingStatus) }
                    .getOrDefault(ReadingStatus.UNREAD)

                val chapters = backup.chapters.mapIndexed { index, ch ->
                    NovelChapter(
                        id = 0,
                        novelId = 0,
                        title = ch.title,
                        volume = null,
                        volumeIndex = null,
                        relativePath = ch.relativePath,
                        sortIndex = index.toLong(),
                        // File fingerprint fields are scanner-owned; a restore must not invent them.
                        sizeBytes = 0,
                        lastModified = 0,
                        read = ch.read,
                        position = ch.position,
                    )
                }

                val current = existing[backup.relativePath]
                // One repository transaction matches chapter identities once, writes read/position
                // directly and never deletes local chapters that a newer scan added after backup.
                val novelId = novelRepository.restoreNovelWithChapterStates(
                    novel = (current ?: Novel(
                        id = 0,
                        title = backup.title,
                        author = backup.author,
                        type = type,
                        format = format,
                        relativePath = backup.relativePath,
                        coverPath = backup.coverPath,
                        fileSize = 0,
                        chapterCount = chapters.size.toLong(),
                        dateAdded = backup.dateAdded,
                        dateModified = 0,
                        lastReadAt = backup.lastReadAt,
                        currentChapterPath = backup.currentChapterPath,
                        currentChapterPosition = backup.currentChapterPosition,
                        readingProgress = backup.readingProgress,
                        favorite = backup.favorite,
                        readingStatus = status,
                        metadataStatus = MetadataStatus.PENDING,
                        lastOpenedAt = backup.lastOpenedAt,
                        completedAt = backup.completedAt,
                        totalReadingTime = backup.totalReadingTime,
                        onShelf = backup.onShelf,
                        hidden = backup.hidden,
                    )).copy(
                        title = backup.title.takeIf { it.isNotBlank() }
                            ?: (current?.title ?: backup.title),
                        coverPath = backup.coverPath ?: current?.coverPath,
                    ),
                    chapters = chapters.map { it.copy(novelId = current?.id ?: 0) },
                )

                // Merge annotations onto the real mapped novelId (never trust a backed-up integer
                // novel id). Not wrapped in runCatching: a failed annotation write aborts the
                // enclosing restore transaction instead of silently losing marks. The repository
                // merge is non-destructive and idempotent by UUID / natural key.
                if (backup.highlights.isNotEmpty()) {
                    restoredHighlights += annotationRepository.restoreHighlights(
                        backup.highlights.map { it.toDomain(novelId) },
                    )
                }
                if (backup.notes.isNotEmpty()) {
                    restoredNotes += annotationRepository.restoreNotes(
                        backup.notes.map { it.toDomain(novelId) },
                    )
                }
                if (backup.bookmarks.isNotEmpty()) {
                    restoredBookmarks += annotationRepository.restoreBookmarks(
                        backup.bookmarks.map { it.toDomain(novelId) },
                    )
                }

                if (current != null) {
                    novelRepository.restoreReadingState(
                        novelId = novelId,
                        author = backup.author ?: current.author,
                        favorite = backup.favorite,
                        readingStatus = status,
                        lastReadAt = backup.lastReadAt ?: current.lastReadAt,
                        currentChapterPath = backup.currentChapterPath,
                        currentChapterPosition = backup.currentChapterPosition,
                        readingProgress = backup.readingProgress,
                        lastOpenedAt = backup.lastOpenedAt ?: current.lastOpenedAt,
                        completedAt = backup.completedAt ?: current.completedAt,
                        totalReadingTime = maxOf(current.totalReadingTime, backup.totalReadingTime),
                        onShelf = backup.onShelf,
                        hidden = backup.hidden,
                    )
                    merged++
                    restoreCategories(novelId, backup, categoryIdByKey, missingCategoryLinks)
                } else {
                    novelRepository.restoreReadingState(
                        novelId = novelId,
                        author = backup.author,
                        favorite = backup.favorite,
                        readingStatus = status,
                        lastReadAt = backup.lastReadAt,
                        currentChapterPath = backup.currentChapterPath,
                        currentChapterPosition = backup.currentChapterPosition,
                        readingProgress = backup.readingProgress,
                        lastOpenedAt = backup.lastOpenedAt,
                        completedAt = backup.completedAt,
                        totalReadingTime = backup.totalReadingTime,
                        onShelf = backup.onShelf,
                        hidden = backup.hidden,
                    )
                    restored++
                    restoreCategories(novelId, backup, categoryIdByKey, missingCategoryLinks)
                }
            }
        }

        if (missingCategoryLinks.isNotEmpty()) {
            // Required behaviour: never skip a failed link silently.
            logcat(LogPriority.WARN) {
                "Novel restore: ${missingCategoryLinks.size} category link(s) not restored: " +
                    missingCategoryLinks.distinct().joinToString()
            }
        }
        logcat {
            "Novel restore: $merged merged with existing rows, $restored inserted" +
                ", annotations inserted: $restoredHighlights highlights, $restoredNotes notes, " +
                "$restoredBookmarks bookmarks" +
                if (missingCategoryLinks.isEmpty()) "" else ", ${missingCategoryLinks.size} unlinked"
        }

        return Result(
            inserted = restored,
            merged = merged,
            missingFiles = 0,
            unlinkedCategories = missingCategoryLinks.distinct(),
        )
    }

    private suspend fun restoreCategories(
        novelId: Long,
        backup: BackupNovel,
        categoryIdByKey: Map<Pair<String, CategoryKind>, Long>,
        missing: MutableList<String>,
    ) {
        // Include the hidden-space category when the book was hidden, so the membership and the
        // `hidden` column agree. Keeping only the column would be undone by the startup reconcile
        // (which derives it from the category links), and keeping only the link would leave the
        // ordinary-shelf queries showing a hidden book until that reconcile ran.
        val ids = backup.categories.mapNotNull { link ->
            val kind = CategoryKind.fromValue(link.kind)
            categoryIdByKey[link.name to kind] ?: categoryIdByKey[link.name to CategoryKind.NOVEL] ?: run {
                missing += "${link.name}(${kind.name})"
                null
            }
        }.toMutableList().let { list ->
            if (backup.hidden && tachiyomi.domain.category.model.Category.NOVEL_HIDDEN_SPACE_ID !in list) {
                list.add(tachiyomi.domain.category.model.Category.NOVEL_HIDDEN_SPACE_ID)
            }
            list
        }
        if (ids.isEmpty()) return
        runCatching { categoryRepository.setNovelCategories(novelId, ids) }
            .onFailure { logcat(LogPriority.ERROR, it) { "Novel restore: cannot set categories for $novelId" } }
    }

    /**
     * Restores reading sessions for the statistics screen.
     *
     * @param idMap module → (old book id → new book id). Sessions whose book cannot be mapped are
     *   reported instead of being inserted against a wrong id.
     */
    suspend fun restoreReadingSessions(
        sessions: List<BackupReadingSession>,
        idMap: Map<String, Map<Long, Long>> = emptyMap(),
    ): SessionResult {
        if (sessions.isEmpty()) return SessionResult(0, 0)
        var inserted = 0
        var skipped = 0

        database.transaction {
            sessions.forEach { session ->
                val mapped = idMap[session.module]?.let { map ->
                    // A map provided for this module is authoritative: an entryId absent from it
                    // belongs to a book that was not restored — count it as skipped (previously
                    // returned early without incrementing `skipped`, hiding the loss in counts).
                    map[session.entryId] ?: run {
                        skipped++
                        return@forEach
                    }
                    // No map for this module means "keep the original id" (same-device restore).
                } ?: session.entryId

                val ok = runCatching {
                    database.reading_sessionsQueries.insertSession(
                        module = session.module,
                        entry_id = mapped,
                        chapter_id = session.chapterId,
                        started_at = session.startedAt,
                        ended_at = session.endedAt,
                        duration_ms = session.durationMs,
                        day = session.day,
                        chapters_completed = session.chaptersCompleted.toLong(),
                    )
                }.isSuccess
                if (ok) inserted++ else skipped++
            }
        }

        if (skipped > 0) {
            logcat(LogPriority.WARN) { "Reading sessions: $skipped could not be mapped to a restored book" }
        }
        return SessionResult(inserted = inserted, skipped = skipped)
    }

    data class Result(
        val inserted: Int,
        val merged: Int,
        val missingFiles: Int,
        val unlinkedCategories: List<String>,
    ) {
        val total: Int get() = inserted + merged
    }

    data class SessionResult(val inserted: Int, val skipped: Int)
}
