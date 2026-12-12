package tachiyomi.domain.novel.model

/**
 * A novel (book) in the local novel library, together with its reading state.
 *
 * Filesystem-derived fields (title, type, format, relativePath, fileSize, chapterCount,
 * dateModified) are owned by the scanner and refreshed on every scan. Reading-state fields
 * (author, coverPath, lastReadAt, currentChapterPath, currentChapterPosition, readingProgress,
 * favorite, readingStatus, metadataStatus) are owned by the reader/user and are preserved
 * across scans, including rename/move of the underlying file or directory.
 *
 * [relativePath] is the stable storage identity, always relative to the `novel/` directory
 * using `/` separators. [currentChapterPath] references the last-read chapter by its own
 * [NovelChapter.relativePath] so it survives chapter re-insertions during scans.
 */
data class Novel(
    val id: Long,
    val title: String,
    val author: String?,
    val type: NovelType,
    val format: NovelFormat,
    val relativePath: String,
    val coverPath: String?,
    val fileSize: Long,
    val chapterCount: Long,
    val dateAdded: Long,
    val dateModified: Long,
    val lastReadAt: Long?,
    val currentChapterPath: String?,
    val currentChapterPosition: Double,
    val readingProgress: Double,
    val favorite: Boolean,
    val readingStatus: ReadingStatus,
    val metadataStatus: MetadataStatus,
    val lastOpenedAt: Long?,
    val completedAt: Long?,
    val totalReadingTime: Long,
    /**
     * 是否在书架上（对应 `novels.on_shelf`）。
     *
     * `true` = 正常出现在书架。
     * `false` = 用户执行过「移除书架」：书籍行、章节行、阅读进度、元数据、文件全部保留，
     * 只是不在书架展示；扫描器发现原始文件仍存在时会重新置回 `true`（刷新即恢复）。
     *
     * 注意：它与 [favorite]（收藏筛选维度）是两个独立概念，互不影响。
     */
    val onShelf: Boolean = true,

    /**
     * P0-1: true when this novel belongs to the novel hidden space.
     *
     * Mirrors the `hidden` column (migration 19); the shelf query and full-text search filter on
     * it so ordinary surfaces are safe by default.
     */
    val hidden: Boolean = false,
)

enum class NovelType {
    SINGLE_FILE,
    DIRECTORY,
}

enum class NovelFormat {
    TXT,
    EPUB,
    PDF,
    MOBI,
    AZW3,
    UMD,
}

/**
 * Explicit reading state of a novel. Updated automatically from reading behavior, but can also
 * be set manually via the repository for future UI support.
 */
enum class ReadingStatus {
    UNREAD,
    READING,
    COMPLETED,
}

/**
 * Tracks whether optional metadata (author, cover, ...) has been parsed from the source file.
 * TXT files carry no embedded metadata, so they stay [PENDING] until a sidecar/parser exists.
 */
enum class MetadataStatus {
    PENDING,
    PARSED,
    FAILED,
}
