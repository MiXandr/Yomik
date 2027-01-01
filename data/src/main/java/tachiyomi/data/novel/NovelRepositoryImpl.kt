package tachiyomi.data.novel

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOneOrNull
import tachiyomi.domain.novel.content.ChapterIdentityResolver
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.model.ReadingStatusTransition
import tachiyomi.domain.novel.repository.NovelRepository

class NovelRepositoryImpl(
    private val database: Database,
) : NovelRepository {

    override fun getNovelsAsFlow(): Flow<List<Novel>> {
        return database.novelsQueries
            .getNovels(NovelMapper::mapNovel)
            .subscribeToList()
    }

    override fun getShelfNovelsAsFlow(): Flow<List<Novel>> {
        return database.novelsQueries
            .getShelfNovels(NovelMapper::mapNovel)
            .subscribeToList()
    }

    /** 隐藏空间书架：与 [getShelfNovelsAsFlow] 互补，只取 `hidden = 1`。 */
    override fun getHiddenShelfNovelsAsFlow(): Flow<List<Novel>> {
        return database.novelsQueries
            .getHiddenShelfNovels(NovelMapper::mapNovel)
            .subscribeToList()
    }

    override fun getChaptersAsFlow(novelId: Long): Flow<List<NovelChapter>> {
        return database.novel_chaptersQueries
            .getChaptersByNovelId(novelId, NovelMapper::mapChapter)
            .subscribeToList()
    }

    override suspend fun getNovelById(id: Long): Novel? {
        return database.novelsQueries
            .getNovelById(id, NovelMapper::mapNovel)
            .awaitAsOneOrNull()
    }

    override fun getNovelByIdAsFlow(id: Long): Flow<Novel?> {
        return database.novelsQueries
            .getNovelById(id, NovelMapper::mapNovel)
            .subscribeToOneOrNull()
    }

    override suspend fun getAllNovels(): List<Novel> {
        return database.novelsQueries
            .getAllNovels(NovelMapper::mapNovel)
            .awaitAsList()
    }

    override suspend fun getAllChapters(): List<NovelChapter> {
        return database.novel_chaptersQueries
            .getAllChapters(NovelMapper::mapChapter)
            .awaitAsList()
    }

    override suspend fun upsertNovel(novel: Novel, chapters: List<NovelChapter>) {
        database.transaction {
            val existingId = database.novelsQueries
                .getNovelByRelativePath(novel.relativePath, NovelMapper::mapNovel)
                .awaitAsOneOrNull()
                ?.id

            val novelId = if (existingId != null) {
                database.novelsQueries.updateFromScan(
                    title = novel.title,
                    type = novel.type.name,
                    format = novel.format.name,
                    relativePath = novel.relativePath,
                    coverPath = novel.coverPath,
                    fileSize = novel.fileSize,
                    chapterCount = novel.chapterCount,
                    dateModified = novel.dateModified,
                    novelId = existingId,
                )
                existingId
            } else {
                database.novelsQueries.insertReturningId(
                    title = novel.title,
                    type = novel.type.name,
                    format = novel.format.name,
                    relativePath = novel.relativePath,
                    coverPath = novel.coverPath,
                    fileSize = novel.fileSize,
                    chapterCount = novel.chapterCount,
                    dateAdded = novel.dateAdded,
                    dateModified = novel.dateModified,
                ).awaitAsOne()
            }

            reconcileChapters(novelId, chapters, byContent = false)
        }
    }

    override suspend fun moveNovel(novelId: Long, newNovel: Novel, chapters: List<NovelChapter>) {
        database.transaction {
            val existing = database.novelsQueries
                .getNovelById(novelId, NovelMapper::mapNovel)
                .awaitAsOne()

            database.novelsQueries.updateFromScan(
                title = newNovel.title,
                type = newNovel.type.name,
                format = newNovel.format.name,
                relativePath = newNovel.relativePath,
                coverPath = newNovel.coverPath,
                fileSize = newNovel.fileSize,
                chapterCount = newNovel.chapterCount,
                dateModified = newNovel.dateModified,
                novelId = novelId,
            )

            val pathMap = reconcileChapters(novelId, chapters, byContent = true)

            // Keep the current-chapter reference consistent with the new paths.
            existing.currentChapterPath?.let { oldPath ->
                pathMap[oldPath]?.let { newPath ->
                    database.novelsQueries.updateCurrentChapterPath(newPath, novelId)
                }
            }
        }
    }

    override suspend fun resetReadingProgress(novelId: Long) {
        // 单事务：整本进度与章节级状态必须一起归零，否则会出现"书显示 0% 但章节还是已读"。
        database.transaction {
            database.novelsQueries.resetReadingProgress(novelId)
            database.novel_chaptersQueries.resetReadStateByNovel(novelId)
        }
    }

    override suspend fun deleteNovel(novelId: Long) {
        database.novelsQueries.deleteNovel(novelId)
    }

    override suspend fun relativePathReferenceCount(relativePath: String): Long {
        return database.novelsQueries.countNovelsByRelativePath(relativePath).awaitAsOne()
    }

    override suspend fun clearAll() {
        database.novelsQueries.deleteAllNovels()
    }

    override suspend fun updateReaderPosition(
        novelId: Long,
        chapterPath: String,
        position: Double,
        chapterIndex: Int,
        status: ReadingStatus,
    ) {
        // P1-2: the reader can only *derive* a status from where it currently is, so the value it
        // passes is a request, not a verdict. Writing it verbatim (and clearing `completed_at`
        // whenever it was not COMPLETED) is what made a finished book lose its completion time
        // the moment it was reopened. Resolve the transition against the stored status instead,
        // inside one transaction so status and completed_at can never disagree.
        database.transaction {
            val stored = database.novelsQueries
                .getNovelById(novelId, NovelMapper::mapNovel)
                .awaitAsOneOrNull()

            // Row vanished (deleted concurrently): nothing to update, and we must not
            // re-create it from a stale in-memory novel.
            if (stored == null) return@transaction

            val resolved = ReadingStatusTransition.next(stored.readingStatus, status)
            val chapters = database.novel_chaptersQueries
                .getChaptersByNovelId(novelId, NovelMapper::mapChapter)
                .awaitAsList()
            val storedProgress = if (stored.readingProgress.isFinite()) {
                stored.readingProgress.coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val current = chapters.getOrNull(chapterIndex)
            val firstUnread = chapters.indexOfFirst { !it.read }.takeIf { it >= 0 }
            val nextProgress = NovelProgress.nextOverall(
                storedProgress = storedProgress,
                readChapterCount = chapters.count { it.read },
                chapterCount = chapters.size,
                firstUnreadChapterIndex = firstUnread,
                currentChapterIndex = chapterIndex,
                currentFraction = position.toFloat(),
                // 章节表与阅读器章节表对不上时，不把未知章节当作阅读前沿来增加进度。
                currentChapterRead = current?.read ?: true,
            )

            database.novelsQueries.updateReadingState(
                lastReadAt = System.currentTimeMillis(),
                currentChapterPath = chapterPath,
                currentChapterPosition = position,
                readingProgress = nextProgress,
                readingStatus = resolved.name,
                novelId = novelId,
            )

            // Only the first crossing into COMPLETED stamps the time; repeated saves keep the
            // original timestamp, and no save path can null it out.
            if (ReadingStatusTransition.crossesIntoCompleted(stored.readingStatus, resolved)) {
                database.novelsQueries.updateCompletedAt(System.currentTimeMillis(), novelId)
            }
        }
    }

    override suspend fun markOpened(novelId: Long) {
        database.novelsQueries.updateOpenedAt(System.currentTimeMillis(), novelId)
    }

    override suspend fun updateChapterReadState(
        novelId: Long,
        chapterPath: String,
        read: Boolean,
        position: Double,
        sortIndex: Long?,
    ): Boolean {
        var updated = false
        try {
            database.transaction {
                val chapters = database.novel_chaptersQueries
                    .getChaptersByNovelId(novelId, NovelMapper::mapChapter)
                    .awaitAsList()
                val matches = chapters.filter { it.relativePath == chapterPath }

                // A single-file TXT novel stores every chapter with the same relative_path (the file
                // name), so the path alone cannot identify a chapter there. The reader knows the
                // chapter's position in its own list, which is exactly the 0-based index the scanner
                // stored as sort_index, so use it to disambiguate; if it still does not resolve to
                // exactly one row, write nothing rather than risk marking the wrong chapter.
                val chapter = when {
                    matches.size == 1 -> matches.single()
                    sortIndex == null -> null
                    else -> matches.filter { it.sortIndex == sortIndex }.singleOrNull()
                }

                if (chapter != null) {
                    database.novel_chaptersQueries.updateReadState(
                        read = read,
                        position = position,
                        chapterId = chapter.id,
                    )

                    // 读完一章就是“整体进度”的一次真实推进，不能等下一次阅读位置保存才落库：
                    // 进程被杀/正常退出时，已读章节数至少能立即换算成对应百分比。
                    if (read && chapters.isNotEmpty()) {
                        val novel = database.novelsQueries
                            .getNovelById(novelId, NovelMapper::mapNovel)
                            .awaitAsOneOrNull()
                        if (novel != null) {
                            val readCount = chapters.count { it.read || it.id == chapter.id }
                            database.novelsQueries.advanceReadingProgress(
                                readingProgress = readCount.toDouble() / chapters.size.toDouble(),
                                novelId = novelId,
                            )
                        }
                    }
                    updated = true
                }
            }
        } catch (e: Exception) {
            // Reading state is best-effort: never let it break reading.
            updated = false
        }
        return updated
    }

    override suspend fun addReadingTime(novelId: Long, deltaMs: Long) {
        database.novelsQueries.addReadingTime(deltaMs, novelId)
    }

    override suspend fun updateMetadata(
        novelId: Long,
        title: String,
        author: String?,
        coverPath: String?,
        status: MetadataStatus,
    ) {
        database.novelsQueries.updateMetadata(title, author, coverPath, status.name, novelId)
    }

    override suspend fun setMetadataStatus(novelId: Long, status: MetadataStatus) {
        database.novelsQueries.updateMetadataStatus(status.name, novelId)
    }

    override suspend fun setFavorite(novelId: Long, favorite: Boolean) {
        database.novelsQueries.updateFavorite(favorite = favorite, novelId = novelId)
    }

    override suspend fun setOnShelf(novelId: Long, onShelf: Boolean) {
        database.novelsQueries.updateOnShelf(onShelf = onShelf, novelId = novelId)
    }

    override suspend fun markOnShelf(novelIds: List<Long>) {
        if (novelIds.isEmpty()) return
        database.novelsQueries.markOnShelfByIds(novelIds)
    }

    override suspend fun setReadingStatus(novelId: Long, status: ReadingStatus) {
        // Explicit user action: this is the one path allowed to move the status *backwards*
        // (e.g. "mark as unfinished"), so the requested value is written verbatim here.
        // `completed_at` follows the same "first crossing wins" rule as the reader path: it is
        // stamped only when the book was not already completed, and cleared only when the user
        // explicitly leaves the completed state.
        database.transaction {
            val stored = database.novelsQueries
                .getNovelById(novelId, NovelMapper::mapNovel)
                .awaitAsOneOrNull()
                ?: return@transaction

            database.novelsQueries.updateReadingStatus(readingStatus = status.name, novelId = novelId)

            when {
                status != ReadingStatus.COMPLETED -> database.novelsQueries.updateCompletedAt(null, novelId)
                ReadingStatusTransition.crossesIntoCompleted(stored.readingStatus, status) ->
                    database.novelsQueries.updateCompletedAt(System.currentTimeMillis(), novelId)
                else -> Unit // already completed: keep the original completion timestamp
            }
        }
    }

    /**
     * Reconciles [chapters] against the existing rows of [novelId].
     *
     * With [byContent] false, chapters are matched by exact [NovelChapter.relativePath]; with
     * [byContent] true (used after a rename/move) they are matched by their content fingerprint
     * (basename + size + last modified) so existing rows keep their id/read/position.
     *
     * ## P1-12：单文件 TXT 的章节共享 relativePath，必须按位置消歧
     *
     * 一个单文件 TXT 的所有章节行 `relative_path` 都是**同一个文件名**，只有 `sort_index`
     * 不同。旧实现只用 `relativePath` 做 key，于是：
     *  - `existing.associateBy(::key)` 把 N 行折叠成 1 行（后者覆盖前者）；
     *  - 新一轮的 N 个章节全部匹配到那 1 行 → 重复 UPDATE 同一行，其余章节既不更新也不插入；
     *  - 删旧行时又因为 key 相同把"还存在"的章节当成不存在。
     *
     * 结果就是扫描器最多只保留极少数章节行，与阅读器的 N 章对不上（P1-12 的"详情页章节数
     * 异常"）。现在 **path + sortIndex** 一起作为身份，重复 path 才能真正逐章对齐。
     *
     * 返回值语义保持不变。
     */
    private suspend fun reconcileChapters(
        novelId: Long,
        chapters: List<NovelChapter>,
        byContent: Boolean,
    ): Map<String, String> {
        val existing = database.novel_chaptersQueries
            .getChaptersByNovelId(novelId, NovelMapper::mapChapter)
            .awaitAsList()

        // 审计 R2-2（P1，数据丢失）：`chapters` 为空**不等于**"这本书现在没有章节"。
        // 备份恢复路径（NovelRestorer）在用户导出时关闭了"章节"选项的情况下会传 emptyList()，
        // 而下面的 reconcile 会把 `newKeys` 当成权威集合，把**全部既有章节行删掉**
        // （连同每章已读/进度）；漫画侧 MangaRestorer 只增不删，所以这个不对称一直没被发现。
        // 空集合一律视为"调用方没有章节信息"，直接跳过删除与对齐。
        if (chapters.isEmpty()) {
            logcat(LogPriority.INFO) {
                "NovelRepo: reconcileChapters called with empty chapter list for novelId=$novelId; " +
                    "keeping existing rows (a backup without chapters must not wipe them)"
            }
            return emptyMap()
        }

        // C-03：章节身份**不再**用 `sortIndex`。
        //
        // 旧实现 `key = "relativePath#sortIndex"` 把"位置"当身份：用户在目录型小说的中间
        // 插入/删除一章后，后续所有章节的 sortIndex 平移 → 全部 key 失配 → 旧行被删除、
        // 新行以 read=false/position=0 重建，**已读状态与阅读进度归零**。
        //
        // 现在交给 [ChapterIdentityResolver]：先按 (路径, 规范化标题) 配对，再按同路径分组
        // 内的位置兜底，最后才删除确实对不上的旧行（保留正常删除能力）。
        // sortIndex 从此只用于排序与兜底对齐，不再单独充当身份。
        val resolution = ChapterIdentityResolver.match(existing, chapters, byContent = byContent)
        val existingById = existing.associateBy { it.id }
        val pathMap = mutableMapOf<String, String>()

        // 删除：三步匹配之后仍未被任何新章节认领的旧行 —— 这才代表"章节真的没了"。
        resolution.removedExistingIds.forEach { id ->
            database.novel_chaptersQueries.deleteChapter(id)
        }

        chapters.forEachIndexed { index, chapter ->
            val previous = resolution.existingIdByIncomingIndex[index]?.let { existingById[it] }
            if (previous != null) {
                database.novel_chaptersQueries.updateFromScan(
                    title = chapter.title,
                    volume = chapter.volume,
                    volumeIndex = chapter.volumeIndex,
                    relativePath = chapter.relativePath,
                    sortIndex = chapter.sortIndex,
                    sizeBytes = chapter.sizeBytes,
                    lastModified = chapter.lastModified,
                    chapterId = previous.id,
                )
                pathMap[previous.relativePath] = chapter.relativePath
            } else {
                // 新章节：这是唯一会写入 read=false / position=0 的路径，
                // 已存在的章节永远不会走到这里（它们在上面被原地 UPDATE）。
                database.novel_chaptersQueries.insert(
                    novelId = novelId,
                    title = chapter.title,
                    volume = chapter.volume,
                    volumeIndex = chapter.volumeIndex,
                    relativePath = chapter.relativePath,
                    sortIndex = chapter.sortIndex,
                    sizeBytes = chapter.sizeBytes,
                    lastModified = chapter.lastModified,
                    read = false,
                    position = 0.0,
                )
            }
        }

        return pathMap
    }
    override suspend fun restoreReadingState(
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
    ): Boolean {
        // Only the user-owned columns: `upsertNovel` deliberately writes the scanner-owned ones.
        // Restoring through that method alone silently discarded progress/time/favorite/hidden.
        database.novelsQueries.restoreReadingState(
            author = author,
            favorite = favorite,
            readingStatus = readingStatus.name,
            lastReadAt = lastReadAt,
            currentChapterPath = currentChapterPath,
            currentChapterPosition = currentChapterPosition,
            readingProgress = readingProgress,
            lastOpenedAt = lastOpenedAt,
            completedAt = completedAt,
            totalReadingTime = totalReadingTime,
            onShelf = onShelf,
            hidden = hidden,
            novelId = novelId,
        )
        return true
    }

    override suspend fun restoreNovelWithChapterStates(
        novel: Novel,
        chapters: List<NovelChapter>,
    ): Long {
        return database.transactionWithResult {
            val novelId = database.novelsQueries
                .getNovelByRelativePath(novel.relativePath, NovelMapper::mapNovel)
                .awaitAsOneOrNull()
                ?.id
                ?.also { existingId ->
                    database.novelsQueries.updateFromScan(
                        title = novel.title,
                        type = novel.type.name,
                        format = novel.format.name,
                        relativePath = novel.relativePath,
                        coverPath = novel.coverPath,
                        fileSize = novel.fileSize,
                        chapterCount = novel.chapterCount,
                        dateModified = novel.dateModified,
                        novelId = existingId,
                    )
                }
                ?: database.novelsQueries.insertReturningId(
                    title = novel.title,
                    type = novel.type.name,
                    format = novel.format.name,
                    relativePath = novel.relativePath,
                    coverPath = novel.coverPath,
                    fileSize = novel.fileSize,
                    chapterCount = novel.chapterCount,
                    dateAdded = novel.dateAdded,
                    dateModified = novel.dateModified,
                ).awaitAsOne()

            if (chapters.isEmpty()) return@transactionWithResult novelId

            val existing = database.novel_chaptersQueries
                .getChaptersByNovelId(novelId, NovelMapper::mapChapter)
                .awaitAsList()
            val resolution = ChapterIdentityResolver.match(existing, chapters, byContent = false)

            chapters.forEachIndexed { index, backupChapter ->
                val matchedId = resolution.existingIdByIncomingIndex[index]
                if (matchedId != null) {
                    database.novel_chaptersQueries.updateReadState(
                        read = backupChapter.read,
                        position = backupChapter.position.coerceIn(0.0, 1.0),
                        chapterId = matchedId,
                    )
                } else {
                    database.novel_chaptersQueries.insert(
                        novelId = novelId,
                        title = backupChapter.title,
                        volume = backupChapter.volume,
                        volumeIndex = backupChapter.volumeIndex,
                        relativePath = backupChapter.relativePath,
                        sortIndex = backupChapter.sortIndex,
                        sizeBytes = backupChapter.sizeBytes,
                        lastModified = backupChapter.lastModified,
                        read = backupChapter.read,
                        position = backupChapter.position.coerceIn(0.0, 1.0),
                    )
                }
            }
            novelId
        }
    }
}
