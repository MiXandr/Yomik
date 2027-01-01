package tachiyomi.domain.novel.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.ReadingStatus

interface NovelRepository {

    // --- Queries (book library / reader UI) ---

    fun getNovelsAsFlow(): Flow<List<Novel>>

    /**
     * 只在书架上的小说（`on_shelf = 1`）。
     *
     * 这是小说书架 / 继续阅读 / 仪表盘统计的唯一取数口径：被「移除书架」的书
     * （`on_shelf = 0`）不会出现在这里，但其行、章节、阅读进度全部保留。
     */
    fun getShelfNovelsAsFlow(): Flow<List<Novel>>

    /**
     * 隐藏空间书架上的小说（`on_shelf = 1 AND hidden = 1`）。
     *
     * 与 [getShelfNovelsAsFlow] 互补：那个查询带 `hidden = 0`（隐藏隔离的默认安全口径），
     * 因此隐藏空间自己的书架必须走这条专用取数，否则读到的永远是空集合。
     */
    fun getHiddenShelfNovelsAsFlow(): Flow<List<Novel>>

    fun getChaptersAsFlow(novelId: Long): Flow<List<NovelChapter>>

    suspend fun getNovelById(id: Long): Novel?

    fun getNovelByIdAsFlow(id: Long): Flow<Novel?>

    // --- Scanner index ---

    suspend fun getAllNovels(): List<Novel>

    suspend fun getAllChapters(): List<NovelChapter>

    /**
     * Inserts [novel] if its [Novel.relativePath] is unknown, otherwise updates only the
     * scanner-owned fields in place, then reconciles [chapters] by relative path so existing
     * chapters keep their id/read/position. Runs in a single transaction.
     */
    suspend fun upsertNovel(novel: Novel, chapters: List<NovelChapter>)

    /**
     * Moves/renames an existing novel to a new [Novel.relativePath] while preserving all
     * reading-state fields, remapping its chapters by content fingerprint so read/position
     * survive the move.
     */
    suspend fun moveNovel(novelId: Long, newNovel: Novel, chapters: List<NovelChapter>)

    /**
     * 重置这本书的**全部阅读进度**（保留书籍与章节索引本身）。
     *
     * 与 [deleteNovel] 的区别：删除会把书从书库移除；重置只把「读到哪」清空 ——
     * 整本进度归零、当前章节位置清空、章节级 read/position 全部清零、状态回到未读，
     * 用户下次打开从第一章开头开始。**只写已有列，不新增 schema。**
     */
    suspend fun resetReadingProgress(novelId: Long)

    suspend fun deleteNovel(novelId: Long)

    /**
     * 有多少条记录引用了这个 `relative_path`（删除文件的引用保护）。
     *
     * 小说的 `relative_path` 是相对 `novel/` 的路径，一条物理条目本该只有一条记录。
     * 历史迁移 / 备份恢复可能造出重复行，此时删文件会让**其它记录**指向不存在的内容 ——
     * 那条记录的阅读进度与章节索引就再也对不上了。删除前必须查这个数，
     * `> 1` 即表示必须拒绝删除文件（而不是连带毁掉别人的数据）。
     */
    suspend fun relativePathReferenceCount(relativePath: String): Long

    /** Removes the entire novel index (novels + chapters), keeping local files untouched. */
    suspend fun clearAll()

    // --- Reading state ---

    /**
     * Saves the **current reading position** and advances the **overall reading progress**.
     *
     * [chapterPath] is the locator for the chapter being opened, [position] is the
     * within-chapter fraction (`0..1`), and [chapterIndex] is the 0-based index of the chapter
     * in the reader's ordered chapter list. For single-file TXT the current-version locator
     * (`#i/<index>`) addresses the chapter directly, so [position] is also within-chapter for
     * that format. Legacy `#@<offset>` records keep their historical whole-file fraction and
     * are only read, never written by this method.
     *
     * 整体进度由实现按 `novel_chapters.read` 计算（已读完章节数 + 阅读前沿章节的章内进度），
     * 并与已保存的历史最高值取较大者；**不再**采用 [chapterIndex] 直接换算出的位置分数。
     * 回看旧章节时只更新 `current_chapter_path/position`，不会降低 `reading_progress`。
     *
     * ## [status] 是**请求值**，不是最终值（P1-2）
     *
     * 阅读器只能从"停在哪一章 / 章内进度"推导状态，它无法知道这本书以前是否已经读完。
     * 因此实现必须把 [status] 当作**建议**，用
     * [tachiyomi.domain.novel.model.ReadingStatusTransition.next] 单调推进后落库：
     *
     *  - 已 `COMPLETED` 的书**不会**因为重新打开、翻几页、退出而回退成 `READING`；
     *  - `completed_at` 只在**首次**进入完成态时写入，位置保存**绝不**清空它；
     *  - 想真正把一本读完的书标记为未完成，必须走 [setReadingStatus] 或
     *    [resetReadingProgress]（用户显式操作），不能靠保存阅读位置"顺便"改状态。
     *
     * 这条契约是数据安全要求，实现方不得绕过。
     */
    suspend fun updateReaderPosition(
        novelId: Long,
        chapterPath: String,
        position: Double,
        chapterIndex: Int,
        status: ReadingStatus,
    )

