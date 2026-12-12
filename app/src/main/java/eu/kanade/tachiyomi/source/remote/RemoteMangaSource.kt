package eu.kanade.tachiyomi.source.remote

import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate

/**
 * 电脑漫画（YACReader）的 Mihon 内部数据源 —— 只服务 内置阅读器，不做浏览。
 *
 * 设计（Phase 3 统一 Reader）：
 *  - **folder → Manga、comic → Chapter** 镜像（manga.url / chapter.url 使用
 *    [RemoteComicIdentity] 的稳定身份编码，不依赖数据库自增 id）；
 *  - 不实现 Browse（getPopularManga/getLatestUpdates/getSearchManga 返回空）；
 *  - **getMangaUpdate 必须返回整个 folder 的全量 comics 章节**——否则
 *    `SyncChaptersWithSource` 会删除不在返回列表的章节（书架更新/章节导航被破坏），
 *    空列表还会抛 NoChaptersException。
 *  - 页面加载完全由 [eu.kanade.tachiyomi.ui.reader.loader.RemotePageLoader] 承担，
 *    getPageList 不需要实现。
 */
class RemoteMangaSource(
    private val indexDb: RemoteIndexDb,
) : Source, UnmeteredSource {

    override val id: Long = ID

    override val name: String = "Remote manga (YACReader)"

    override val lang: String = "other"

    override val supportsLatest: Boolean = false

    override fun getFilterList(): FilterList = FilterList()

    // ---- Browse：远程浏览走 RemoteFolderScreen（不依赖 source browse） ----

    override suspend fun getPopularManga(page: Int): MangasPage = MangasPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int): MangasPage = MangasPage(emptyList(), false)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        MangasPage(emptyList(), false)

    // ---- 更新：返回整个 folder 的全量章节（防误删/防 NoChaptersException） ----

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val identity = RemoteComicIdentity.parseMangaUrl(manga.url)
        if (identity == null) {
            // 不是远程身份（防御）：原样返回，不产生删除/异常。
            return SMangaUpdate(manga, chapters)
        }
        val rows = indexDb.getComics(identity.serverId, identity.libraryId, identity.folderId)
        // 返回**反向顺序**：内置阅读器 对章节列表按 sourceOrder 降序排序（`getChapterSort(SOURCE, false)`），
        // 反向映射使最终列表 = 阅读顺序（fileName 升序）→ 「上一章/下一章」= 文件顺序的前/后一本。
        return SMangaUpdate(manga, rows.reversed().map { it.toSChapter() })
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> =
        throw UnsupportedOperationException("Remote pages are loaded by RemotePageLoader")

    companion object {
        /**
         * 固定内部 source id：远大于任何 Mihon 扩展 source id（扩展 id 为 Int 范围），
         * 且与 `LocalSource.ID = 0L` 不冲突。此 source 只存在于 app 进程内，不来自扩展。
         */
        const val ID = 9_001_000_000L
    }
}

/** RemoteIndexDb 的 comic 行 → Mihon SChapter（folder → manga 镜像中的章节）。 */
internal fun RemoteIndexDb.ComicRow.toSChapter(): SChapter = SChapter.create().apply {
    url = "comic:$remoteId"
    name = title.ifBlank { fileName }
    chapter_number = -1.0f
}
