package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.novel.model.Novel

/**
 * A novel row in the backup (P0-3a).
 *
 * The audit found the backup format had **no novels at all** (`data/backup` grep for "novel" was
 * empty), so a reinstall or device change permanently lost the novel shelf and every reading
 * position. This model mirrors the `novels` table's user-owned columns.
 *
 * Deliberately excluded: `chapter_count` / `file_size` / `date_modified` are derivable from the
 * file and are re-established by the scanner on the next scan; backing them up would risk restoring
 * stale values over fresh ones.
 *
 * [relativePath] is the file's path relative to the novel root — that is the stable identity of the
 * book, and what the restored row is matched against after the file is placed back by the user.
 */
@Serializable
data class BackupNovel(
    @ProtoNumber(1) val title: String,
    @ProtoNumber(2) val relativePath: String,
    @ProtoNumber(3) val type: String,
    @ProtoNumber(4) val format: String,
    @ProtoNumber(5) val author: String? = null,
    @ProtoNumber(6) val coverPath: String? = null,
    @ProtoNumber(7) val dateAdded: Long = 0,
    @ProtoNumber(8) val favorite: Boolean = false,
    @ProtoNumber(9) val readingStatus: String = "UNREAD",
    @ProtoNumber(10) val currentChapterPath: String? = null,
    @ProtoNumber(11) val currentChapterPosition: Double = 0.0,
    @ProtoNumber(12) val readingProgress: Double = 0.0,
    @ProtoNumber(13) val lastReadAt: Long? = null,
    @ProtoNumber(14) val lastOpenedAt: Long? = null,
    @ProtoNumber(15) val completedAt: Long? = null,
    @ProtoNumber(16) val totalReadingTime: Long = 0,
    @ProtoNumber(17) val onShelf: Boolean = true,
    /** Category names this novel belonged to; resolved against the restored categories. */
    @ProtoNumber(18) val categories: List<BackupNovelCategoryLink> = emptyList(),
    /** Read/position state per chapter, keyed by chapter path. */
    @ProtoNumber(19) val chapters: List<BackupNovelChapter> = emptyList(),
    /**
     * Whether the book belonged to the novel hidden space.
     *
     * Added so a restore puts it back where it was. Without it a hidden book reappeared on the
     * ordinary shelf after a restore — the isolation held, but the user's placement was lost.
     */
    @ProtoNumber(20) val hidden: Boolean = false,
    /**
     * Novel annotations. Nested under [BackupNovel] so they are only ever exported or restored
     * together with the novel itself, and older builds ignore tags 21–23.
     */
    @ProtoNumber(21) val highlights: List<BackupNovelHighlight> = emptyList(),
    @ProtoNumber(22) val notes: List<BackupNovelNote> = emptyList(),
    @ProtoNumber(23) val bookmarks: List<BackupNovelBookmark> = emptyList(),
)

/** A novel's membership in a category (by name, resolved on restore). */
@Serializable
data class BackupNovelCategoryLink(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val kind: Long = 0,
)

/** Per-chapter reading state for a novel. */
@Serializable
data class BackupNovelChapter(
    @ProtoNumber(1) val relativePath: String,
    @ProtoNumber(2) val title: String = "",
    @ProtoNumber(3) val read: Boolean = false,
    @ProtoNumber(4) val position: Double = 0.0,
    @ProtoNumber(5) val lastReadAt: Long? = null,
)

/**
 * A reading session (P0-3a).
 *
 * `reading_sessions` drives the statistics screen. It was not in the backup either, so "reading
 * time" could never survive a device change — the audit called this out explicitly.
 *
 * [entryId] is the module-local book id. Because ids are reassigned on restore, the restorer
 * translates it through the id map built while restoring novels/manga; sessions whose book no
 * longer exists are reported rather than silently dropped.
 */
@Serializable
data class BackupReadingSession(
    @ProtoNumber(1) val module: String,
    @ProtoNumber(2) val entryId: Long,
    @ProtoNumber(3) val chapterId: Long? = null,
    @ProtoNumber(4) val startedAt: Long,
    @ProtoNumber(5) val endedAt: Long,
    @ProtoNumber(6) val durationMs: Long,
    @ProtoNumber(7) val day: Long,
    @ProtoNumber(8) val chaptersCompleted: Int = 0,
)

/** Maps a domain [Novel] to its backup form. */
fun novelToBackup(
    novel: Novel,
    categories: List<BackupNovelCategoryLink> = emptyList(),
    chapters: List<BackupNovelChapter> = emptyList(),
    highlights: List<BackupNovelHighlight> = emptyList(),
    notes: List<BackupNovelNote> = emptyList(),
    bookmarks: List<BackupNovelBookmark> = emptyList(),
): BackupNovel = BackupNovel(
    title = novel.title,
    relativePath = novel.relativePath,
    type = novel.type.name,
    format = novel.format.name,
    author = novel.author,
    coverPath = novel.coverPath,
    dateAdded = novel.dateAdded,
    favorite = novel.favorite,
    readingStatus = novel.readingStatus.name,
    currentChapterPath = novel.currentChapterPath,
    currentChapterPosition = novel.currentChapterPosition,
    readingProgress = novel.readingProgress,
    lastReadAt = novel.lastReadAt,
    lastOpenedAt = novel.lastOpenedAt,
    completedAt = novel.completedAt,
    totalReadingTime = novel.totalReadingTime,
    onShelf = novel.onShelf,
    hidden = novel.hidden,
    categories = categories,
    chapters = chapters,
    highlights = highlights,
    notes = notes,
    bookmarks = bookmarks,
)