    suspend fun setFavorite(novelId: Long, favorite: Boolean)

    /**
     * 「移除书架 / 恢复书架」：只改 `on_shelf`。
     *
     * **不删除任何文件**，不清空阅读进度、章节索引、元数据、收藏状态；
     * 之后刷新书库时若原始文件仍存在，扫描器会把该书重新置回书架。
     */
    suspend fun setOnShelf(novelId: Long, onShelf: Boolean)

    /** 扫描器回填：把磁盘上仍存在的书重新置回书架（保留 id / 进度）。 */
    suspend fun markOnShelf(novelIds: List<Long>)

    suspend fun setReadingStatus(novelId: Long, status: ReadingStatus)

    /** Marks the novel as opened (sets `last_opened_at`). */
    suspend fun markOpened(novelId: Long)

    /** Accumulates active reading time in milliseconds. */
    suspend fun addReadingTime(novelId: Long, deltaMs: Long)

    /** Updates optional metadata (title/author/cover) and its parse status. */
    suspend fun updateMetadata(
        novelId: Long,
        title: String,
        author: String?,
        coverPath: String?,
        status: MetadataStatus,
    )

    /** Marks the novel parse/read health status. */
    suspend fun setMetadataStatus(novelId: Long, status: MetadataStatus)

    /**
     * Persists the per-chapter reading state, writing the previously unused `novel_chapters.read`
     * / `novel_chapters.position` columns (existing columns, no schema change).
     *
     * Used by the novel reader to mark the chapter that was just left as read so the reading
     * statistics feature can observe a real `unread -> read` transition. Failures must degrade
     * silently: writing reading state must never break reading itself.
     *
     * @param chapterPath [NovelChapter.relativePath] of the chapter to update.
     * @param position fraction within the chapter, `0.0..1.0`.
     * @param sortIndex when non-null, disambiguates a [chapterPath] shared by several chapters
     * (single-file TXT). It must be the chapter's 0-based position in the reader's chapter list,
     * which is the same index the scanner stored as [NovelChapter.sortIndex].
     * @return true when exactly one chapter row was updated. Returns false when the path is
     * unknown **or ambiguous**: a single-file TXT novel stores every chapter with the same
     * `relative_path`, and in that case no write is performed rather than risking marking the
     * wrong chapter as read.
     */
    suspend fun updateChapterReadState(
        novelId: Long,
        chapterPath: String,
        read: Boolean,
        position: Double,
        sortIndex: Long? = null,
    ): Boolean

    /**
     * Writes the **user-owned** reading state of a novel (backup restore).
     *
     * Deliberately separate from [upsertNovel], which only writes the scanner-owned file-derived
     * fields (title / type / format / path / size / chapter count / modified time). Passing reading
     * state through [upsertNovel] silently drops it — that was a real defect: a restored library
     * came back with zero progress, zero reading time and cleared favorites.
     *
     * @return true when a row was updated.
     */
    suspend fun restoreReadingState(
        novelId: Long,
        author: String?,
        favorite: Boolean,
        readingStatus: tachiyomi.domain.novel.model.ReadingStatus,
        lastReadAt: Long?,
        currentChapterPath: String?,
        currentChapterPosition: Double,
        readingProgress: Double,
        lastOpenedAt: Long?,
        completedAt: Long?,
        totalReadingTime: Long,
        onShelf: Boolean,
        hidden: Boolean,
    ): Boolean

    /**
     * Restores a novel and its backed-up per-chapter `read` / `position` state in one transaction.
     *
     * Differs from [upsertNovel] in three deliberate ways:
     *  1. chapter identity is resolved **once** per chapter and `read` / `position` are written
     *     directly onto the matched row (or into the INSERT for a newly inserted chapter), so
     *     there is no second reconciliation pass that could pair a backup chapter with a wrong row;
     *  2. existing chapter rows that are absent from the backup are **never deleted** — restoring
     *     an older backup onto a newer library must not drop newly added chapters or their state;
     *  3. scanner-owned chapter columns (`sizeBytes` / `lastModified`) of already existing rows are
     *     left untouched instead of being reset to the backup's zero placeholders.
     *
     * An empty [chapters] list leaves existing chapter rows completely untouched (the backup had
     * no chapter section selected). [novel.id] is ignored; the book is matched by
     * [Novel.relativePath].
     *
     * @return the `novels._id` row id, for applying book-level state and category links.
     */
    suspend fun restoreNovelWithChapterStates(
        novel: Novel,
        chapters: List<NovelChapter>,
    ): Long
}
