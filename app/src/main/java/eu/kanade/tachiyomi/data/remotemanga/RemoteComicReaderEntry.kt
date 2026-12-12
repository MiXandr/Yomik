package eu.kanade.tachiyomi.data.remotemanga

import android.content.Context
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.remote.RemoteComicIdentity
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * 电脑漫画 → 内置阅读器 的统一入口（folder → Manga、comic → Chapter 镜像）。
 *
 * 点击某个远程 comic 时：
 *  1. 确保其所属 folder 对应的 Mihon Manga 存在（复用/创建，url 用 [RemoteComicIdentity]
 *     稳定身份编码，source = [RemoteMangaSource].ID，favorite = true）；
 *  2. **同步整个 folder**：folder 内全部 comics 映射为 chapters（sourceOrder = 浏览顺序），
 *     保证 内置阅读器 的「上一章/下一章」与 [RemoteMangaSource.getMangaUpdate] 全量一致；
 *  3. 目标 comic 的 chapter 若已存在 → 复用（阅读状态保留，应用数据库 为权威）；
 *     若不存在 → 创建，并用 RemoteIndexDb 既有进度初始化（1-based → 0-based 换算）。
 */
class RemoteComicReaderEntry(
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val serverStore: RemoteServerStore,
    private val indexDb: RemoteIndexDb,
) {

    /**
     * 确保 folder → manga 镜像存在并同步全部章节，返回 (mangaId, 目标 chapterId)。
     */
    suspend fun ensureAndOpen(
        serverId: String,
        libraryId: Int,
        folderId: Int,
        folderName: String,
        target: RemoteIndexDb.ComicRow,
    ): Pair<Long, Long> {
        val server = serverStore.get(serverId) ?: error("Remote server not found: $serverId")
        val identity = RemoteComicIdentity.folderOf(server.id, libraryId, folderId)
        val mangaUrl = identity.mangaUrl()

        // 1. folder → Manga（复用，绝不重复创建）。
        //    注意：远程漫画**不加入本地书架**（favorite=false）——本地书架只显示本地漫画；
        //    阅读不依赖 favorite（Reader 从 DB 按 id 读取），进度走 应用数据库 + RemoteIndexDb 桥接。
        var manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, RemoteMangaSource.ID)
        if (manga == null) {
            val toInsert = SManga.create().apply {
                title = folderName.ifBlank { "Library" }
                url = mangaUrl
                initialized = true
            }.toDomainManga(RemoteMangaSource.ID).copy(favorite = false)
            mangaRepository.insertNetworkManga(listOf(toInsert))
            manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, RemoteMangaSource.ID)
            checkNotNull(manga) { "failed to insert remote manga $mangaUrl" }
        } else if (manga.favorite) {
            // 历史版本曾把远程漫画置为书架（favorite=true）：从书架移除，本地书架保持干净。
            mangaRepository.update(MangaUpdate(id = manga.id, favorite = false))
        }

        // 2. 同步整个 folder（顺序 = 浏览显示顺序 → sourceOrder；已存在章节复用不覆盖进度）。
        //    内置阅读器 章节列表按 sourceOrder 降序排序，因此这里**反向**映射 sourceOrder
        //    （fileName 升序的第一个 → 最大 sourceOrder），使列表 = 阅读顺序 → 上一章/下一章方向正确。
        val comics = indexDb.getComics(serverId, libraryId, folderId)
        var targetChapterId: Long? = null
        for ((index, comic) in comics.withIndex()) {
            val chapterUrl = RemoteComicIdentity(serverId, libraryId, folderId, comic.remoteId).chapterUrl()
            val expectedSourceOrder = (comics.size - 1 - index).toLong()
            var chapter = chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id)
            if (chapter == null) {
                val toInsert = Chapter.create().copy(
                    mangaId = manga.id,
                    url = chapterUrl,
                    name = comic.title.ifBlank { comic.fileName },
                    dateUpload = 0L,
                    chapterNumber = -1.0,
                    sourceOrder = expectedSourceOrder,
                    // 首次创建：用 RemoteIndexDb 既有进度初始化（current_page 1-based → last_page_read 0-based）。
                    read = comic.read,
                    lastPageRead = (comic.currentPage - 1).coerceAtLeast(0).toLong(),
                )
                val inserted = chapterRepository.addAll(listOf(toInsert))
                chapter = inserted.firstOrNull() ?: chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id)
                checkNotNull(chapter) { "failed to insert remote chapter $chapterUrl" }
            } else if (chapter.sourceOrder != expectedSourceOrder) {
                // 复用分支：纠正旧版本写入的正向 sourceOrder（反向映射策略），保证上一章/下一章方向一致；
                // 不动 read/lastPageRead（阅读状态保留）。
                chapterRepository.update(ChapterUpdate(id = chapter.id, sourceOrder = expectedSourceOrder))
            }
            if (comic.remoteId == target.remoteId) {
                targetChapterId = chapter.id
            }
        }
        checkNotNull(targetChapterId) { "target remote comic chapter not found" }
        return manga.id to targetChapterId
    }

    /** 确保镜像存在并通过 内置阅读器 打开目标 comic。 */
    suspend fun openReader(
        context: Context,
        serverId: String,
        libraryId: Int,
        folderId: Int,
        folderName: String,
        target: RemoteIndexDb.ComicRow,
    ) {
        val (mangaId, chapterId) = ensureAndOpen(serverId, libraryId, folderId, folderName, target)
        context.startActivity(ReaderActivity.newIntent(context, mangaId, chapterId))
    }
}
